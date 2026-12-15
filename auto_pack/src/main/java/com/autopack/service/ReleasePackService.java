package com.autopack.service;

import com.autopack.dto.*;
import com.autopack.enums.*;
import com.autopack.util.ReleaseVersion;
import com.autopack.util.SqlArchiveNames;
import com.autopack.util.TsfArchiveNames;
import com.autopack.util.ShellParameterUtils;
import com.autopack.util.RequestChecks;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.Value;
import com.autopack.util.ReleaseFiles;
import java.nio.file.*;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import org.apache.commons.compress.archivers.zip.*;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;

/** A complete version release composed from an uploaded mixed execution ZIP. */
@Service
@RequiredArgsConstructor
public class ReleasePackService {
    static final String METADATA_FILE = "release-info.json";
    private final ReentrantLock buildLock = new ReentrantLock();

    /** Runs legacy in-memory packaging under the same single-build lock as the page workflow. */
    public <T> T exclusive(java.util.function.Supplier<T> action) {
        if (!buildLock.tryLock()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"已有组包或校验任务正在执行，请稍后重试");
        try { return action.get(); } finally { buildLock.unlock(); }
    }
    private final ExecutionArchiveReader archiveReader;
    private final PackService packService;
    private final TsfPackService tsfPackService;
    private final ObjectMapper objectMapper;
    private final ParameterWorkbookService parameterWorkbookService;
    private final SystemSettings systemSettings;
    private final ServerGroupWorkbookService serverGroupWorkbookService;
    private final DeployFlowService deployFlowService;
    private final ConfigurationPackService configurationPackService;
    private final SqlBackupService sqlBackupService;
    private final DeliveryTreeService deliveryTreeService;

    public FlowValidationResult validateFlow(String version,String batchNo,String environment,MultipartFile executionArchive,MultipartFile deployFlow,ConfigurationUploads configuration) throws IOException {
        return build(version,batchNo,environment,executionArchive,deployFlow,configuration,true).report;
    }

    @Value
    public static class ReleaseFile implements AutoCloseable {
        Path path;
        String name;
        FlowValidationResult report;
        public void close() throws IOException { ReleaseFiles.deleteTree(path.getParent()); }
    }

    public ReleaseFile packToFile(String version,String batchNo,String environment,MultipartFile executionArchive,MultipartFile deployFlow,ConfigurationUploads configuration) throws IOException {
        Build result = build(version,batchNo,environment,executionArchive,deployFlow,configuration,false);
        return new ReleaseFile(result.file,version+".zip",result.report);
    }

    public ReleaseFile prepare(String version,String batchNo,String environment,MultipartFile executionArchive,MultipartFile deployFlow,ConfigurationUploads configuration,List<MultipartFile> supplements) throws IOException {
        return prepare(version,batchNo,environment,executionArchive,deployFlow,configuration,supplements,null);
    }

    public ReleaseFile prepare(String version,String batchNo,String environment,MultipartFile executionArchive,MultipartFile deployFlow,ConfigurationUploads configuration,List<MultipartFile> supplements,String sourceRemovals) throws IOException {
        List<SourceRemoval> removals=Collections.emptyList();
        if(sourceRemovals!=null) {
            if(sourceRemovals.length()>1024*1024)throw new IllegalArgumentException("删除记录过多，请重新整理主 ZIP");
            try {removals=objectMapper.readValue(sourceRemovals,new TypeReference<List<SourceRemoval>>(){});}
            catch(IOException ex){throw new IllegalArgumentException("无法读取执行码删除记录");}
        }
        Build result=buildEditable(version,batchNo,environment,executionArchive,deployFlow,configuration,false,supplements,null,true,removals,false);
        return new ReleaseFile(result.file,version+".zip",result.report);
    }

    /** Builds an SP release from loose files gathered from earlier packages; {@code extraInfo} is recorded in the private metadata. */
    public ReleaseFile prepareMerged(String version,String batchNo,String environment,List<MultipartFile> files,Map<String,Object> extraInfo,DeliveryLayout layout) throws IOException {
        Build result=buildEditable(version,batchNo,environment,null,null,ConfigurationUploads.empty(),false,files,null,true,Collections.emptyList(),false,extraInfo,layout);
        return new ReleaseFile(result.file,version+".zip",result.report);
    }

    public ReleaseFile supplement(ReleaseFile base,List<MultipartFile> supplements) throws IOException {
        if(supplements==null || supplements.isEmpty())throw new IllegalArgumentException("请选择需要补充的 ZIP、SQL、Shell 或 JAR");
        Build result=buildEditable(null,null,null,null,null,null,false,supplements,base.path.getParent(),true,Collections.emptyList(),false);
        return new ReleaseFile(result.file,base.name,result.report);
    }

    public ReleaseFile removeFiles(ReleaseFile base,List<String> names) throws IOException {
        SourceRemoval removal=new SourceRemoval();removal.setNames(names);
        Build result=buildEditable(null,null,null,null,null,null,false,Collections.emptyList(),base.path.getParent(),true,Collections.singletonList(removal),true);
        return new ReleaseFile(result.file,base.name,result.report);
    }

    private Build build(String version, String batchNo, String environment, MultipartFile executionArchive, MultipartFile deployFlow, ConfigurationUploads configuration,boolean validationOnly) throws IOException {
        return buildEditable(version,batchNo,environment,executionArchive,deployFlow,configuration,validationOnly,Collections.emptyList(),null,false,Collections.emptyList(),false);
    }

    private Build buildEditable(String version,String batchNo,String environment,MultipartFile executionArchive,MultipartFile deployFlow,ConfigurationUploads configuration,boolean validationOnly,List<MultipartFile> supplements,Path base,boolean editable,List<SourceRemoval> removals,boolean requireExisting) throws IOException {
        return buildEditable(version,batchNo,environment,executionArchive,deployFlow,configuration,validationOnly,supplements,base,editable,removals,requireExisting,null,null);
    }
    private Build buildEditable(String version,String batchNo,String environment,MultipartFile executionArchive,MultipartFile deployFlow,ConfigurationUploads configuration,boolean validationOnly,List<MultipartFile> supplements,Path base,boolean editable,List<SourceRemoval> removals,boolean requireExisting,Map<String,Object> extraInfo,DeliveryLayout selectedLayout) throws IOException {
        validateRemovals(removals,supplements==null?0:supplements.size());
        if (!buildLock.tryLock()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"已有组包或校验任务正在执行，请稍后重试");
        Path workspace = null; boolean keep = false;
        try {
            workspace = Files.createTempDirectory("auto-pack-release-");
            Build result = buildInWorkspace(version,batchNo,environment,executionArchive,deployFlow,configuration,validationOnly,workspace,supplements,base,editable,removals,requireExisting,extraInfo,selectedLayout);
            if (result.file != null) {
                Set<String> retained=new HashSet<>();retained.add("release.zip");retained.add(METADATA_FILE);
                if(editable) {
                    ReleaseInputSnapshot snapshot=objectMapper.readValue(workspace.resolve("inputs.json").toFile(),ReleaseInputSnapshot.class);
                    retained.addAll(snapshot.retainedFiles());retained.add("input-view.json");
                }
                try (java.util.stream.Stream<Path> children = Files.list(workspace)) {
                    for (Path child : children.collect(Collectors.toList())) if (!retained.contains(child.getFileName().toString())) ReleaseFiles.deleteTree(child);
                }
                keep = true;
            }
            return result;
        } finally {
            try { if (!keep) ReleaseFiles.deleteTree(workspace); } finally { buildLock.unlock(); }
        }
    }

    private Build buildInWorkspace(String version, String batchNo, String environment, MultipartFile executionArchive, MultipartFile deployFlow, ConfigurationUploads configuration,boolean validationOnly,Path workspace,List<MultipartFile> supplements,Path base,boolean editable,List<SourceRemoval> removals,boolean requireExisting,Map<String,Object> extraInfo,DeliveryLayout selectedLayout) throws IOException {
        ReleaseInputSnapshot previous=base==null?null:ReleaseInputSnapshot.cloneFrom(objectMapper,base,workspace);
        if(previous!=null) {
            version=previous.getVersion();batchNo=previous.getBatch();environment=previous.getEnvironment();
            configuration=previous.configuration(workspace);deployFlow=previous.manual(workspace);
        }
        String sourceArchive=previous==null?null:previous.getSourceArchive();
        VersionInfo info = systemSettings.describe(ReleaseVersion.parse(version));
        DeliveryLayout layout = previous != null && previous.getDeliveryLayout() != null ? previous.getDeliveryLayout()
                : selectedLayout != null ? selectedLayout : systemSettings.delivery();
        validateBatch(batchNo);
        String testEnvironment = environment == null || environment.trim().isEmpty() ? "" : TestEnvironment.fromCode(environment).name();
        String batchFileName = batchFileName(batchNo);
        String sqlBatchFileName = SqlArchiveNames.batchSuffix(batchNo);
        ConfigurationPackService.Result parameters=configurationPackService.generate(info,batchNo,configuration,previous!=null);
        boolean hasConfiguration = !parameters.getFiles().isEmpty();
        List<ExecutionArchiveReader.DiskFile> files = previous!=null?previous.files(workspace)
                :executionArchive==null?Collections.emptyList():archiveReader.readToDisk(executionArchive,workspace);
        if(previous==null&&executionArchive!=null)sourceArchive=executionArchive.getOriginalFilename();
        Map<String,ExecutionArchiveReader.DiskFile> merged=new LinkedHashMap<>();
        for(ExecutionArchiveReader.DiskFile file:files)merged.put(file.getName().toLowerCase(Locale.ROOT),file);
        Set<String> original=new HashSet<>(merged.keySet()),touched=new LinkedHashSet<>();
        Set<String> removed=new LinkedHashSet<>();
        applyRemovals(merged,removals,0,requireExisting,removed);
        ExecutionArchiveReader.ReadBudget budget=new ExecutionArchiveReader.ReadBudget();
        int supplementIndex=0;
        if(supplements!=null) {
            if(supplements.size()>ExecutionArchiveReader.MAX_ENTRIES)throw new IllegalArgumentException("一次最多补充 2000 个文件");
            for(MultipartFile upload:supplements) {
                // Count what is already merged so the combined 1 GB / 2000-file limits stop extraction early, crediting same-name overwrites.
                budget.seedMerged(merged.values());
                String name=upload.getOriginalFilename();
                if(name==null)throw new IllegalArgumentException("补充文件缺少文件名");
                String lower=name.toLowerCase(Locale.ROOT);
                List<ExecutionArchiveReader.DiskFile> incoming=lower.endsWith(".zip")&&!lower.equals("t-bps-dbse.zip")&&!lower.equals(ExecutionArchiveReader.FRONTEND_ARCHIVE)
                        ?archiveReader.readToDisk(upload,workspace,budget):Collections.singletonList(archiveReader.stageLoose(upload,workspace,budget));
                for(ExecutionArchiveReader.DiskFile file:incoming) {
                    String key=file.getName().toLowerCase(Locale.ROOT);merged.put(key,file);touched.add(key);
                }
                applyRemovals(merged,removals,++supplementIndex,false,removed);
            }
        }
        files=new ArrayList<>(merged.values());
        if(files.size()>ExecutionArchiveReader.MAX_ENTRIES)throw new IllegalArgumentException("合并后的执行码最多包含 2000 个文件");
        long mergedSize=0,textSize=0;
        for(ExecutionArchiveReader.DiskFile file:files) {
            mergedSize+=file.getSize();String name=file.getName().toLowerCase(Locale.ROOT);
            if(name.endsWith(".sql")||name.endsWith(".sh"))textSize+=file.getSize();
        }
        if(mergedSize>ExecutionArchiveReader.MAX_EXPANDED_BYTES)throw new IllegalArgumentException("合并后的执行码不能超过 1 GB");
        if(textSize>ExecutionArchiveReader.MAX_TEXT_BYTES)throw new IllegalArgumentException("SQL 和 Shell 内容合计不能超过 50 MB");
        Map<String,List<String>> changes=new LinkedHashMap<>();changes.put("added",new ArrayList<>());changes.put("overwritten",new ArrayList<>());changes.put("removed",new ArrayList<>());
        for(String key:touched)if(merged.containsKey(key))changes.get(original.contains(key)?"overwritten":"added").add(merged.get(key).getName());
        for(String name:removed)if(!merged.containsKey(name.toLowerCase(Locale.ROOT)))changes.get("removed").add(name);
        List<PackRequest.SqlFile> sqlFiles = new ArrayList<>();
        List<PackRequest.CustomScript> scripts = new ArrayList<>();
        Map<String, Path> artifacts = new LinkedHashMap<>();
        List<String> regeneratedScripts = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        Path frontend = null;
        ModuleType module = ModuleType.fromCode(info.getModuleCode());
        List<TsfModuleType> supported = Arrays.stream(TsfModuleType.values())
                .filter(type -> type.getRootDirSuffix().equals(module.getEnglishName())).collect(Collectors.toList());
        Map<String,List<TsfModuleType>> supportedArtifacts = new LinkedHashMap<>();
        for (TsfModuleType type : supported) {
            String name = layout.artifact(type).getFileName().toLowerCase(Locale.ROOT);
            supportedArtifacts.computeIfAbsent(name, key -> new ArrayList<>()).add(type);
        }

        for (ExecutionArchiveReader.DiskFile file : files) {
            String lower = file.getName().toLowerCase(Locale.ROOT);
            if (lower.equals("install.sh")) {
                regeneratedScripts.add(file.getPath());
            } else if (lower.endsWith(".sql")) {
                sqlFiles.add(PackRequest.SqlFile.builder().name(file.getName()).content(utf8(file)).build());
            } else if (lower.endsWith(".sh")) {
                if (FrontendScripts.reserved(file.getName())) throw new IllegalArgumentException(file.getName() + " 由系统随前端代码 dist.zip 生成，请勿上传同名脚本");
                scripts.add(PackRequest.CustomScript.builder().name(file.getName()).content(utf8(file)).build());
            } else if (lower.equals(ExecutionArchiveReader.FRONTEND_ARCHIVE)) {
                if (!module.hasFrontend()) throw new IllegalArgumentException("只有 DFILE、OFILE 模块交付前端代码，当前模块 " + info.getModuleCode() + " 不能上传 dist.zip");
                if (file.getSize() == 0) throw new IllegalArgumentException("前端代码 dist.zip 不能为空");
                if (file.getSize() > ExecutionArchiveReader.MAX_FRONTEND_BYTES) throw new IllegalArgumentException("前端代码 dist.zip 不能超过 100 MB");
                frontend = file.getFile();
            } else if (supportedArtifacts.containsKey(lower)) {
                if (file.getSize() == 0) {
                    throw new IllegalArgumentException("执行码制品不能为空：" + file.getPath());
                }
                for (TsfModuleType type : supportedArtifacts.get(lower)) artifacts.put(type.getCode(), file.getFile());
            } else {
                unknown.add(file.getPath());
            }
        }
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("以下文件无法匹配当前模块 " + info.getModuleCode() + "，请检查文件名和版本号："
                    + String.join("、", unknown.subList(0, Math.min(unknown.size(), 10))));
        }
        boolean hasExecutionCode = !sqlFiles.isEmpty() || !scripts.isEmpty() || !artifacts.isEmpty() || frontend != null;
        if (!hasExecutionCode && !files.isEmpty()) {
            throw new IllegalArgumentException("至少保留一份可交付的执行码文件（SQL、Shell、前端 dist.zip 或已知组件制品）");
        }
        if (!hasExecutionCode && !hasConfiguration) {
            throw new IllegalArgumentException("至少保留一类可交付内容：执行码或参数配置");
        }
        List<String> components = supported.stream().filter(type -> artifacts.containsKey(type.getCode()))
                .map(TsfModuleType::getCode).collect(Collectors.toList());
        SqlBackupService.Result backup = sqlBackupService.generate(module,version,batchNo,sqlFiles,scripts);
        if (backup.getScript()!=null) scripts.add(PackRequest.CustomScript.builder()
                .name("pre_install.sh").content(backup.getScript()).build());
        if (backup.getUninstallScript()!=null) scripts.add(PackRequest.CustomScript.builder()
                .name("uninstall.sh").content(backup.getUninstallScript()).build());
        String sqlDirectory = layout.directory("sql"), flowDirectory = layout.directory("flow"),
                configurationDirectory = layout.directory("configuration"), documentDirectory = layout.directory("documents");
        String sqlPath = hasExecutionCode ? sqlDirectory + "version_sql_" + sqlBatchFileName + ".zip" : null;
        byte[] sqlArchive = null;
        Map<String,String> shellFiles = new LinkedHashMap<>();
        if (hasExecutionCode) {
            PackRequest sqlRequest = PackRequest.builder().version(version).moduleType(info.getModuleCode())
                    .sqlFiles(sqlFiles).customScripts(scripts).build();
            sqlArchive = packService.executeSqlArchive(sqlRequest, frontend == null ? null : Files.readAllBytes(frontend), sqlBatchFileName);
            shellFiles.put("install.sh",installScript(sqlArchive));
            scripts.forEach(script -> shellFiles.put(script.getName(),script.getContent()));
        }
        // The SQL archive is read once; generated install.sh first, then delivered scripts (names are unique ignoring case).
        List<String> deliveredShells = new ArrayList<>(shellFiles.values());
        ReleaseContent content = new ReleaseContent(info,batchFileName,testEnvironment,
                sqlFiles.stream().map(PackRequest.SqlFile::getName).collect(Collectors.toList()),shellFiles,
                components.stream().map(TsfModuleType::fromCode).collect(Collectors.toList()), frontend != null);
        ServerGroupWorkbookService.Plan groupPlan = serverGroupWorkbookService.plan(content);
        DeployFlowService.Result flow = deployFlowService.create(content,groupPlan,deployFlow,parameters.getDeploymentGroups());
        for (SqlBackupReport.Issue issue:backup.getReport().getIssues()) flow.getReport().suggest(
                issue.getCode(),issue.getFile(),issue.getLine(),issue.getMessage());
        if (validationOnly) return new Build(null,flow.getReport());
        String groupWorkbookPath = hasExecutionCode ? documentDirectory + serverGroupWorkbookService.fileName(content) : null;
        Set<String> customerParameters = ShellParameterUtils.extractExternalVariables(deliveredShells);
        // DFILE / OFILE database parameters are maintained in the deployment platform; no value is collected for them.
        customerParameters.removeAll(module.backendDatabaseParameters());
        String parameterWorkbookPath = hasExecutionCode ? documentDirectory + parameterWorkbookService.fileName(info, testEnvironment) : null;
        Path tsfArchive = null;
        String tsfPath = null;
        if (!components.isEmpty()) {
            tsfPath = layout.directory("tsf") + TsfArchiveNames.fileName(version);
            tsfArchive = workspace.resolve("tsf.zip");
            tsfPackService.writeTsfFiles(version,content.getComponents(),artifacts,layout,tsfArchive);
        }
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("schemaVersion", 1);
        manifest.put("version", info);
        manifest.put("batchNo", batchNo);
        manifest.put("batchFileName", batchFileName);
        manifest.put("sqlBatchFileName", sqlBatchFileName);
        manifest.put("environment", testEnvironment);
        manifest.put("createdAt", OffsetDateTime.now().toString());
        manifest.put("sourceArchive", sourceArchive);
        manifest.put("supplementChanges",changes);
        manifest.put("sourceFiles", files.stream().map(ExecutionArchiveReader.DiskFile::getPath).collect(Collectors.toList()));
        manifest.put("sqlFiles", sqlFiles.stream().map(PackRequest.SqlFile::getName).collect(Collectors.toList()));
        manifest.put("shellScripts", scripts.stream().map(PackRequest.CustomScript::getName).collect(Collectors.toList()));
        manifest.put("tsfModules", components);
        manifest.put("frontendArchive", frontend == null ? null : PackService.FRONTEND_PATH);
        manifest.put("frontendScripts", frontend == null ? Collections.emptyList() : Arrays.asList(FrontendScripts.INSTALL, FrontendScripts.UNINSTALL));
        Map<String,String> artifactNames = new LinkedHashMap<>();
        for (TsfModuleType type : content.getComponents()) artifactNames.put(type.getCode(),layout.artifact(type).getFileName());
        manifest.put("tsfArtifactNames", artifactNames);
        manifest.put("tsfArchive", tsfPath);
        manifest.put("sqlArchive", sqlPath);
        manifest.put("replacedInstallScripts", regeneratedScripts);
        manifest.put("customerParameters", customerParameters);
        manifest.put("sqlBackup", backup.getReport());
        manifest.put("parameterWorkbook", parameterWorkbookPath);
        manifest.put("serverGroupWorkbook", groupWorkbookPath);
        manifest.put("deployFlowWorkbook", flowDirectory + flow.getFileName());
        manifest.put("deployFlowSource", flow.getReport().getSource());
        manifest.put("sourceDeployFlowWorkbook", deployFlow==null?null:deployFlow.getOriginalFilename());
        manifest.put("deployFlowValidation", flow.getReport());
        if(hasConfiguration) {
            Map<String,Object> configMetadata=new LinkedHashMap<>(parameters.getMetadata());
            configMetadata.put("root",configurationDirectory);manifest.put("configuration",configMetadata);
        }
        if(extraInfo!=null) manifest.putAll(extraInfo);
        // Workstation metadata is private sidecar data, never part of the delivery ZIP.
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(workspace.resolve(METADATA_FILE).toFile(),manifest);
        Path output = workspace.resolve("release.zip");
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(output.toFile())) {
            zip.setLevel(1);
            zip.setEncoding(StandardCharsets.UTF_8.name());
            Set<String> directories = new HashSet<>();
            directory(zip, directories, "exe/");
            if (hasExecutionCode) {
                directory(zip, directories, sqlDirectory);
                add(zip, sqlPath, sqlArchive);
            }
            directory(zip, directories, flowDirectory);
            add(zip, flowDirectory + flow.getFileName(), flow.getBytes());
            if(hasConfiguration) {
                for(Map.Entry<String,byte[]> entry:parameters.getFiles().entrySet()) {
                    String path=configurationDirectory+entry.getKey();
                    directory(zip,directories,path.substring(0,path.lastIndexOf('/')+1));
                    add(zip,path,entry.getValue());
                }
            }
            if (tsfArchive != null) { directory(zip,directories,layout.directory("tsf"));add(zip, tsfPath, tsfArchive); }
            directory(zip, directories, "reldoc/");
            if (hasExecutionCode) {
                directory(zip, directories, documentDirectory);
                add(zip, parameterWorkbookPath, parameterWorkbookService.generate(info, testEnvironment, customerParameters));
                add(zip, groupWorkbookPath, serverGroupWorkbookService.generate(content,groupPlan));
            }
            zip.finish();
        }
        if(editable) {
            ReleaseInputSnapshot.capture(version,batchNo,testEnvironment,sourceArchive,files,deployFlow,configuration,layout,workspace).save(objectMapper,workspace);
            Map<String,Object> view=new LinkedHashMap<>();List<Map<String,Object>> inventory=new ArrayList<>();
            for(ExecutionArchiveReader.DiskFile file:files) {
                Map<String,Object> item=new LinkedHashMap<>();item.put("name",file.getName());item.put("size",file.getSize());item.put("replaced",file.getName().equalsIgnoreCase("install.sh"));inventory.add(item);
            }
            Map<String,byte[]> configurationArchives=new LinkedHashMap<>();
            for(Map.Entry<String,byte[]> entry:parameters.getFiles().entrySet())configurationArchives.put(configurationDirectory+entry.getKey(),entry.getValue());
            view.put("deliveryTree",deliveryTreeService.read(output,sqlPath,sqlArchive,
                    tsfPath,tsfArchive,configurationArchives,files));
            view.put("inputs",inventory);view.put("changes",changes);objectMapper.writeValue(workspace.resolve("input-view.json").toFile(),view);
        }
        return new Build(output,flow.getReport());
    }

    private void validateRemovals(List<SourceRemoval> removals,int supplements) {
        if(removals==null||removals.size()>2000)throw new IllegalArgumentException("执行码删除记录无效");
        int total=0;
        for(SourceRemoval removal:removals) {
            if(removal==null||removal.getAfterSupplement()<0||removal.getAfterSupplement()>supplements||removal.getNames()==null||removal.getNames().isEmpty())throw new IllegalArgumentException("执行码删除记录无效");
            Set<String> unique=new HashSet<>();
            for(String name:removal.getNames()) {
                RequestChecks.fileName(name,"待删除的上传文件名");
                if(!unique.add(name.toLowerCase(Locale.ROOT)))throw new IllegalArgumentException("待删除文件名重复");
                if(++total>20000)throw new IllegalArgumentException("删除记录过多，请重新整理主 ZIP");
            }
        }
    }

    private void applyRemovals(Map<String,ExecutionArchiveReader.DiskFile> files,List<SourceRemoval> removals,int after,boolean requireExisting,Set<String> removed) {
        for(SourceRemoval removal:removals)if(removal.getAfterSupplement()==after)for(String name:removal.getNames()) {
            ExecutionArchiveReader.DiskFile file=files.remove(name.toLowerCase(Locale.ROOT));
            if(file==null&&requireExisting)throw new IllegalArgumentException("只能删除本次上传的执行码文件，未找到："+name);
            if(file!=null)removed.add(file.getName());
        }
    }

    private static class Build {
        final Path file; final FlowValidationResult report;
        Build(Path file,FlowValidationResult report) { this.file=file;this.report=report; }
    }

    private String utf8(ExecutionArchiveReader.DiskFile file) throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(Files.readAllBytes(file.getFile()))).toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("SQL 和 Shell 文件请使用 UTF-8 编码：" + file.getPath());
        }
    }

    private String installScript(byte[] sqlArchive) throws IOException {
        try (java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(new ByteArrayInputStream(sqlArchive))) {
            java.util.zip.ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!"sqls/install.sh".equals(entry.getName())) continue;
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                int count;
                while ((count = zip.read(buffer)) != -1) bytes.write(buffer, 0, count);
                return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Generated SQL archive has no install.sh");
    }

    private void validateBatch(String batchNo) {
        if (batchNo == null || batchNo.trim().isEmpty() || batchNo.length() > 100
                || batchNo.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("投产批次必填，最多 100 个字符，且不能包含换行或控制字符");
        }
    }

    private String batchFileName(String batchNo) {
        return SqlArchiveNames.safeFileName(batchNo);
    }

    private void directory(ZipArchiveOutputStream zip, Set<String> directories, String name) throws IOException {
        for (int slash = name.indexOf('/'); slash >= 0; slash = name.indexOf('/', slash + 1)) {
            String path = name.substring(0, slash + 1);
            if (!directories.add(path)) continue;
            ZipArchiveEntry entry = new ZipArchiveEntry(path);
            entry.setUnixMode(0755);
            zip.putArchiveEntry(entry);
            zip.closeArchiveEntry();
        }
    }

    private void add(ZipArchiveOutputStream zip,String name,Path file) throws IOException {
        ZipArchiveEntry entry = new ZipArchiveEntry(name); entry.setUnixMode(0644); entry.setSize(Files.size(file));
        zip.putArchiveEntry(entry); Files.copy(file,zip); zip.closeArchiveEntry();
    }

    private void add(ZipArchiveOutputStream zip, String name, byte[] content) throws IOException {
        ZipArchiveEntry entry = new ZipArchiveEntry(name);
        entry.setUnixMode(0644);
        zip.putArchiveEntry(entry);
        zip.write(content);
        zip.closeArchiveEntry();
    }
}
