package com.autopack;

import com.autopack.dto.TsfPackRequest;
import com.autopack.enums.TsfModuleType;
import com.autopack.service.TsfPackService;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.*;

/**
 * TsfPackService 单元测试
 */
class TsfPackServiceTest {

    private final TsfPackService service = new TsfPackService();

    // ==================== 国内文本上下传 (tbpsd-application) ====================

    @Test
    void testTsfPack_Tbpsd_AllModules() throws Exception {
        // 准备请求：国内文本上下传 - 所有模块
        Map<String, String> moduleFiles = new HashMap<>();
        moduleFiles.put("T-BPS-DBSE.zip", base64Encode("batch-zip-content"));
        moduleFiles.put("t20382-linecn-bootstrap.jar", base64Encode("ol-jar-content"));
        moduleFiles.put("t20382-csptcn-bootstrap.jar", base64Encode("web-jar-content"));

        TsfPackRequest request = TsfPackRequest.builder()
                .version("T-BPS_V02.0D_SP01")
                .modules(Arrays.asList("tbpsd_batch", "tbpsd_ol", "tbpsd_web"))
                .moduleFiles(moduleFiles)
                .build();

        // 执行打包
        byte[] zipBytes = service.executeTsfPack(request);
        assertNotNull(zipBytes);
        assertTrue(zipBytes.length > 0);

        // 验证 ZIP 内容
        verifyZipContent(zipBytes, Arrays.asList("tbpsd_batch", "tbpsd_ol", "tbpsd_web"));
    }

    @Test
    void testTsfPack_Tbpsd_BatchOnly() throws Exception {
        // 准备请求：仅包含 batch 模块
        Map<String, String> moduleFiles = new HashMap<>();
        moduleFiles.put("T-BPS-DBSE.zip", base64Encode("batch-zip-content"));

        TsfPackRequest request = TsfPackRequest.builder()
                .version("T-BPS_V02.0D_SP01")
                .modules(Arrays.asList("tbpsd_batch"))
                .moduleFiles(moduleFiles)
                .build();

        byte[] zipBytes = service.executeTsfPack(request);
        assertNotNull(zipBytes);
        assertTrue(zipBytes.length > 0);

        verifyZipContent(zipBytes, Arrays.asList("tbpsd_batch"));
    }

    // ==================== 海外文本上下传 (tbpso-application) ====================

    @Test
    void testTsfPack_Tbpso_AllModules() throws Exception {
        // 准备请求：海外文本上下传 - 所有模块
        Map<String, String> moduleFiles = new HashMap<>();
        moduleFiles.put("T-BPS-DBSE.zip", base64Encode("batch-zip-content"));
        moduleFiles.put("t20382-online-bootstrap.jar", base64Encode("cd-ol-jar-content"));
        moduleFiles.put("t20382-csptos-bootstrap.jar", base64Encode("web-jar-content"));

        TsfPackRequest request = TsfPackRequest.builder()
                .version("T-BPS_V02.0H_SP01")
                .modules(Arrays.asList("tbpso_batch", "tbpso_cd", "tbpso_ol", "tbpso_web"))
                .moduleFiles(moduleFiles)
                .build();

        byte[] zipBytes = service.executeTsfPack(request);
        assertNotNull(zipBytes);
        assertTrue(zipBytes.length > 0);

        verifyZipContent(zipBytes, Arrays.asList("tbpso_batch", "tbpso_cd", "tbpso_ol", "tbpso_web"));
    }

    // ==================== 文件网关 ====================

    @Test
    void testTsfPack_Filegw_D() throws Exception {
        // 准备请求：国内文件网关
        Map<String, String> moduleFiles = new HashMap<>();
        moduleFiles.put("t20382-filegd-bootstrap-1.0.0.jar", base64Encode("filegd-jar-content"));

        TsfPackRequest request = TsfPackRequest.builder()
                .version("T-BPS_V02.1D_SP01")
                .modules(Arrays.asList("filegw_d"))
                .moduleFiles(moduleFiles)
                .build();

        byte[] zipBytes = service.executeTsfPack(request);
        assertNotNull(zipBytes);
        assertTrue(zipBytes.length > 0);

        verifyZipContent(zipBytes, Arrays.asList("filegw_d"));
    }

    @Test
    void testTsfPack_Filegw_O() throws Exception {
        // 准备请求：海外文件网关
        Map<String, String> moduleFiles = new HashMap<>();
        moduleFiles.put("t20382-filego-bootstrap-1.0.0.jar", base64Encode("filego-jar-content"));

        TsfPackRequest request = TsfPackRequest.builder()
                .version("T-BPS_V02.1H_SP01")
                .modules(Arrays.asList("filegw_o"))
                .moduleFiles(moduleFiles)
                .build();

        byte[] zipBytes = service.executeTsfPack(request);
        assertNotNull(zipBytes);
        assertTrue(zipBytes.length > 0);

        verifyZipContent(zipBytes, Arrays.asList("filegw_o"));
    }

    // ==================== 通用测试 ====================

    @Test
    void testTsfPackageListGeneration() throws Exception {
        // 准备请求
        Map<String, String> moduleFiles = new HashMap<>();
        moduleFiles.put("T-BPS-DBSE.zip", base64Encode("test-batch-data"));
        moduleFiles.put("t20382-linecn-bootstrap.jar", base64Encode("test-ol-data"));

        TsfPackRequest request = TsfPackRequest.builder()
                .version("T-BPS_V02.0D_SP01")
                .modules(Arrays.asList("tbpsd_batch", "tbpsd_ol"))
                .moduleFiles(moduleFiles)
                .build();

        // 执行打包
        byte[] zipBytes = service.executeTsfPack(request);

        // 验证清单文件
        ZipArchiveInputStream zis = new ZipArchiveInputStream(new ByteArrayInputStream(zipBytes));
        ZipArchiveEntry entry;
        boolean foundList = false;
        StringBuilder listContent = new StringBuilder();

        while ((entry = zis.getNextZipEntry()) != null) {
            if (entry.getName().contains("tsf-package-list.txt")) {
                foundList = true;
                try (InputStreamReader reader = new InputStreamReader(zis, StandardCharsets.UTF_8)) {
                    char[] buffer = new char[1024];
                    int len;
                    while ((len = reader.read(buffer)) > 0) {
                        listContent.append(buffer, 0, len);
                    }
                }
                break;
            }
        }
        zis.close();

        assertTrue(foundList, "tsf-package-list.txt should exist in ZIP");
        String content = listContent.toString();
        System.out.println("=== Package List Content ===");
        System.out.println(content);

        // 验证清单格式：路径:MD5
        assertTrue(content.contains("tbpsd-application-batch/T-BPS-DBSE.zip:"),
                "List should contain batch module entry");
        assertTrue(content.contains("tbpsd-application-ol/t20382-linecn-bootstrap.jar:"),
                "List should contain OL module entry");
        
        // 验证 MD5 格式（32位十六进制）
        String[] lines = content.trim().split("\n");
        for (String line : lines) {
            String[] parts = line.split(":");
            String md5 = parts[parts.length - 1];
            assertTrue(md5.matches("[a-f0-9]{32}"), 
                    "MD5 should be 32-char hex: " + md5);
        }
    }

    @Test
    void testTsfModuleTypeEnum() {
        // 国内文本上下传
        assertEquals("tbpsd-application-batch", TsfModuleType.TBPSD_BATCH.getFolderName());
        assertEquals("T-BPS-DBSE.zip", TsfModuleType.TBPSD_BATCH.getArtifactName());
        assertEquals("tbpsd_batch", TsfModuleType.TBPSD_BATCH.getCode());
        assertEquals("DFILE", TsfModuleType.TBPSD_BATCH.getRootDirSuffix());

        assertEquals("tbpsd-application-ol", TsfModuleType.TBPSD_OL.getFolderName());
        assertEquals("t20382-linecn-bootstrap.jar", TsfModuleType.TBPSD_OL.getArtifactName());
        assertEquals("tbpsd_ol", TsfModuleType.TBPSD_OL.getCode());
        assertEquals("DFILE", TsfModuleType.TBPSD_OL.getRootDirSuffix());

        assertEquals("tbpsd-application-web", TsfModuleType.TBPSD_WEB.getFolderName());
        assertEquals("t20382-csptcn-bootstrap.jar", TsfModuleType.TBPSD_WEB.getArtifactName());
        assertEquals("tbpsd_web", TsfModuleType.TBPSD_WEB.getCode());
        assertEquals("DFILE", TsfModuleType.TBPSD_WEB.getRootDirSuffix());

        // 海外文本上下传
        assertEquals("tbpso-application-batch", TsfModuleType.TBPSO_BATCH.getFolderName());
        assertEquals("T-BPS-DBSE.zip", TsfModuleType.TBPSO_BATCH.getArtifactName());
        assertEquals("tbpso_batch", TsfModuleType.TBPSO_BATCH.getCode());
        assertEquals("OFILE", TsfModuleType.TBPSO_BATCH.getRootDirSuffix());

        assertEquals("tbpso-application-cd", TsfModuleType.TBPSO_CD.getFolderName());
        assertEquals("t20382-online-bootstrap.jar", TsfModuleType.TBPSO_CD.getArtifactName());
        assertEquals("tbpso_cd", TsfModuleType.TBPSO_CD.getCode());
        assertEquals("OFILE", TsfModuleType.TBPSO_CD.getRootDirSuffix());

        assertEquals("tbpso-application-ol", TsfModuleType.TBPSO_OL.getFolderName());
        assertEquals("t20382-online-bootstrap.jar", TsfModuleType.TBPSO_OL.getArtifactName());
        assertEquals("tbpso_ol", TsfModuleType.TBPSO_OL.getCode());
        assertEquals("OFILE", TsfModuleType.TBPSO_OL.getRootDirSuffix());

        assertEquals("tbpso-application-web", TsfModuleType.TBPSO_WEB.getFolderName());
        assertEquals("t20382-csptos-bootstrap.jar", TsfModuleType.TBPSO_WEB.getArtifactName());
        assertEquals("tbpso_web", TsfModuleType.TBPSO_WEB.getCode());
        assertEquals("OFILE", TsfModuleType.TBPSO_WEB.getRootDirSuffix());

        // 文件网关
        assertEquals("tbpsd-service-filegw", TsfModuleType.FILEGW_D.getFolderName());
        assertEquals("t20382-filegd-bootstrap-1.0.0.jar", TsfModuleType.FILEGW_D.getArtifactName());
        assertEquals("filegw_d", TsfModuleType.FILEGW_D.getCode());
        assertEquals("FILEGD", TsfModuleType.FILEGW_D.getRootDirSuffix());

        assertEquals("tbpso-service-filegw", TsfModuleType.FILEGW_O.getFolderName());
        assertEquals("t20382-filego-bootstrap-1.0.0.jar", TsfModuleType.FILEGW_O.getArtifactName());
        assertEquals("filegw_o", TsfModuleType.FILEGW_O.getCode());
        assertEquals("FILEGO", TsfModuleType.FILEGW_O.getRootDirSuffix());

        // 验证 fromCode
        assertEquals(TsfModuleType.TBPSD_BATCH, TsfModuleType.fromCode("tbpsd_batch"));
        assertEquals(TsfModuleType.TBPSD_OL, TsfModuleType.fromCode("tbpsd_ol"));
        assertEquals(TsfModuleType.TBPSD_WEB, TsfModuleType.fromCode("tbpsd_web"));
        assertEquals(TsfModuleType.TBPSO_BATCH, TsfModuleType.fromCode("tbpso_batch"));
        assertEquals(TsfModuleType.TBPSO_CD, TsfModuleType.fromCode("tbpso_cd"));
        assertEquals(TsfModuleType.TBPSO_OL, TsfModuleType.fromCode("tbpso_ol"));
        assertEquals(TsfModuleType.TBPSO_WEB, TsfModuleType.fromCode("tbpso_web"));
        assertEquals(TsfModuleType.FILEGW_D, TsfModuleType.fromCode("filegw_d"));
        assertEquals(TsfModuleType.FILEGW_O, TsfModuleType.fromCode("filegw_o"));
    }

    /**
     * 验证不同模块类型的根目录后缀
     */
    @Test
    void testRootDirSuffix() {
        // 国内文本上下传 -> DFILE
        List<TsfModuleType> tbpsdModules = Arrays.asList(
                TsfModuleType.TBPSD_BATCH, TsfModuleType.TBPSD_OL, TsfModuleType.TBPSD_WEB);
        assertEquals("DFILE", TsfModuleType.getRootDirSuffix(tbpsdModules));

        // 海外文本上下传 -> OFILE
        List<TsfModuleType> tbpsoModules = Arrays.asList(
                TsfModuleType.TBPSO_BATCH, TsfModuleType.TBPSO_CD, TsfModuleType.TBPSO_OL, TsfModuleType.TBPSO_WEB);
        assertEquals("OFILE", TsfModuleType.getRootDirSuffix(tbpsoModules));

        // 国内文件网关 -> FILEGD
        assertEquals("FILEGD", TsfModuleType.getRootDirSuffix(Arrays.asList(TsfModuleType.FILEGW_D)));

        // 海外文件网关 -> FILEGO
        assertEquals("FILEGO", TsfModuleType.getRootDirSuffix(Arrays.asList(TsfModuleType.FILEGW_O)));

        // 空列表无法确定模块，明确报错而不是返回误导性的默认值
        assertThrows(IllegalArgumentException.class, () -> TsfModuleType.getRootDirSuffix(null));
        assertThrows(IllegalArgumentException.class, () -> TsfModuleType.getRootDirSuffix(Arrays.asList()));
    }

    /**
     * 验证 ZIP 包中的条目结构
     */
    private void verifyZipContent(byte[] zipBytes, java.util.List<String> expectedCodes) throws Exception {
        ZipArchiveInputStream zis = new ZipArchiveInputStream(new ByteArrayInputStream(zipBytes));
        ZipArchiveEntry entry;

        java.util.Set<String> foundEntries = new java.util.HashSet<>();
        java.util.Set<String> foundCodes = new java.util.HashSet<>();

        while ((entry = zis.getNextZipEntry()) != null) {
            String name = entry.getName();
            foundEntries.add(name);

            assertFalse(name.matches("[0-9]{14}_T-BPS_.*"), "Timestamp wrapper must not exist inside TSF ZIP");

            // 根据路径提取模块代码
            if (name.contains("tbpsd-application-batch/")) {
                foundCodes.add("tbpsd_batch");
            } else if (name.contains("tbpsd-application-ol/")) {
                foundCodes.add("tbpsd_ol");
            } else if (name.contains("tbpsd-application-web/")) {
                foundCodes.add("tbpsd_web");
            } else if (name.contains("tbpso-application-batch/")) {
                foundCodes.add("tbpso_batch");
            } else if (name.contains("tbpso-application-cd/")) {
                foundCodes.add("tbpso_cd");
            } else if (name.contains("tbpso-application-ol/")) {
                foundCodes.add("tbpso_ol");
            } else if (name.contains("tbpso-application-web/")) {
                foundCodes.add("tbpso_web");
            } else if (name.contains("tbpsd-service-filegw/")) {
                foundCodes.add("filegw_d");
            } else if (name.contains("tbpso-service-filegw/")) {
                foundCodes.add("filegw_o");
            }
        }
        zis.close();

        // 验证期望的模块都存在
        for (String code : expectedCodes) {
            assertTrue(foundCodes.contains(code),
                    "Expected module '" + code + "' not found in ZIP. Found: " + foundCodes);
        }

        // 验证不应该存在的模块不存在
        java.util.Set<String> allCodes = new java.util.HashSet<>(Arrays.asList(
                "tbpsd_batch", "tbpsd_ol", "tbpsd_web",
                "tbpso_batch", "tbpso_cd", "tbpso_ol", "tbpso_web",
                "filegw_d", "filegw_o"
        ));
        allCodes.removeAll(expectedCodes);
        for (String code : allCodes) {
            assertFalse(foundCodes.contains(code),
                    "Unexpected module '" + code + "' found in ZIP. Found: " + foundCodes);
        }

        java.util.Set<String> expectedFolders = expectedCodes.stream().map(code -> TsfModuleType.fromCode(code).getFolderName() + "/").collect(java.util.stream.Collectors.toSet());
        for (String name : foundEntries) assertTrue(name.equals("tsf-package-list.txt") || expectedFolders.stream().anyMatch(name::startsWith), name);

        // 验证清单文件存在
        assertTrue(foundEntries.stream().anyMatch(n -> n.contains("tsf-package-list.txt")),
                "tsf-package-list.txt should exist in ZIP");

        System.out.println("=== Verified ZIP entries ===");
        for (String e : foundEntries) {
            System.out.println("  " + e);
        }
    }

    /**
     * 简单的 Base64 编码辅助方法
     */
    private String base64Encode(String text) {
        return java.util.Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }
}
