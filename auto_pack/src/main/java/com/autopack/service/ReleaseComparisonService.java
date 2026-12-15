package com.autopack.service;

import com.autopack.service.WorkstationModel.Version;
import com.autopack.util.ReleaseFiles;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import javax.annotation.PreDestroy;
import javax.servlet.http.HttpServletResponse;
import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/** An uploaded manual ZIP and an immutable snapshot of its system counterpart. Both are local to this comparison. */
@Service
@Slf4j
public class ReleaseComparisonService {
    private final WorkstationStore store;
    private final ComparisonVersions versions;
    private final DeliveryPackageComparison comparison;
    private final Map<String,Session> sessions = new HashMap<>();
    private static final long TIMEOUT = Duration.ofMinutes(30).toMillis();
    private static final int MAX_SESSIONS = 4;

    public ReleaseComparisonService(WorkstationStore store, ComparisonVersions versions, DeliveryPackageComparison comparison) {
        this.store = store; this.versions = versions; this.comparison = comparison;
    }

    private static final class Session {
        final String token = UUID.randomUUID().toString();
        final Path dir, left, right;
        final String fileName;
        int users;
        long touched;
        boolean closed;
        String outputId;
        Session(Path dir, String version) {
            this.dir = dir; left = dir.resolve("system.zip"); right = dir.resolve("manual.zip");
            fileName = version + ".zip";
        }
    }

    public Map<String,Object> supplement(String versionId, String previousId) throws IOException {
        if (blank(versionId) || blank(previousId) || versionId.equals(previousId)) {
            throw new IllegalArgumentException("请选择补充 B 版本和用于比对的上一版本");
        }
        return store.withVersions(Arrays.asList(previousId,versionId), sources -> {
            WorkstationStore.MergeSource left = sources.get(0), right = sources.get(1);
            ComparisonVersions.requirePrevious(left.getVersion(),right.getVersion());
            Map<String,Object> result = new LinkedHashMap<>(comparison.compare(left.getRelease(),right.getRelease()));
            result.put("leftLabel",left.getVersion().getVersion()); result.put("rightLabel",right.getVersion().getVersion());
            return result;
        });
    }

    public Map<String,Object> manual(String id, MultipartFile file) throws IOException {
        if (blank(id)) throw new IllegalArgumentException("请选择用于比对的基准版本");
        String name = file == null ? null : file.getOriginalFilename();
        if (blank(name) || file.isEmpty() || !name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            throw new IllegalArgumentException("请上传用于比对的完整版本 ZIP");
        }
        if (file.getSize() > ExecutionArchiveReader.MAX_UPLOAD_BYTES) throw new IllegalArgumentException("上传的版本 ZIP 不能超过 500 MB");
        return store.withVersions(Collections.singletonList(id), sources -> {
            WorkstationStore.MergeSource source = sources.get(0);
            Version version = source.getVersion();
            versions.requireBaseline(version);
            Session session = open(version.getVersion());
            try {
                try { Files.createLink(session.left,source.getRelease()); }
                catch (IOException | UnsupportedOperationException ex) { Files.copy(source.getRelease(),session.left); }
                file.transferTo(session.right.toFile());
                Map<String,Object> result = new LinkedHashMap<>(comparison.compare(session.left,session.right));
                result.put("leftLabel",version.getVersion()); result.put("rightLabel",name);
                result.put("token",session.token);
                return result;
            } catch (IOException | RuntimeException ex) {
                discard(session.token);
                throw ex;
            } finally { release(session); }
        });
    }

    public Map<String,Object> build(String token, Map<String,String> choices) throws IOException {
        if (choices == null) throw new IllegalArgumentException("请提交各项差异的选用结果");
        Session session = acquire(token);
        try {
            synchronized (session) {
                String outputId = UUID.randomUUID().toString();
                Path output = session.dir.resolve("result-" + outputId + ".zip");
                try { comparison.build(session.left,session.right,choices,output); }
                catch (IOException | RuntimeException ex) { Files.deleteIfExists(output); throw ex; }
                if (session.outputId != null) Files.deleteIfExists(session.dir.resolve("result-" + session.outputId + ".zip"));
                session.outputId = outputId;
                Map<String,Object> result = new LinkedHashMap<>();
                result.put("fileName",session.fileName);
                result.put("downloadUrl","/api/workstation/comparisons/" + token + "/outputs/" + outputId + "/download");
                return result;
            }
        } finally { release(session); }
    }

    public void download(String token, String outputId, HttpServletResponse response) throws IOException {
        Session session = acquire(token);
        try {
            synchronized (session) {
                if (!outputId.equals(session.outputId)) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"该结果已由新的选用结果替代，请重新生成");
                Path path = session.dir.resolve("result-" + session.outputId + ".zip");
                ReleaseControllerSupport.write(new ReleasePackService.ReleaseFile(path,session.fileName,null),response);
            }
        } finally { release(session); }
    }

    private static boolean blank(String value) { return value == null || value.trim().isEmpty(); }

    private synchronized Session open(String version) throws IOException {
        expire();
        if (sessions.size() >= MAX_SESSIONS) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                "同时保留的版本比对已达上限，请先结束其他比对，或稍后重试");
        Session session = new Session(Files.createTempDirectory("versiondesk-compare-"),version);
        session.users = 1; sessions.put(session.token,session); return session;
    }

    private synchronized Session acquire(String token) {
        expire();
        Session session = sessions.get(token);
        if (session == null || session.closed) throw new ResponseStatusException(HttpStatus.GONE,"本次比对已结束或过期，请重新上传比对包");
        session.users++; return session;
    }

    private synchronized void release(Session session) {
        session.users--; session.touched = System.currentTimeMillis();
        if (session.closed && session.users == 0) remove(session);
    }

    public synchronized void discard(String token) {
        Session session = sessions.get(token);
        if (session == null) return;
        session.closed = true;
        if (session.users == 0) remove(session);
    }

    private void remove(Session session) {
        try { ReleaseFiles.deleteTree(session.dir); sessions.remove(session.token); }
        catch (IOException ex) { session.closed = true; log.warn("未能清理版本比对临时目录 {}",session.dir,ex); }
    }

    @Scheduled(fixedDelay=60000)
    public synchronized void expire() {
        long now = System.currentTimeMillis();
        for (Session s : new ArrayList<>(sessions.values())) {
            if (s.users == 0 && (s.closed || now-s.touched >= TIMEOUT)) remove(s);
        }
    }

    @PreDestroy
    public synchronized void close() {
        for (String token : new ArrayList<>(sessions.keySet())) discard(token);
    }
}
