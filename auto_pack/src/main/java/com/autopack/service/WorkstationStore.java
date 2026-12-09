package com.autopack.service;

import com.autopack.enums.ModuleType;
import com.autopack.util.ReleaseFiles;
import com.autopack.util.RequestChecks;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.*;
import org.springframework.web.multipart.MultipartFile;
import javax.annotation.PreDestroy;
import javax.servlet.http.HttpServletResponse;
import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.*;
import static com.autopack.service.WorkstationModel.*;

/** Completed release ledger and one production interface baseline per module. No deployment is performed. */
@Service @Slf4j
public class WorkstationStore implements AutoCloseable {
    private final Path root,packages,baselines;
    private final ObjectMapper mapper;private final InterfaceCatalogService catalogs;private final WorkstationPackageReader reader;
    private State state;private final Map<String,Catalog> cache=new HashMap<>();private final Map<String,Integer> downloads=new HashMap<>();private final Set<String> pendingDeletion=new HashSet<>();
    private final FileChannel lockChannel;private final FileLock processLock;
    private final Map<String,PendingImport> pendingImports=new LinkedHashMap<>();
    private static final class PendingImport {InterfaceImport event;ImportPlan plan;byte[] bytes;long created=System.nanoTime();}

    public WorkstationStore(@Value("${autopack.workstation-directory:./data/workstation}") String directory,ObjectMapper mapper,InterfaceCatalogService catalogs,WorkstationPackageReader reader) throws IOException {
        this.root=Paths.get(directory).toAbsolutePath().normalize();this.mapper=mapper;this.catalogs=catalogs;this.reader=reader;
        Files.createDirectories(root);if(Files.isSymbolicLink(root))throw new IOException("工作站数据目录不能是符号链接");
        this.packages=root.resolve("versions");this.baselines=root.resolve("baselines");Files.createDirectories(packages);Files.createDirectories(baselines);
        if(Files.isSymbolicLink(packages)||Files.isSymbolicLink(baselines))throw new IOException("工作站存储目录无效");
        lockChannel=FileChannel.open(root.resolve("workstation.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
        FileLock acquired;
        try{acquired=lockChannel.tryLock();}catch(OverlappingFileLockException ex){lockChannel.close();throw new IOException("工作站数据目录已被其他服务使用",ex);}
        if(acquired==null){lockChannel.close();throw new IOException("工作站数据目录已被其他服务使用");}processLock=acquired;
        try {
            Path index=root.resolve(INDEX),backup=root.resolve(INDEX_BACKUP);
            if(Files.isSymbolicLink(index)||Files.isSymbolicLink(backup))throw new IOException("工作站索引无效");
            state=loadState(index,backup);
            checkSequences(state);
            migrateTasks(state);
            quarantineOrphans();
        } catch(IOException|RuntimeException ex){processLock.release();lockChannel.close();throw ex;}
    }
    private static final String INDEX="index.json",INDEX_BACKUP="index.json.bak";
    /** Task lists saved before tasks could be edited have no ids and no base; they cannot be written back until refreshed from the document. */
    private void migrateTasks(State loaded) {
        TaskLedger ledger=loaded.getProductionTasks();if(ledger==null)return;
        boolean old=false;for(ProductionTask task:ledger.getTasks())if(task.getId()==null){task.setId(UUID.randomUUID().toString().substring(0,13));old=true;}
        if(old||ledger.getBase().isEmpty()&&!ledger.getTasks().isEmpty()){ledger.setBase(copyTasks(ledger.getTasks()));ledger.setBaseHash(null);for(ProductionTask task:ledger.getBase())task.setRow(null);for(ProductionTask task:ledger.getTasks())task.setRow(null);}
    }

    /** Falls back to the previous index only when the current one cannot be read; the unreadable file is kept for review. */
    private State loadState(Path index,Path backup) throws IOException {
        IOException failure=null;
        if(Files.exists(index)) {
            try{return validated(mapper.readValue(index.toFile(),State.class));}
            catch(IOException|RuntimeException ex){failure=ex instanceof IOException?(IOException)ex:new IOException(ex.getMessage(),ex);}
        }
        if(!Files.isRegularFile(backup)) {
            if(failure!=null)throw new IOException("工作站索引 index.json 无法读取，且没有可用的 index.json.bak，请人工修复后再启动",failure);
            return new State();
        }
        State recovered;
        try{recovered=validated(mapper.readValue(backup.toFile(),State.class));}
        catch(IOException|RuntimeException ex){IOException both=new IOException("工作站索引 index.json 与 index.json.bak 都无法读取，请人工修复后再启动",ex);if(failure!=null)both.addSuppressed(failure);throw both;}
        String kept="无";
        if(Files.exists(index)){Path corrupt=root.resolve(INDEX+".corrupt-"+stamp());Files.move(index,corrupt);kept=corrupt.getFileName().toString();}
        replaceDurably(index,Files.readAllBytes(backup));
        log.error("工作站索引 index.json 无法读取或缺失，已改用上一份 index.json.bak 恢复（台账版本 {}），原文件保留为 {}。备份之后的最近一次操作需要人工核对。",recovered.getRevision(),kept,failure);
        return recovered;
    }
    private static State validated(State loaded) throws IOException {
        if(loaded==null)throw new IOException("工作站索引为空");
        if(loaded.getSchemaVersion()!=1)throw new IOException("工作站数据版本不兼容");
        for(Map.Entry<String,Version> entry:loaded.getVersions().entrySet())if(!uuid(entry.getKey())||entry.getValue()==null||!entry.getKey().equals(entry.getValue().getId()))throw new IOException("版本记录无效");
        return loaded;
    }
    /** Replay orders events by sequence per module; a duplicate would silently drop one event from the ledger. */
    static void checkSequences(State loaded) throws IOException {
        Map<String,Map<Long,String>> seen=new HashMap<>();
        for(Version version:loaded.getVersions().values())if(version.isPublished())
            sequence(seen,version.getModule(),version.getPublicationSequence(),"版本 "+version.getVersion()+"（"+version.getId()+"）");
        for(InterfaceImport event:loaded.getImports().values())if(!event.isInitial())
            sequence(seen,event.getModule(),event.getSequence(),"导入 "+event.getName()+"（"+event.getId()+"）");
    }
    private static void sequence(Map<String,Map<Long,String>> seen,String module,long sequence,String label) throws IOException {
        String previous=seen.computeIfAbsent(String.valueOf(module),key->new HashMap<>()).putIfAbsent(sequence,label);
        if(previous!=null)throw new IOException("工作站索引中模块 "+module+" 的发布/导入事件序号 "+sequence+" 重复（"+previous+" 与 "+label+"），无法确定台账重放顺序，已拒绝启动，请人工修复 index.json");
    }
    /** Package directories missing from the index are moved aside instead of deleted, so a restored older index cannot destroy newer releases. */
    private void quarantineOrphans() throws IOException {
        List<Path> orphans;
        try(Stream<Path> children=Files.list(packages)){orphans=children.filter(child->uuid(child.getFileName().toString())&&!state.getVersions().containsKey(child.getFileName().toString())).collect(Collectors.toList());}
        if(orphans.isEmpty())return;
        Path target=root.resolve("orphans");Files.createDirectories(target);if(Files.isSymbolicLink(target))throw new IOException("工作站隔离目录无效");
        for(Path orphan:orphans) {
            Path moved=target.resolve(orphan.getFileName()+"-"+stamp());Files.move(orphan,moved);
            log.warn("版本目录 {} 不在工作站索引中，已移到 {}，请人工确认后再删除",orphan.getFileName(),root.relativize(moved));
        }
    }
    private static String stamp(){return java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))+"-"+UUID.randomUUID().toString().substring(0,8);}
    /** Writes, flushes to disk, then atomically replaces the target. */
    private void replaceDurably(Path target,byte[] content) throws IOException {
        Path temporary=root.resolve(target.getFileName()+"-"+UUID.randomUUID()+".tmp");
        try {
            writeDurably(temporary,content);
            try{Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
            catch(AtomicMoveNotSupportedException ex){Files.move(temporary,target,StandardCopyOption.REPLACE_EXISTING);}
        } finally {Files.deleteIfExists(temporary);}
    }
    private static void writeDurably(Path file,byte[] content) throws IOException {
        try(FileChannel channel=FileChannel.open(file,StandardOpenOption.CREATE,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING)) {
            java.nio.ByteBuffer buffer=java.nio.ByteBuffer.wrap(content);while(buffer.hasRemaining())channel.write(buffer);channel.force(true);
        }
    }
    private static void forceToDisk(Path file) throws IOException {
        try(FileChannel channel=FileChannel.open(file,StandardOpenOption.WRITE)){channel.force(true);}
    }
    @PreDestroy public void close() throws IOException {if(processLock.isValid())processLock.release();if(lockChannel.isOpen())lockChannel.close();}
    public synchronized List<Map<String,Object>> versions(){return state.getVersions().values().stream().sorted(Comparator.comparing((Version version)->instant(version.getCreatedAt())).reversed()).map(this::publicVersion).collect(Collectors.toList());}
    private static Instant instant(String value){try{return value==null?Instant.EPOCH:Instant.parse(value);}catch(java.time.format.DateTimeParseException ex){return Instant.EPOCH;}}

    public Map<String,Object> register(String token,ReleasePackService.ReleaseFile source) throws IOException {return register(token,source,null);}
    /** {@code taskNos} links the new version to production tasks; numbers must exist in the task ledger. */
    public Map<String,Object> register(String token,ReleasePackService.ReleaseFile source,List<String> taskNos) throws IOException {
        synchronized(this){if(taskNos!=null)cleanTaskNos(taskNos,linkedTaskNos());}
        synchronized(this){for(Version version:state.getVersions().values())if(token.equals(version.getSourceToken()))return publicVersion(version);}
        String id=UUID.randomUUID().toString();Path directory=packages.resolve(id);Files.createDirectory(directory);boolean committed=false;
        try {
            Path file=directory.resolve("release.zip");try{Files.createLink(file,source.getPath());}catch(IOException|UnsupportedOperationException ex){Files.copy(source.getPath(),file);}
            forceToDisk(file);
            Path sourceMetadata=source.getPath().getParent().resolve(ReleasePackService.METADATA_FILE),metadata=null;
            if(Files.isRegularFile(sourceMetadata)) {metadata=directory.resolve(ReleasePackService.METADATA_FILE);Files.copy(sourceMetadata,metadata);forceToDisk(metadata);}
            Version version=reader.read(file,source.getName(),directory,metadata);version.setId(id);version.setSourceToken(token);version.setCreatedAt(Instant.now().toString());
            synchronized(this){
                if(taskNos!=null)version.setTaskNos(cleanTaskNos(taskNos,linkedTaskNos()));
                for(Version existing:state.getVersions().values())if(token.equals(existing.getSourceToken()))return publicVersion(existing);
                // An unpublished version does not change any module ledger.
                State next=copyState();next.getVersions().put(id,version);commit(next,Collections.emptySet());committed=true;return publicVersion(version);
            }
        } finally {if(!committed)ReleaseFiles.deleteTree(directory);}
    }

    /** XLSX parsing runs outside the store lock; the state checks run before parsing and again, authoritatively, under the lock. */
    public Map<String,Object> importBaseline(String module,MultipartFile upload) throws IOException {
        checkModule(module);
        synchronized(this){checkBaselineReplaceable(module);}
        if(upload==null||upload.isEmpty()||upload.getSize()>10L*1024*1024)throw new IllegalArgumentException("接口汇总初版须为非空 XLSX，且不能超过 10 MB");
        RequestChecks.fileName(upload.getOriginalFilename(),"初版文件名");
        if(!upload.getOriginalFilename().toLowerCase(Locale.ROOT).endsWith(".xlsx"))throw new IllegalArgumentException("请将接口汇总另存为 XLSX 后导入");
        byte[] bytes=upload.getBytes();
        Baseline baseline=catalogs.read(module,upload.getOriginalFilename(),bytes);baseline.setId(UUID.randomUUID().toString());
        synchronized(this) {
            checkBaselineReplaceable(module);baseline.setImportedAt(Instant.now().toString());
            Path file=baselines.resolve(baseline.getId()+".xlsx");boolean committed=false;
            try{writeDurably(file,bytes);State next=copyState();next.getBaselines().put(module,baseline);commit(next,Collections.singleton(module));committed=true;return summary(module,true);}finally{if(!committed)Files.deleteIfExists(file);}
        }
    }
    private void checkBaselineReplaceable(String module) {
        if(state.getImports().values().stream().anyMatch(event->event.getModule().equals(module)))throw conflict("已有导入更新记录，请使用导入更新并预览变更，不能替换最初的基准");
        if(state.getVersions().values().stream().anyMatch(version->version.getModule().equals(module)&&version.isPublished()))throw conflict("该模块已有已发布版本，请先撤销后再替换初版，避免覆盖生产汇总");
    }

    /** XLSX parsing runs outside the store lock; the plan is computed against the state under the lock. */
    public ImportPlan prepareImport(String module,MultipartFile upload) throws IOException {
        checkModule(module);
        if(upload==null||upload.isEmpty()||upload.getSize()>10L*1024*1024)throw new IllegalArgumentException("接口汇总须为非空 XLSX，且不能超过 10 MB");
        return prepareImport(module,upload.getOriginalFilename(),upload.getBytes());
    }
    /** Same preview for a document fetched from its configured source. Nothing is written until the plan is confirmed. */
    public ImportPlan prepareImport(String module,String fileName,byte[] bytes) throws IOException {
        checkModule(module);
        if(bytes==null||bytes.length==0||bytes.length>10L*1024*1024)throw new IllegalArgumentException("接口汇总须为非空 XLSX，且不能超过 10 MB");
        RequestChecks.fileName(fileName,"接口汇总文件名");
        if(!fileName.toLowerCase(Locale.ROOT).endsWith(".xlsx"))throw new IllegalArgumentException("请将接口汇总另存为 XLSX 后导入");
        PendingImport pending=new PendingImport();pending.bytes=bytes;
        Baseline source=catalogs.read(module,fileName,pending.bytes);String id=UUID.randomUUID().toString();source.setId(id);
        synchronized(this){return planImport(module,pending,source,id);}
    }
    private static final Set<String> KEY_FIELDS=new HashSet<>(Arrays.asList("apsysid","系统","系统标识","文件类型","状态","最近更新来源"));
    /**
     * Saves field edits made on the interface summary page (batch edit or a sheet import). They are kept in the system
     * only, replay in order with imports and published versions, and are overwritten by a later import or version.
     */
    public synchronized Map<String,Object> editInterfaces(String module,long revision,List<FieldEdit> edits) throws IOException {
        checkModule(module);checkRevision(revision);
        if(!state.getBaselines().containsKey(module))throw new IllegalArgumentException("请先为 "+module+" 导入接口汇总初版");
        if(edits==null||edits.isEmpty())throw new IllegalArgumentException("没有需要修改的接口");
        if(edits.size()>5000)throw new IllegalArgumentException("一次最多修改 5000 个接口");
        Catalog current=current(module,null);List<FieldEdit> clean=new ArrayList<>();int count=0;
        for(FieldEdit edit:edits) {
            if(edit==null||edit.getApsysid()==null)throw new IllegalArgumentException("缺少接口 apsysid");
            Entry entry=current.getEntries().get(edit.getApsysid());
            if(entry==null||entry.isDeleted())throw new IllegalArgumentException("接口 "+edit.getApsysid()+" 不存在或已删除");
            String sheet=edit.getSheet()==null||edit.getSheet().isEmpty()?null:edit.getSheet();
            if(sheet!=null&&entry.getVariants().stream().noneMatch(row->sheet.equals(row.get("_sheet")))&&!sheet.equals(entry.getSystemName()))throw new IllegalArgumentException("接口 "+edit.getApsysid()+" 没有来源系统 "+sheet);
            FieldEdit item=new FieldEdit();item.setApsysid(edit.getApsysid());item.setSheet(sheet);
            for(Map.Entry<String,String> field:(edit.getFields()==null?Collections.<String,String>emptyMap():edit.getFields()).entrySet()) {
                String key=field.getKey()==null?"":field.getKey().trim(),value=field.getValue()==null?"":field.getValue().replace("\r\n","\n").trim();
                if(key.isEmpty()||key.startsWith("_")||KEY_FIELDS.contains(key)||key.length()>60||key.matches(".*\\p{Cntrl}.*"))throw new IllegalArgumentException("不能修改的接口字段："+key);
                if(value.length()>5000||value.matches("(?s).*[\\p{Cntrl}&&[^\\n\\t]].*"))throw new IllegalArgumentException("接口 "+edit.getApsysid()+" 的“"+key+"”过长或包含控制字符");
                item.getFields().put(key,value);
            }
            if(item.getFields().isEmpty())continue;clean.add(item);count+=item.getFields().size();
        }
        if(clean.isEmpty())throw new IllegalArgumentException("没有需要修改的字段");
        InterfaceEdit event=new InterfaceEdit();event.setId(UUID.randomUUID().toString());event.setModule(module);event.setEditedAt(Instant.now().toString());event.setSequence(state.getNextPublication());event.setCount(count);event.setEdits(clean);
        catalogs.applyEdit(current,event,new ArrayList<>());
        State next=copyState();next.getInterfaceEdits().put(event.getId(),event);next.setNextPublication(state.getNextPublication()+1);commit(next,Collections.singleton(module));
        return summary(module,true);
    }
    public synchronized InterfaceImport latestImport(String module){checkModule(module);return state.getImports().values().stream().filter(event->module.equals(event.getModule())).max(Comparator.comparingLong(InterfaceImport::getSequence)).orElse(null);}
    private ImportPlan planImport(String module,PendingImport pending,Baseline source,String id) {
        expireImports();
        InterfaceImport event=new InterfaceImport();event.setId(id);event.setModule(module);event.setName(source.getName());event.setSource(source);event.setInitial(!state.getBaselines().containsKey(module));pending.event=event;
        Catalog before=current(module,null);List<String> warnings=new ArrayList<>(source.getWarnings());Catalog after=event.isInitial()?catalogs.copy(source.getCatalog()):catalogs.applyImport(before,event,warnings);
        ImportPlan plan=new ImportPlan();plan.setToken(id);plan.setModule(module);plan.setName(source.getName());plan.setRevision(state.getRevision());plan.setInitial(event.isInitial());plan.setIncoming(source.getCatalog().getEntries().size());plan.setWarnings(warnings);plan.setChanges(catalogs.importChanges(before,after));
        plan.setRetained((int)before.getEntries().keySet().stream().filter(key->!source.getCatalog().getEntries().containsKey(key)).count());
        for(Change change:plan.getChanges())if(change.getAction().equals("新增"))plan.setAdded(plan.getAdded()+1);else if(change.getAction().equals("删除"))plan.setDeleted(plan.getDeleted()+1);else plan.setUpdated(plan.getUpdated()+1);
        Set<String> changed=plan.getChanges().stream().map(Change::getApsysid).collect(Collectors.toSet());plan.setUnchanged((int)source.getCatalog().getEntries().keySet().stream().filter(key->!changed.contains(key)).count());
        if(!source.isPermissionsIncluded())warnings.add("未发现文本权限清单，现有权限关联保持不变；文件删除和申请渠道变更仍影响有效权限展示");
        if(state.getVersions().values().stream().anyMatch(version->version.isPublished()&&module.equals(version.getModule())))warnings.add("本次导入按当前操作顺序生效；已发布记录保留，撤销旧版本时保留本次导入覆盖的数据");
        pending.plan=plan;while(pendingImports.size()>=2)pendingImports.remove(pendingImports.keySet().iterator().next());pendingImports.put(id,pending);return plan;
    }
    public synchronized Map<String,Object> confirmImport(String module,String id,long revision) throws IOException {
        checkModule(module);if(state.getImports().containsKey(id)){if(!state.getImports().get(id).getModule().equals(module))throw missing("导入预览不存在");return summary(module,true);}
        expireImports();PendingImport pending=pendingImports.get(id);
        if(pending==null||!pending.event.getModule().equals(module))throw new ResponseStatusException(HttpStatus.GONE,"导入预览已过期，请重新上传并核对");
        checkRevision(revision);if(revision!=pending.plan.getRevision())throw conflict("台账已更新，请重新上传预览");
        InterfaceImport event=pending.event;event.setImportedAt(Instant.now().toString());event.setSequence(state.getNextPublication());event.setAdded(pending.plan.getAdded());event.setUpdated(pending.plan.getUpdated());event.setDeleted(pending.plan.getDeleted());event.setUnchanged(pending.plan.getUnchanged());event.getSource().setImportedAt(event.getImportedAt());
        // Validate replay before touching durable state. Imports upsert covered records independently of earlier versions.
        if(!event.isInitial())catalogs.applyImport(current(module,null),event,new ArrayList<>());
        Path file=root.resolve(event.isInitial()?"baselines":"imports").resolve(id+".xlsx");Files.createDirectories(file.getParent());
        if(Files.isSymbolicLink(file.getParent()))throw new IOException("导入存储目录无效");
        boolean committed=false;try {
            writeDurably(file,pending.bytes);State next=copyState();if(event.isInitial())next.getBaselines().put(module,event.getSource());next.getImports().put(id,event);next.setNextPublication(state.getNextPublication()+1);commit(next,Collections.singleton(module));committed=true;pendingImports.remove(id);return summary(module,true);
        }finally{if(!committed)Files.deleteIfExists(file);}
    }
    public synchronized byte[] importedFile(String module,String id) throws IOException {
        checkModule(module);InterfaceImport event=state.getImports().get(id);if(!uuid(id)||event==null||!event.getModule().equals(module))throw missing("导入记录不存在");
        return Files.readAllBytes(root.resolve(event.isInitial()?"baselines":"imports").resolve(id+".xlsx"));
    }
    private void expireImports(){pendingImports.values().removeIf(pending->System.nanoTime()-pending.created>10L*60*1000000000);}

    public synchronized Map<String,Object> summary(String module,boolean includeDeleted) {
        checkModule(module);Catalog current=current(module,null);Baseline baseline=state.getBaselines().get(module);Map<String,Object> result=new LinkedHashMap<>();
        result.put("revision",state.getRevision());result.put("module",module);result.put("scope","生产接口汇总");result.put("baseline",publicBaseline(baseline));
        result.put("imports",state.getImports().values().stream().filter(event->module.equals(event.getModule())).sorted(Comparator.comparingLong(InterfaceImport::getSequence).reversed()).map(this::publicImport).collect(Collectors.toList()));
        List<Entry> entries=new ArrayList<>(current.getEntries().values());result.put("total",entries.size());result.put("active",entries.stream().filter(entry->!entry.isDeleted()).count());result.put("deleted",entries.stream().filter(Entry::isDeleted).count());
        result.put("entries",entries.stream().filter(entry->includeDeleted||!entry.isDeleted()).collect(Collectors.toList()));
        result.put("forward",entries.stream().flatMap(entry->catalogs.forwardEntries(entry).stream()).collect(Collectors.toList()));
        List<Map<String,Object>> permissions=new ArrayList<>();
        for(Entry entry:entries)if(!entry.isDeleted()&&!catalogs.onlyAuto(entry))for(String id:entry.getPermissionIds()) {
            Permission permission=current.getFunctions().get(id);if(permission==null)continue;
            for(String system:entry.getPermissionSystems().getOrDefault(id,Collections.singletonList(entry.getSystemGroup()))) {Map<String,Object> row=new LinkedHashMap<>();row.put("system",system);row.put("systemName",catalogs.systemName(entry,system));row.put("apsysid",entry.getApsysid());row.put("fileType",entry.getFileType());row.put("funcid",id);row.put("funcgrpid",permission.getFuncgrpid());row.put("entry",permission.getEntry());permissions.add(row);}
        }result.put("permissions",permissions);return result;
    }
    public synchronized Plan preview(String id) {
        Version version=find(id);Plan plan=new Plan();plan.setRevision(state.getRevision());plan.setVersion(publicVersion(version));plan.setOperations(version.getOperations());plan.setIssues(version.getIssues());
        if(version.isPublished()){plan.setChanges(version.getPublishedChanges());plan.setWarnings(version.getReviewWarnings());return plan;}
        return plan(version);
    }
    private Plan plan(Version version) {
        Plan plan=new Plan();plan.setRevision(state.getRevision());plan.setVersion(publicVersion(version));plan.setOperations(version.getOperations());plan.setIssues(version.getIssues());
        plan.setBaselineRequired(!version.getOperations().isEmpty()&&!state.getBaselines().containsKey(version.getModule()));
        if(plan.isBaselineRequired())plan.getErrors().add("请先为 "+version.getModule()+" 导入接口汇总初版");
        if(!version.getIssues().isEmpty())plan.getErrors().add("有 "+version.getIssues().size()+" 处接口 SQL 无法可靠识别，请按文件和行号核对处理");
        if(plan.isBaselineRequired())return plan;
        try{Catalog before=current(version.getModule(),null),after=catalogs.apply(before,version,plan.getWarnings());plan.setChanges(catalogs.changes(before,after));plan.getErrors().addAll(catalogs.missingMetadata(plan.getChanges()));}
        catch(IllegalArgumentException ex){plan.getErrors().add(ex.getMessage());}
        return plan;
    }
    public synchronized Map<String,Object> publish(String id,PublishRequest request) throws IOException {
        Version original=find(id);if(original.isPublished())return publicVersion(original);if(original.getVoidedAt()!=null)throw conflict("已作废的版本不能发布，请先恢复为未发布");checkRevision(request.getRevision());
        Version version=mapper.convertValue(original,Version.class);version.setOverrides(request.getOverrides()==null?new LinkedHashMap<>():request.getOverrides());Plan plan=plan(version);
        if(!plan.getErrors().isEmpty())throw new IllegalArgumentException(String.join("；",plan.getErrors()));
        version.setPublished(true);version.setPublishedAt(Instant.now().toString());version.setPublicationSequence(state.getNextPublication());version.setPublishedChanges(plan.getChanges());version.setReviewWarnings(plan.getWarnings());
        State next=copyState();next.setNextPublication(state.getNextPublication()+1);next.getVersions().put(id,version);commit(next,Collections.singleton(version.getModule()));return publicVersion(version);
    }
    public synchronized Map<String,Object> revoke(String id,long revision) throws IOException {
        Version original=find(id);if(!original.isPublished())return publicVersion(original);checkRevision(revision);
        try {current(original.getModule(),id);}catch(IllegalArgumentException ex){throw conflict("撤销会影响后续已发布版本，请先处理关联版本："+ex.getMessage());}
        Version version=mapper.convertValue(original,Version.class);version.setPublished(false);version.setRetractedAt(Instant.now().toString());State next=copyState();next.getVersions().put(id,version);commit(next,Collections.singleton(version.getModule()));return publicVersion(version);
    }
    /** Marks an unpublished version as voided, or restores it to unpublished. A published version must be revoked first. */
    public synchronized Map<String,Object> setVoided(String id,long revision,boolean voided) throws IOException {
        Version original=find(id);if(voided==(original.getVoidedAt()!=null))return publicVersion(original);checkRevision(revision);
        if(voided&&original.isPublished())throw conflict("已发布的版本需要先撤销发布标记，才能作废");
        Version version=mapper.convertValue(original,Version.class);version.setVoidedAt(voided?Instant.now().toString():null);
        State next=copyState();next.getVersions().put(id,version);commit(next,Collections.singleton(version.getModule()));return publicVersion(version);
    }
    public synchronized void delete(String id,long revision) throws IOException {
        Version version=find(id);checkRevision(revision);
        if(version.isPublished()||version.getPublishedAt()!=null)throw conflict("有发布历史的版本需要保留追溯，不能删除记录");
        State next=copyState();next.getVersions().remove(id);commit(next,Collections.singleton(version.getModule()));
        if(downloads.getOrDefault(id,0)>0){pendingDeletion.add(id);return;}
        // The record is already gone from the index; a leftover directory is moved to orphans at the next startup.
        try{ReleaseFiles.deleteTree(packageDirectory(id));}
        catch(IOException|RuntimeException ex){log.warn("版本记录 {} 已删除，但版本目录未能删除，下次启动时会移到 orphans 目录",id,ex);}
    }

    public void download(String id,HttpServletResponse response) throws IOException {
        Version version;
        synchronized(this){version=find(id);downloads.put(id,downloads.getOrDefault(id,0)+1);}
        try{ReleaseControllerSupport.write(new ReleasePackService.ReleaseFile(packageDirectory(id).resolve("release.zip"),version.getFileName(),null),response);}
        finally{synchronized(this){releaseLease(id);}}
    }
    private void releaseLease(String id) throws IOException {
        int remaining=downloads.get(id)-1;
        if(remaining==0){downloads.remove(id);if(pendingDeletion.remove(id))ReleaseFiles.deleteTree(packageDirectory(id));}else downloads.put(id,remaining);
    }
    /** A registered version together with its stored release ZIP. */
    @lombok.Value public static class MergeSource {Version version;Path release;}
    public interface MergeAction<T> {T run(List<MergeSource> sources) throws IOException;}
    /** Runs {@code action} while the listed versions cannot be deleted, so their release ZIPs stay readable. */
    public <T> T withVersions(List<String> ids,MergeAction<T> action) throws IOException {
        List<MergeSource> sources=new ArrayList<>();List<String> held=new ArrayList<>();
        synchronized(this) {
            for(String id:new LinkedHashSet<>(ids)) {
                Version version=find(id);sources.add(new MergeSource(version,packageDirectory(id).resolve("release.zip")));
                downloads.put(id,downloads.getOrDefault(id,0)+1);held.add(id);
            }
        }
        try{return action.run(sources);}
        finally{synchronized(this){for(String id:held)releaseLease(id);}}
    }
    public synchronized boolean versionExists(String name){return state.getVersions().values().stream().anyMatch(version->name.equals(version.getVersion()));}
    public synchronized byte[] baseline(String module) throws IOException {checkModule(module);Baseline baseline=state.getBaselines().get(module);if(baseline==null)throw missing("尚未导入该模块初版");return Files.readAllBytes(baselines.resolve(baseline.getId()+".xlsx"));}

    private Catalog current(String module,String excluding) {
        if(excluding==null&&cache.containsKey(module))return cache.get(module);
        Baseline baseline=state.getBaselines().get(module);Catalog result=baseline==null?new Catalog():catalogs.copy(baseline.getCatalog());
        SortedMap<Long,Object> events=new TreeMap<>();
        for(Version version:state.getVersions().values())if(version.isPublished()&&version.getModule().equals(module)&&!version.getId().equals(excluding))events.put(version.getPublicationSequence(),version);
        for(InterfaceImport event:state.getImports().values())if(!event.isInitial()&&event.getModule().equals(module))events.put(event.getSequence(),event);
        for(InterfaceEdit event:state.getInterfaceEdits().values())if(event.getModule().equals(module))events.put(event.getSequence(),event);
        for(Object event:events.values()) {
            if(event instanceof InterfaceImport)result=catalogs.applyImport(result,(InterfaceImport)event,new ArrayList<>());
            else if(event instanceof InterfaceEdit)result=catalogs.applyEdit(result,(InterfaceEdit)event,new ArrayList<>());
            else {Version version=(Version)event;try{result=catalogs.apply(result,version,new ArrayList<>());}catch(IllegalArgumentException ex){throw new IllegalArgumentException(version.getVersion()+"："+ex.getMessage(),ex);}}
        }
        if(excluding==null)cache.put(module,result);return result;
    }
    private State copyState(){State next=new State();next.setRevision(state.getRevision());next.setNextPublication(state.getNextPublication());next.setBaselines(new LinkedHashMap<>(state.getBaselines()));next.setVersions(new LinkedHashMap<>(state.getVersions()));next.setImports(new LinkedHashMap<>(state.getImports()));next.setBatches(new LinkedHashMap<>(state.getBatches()));next.setProductionTasks(state.getProductionTasks());next.setInterfaceEdits(new LinkedHashMap<>(state.getInterfaceEdits()));return next;}
    /** Only the ledgers of the given modules are recomputed afterwards; other modules keep their cached replay. */
    private void commit(State next,Collection<String> modules) throws IOException {
        next.setRevision(state.getRevision()+1);byte[] content=mapper.writeValueAsBytes(next);
        // Keep the previous generation so a damaged index can be recovered at startup.
        Path index=root.resolve(INDEX);if(Files.isRegularFile(index))replaceDurably(root.resolve(INDEX_BACKUP),Files.readAllBytes(index));
        replaceDurably(index,content);state=next;cache.keySet().removeAll(modules);
    }
    private Version find(String id){if(!uuid(id)||!state.getVersions().containsKey(id))throw missing("版本记录不存在或已删除");return state.getVersions().get(id);}
    private Path packageDirectory(String id){if(!uuid(id))throw missing("版本记录不存在");Path path=packages.resolve(id);if(Files.isSymbolicLink(path))throw missing("版本文件无效");return path;}
    private void checkRevision(long revision){if(revision!=state.getRevision())throw conflict("台账已更新，请刷新预览后重试，避免覆盖其他操作");}
    private void checkModule(String module){if(!Arrays.asList("DFILE","OFILE","FILEGD","FILEGO").contains(module))throw new IllegalArgumentException("产品模块无效");}
    private static boolean uuid(String id){return id!=null&&id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");}
    // ---- batches, production tasks and version relations
    private static final java.util.regex.Pattern BATCH_NO=java.util.regex.Pattern.compile("[^/\\p{Cntrl}]{1,40}");
    public synchronized List<Version> versionList(){List<Version> copy=new ArrayList<>();for(Version version:state.getVersions().values())copy.add(mapper.convertValue(version,Version.class));return copy;}
    public synchronized Map<String,Batch> batchMeta(){Map<String,Batch> copy=new LinkedHashMap<>();for(Map.Entry<String,Batch> item:state.getBatches().entrySet())copy.put(item.getKey(),mapper.convertValue(item.getValue(),Batch.class));return copy;}
    private static String batchKey(String module,String batchNo){return module+"|"+batchNo;}
    private void checkBatch(String module,String batchNo){
        checkModule(module);if(batchNo==null||!BATCH_NO.matcher(batchNo).matches())throw new IllegalArgumentException("投产批次格式无效");
        if(state.getVersions().values().stream().noneMatch(version->module.equals(version.getModule())&&batchNo.equals(version.getBatchNo())))throw missing("该批次下还没有登记的版本");
    }
    private Batch editableBatch(State next,String module,String batchNo){
        Batch existing=next.getBatches().get(batchKey(module,batchNo)),batch=existing==null?new Batch():mapper.convertValue(existing,Batch.class);
        batch.setModule(module);batch.setBatchNo(batchNo);next.getBatches().put(batchKey(module,batchNo),batch);return batch;
    }
    public synchronized Map<String,Object> saveBatch(String module,String batchNo,String plannedDate) throws IOException {
        checkBatch(module,batchNo);String date=plannedDate==null||plannedDate.trim().isEmpty()?null:plannedDate.trim();
        if(date!=null)try{java.time.LocalDate.parse(date);}catch(java.time.format.DateTimeParseException ex){throw new IllegalArgumentException("计划发布日期格式应为 yyyy-MM-dd");}
        State next=copyState();editableBatch(next,module,batchNo).setPlannedDate(date);commit(next,Collections.<String>emptySet());
        Map<String,Object> result=new LinkedHashMap<>();result.put("plannedDate",date);return result;
    }
    public synchronized Map<String,Object> setVersionTasks(String id,List<String> taskNos) throws IOException {
        Version original=find(id);Version version=mapper.convertValue(original,Version.class);version.setTaskNos(cleanTaskNos(taskNos,original.getTaskNos()));
        State next=copyState();next.getVersions().put(id,version);commit(next,Collections.<String>emptySet());return publicVersion(version);
    }
    /**
     * Edits several versions at once: batch, test environment, note and linked tasks. The package files are not changed.
     * Published versions may be edited; a batch change of a published version is replayed into the interface summary.
     */
    public synchronized List<Map<String,Object>> updateVersions(long revision,List<VersionUpdate> updates) throws IOException {
        checkRevision(revision);
        if(updates==null||updates.isEmpty())throw new IllegalArgumentException("没有需要修改的版本");
        if(updates.size()>2000)throw new IllegalArgumentException("一次最多修改 2000 个版本");
        State next=copyState();Set<String> seen=new HashSet<>(),modules=new HashSet<>();List<Version> changed=new ArrayList<>();
        for(VersionUpdate update:updates) {
            if(update==null||!seen.add(String.valueOf(update.getId())))throw new IllegalArgumentException("版本重复或为空："+(update==null?"":update.getId()));
            Version original=find(update.getId()),version=mapper.convertValue(original,Version.class);
            if(update.getBatchNo()!=null){String batch=update.getBatchNo().trim();if(!BATCH_NO.matcher(batch).matches())throw new IllegalArgumentException(original.getVersion()+"：投产批次格式无效");version.setBatchNo(batch);}
            if(update.getEnvironment()!=null){String environment=update.getEnvironment().trim();if(!BATCH_NO.matcher(environment).matches())throw new IllegalArgumentException(original.getVersion()+"：测试环境格式无效");version.setEnvironment(environment);}
            if(update.getNote()!=null){String note=update.getNote().replace("\r\n","\n").trim();if(note.length()>500||note.matches("(?s).*[\\p{Cntrl}&&[^\\n\\t]].*"))throw new IllegalArgumentException(original.getVersion()+"：备注不能超过 500 个字符或包含控制字符");version.setNote(note.isEmpty()?null:note);}
            if(update.getTaskNos()!=null)try{version.setTaskNos(cleanTaskNos(update.getTaskNos(),original.getTaskNos()));}catch(IllegalArgumentException ex){throw new IllegalArgumentException(original.getVersion()+"："+ex.getMessage(),ex);}
            if(original.isPublished()&&!Objects.equals(original.getBatchNo(),version.getBatchNo()))modules.add(version.getModule());
            next.getVersions().put(version.getId(),version);changed.add(version);
        }
        State previous=state;commit(next,modules);
        // A published version's batch is part of the interface summary replay: check it still replays, otherwise restore.
        try{for(String module:modules)current(module,null);}
        catch(IllegalArgumentException ex){commit(previous,modules);throw conflict("修改后接口汇总无法按版本顺序重放，已恢复："+ex.getMessage());}
        List<Map<String,Object>> result=new ArrayList<>();for(Version version:changed)result.add(publicVersion(state.getVersions().get(version.getId())));return result;
    }
    /** Numbers linked to any version: a merged version keeps the links of its sources, deleted tasks included. */
    private List<String> linkedTaskNos(){List<String> all=new ArrayList<>();for(Version version:state.getVersions().values())all.addAll(version.getTaskNos());return all;}
    /** Task numbers must be in the production task ledger; numbers already linked stay valid after their task is deleted. */
    private List<String> cleanTaskNos(List<String> taskNos,List<String> already) {
        Set<String> known=new HashSet<>(already);TaskLedger ledger=state.getProductionTasks();
        if(ledger!=null)for(ProductionTask task:ledger.getTasks())if(task.getTaskNo()!=null)known.add(task.getTaskNo());
        List<String> clean=new ArrayList<>();
        for(String no:taskNos==null?Collections.<String>emptyList():taskNos){if(no==null||!known.contains(no))throw new IllegalArgumentException("生产任务中没有 "+no+"，请先在生产任务页维护");if(!clean.contains(no))clean.add(no);}
        if(clean.size()>200)throw new IllegalArgumentException("一个版本最多关联 200 个生产任务");
        return clean;
    }
    /** {@code relation} is "increment", "override", or null to return to the automatic judgement. */
    public synchronized Map<String,Object> setRelation(String id,String relation) throws IOException {
        if(relation!=null&&!relation.equals("increment")&&!relation.equals("override"))throw new IllegalArgumentException("关系只能是增量或覆盖");
        Version version=mapper.convertValue(find(id),Version.class);version.setRelation(relation);
        State next=copyState();next.getVersions().put(id,version);commit(next,Collections.<String>emptySet());return publicVersion(version);
    }
    // ---- production task ledger
    public synchronized Map<String,Object> productionTasks() {
        TaskLedger ledger=state.getProductionTasks();Map<String,Object> result=new LinkedHashMap<>();
        result.put("fileName",ledger==null?null:ledger.getFileName());result.put("sheet",ledger==null?null:ledger.getSheet());
        result.put("importedAt",ledger==null?null:ledger.getImportedAt());result.put("source",ledger==null?null:ledger.getSource());result.put("commit",ledger==null?null:ledger.getCommit());
        result.put("editedAt",ledger==null?null:ledger.getEditedAt());result.put("writable",ledger!=null&&ledger.getBaseHash()!=null);
        result.put("tasks",ledger==null?new ArrayList<ProductionTask>():ledger.getTasks());
        result.put("pending",ledger==null?TaskEdits.diff(Collections.<ProductionTask>emptyList(),Collections.<ProductionTask>emptyList()):TaskEdits.diff(ledger.getBase(),ledger.getTasks()));
        return result;
    }
    /** The ledger itself (a copy), for comparing and writing back. */
    public synchronized TaskLedger taskLedger(){TaskLedger ledger=state.getProductionTasks();return ledger==null?null:mapper.convertValue(ledger,TaskLedger.class);}
    public synchronized Map<String,Object> replaceProductionTasks(String fileName,String sheet,List<ProductionTask> tasks) throws IOException {
        return replaceProductionTasks(fileName,sheet,tasks,"upload",null,null,null);
    }
    /**
     * Replaces the whole ledger with a document's tasks, discarding edits not yet written back. {@code baseHash} is the
     * document the tasks were read from, null for a manual upload, which cannot be written back.
     * {@code syncHash} is the last automatically synced document; a manual upload keeps the previous one.
     */
    public synchronized Map<String,Object> replaceProductionTasks(String fileName,String sheet,List<ProductionTask> tasks,String source,String commit,String syncHash,String baseHash) throws IOException {
        if(tasks.size()>5000)throw new IllegalArgumentException("生产任务不能超过 5000 条");
        TaskLedger ledger=new TaskLedger();ledger.setFileName(fileName);ledger.setSheet(sheet);ledger.setImportedAt(Instant.now().toString());
        List<ProductionTask> base=new ArrayList<>();for(ProductionTask task:tasks){ProductionTask copy=mapper.convertValue(task,ProductionTask.class);copy.setId(UUID.randomUUID().toString().substring(0,13));base.add(copy);}
        if(baseHash==null)for(ProductionTask task:base)task.setRow(null);
        ledger.setBase(base);ledger.setTasks(copyTasks(base));ledger.setBaseHash(baseHash);
        ledger.setSource(source);ledger.setCommit(commit);ledger.setGitHash(syncHash!=null?syncHash:taskSyncHash());
        State next=copyState();next.setProductionTasks(ledger);commit(next,Collections.<String>emptySet());return productionTasks();
    }
    public synchronized String taskSyncHash(){TaskLedger ledger=state.getProductionTasks();return ledger==null?null:ledger.getGitHash();}
    /** Whether the page holds edits that the document does not have yet. */
    public synchronized boolean hasTaskEdits(){TaskLedger ledger=state.getProductionTasks();return ledger!=null&&((Integer)TaskEdits.diff(ledger.getBase(),ledger.getTasks()).get("total"))>0;}
    private List<ProductionTask> copyTasks(List<ProductionTask> tasks){List<ProductionTask> copy=new ArrayList<>();for(ProductionTask task:tasks)copy.add(mapper.convertValue(task,ProductionTask.class));return copy;}
    private TaskLedger editableLedger(){
        TaskLedger ledger=state.getProductionTasks();
        if(ledger==null){ledger=new TaskLedger();ledger.setSource("page");ledger.setImportedAt(Instant.now().toString());}
        return mapper.convertValue(ledger,TaskLedger.class);
    }
    private void commitLedger(TaskLedger ledger) throws IOException {ledger.setEditedAt(Instant.now().toString());State next=copyState();next.setProductionTasks(ledger);commit(next,Collections.<String>emptySet());}

    /** Adds a task on the page; the next write-back appends it to the document. */
    public synchronized Map<String,Object> addProductionTask(ProductionTask input) throws IOException {
        TaskLedger ledger=editableLedger();ProductionTask task=TaskEdits.clean(input);
        if(ledger.getTasks().size()>=5000)throw new IllegalArgumentException("生产任务不能超过 5000 条");
        TaskEdits.checkUnique(ledger.getTasks(),task,null);
        task.setId(UUID.randomUUID().toString().substring(0,13));task.setRow(null);ledger.getTasks().add(task);commitLedger(ledger);return productionTasks();
    }
    /** Edits a task; a changed task number is carried over to the versions linked to it. */
    public synchronized Map<String,Object> updateProductionTask(String id,ProductionTask input) throws IOException {
        TaskLedger ledger=editableLedger();ProductionTask current=ledger.getTasks().stream().filter(task->task.getId().equals(id)).findFirst().orElseThrow(()->missing("生产任务不存在，可能已被删除或重新导入"));
        ProductionTask task=TaskEdits.clean(input);TaskEdits.checkUnique(ledger.getTasks(),task,id);
        String oldNo=current.getTaskNo();
        current.setBatchNo(task.getBatchNo());current.setTaskNo(task.getTaskNo());current.setName(task.getName());current.setFeatureDate(task.getFeatureDate());current.setSpDate(task.getSpDate());current.setContent(task.getContent());
        ledger.setEditedAt(Instant.now().toString());State next=copyState();next.setProductionTasks(ledger);
        if(oldNo!=null&&!oldNo.equals(task.getTaskNo()))for(Version version:state.getVersions().values())if(version.getTaskNos().contains(oldNo)){
            Version copy=mapper.convertValue(version,Version.class);List<String> nos=new ArrayList<>();
            for(String no:copy.getTaskNos()){String renamed=no.equals(oldNo)?task.getTaskNo():no;if(!nos.contains(renamed))nos.add(renamed);}
            copy.setTaskNos(nos);next.getVersions().put(copy.getId(),copy);
        }
        commit(next,Collections.<String>emptySet());return productionTasks();
    }
    /** Edits fields of several tasks at once (page batch edit or a sheet import); like single edits, they stay pending until written back. */
    public synchronized Map<String,Object> updateProductionTasks(List<TaskUpdate> updates) throws IOException {
        if(updates==null||updates.isEmpty())throw new IllegalArgumentException("没有需要修改的任务");
        if(updates.size()>5000)throw new IllegalArgumentException("一次最多修改 5000 个任务");
        TaskLedger ledger=editableLedger();Set<String> seen=new HashSet<>();
        for(TaskUpdate update:updates) {
            if(update==null||!seen.add(String.valueOf(update.getId())))throw new IllegalArgumentException("任务重复或为空");
            ProductionTask current=ledger.getTasks().stream().filter(task->task.getId().equals(update.getId())).findFirst().orElseThrow(()->missing("生产任务不存在，可能已被删除或重新导入"));
            ProductionTask input=mapper.convertValue(current,ProductionTask.class);
            for(Map.Entry<String,String> field:(update.getFields()==null?Collections.<String,String>emptyMap():update.getFields()).entrySet()) {
                String value=field.getValue();
                switch(field.getKey()) {
                    case "batchNo":input.setBatchNo(value);break;
                    case "name":input.setName(value);break;
                    case "featureDate":input.setFeatureDate(value);break;
                    case "spDate":input.setSpDate(value);break;
                    case "content":input.setContent(value);break;
                    default:throw new IllegalArgumentException("不能批量修改的字段："+field.getKey());
                }
            }
            ProductionTask task;try{task=TaskEdits.clean(input);}catch(IllegalArgumentException ex){throw new IllegalArgumentException(current.getTaskNo()+"："+ex.getMessage(),ex);}
            current.setBatchNo(task.getBatchNo());current.setName(task.getName());current.setFeatureDate(task.getFeatureDate());current.setSpDate(task.getSpDate());current.setContent(task.getContent());
        }
        commitLedger(ledger);return productionTasks();
    }
    /** Deletes a task; versions keep the number they were linked to, shown as deleted. */
    public synchronized Map<String,Object> removeProductionTask(String id) throws IOException {
        TaskLedger ledger=editableLedger();if(!ledger.getTasks().removeIf(task->task.getId().equals(id)))throw missing("生产任务不存在，可能已被删除或重新导入");
        commitLedger(ledger);return productionTasks();
    }
    /** Drops every edit that has not been written back. */
    public synchronized Map<String,Object> discardProductionTaskEdits() throws IOException {
        TaskLedger ledger=editableLedger();ledger.setTasks(copyTasks(ledger.getBase()));commitLedger(ledger);return productionTasks();
    }
    /**
     * After a write-back the document holds the written rows: they become the base, keeping task ids. Edits made on the
     * page while the document was being written stay pending; rows move to their new numbers.
     */
    public synchronized Map<String,Object> wroteProductionTasks(String fileName,String sheet,List<ProductionTask> written,String source,String commit,String hash) throws IOException {
        TaskLedger ledger=editableLedger();Map<String,Integer> rows=new HashMap<>();
        for(ProductionTask task:written)if(task.getId()!=null)rows.put(task.getId(),task.getRow());
        for(ProductionTask task:ledger.getTasks())task.setRow(rows.get(task.getId()));
        ledger.setBase(copyTasks(written));ledger.setBaseHash(hash);ledger.setGitHash(hash);ledger.setFileName(fileName);ledger.setSheet(sheet);ledger.setSource(source);ledger.setCommit(commit);ledger.setImportedAt(Instant.now().toString());
        State next=copyState();next.setProductionTasks(ledger);commit(next,Collections.<String>emptySet());return productionTasks();
    }
    private static ResponseStatusException conflict(String message){return new ResponseStatusException(HttpStatus.CONFLICT,message);}
    private static ResponseStatusException missing(String message){return new ResponseStatusException(HttpStatus.NOT_FOUND,message);}
    private Map<String,Object> publicVersion(Version version) {
        Map<String,Object> result=new LinkedHashMap<>();result.put("id",version.getId());result.put("version",version.getVersion());result.put("module",version.getModule());result.put("batchNo",version.getBatchNo());result.put("environment",version.getEnvironment());
        result.put("fileName",version.getFileName());result.put("size",version.getSize());result.put("createdAt",version.getCreatedAt());result.put("published",version.isPublished());result.put("publishedAt",version.getPublishedAt());result.put("retractedAt",version.getRetractedAt());result.put("voidedAt",version.getVoidedAt());result.put("taskNos",version.getTaskNos());result.put("note",version.getNote());result.put("status",version.isPublished()?"published":version.getVoidedAt()!=null?"voided":"unpublished");result.put("operationCount",version.getOperations().size());result.put("issueCount",version.getIssues().size());result.put("sqlFiles",version.getSqlFiles());result.put("revision",state.getRevision());result.put("downloadUrl","/api/workstation/versions/"+version.getId()+"/download");return result;
    }
    private Map<String,Object> publicBaseline(Baseline baseline) {
        if(baseline==null)return null;Map<String,Object> result=new LinkedHashMap<>();result.put("name",baseline.getName());result.put("importedAt",baseline.getImportedAt());result.put("warnings",baseline.getWarnings());result.put("downloadUrl","/api/workstation/interfaces/"+baseline.getModule()+"/baseline");return result;
    }
    private Map<String,Object> publicImport(InterfaceImport event) {
        Map<String,Object> result=new LinkedHashMap<>();result.put("id",event.getId());result.put("name",event.getName());result.put("importedAt",event.getImportedAt());result.put("initial",event.isInitial());result.put("added",event.getAdded());result.put("updated",event.getUpdated());result.put("deleted",event.getDeleted());result.put("unchanged",event.getUnchanged());result.put("downloadUrl","/api/workstation/interfaces/"+event.getModule()+"/imports/"+event.getId()+"/download");return result;
    }
}
