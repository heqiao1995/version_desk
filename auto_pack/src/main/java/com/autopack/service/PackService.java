package com.autopack.service;

import com.autopack.dto.PackRequest;
import com.autopack.enums.ModuleType;
import com.autopack.util.RequestChecks;
import com.autopack.util.ReleaseVersion;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Builds the SQL release package entirely in memory. */
@Slf4j
@Service
public class PackService {
    /** Location of the uploaded front-end build inside the SQL archive (beside sqls/). */
    public static final String FRONTEND_PATH = "static/" + ExecutionArchiveReader.FRONTEND_ARCHIVE;
    private final SqlTypeClassifier sqlTypeClassifier;
    private final InstallScriptGenerator scriptGenerator;

    public PackService(SqlTypeClassifier sqlTypeClassifier, InstallScriptGenerator scriptGenerator) {
        this.sqlTypeClassifier = sqlTypeClassifier;
        this.scriptGenerator = scriptGenerator;
    }

    public byte[] executePack(PackRequest request) {
        validate(request, true);
        try {
            return createZipBundle(request, buildSqlArchive(request));
        } catch (IOException e) {
            throw new IllegalStateException("生成 SQL 安装包失败", e);
        }
    }

    /** SQL payload used inside a full release; batch naming belongs to its caller. */
    public byte[] executeSqlArchive(PackRequest request) {
        return executeSqlArchive(request, null, null);
    }

    /**
     * {@code frontend} is the uploaded dist.zip, stored unchanged at {@link #FRONTEND_PATH} with the generated
     * static_install.sh / static_uninstall.sh for {@code frontendBatch} at the archive root; null when absent.
     */
    public byte[] executeSqlArchive(PackRequest request, byte[] frontend, String frontendBatch) {
        validate(request, false);
        return buildSqlArchive(request, frontend, frontendBatch);
    }

    private byte[] buildSqlArchive(PackRequest request) {
        return buildSqlArchive(request, null, null);
    }

    private byte[] buildSqlArchive(PackRequest request, byte[] frontend, String frontendBatch) {
        ModuleType moduleType = ModuleType.fromCode(request.getModuleType());
        Map<String, List<PackRequest.SqlFile>> classified = sqlTypeClassifier.classify(request.getSqlFiles());
        classified.forEach((subDir, files) -> files.forEach(file -> file.setTargetSubDir(subDir)));
        String script = scriptGenerator.generateInstallScript(moduleType, request.getSqlFiles(), request.getCustomScripts());
        try {
            return createSqlArchive(request, classified, script, frontend, frontendBatch);
        } catch (IOException e) {
            throw new IllegalStateException("生成 SQL 安装包失败", e);
        }
    }

    private void validate(PackRequest request, boolean checkBatch) {
        RequestChecks.required(request, "请求内容");
        String versionModule = ReleaseVersion.parse(request.getVersion()).getModuleCode();
        if (!versionModule.equals(request.getModuleType())) {
            throw new IllegalArgumentException("moduleType 与版本号中的模块不一致，版本号模块为：" + versionModule);
        }
        if (checkBatch) { RequestChecks.identifier(request.getBatchNo(), "批次 batchNo"); }
        ModuleType.fromCode(request.getModuleType());
        Set<String> sqlNames = new HashSet<>();
        if (request.getSqlFiles() != null) {
            for (PackRequest.SqlFile file : request.getSqlFiles()) {
                RequestChecks.required(file, "SQL 文件项");
                RequestChecks.fileName(file.getName(), "SQL 文件名");
                RequestChecks.required(file.getContent(), "SQL 文件内容");
                if (!sqlNames.add(file.getName().toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("SQL 文件名重复（忽略大小写）：" + file.getName());
                }
            }
        }
        Set<String> scriptNames = new HashSet<>();
        scriptNames.add("install.sh");
        if (request.getCustomScripts() != null) {
            for (PackRequest.CustomScript script : request.getCustomScripts()) {
                RequestChecks.required(script, "Shell 脚本项");
                RequestChecks.fileName(script.getName(), "Shell 脚本文件名");
                RequestChecks.required(script.getContent(), "Shell 脚本内容");
                if (!scriptNames.add(script.getName().toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("Shell 脚本名重复（忽略大小写）或使用了系统保留的 install.sh：" + script.getName());
                }
            }
        }
    }

    private byte[] createZipBundle(PackRequest request, byte[] sqlArchive) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(bytes)) {
            zip.setEncoding(StandardCharsets.UTF_8.name());
            // A real inner ZIP is stored as one file; '!' is only archive-viewer notation.
            String sqlArchiveName = "exe/script/version_sql_" + request.getBatchNo() + ".zip";
            addBytesEntry(zip, sqlArchiveName, sqlArchive, 0644);
            zip.finish();
        }
        return bytes.toByteArray();
    }

    private byte[] createSqlArchive(PackRequest request, Map<String, List<PackRequest.SqlFile>> classified,
                                    String installScript, byte[] frontend, String frontendBatch) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(bytes)) {
            zip.setEncoding(StandardCharsets.UTF_8.name());
            addStringEntry(zip, "sqls/install.sh", installScript, true);
            for (Map.Entry<String, List<PackRequest.SqlFile>> group : classified.entrySet()) {
                for (PackRequest.SqlFile file : group.getValue()) {
                    addStringEntry(zip, group.getKey() + file.getName(), file.getContent(), false);
                }
            }
            if (request.getCustomScripts() != null) {
                for (PackRequest.CustomScript script : request.getCustomScripts()) {
                    addStringEntry(zip, "sqls/" + script.getName(), script.getContent(),
                            script.getName().toLowerCase(Locale.ROOT).endsWith(".sh"));
                }
            }
            if (frontend != null) {
                addStringEntry(zip, FrontendScripts.INSTALL, FrontendScripts.install(frontendBatch), true);
                addStringEntry(zip, FrontendScripts.UNINSTALL, FrontendScripts.uninstall(frontendBatch), true);
                addBytesEntry(zip, FRONTEND_PATH, frontend, 0644);
            }
            zip.finish();
        }
        return bytes.toByteArray();
    }

    private void addStringEntry(ZipArchiveOutputStream zip, String name, String content, boolean shell)
            throws IOException {
        String text = shell ? content.replace("\r\n", "\n").replace('\r', '\n') : content;
        addBytesEntry(zip, name, text.getBytes(StandardCharsets.UTF_8), shell ? 0755 : 0644);
    }

    private void addBytesEntry(ZipArchiveOutputStream zip, String name, byte[] content, int unixMode)
            throws IOException {
        ZipArchiveEntry entry = new ZipArchiveEntry(name);
        entry.setUnixMode(unixMode);
        zip.putArchiveEntry(entry);
        zip.write(content);
        zip.closeArchiveEntry();
    }
}
