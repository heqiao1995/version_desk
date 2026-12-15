package com.autopack.service;

import com.autopack.dto.TsfPackRequest;
import com.autopack.dto.ProductProfile;
import com.autopack.enums.TsfModuleType;
import com.autopack.util.FileUtils;
import com.autopack.util.RequestChecks;
import com.autopack.util.ReleaseVersion;
import com.autopack.enums.ModuleType;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * TSF 包打包服务
 * 
 * 负责将业务模块文件打包成 TSF 发布包，并生成 tsf-package-list.txt 校验清单。
 * 
 * 支持的产品变体：
 * <ul>
 *   <li>国内文本上下传 (02.0D): tbpsd-application-{batch|ol|web}</li>
 *   <li>海外文本上下传 (02.0H): tbpso-application-{batch|cd|ol|web}</li>
 *   <li>国内文件网关: tbpsd-service-filegw</li>
 *   <li>海外文件网关: tbpso-service-filegw</li>
 * </ul>
 */
@Slf4j
@Service
public class TsfPackService {
    private final SystemSettings settings;

    public TsfPackService() { this(null); }
    @Autowired public TsfPackService(SystemSettings settings) { this.settings = settings; }

    /** Full release path: binaries and the TSF ZIP stay on disk, never Base64 encoded. */
    public void writeTsfFiles(String version, List<TsfModuleType> modules, Map<String, Path> artifacts, Path output) throws IOException {
        Map<String,Path> byComponent = new java.util.LinkedHashMap<>();
        for (TsfModuleType module : modules) byComponent.put(module.getCode(), artifacts.get(module.getArtifactName()));
        writeTsfFiles(version, modules, byComponent, new DeliveryLayout(), output);
    }

    public void writeTsfFiles(String version, List<TsfModuleType> modules, Map<String, Path> artifacts, DeliveryLayout layout, Path output) throws IOException {
        String suffix = TsfModuleType.getRootDirSuffix(modules);
        if (!ModuleType.fromCode(ReleaseVersion.parse(version).getModuleCode()).getEnglishName().equals(suffix))
            throw new IllegalArgumentException("TSF 组件与版本号中的模块不一致");
        StringBuilder listing = new StringBuilder();
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(output.toFile())) {
            zip.setEncoding("UTF-8"); zip.setLevel(1);
            for (TsfModuleType module : modules) {
                ProductProfile.ArtifactRule rule = layout.artifact(module);
                Path file = artifacts.get(module.getCode());
                if (file == null || Files.size(file) == 0) throw new IllegalArgumentException("缺少组件制品或制品为空：" + rule.getFileName());
                String relative = rule.getDirectory() + "/" + rule.getFileName();
                ZipArchiveEntry entry = new ZipArchiveEntry(relative); entry.setSize(Files.size(file));
                zip.putArchiveEntry(entry); String md5 = FileUtils.copyWithMD5(file, zip); zip.closeArchiveEntry();
                listing.append(relative).append(":").append(md5).append("\n");
            }
            addStringEntry(zip, "tsf-package-list.txt", listing.toString());
            zip.finish();
        }
    }

    /**
     * 执行 TSF 包打包
     *
     * @param request TSF 打包请求
     * @return ZIP 文件字节数组
     */
    public byte[] executeTsfPack(TsfPackRequest request) {
        RequestChecks.required(request, "请求内容");
        ModuleType versionModule = ModuleType.fromCode(ReleaseVersion.parse(request.getVersion()).getModuleCode());
        if (request.getModules() == null || request.getModules().isEmpty()) {
            throw new IllegalArgumentException("请至少选择一个 TSF 组件");
        }
        Set<String> unique = new HashSet<>();
        for (String module : request.getModules()) {
            if (!unique.add(module)) {
                throw new IllegalArgumentException("TSF 组件重复：" + module);
            }
        }
        log.info("Starting TSF pack process for version: {}, modules: {}",
                request.getVersion(), request.getModules());

        // 1. 验证模块类型
        List<TsfModuleType> moduleTypes = request.getModules().stream()
                .map(TsfModuleType::fromCode)
                .collect(Collectors.toList());
        TsfModuleType.getRootDirSuffix(moduleTypes);
        if (!versionModule.getEnglishName().equals(TsfModuleType.getRootDirSuffix(moduleTypes))) {
            throw new IllegalArgumentException("TSF 组件与版本号中的模块不一致，版本号模块为：" + versionModule.getCode());
        }

        log.info("Selected TSF modules: {}", moduleTypes.stream()
                .map(TsfModuleType::getCode)
                .collect(Collectors.joining(", ")));

        // 2. 构建 ZIP 包
        try {
            return createTsfZipBundle(request, moduleTypes);
        } catch (IOException e) {
            log.error("Failed to create TSF zip bundle", e);
            throw new IllegalStateException("生成 TSF 包失败", e);
        }
    }

    /**
     * 创建 TSF ZIP 包
     * 
     * 结构：
     * <pre>
     * {yyyyMMddHHmmss}_T-BPS_{suffix}_tsf.zip
     * ├── {folderName}/
     * │   └── {artifactName}
     * └── tsf-package-list.txt
     * </pre>
     * 
     * 压缩包名称后缀规则（时间前缀由调用方统一生成）：
     * <ul>
     *   <li>国内文本上下传 (02.0D): T-BPS_DFILE_tsf</li>
     *   <li>海外文本上下传 (02.0H): T-BPS_OFILE_tsf</li>
     *   <li>国内文件网关 (02.1D): T-BPS_FILEGD_tsf</li>
     *   <li>海外文件网关 (02.1H): T-BPS_FILEGO_tsf</li>
     * </ul>
     */
    private byte[] createTsfZipBundle(TsfPackRequest request, List<TsfModuleType> moduleTypes) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DeliveryLayout layout = settings == null ? new DeliveryLayout() : settings.delivery();

        try (ZipArchiveOutputStream zaos = new ZipArchiveOutputStream(baos)) {

            // 用于生成清单文件的内容
            StringBuilder listContent = new StringBuilder();

            // 1. 添加各模块文件夹及文件
            for (TsfModuleType moduleType : moduleTypes) {
                ProductProfile.ArtifactRule rule = layout.artifact(moduleType);
                String folderName = rule.getDirectory() + "/";
                String artifactName = rule.getFileName();

                // 获取文件内容
                byte[] fileBytes = getModuleFileBytes(request, artifactName);
                if (fileBytes == null || fileBytes.length == 0) {
                    throw new IllegalArgumentException("缺少组件制品或制品为空：" + artifactName);
                }

                // 计算 MD5
                String md5 = FileUtils.calculateMD5FromBytes(fileBytes);

                // 添加模块文件到 ZIP
                String entryPath = folderName + artifactName;
                addBytesEntry(zaos, entryPath, fileBytes);
                log.info("Added module file: {} -> {}", artifactName, entryPath);

                // 记录到清单
                listContent.append(folderName).append(artifactName).append(":").append(md5).append("\n");
            }

            // 2. 添加清单文件
            String listEntryPath = "tsf-package-list.txt";
            addStringEntry(zaos, listEntryPath, listContent.toString());
            log.info("Added package list: {}", listEntryPath);

            zaos.finish();
        }

        byte[] result = baos.toByteArray();
        log.info("Successfully created TSF ZIP package, size: {} bytes", result.length);
        return result;
    }

    /**
     * 获取模块文件的字节内容
     * 
     * 优先级：
     * 1. moduleFiles (Base64 编码的字节内容)
     * 2. moduleFileContents (原始字符串内容)
     */
    private byte[] getModuleFileBytes(TsfPackRequest request, String fileName) throws IOException {
        // 1. 尝试从 Base64 编码的内容中获取
        if (request.getModuleFiles() != null && request.getModuleFiles().containsKey(fileName)) {
            String base64Content = request.getModuleFiles().get(fileName);
            RequestChecks.required(base64Content, "组件制品 Base64 内容 " + fileName);
            try {
                return Base64.getDecoder().decode(base64Content);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("组件制品 Base64 内容无效：" + fileName);
            }
        }

        // 2. 尝试从字符串内容中获取
        if (request.getModuleFileContents() != null && request.getModuleFileContents().containsKey(fileName)) {
            String textContent = request.getModuleFileContents().get(fileName);
            RequestChecks.required(textContent, "组件制品文本内容 " + fileName);
            return textContent.getBytes(StandardCharsets.UTF_8);
        }

        // 制品只能来自请求本身；不回退读取服务进程当前目录下的同名文件，避免静默打入错误制品或泄露本机文件。
        return null;
    }

    /**
     * 将字节内容添加到 ZIP 条目
     */
    private void addBytesEntry(ZipArchiveOutputStream zaos, String entryName, byte[] content) throws IOException {
        ZipArchiveEntry entry = new ZipArchiveEntry(entryName);
        entry.setSize(content.length);
        zaos.putArchiveEntry(entry);
        zaos.write(content);
        zaos.closeArchiveEntry();
    }

    /**
     * 将字符串内容添加到 ZIP 条目
     */
    private void addStringEntry(ZipArchiveOutputStream zaos, String entryName, String content) throws IOException {
        ZipArchiveEntry entry = new ZipArchiveEntry(entryName);
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        entry.setSize(bytes.length);
        zaos.putArchiveEntry(entry);
        zaos.write(bytes);
        zaos.closeArchiveEntry();
    }
}
