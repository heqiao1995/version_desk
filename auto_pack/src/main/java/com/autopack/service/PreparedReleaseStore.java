package com.autopack.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import javax.annotation.PreDestroy;
import java.io.*;
import java.nio.file.Files;
import java.time.Clock;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.concurrent.*;

/** Two completed disk-backed releases at most; leases protect files while downloading. */
@Service
@Slf4j
public class PreparedReleaseStore {
    public static final long TTL_MILLIS = 30L * 60 * 1000;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Clock clock;
    private final ScheduledExecutorService cleanup = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r,"auto-pack-expiry"); thread.setDaemon(true); return thread;
    });
    private static class Entry {
        final ReleasePackService.ReleaseFile file; final long expires;
        int readers;
        boolean removed;
        Entry(ReleasePackService.ReleaseFile file,long expires) { this.file=file; this.expires=expires; }
    }
    private final ObjectMapper mapper;
    public PreparedReleaseStore() { this(Clock.systemUTC()); }
    public PreparedReleaseStore(Clock clock) { this(clock,new ObjectMapper()); }
    @org.springframework.beans.factory.annotation.Autowired
    public PreparedReleaseStore(ObjectMapper mapper) { this(Clock.systemUTC(),mapper); }
    public PreparedReleaseStore(Clock clock,ObjectMapper mapper) {
        this.clock=clock;this.mapper=mapper;
        cleanup.scheduleWithFixedDelay(() -> { try { expire(); } catch (Exception ex) { log.warn("Temporary release cleanup failed",ex); } },1,1,TimeUnit.MINUTES);
        cleanup.scheduleWithFixedDelay(() -> { try { sweepStale(); } catch (Exception ex) { log.warn("残留临时组包目录清理失败",ex); } },0,1,TimeUnit.HOURS);
    }

    /** Leftovers of killed or crashed processes. Far older than any cache lifetime, and never a workspace still held here. */
    static final long STALE_MILLIS = 6L * 60 * 60 * 1000;
    public void sweepStale() throws IOException {
        java.nio.file.Path temp=java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();
        if(!Files.isDirectory(temp)) return;
        Set<java.nio.file.Path> live=new HashSet<>();
        synchronized(this) { for(Entry entry:entries.values()) live.add(entry.file.getPath().getParent().toAbsolutePath().normalize()); }
        List<java.nio.file.Path> stale=new ArrayList<>();
        long cutoff=System.currentTimeMillis()-STALE_MILLIS;
        try(java.util.stream.Stream<java.nio.file.Path> children=Files.list(temp)) {
            for(java.nio.file.Path child:(Iterable<java.nio.file.Path>)children::iterator) {
                String name=child.getFileName().toString();
                if(!name.startsWith("auto-pack-release-") && !name.startsWith("auto-pack-upload-")) continue;
                if(Files.isSymbolicLink(child) || live.contains(child.toAbsolutePath().normalize())) continue;
                if(Files.getLastModifiedTime(child).toMillis()<cutoff) stale.add(child);
            }
        }
        for(java.nio.file.Path child:stale) {
            try { com.autopack.util.ReleaseFiles.deleteTree(child); log.info("已清理残留临时组包目录 {}",child.getFileName()); }
            catch(IOException ex) { log.warn("残留临时组包目录 {} 无法删除",child.getFileName(),ex); }
        }
    }
    public Map<String,Object> put(ReleasePackService.ReleaseFile file) throws IOException {
        String token=UUID.randomUUID().toString();
        synchronized(this) {
            expire();
            while(entries.size()>=2) remove(entries.keySet().iterator().next());
            entries.put(token,new Entry(file,clock.millis()+TTL_MILLIS));
        }
        try { return describe(token); } catch (IOException | RuntimeException ex) { remove(token); throw ex; }
    }
    /** Holds a reader lease while reading the sidecar files outside the store lock, so removal cannot delete them mid-read. */
    public Map<String,Object> describe(String token) throws IOException {
        return use(token,file->describe(token,file));
    }
    private Map<String,Object> describe(String token,ReleasePackService.ReleaseFile file) throws IOException {
        long expires;
        synchronized(this) { Entry entry=entries.get(token); expires=entry==null?clock.millis():entry.expires; }
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("token",token); result.put("fileName",file.getName()); result.put("size",Files.size(file.getPath()));
        result.put("expiresAt",expires); result.put("downloadUrl","/api/release/prepared/"+token+"/download");
        result.put("validation",file.getReport());
        java.nio.file.Path metadata=file.getPath().getParent().resolve(ReleasePackService.METADATA_FILE);
        if(Files.isRegularFile(metadata))result.put("packaging",mapper.readTree(metadata.toFile()));
        java.nio.file.Path view=file.getPath().getParent().resolve("input-view.json");
        if(Files.isRegularFile(view))result.putAll(mapper.readValue(view.toFile(),Map.class));
        return result;
    }
    private Entry find(String token) throws IOException {
        Entry entry=entries.get(token);
        if(entry==null || entry.expires<=clock.millis()) {
            if(entry!=null) remove(token);
            throw new ResponseStatusException(HttpStatus.GONE,"已准备的版本包不存在或已过期，请重新生成");
        }
        return entry;
    }
    @FunctionalInterface public interface FileAction<T> { T apply(ReleasePackService.ReleaseFile file) throws IOException; }
    public <T> T use(String token,FileAction<T> action) throws IOException {
        Entry entry;
        synchronized(this) { entry=find(token); entry.readers++; }
        try { return action.apply(entry.file); }
        finally {
            synchronized(this) {
                entry.readers--;
                if(entry.removed && entry.readers==0) {
                    try { entry.file.close(); }
                    catch(IOException|RuntimeException ex) { log.warn("已移除的准备结果临时目录无法删除，将由定时清理处理：{}",entry.file.getPath().getParent(),ex); }
                }
            }
        }
    }
    public void download(String token,javax.servlet.http.HttpServletResponse response) throws IOException {
        use(token,file->{ReleaseControllerSupport.write(file,response);return null;});
    }
    public synchronized void remove(String token) throws IOException {
        Entry entry=entries.get(token);
        if(entry!=null) {
            if(entry.readers==0) entry.file.close();
            entry.removed=true; entries.remove(token);
        }
    }
    public synchronized void expire() throws IOException {
        for(String token:new ArrayList<>(entries.keySet())) if(entries.get(token).expires<=clock.millis()) remove(token);
    }
    @PreDestroy public synchronized void close() {
        cleanup.shutdownNow();
        for(String token:new ArrayList<>(entries.keySet())) try { remove(token); } catch(IOException ex) { log.warn("Temporary release cleanup failed",ex); }
    }
}
