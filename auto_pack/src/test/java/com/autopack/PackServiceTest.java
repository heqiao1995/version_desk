package com.autopack;

import com.autopack.dto.PackRequest;
import com.autopack.service.*;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class PackServiceTest {
    private final PackService service = new PackService(new SqlTypeClassifier(), new InstallScriptGenerator());
    @TempDir Path temp;

    private PackRequest request() {
        return PackRequest.builder().version("T-BPS_V02.0D_SP01").batchNo("BATCH_20261116").moduleType("02.0D").build();
    }

    @Test
    void validatesActualSqlZipLayoutContentsOrderAndScriptPermissions() throws Exception {
        PackRequest request = request();
        PackRequest.SqlFile dml = PackRequest.SqlFile.builder().name("2_update.sql")
                .content("UPDATE t SET x = :ftp_port;").targetSubDir("../../wrong/").build();
        PackRequest.SqlFile ddl = PackRequest.SqlFile.builder().name("1_create.sql")
                .content("CREATE TABLE t(id int);\r\n").build();
        request.setSqlFiles(Arrays.asList(dml, ddl));
        request.setCustomScripts(Collections.singletonList(PackRequest.CustomScript.builder()
                .name("pre_install.sh").content("#!/bin/bash\r\necho ready\r\n").build()));
        byte[] zip = service.executePack(request);
        Map<String, byte[]> outerEntries = ZipTestUtils.entries(zip);
        String innerName = "exe/script/version_sql_BATCH_20261116.zip";
        assertEquals(Collections.singleton(innerName), outerEntries.keySet());
        byte[] innerZip = outerEntries.get(innerName);
        Map<String, byte[]> entries = ZipTestUtils.entries(innerZip);
        String root = "sqls/";
        assertEquals(4, entries.size());
        assertArrayEquals(ddl.getContent().getBytes(StandardCharsets.UTF_8), entries.get(root + "02_sql_ddl/1_create.sql"));
        assertArrayEquals(dml.getContent().getBytes(StandardCharsets.UTF_8), entries.get(root + "03_sql_dml/2_update.sql"));
        String install = new String(entries.get(root + "install.sh"), StandardCharsets.UTF_8);
        assertTrue(install.indexOf("2_update.sql") < install.indexOf("1_create.sql"));
        assertTrue(install.contains("-v ftp_port=${ftp_port}"));
        assertFalse(install.contains("pre_install.sh"));
        assertEquals("#!/bin/bash\necho ready\n", new String(entries.get(root + "pre_install.sh"), StandardCharsets.UTF_8));
        Path file = temp.resolve("release.zip");
        Files.write(file, zip);
        try (ZipFile archive = new ZipFile(file.toFile())) {
            assertFalse(archive.getEntry(innerName).isDirectory());
            assertEquals(0644, archive.getEntry(innerName).getUnixMode() & 0777);
        }
        Path innerFile = temp.resolve("inner.zip");
        Files.write(innerFile, innerZip);
        try (ZipFile archive = new ZipFile(innerFile.toFile())) {
            assertEquals(0755, archive.getEntry(root + "install.sh").getUnixMode() & 0777);
            assertEquals(0755, archive.getEntry(root + "pre_install.sh").getUnixMode() & 0777);
            assertEquals(0644, archive.getEntry(root + "02_sql_ddl/1_create.sql").getUnixMode() & 0777);
        }
    }

    @Test
    void allProductsGenerateARealInnerZipEvenWithoutSqlFiles() throws Exception {
        for (String code : Arrays.asList("02.0D", "02.0H", "02.1D", "02.1H")) {
            PackRequest request = request();
            request.setModuleType(code);
            request.setVersion("T-BPS_V" + code + "_B30.1");
            Map<String, byte[]> outer = ZipTestUtils.entries(service.executePack(request));
            assertEquals(Collections.singleton("exe/script/version_sql_BATCH_20261116.zip"), outer.keySet());
            Map<String, byte[]> inner = ZipTestUtils.entries(outer.values().iterator().next());
            assertEquals(Collections.singleton("sqls/install.sh"), inner.keySet());
            assertTrue(new String(inner.get("sqls/install.sh"), StandardCharsets.UTF_8).startsWith("#!/bin/bash\n"));
        }
    }

    @Test
    void rejectsTraversalNullFilesMissingContentAndDuplicateNames() {
        for (String name : Arrays.asList("../bad.sql", "x/y.sql", "x\\y.sql", "bad\n.sql", "..")) {
            PackRequest request = request();
            request.setSqlFiles(Collections.singletonList(PackRequest.SqlFile.builder().name(name).content("SELECT 1").build()));
            assertThrows(IllegalArgumentException.class, () -> service.executePack(request), name);
        }
        PackRequest request = request();
        request.setSqlFiles(Collections.singletonList(null));
        assertThrows(IllegalArgumentException.class, () -> service.executePack(request));
        request.setSqlFiles(Collections.singletonList(PackRequest.SqlFile.builder().name("a.sql").build()));
        assertThrows(IllegalArgumentException.class, () -> service.executePack(request));
        PackRequest.SqlFile file = PackRequest.SqlFile.builder().name("a.sql").content("SELECT 1").build();
        request.setSqlFiles(Arrays.asList(file, file));
        assertThrows(IllegalArgumentException.class, () -> service.executePack(request));
    }

    @Test
    void rejectsNamesThatDifferOnlyByCaseLikeTheReleasePath() {
        PackRequest request = request();
        request.setSqlFiles(Arrays.asList(PackRequest.SqlFile.builder().name("a.sql").content("SELECT 1").build(),
                PackRequest.SqlFile.builder().name("A.SQL").content("SELECT 2").build()));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.executePack(request)).getMessage().contains("忽略大小写"));
        PackRequest scripts = request();
        scripts.setCustomScripts(Collections.singletonList(PackRequest.CustomScript.builder().name("INSTALL.SH").content("echo").build()));
        assertThrows(IllegalArgumentException.class, () -> service.executePack(scripts));
        scripts.setCustomScripts(Arrays.asList(PackRequest.CustomScript.builder().name("a.sh").content("echo").build(),
                PackRequest.CustomScript.builder().name("A.sh").content("echo").build()));
        assertThrows(IllegalArgumentException.class, () -> service.executePack(scripts));
    }

    @Test
    void rejectsCustomInstallOverrideAndInvalidBatch() {
        PackRequest request = request();
        request.setCustomScripts(Collections.singletonList(PackRequest.CustomScript.builder()
                .name("install.sh").content("override").build()));
        assertThrows(IllegalArgumentException.class, () -> service.executePack(request));
        request.setCustomScripts(null);
        request.setBatchNo("../escape");
        assertThrows(IllegalArgumentException.class, () -> service.executePack(request));
    }
}
