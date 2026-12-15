package com.autopack;

import com.autopack.enums.TsfModuleType;
import com.autopack.enums.ModuleType;
import com.autopack.util.XlsxWorkbook;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class ReleaseApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @Test
    void textModuleDatabaseNamesStayInInstallButAreLeftOutOfBothParameterWorkbooks() throws Exception {
        for(String[] module:new String[][]{{"02.0D","DFILE","TBPSD_BATCH_GAUSS_"},{"02.0H","OFILE","TBPSH_BATCH_GAUSS_"}}) {
            String version="T-BPS_V"+module[0]+"_PTF30.1",prefix=module[2];
            Set<String> database=new LinkedHashSet<>();
            StringBuilder references=new StringBuilder();
            for(String suffix:Arrays.asList("HOST","PORT","SID","USER","PASSWORD")) {
                database.add(prefix+suffix);references.append("${").append(prefix).append(suffix).append("} ");
            }
            byte[] input=ExecutionArchiveReaderTest.zip("a.sql","SELECT :record_id, :"+prefix+"PASSWORD;",
                    "pre_install.sh","echo "+references,"uninstall.sh","echo "+references);
            Map<String,byte[]> release=ZipTestUtils.entries(mvc.perform(multipart("/api/release/pack").file(ExecutionArchiveReaderTest.upload(input))
                    .param("version",version).param("batchNo","2612全量").param("environment","T3"))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
            String root="";
            assertFalse(release.keySet().stream().anyMatch(name->name.endsWith(".json")));
            String install=new String(ZipTestUtils.entries(release.get(root+"exe/script/version_sql_2612全量.zip")).get("sqls/install.sh"),StandardCharsets.UTF_8);
            assertTrue(install.contains("-W `echo ${"+prefix+"PASSWORD} | openssl enc -a -d`"));
            assertFalse(install.contains("${"+prefix+"PASS}"));
            assertFalse(install.contains("-v "+prefix+"PASSWORD="));
            XlsxWorkbook customer=new XlsxWorkbook(release.get(root+"reldoc/环境参数_T-BPS_"+module[1]+"_T3_红字客户化.xlsx"));
            // The five database parameters are maintained in the deployment platform: no customer value and no reference.
            Set<String> customerKeys=new LinkedHashSet<>();
            for(XlsxWorkbook.Row row:customer.rows(customer.sheetNames().get(1),7)) customerKeys.add(row.get(2));
            assertTrue(customerKeys.contains("record_id"),customerKeys.toString());
            assertFalse(customerKeys.stream().anyMatch(key->key.startsWith(prefix)),customerKeys.toString());
            String serverPath=release.keySet().stream().filter(name->name.contains("reldoc/脚本服务器分组__")).findFirst().get();
            XlsxWorkbook server=new XlsxWorkbook(release.get(serverPath));
            for(String role:Arrays.asList("指令服务器","备份服务器")) {
                Set<String> actual=new LinkedHashSet<>();
                for(XlsxWorkbook.Row row:server.rows("引用环境变量",4)) if(row.get(2).endsWith("_"+role)&&row.get(3).startsWith(prefix)) actual.add(row.get(3));
                assertEquals(Collections.emptySet(),actual,role);
            }
        }
    }

    @Test
    void gbkNamedZipFromChineseWindowsToolsKeepsChineseFileNames() throws Exception {
        byte[] input = ExecutionArchiveReaderTest.gbkZip("交付/建表.sql", "CREATE TABLE demo(id int);", "交付/数据.sql", "UPDATE demo SET id=1 WHERE id=2;");
        Map<String, byte[]> entries = ZipTestUtils.prepare(mvc,mapper,multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(input))
                .param("version", "T-BPS_V02.0D_B30").param("batchNo", "2612全量").param("environment", "T3"));
        Map<String, byte[]> sql = ZipTestUtils.entries(entries.get("exe/script/version_sql_2612全量.zip"));
        assertTrue(sql.containsKey("sqls/02_sql_ddl/建表.sql"), sql.keySet().toString());
        assertTrue(sql.containsKey("sqls/03_sql_dml/数据.sql"), sql.keySet().toString());
        assertFalse(sql.keySet().stream().anyMatch(name -> name.indexOf('\uFFFD') >= 0));
        assertTrue(new String(sql.get("sqls/install.sh"), StandardCharsets.UTF_8).contains("建表.sql"));
    }

    @Test
    void gatewayDatabaseParametersAreStillReferencedAndCollected() throws Exception {
        byte[] input=ExecutionArchiveReaderTest.zip("a.sql","SELECT :record_id;","pre_install.sh","echo ${gd_dbhost} ${gd_db_passwd}");
        Map<String,byte[]> release=ZipTestUtils.prepare(mvc,mapper,multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(input))
                .param("version","T-BPS_V02.1D_B30").param("batchNo","2612").param("environment","T3"));
        assertTrue(ZipTestUtils.metadata(release).get("customerParameters").toString().contains("gd_db_passwd"));
        XlsxWorkbook server=new XlsxWorkbook(release.entrySet().stream().filter(e->e.getKey().contains("reldoc/脚本服务器分组__")).findFirst().get().getValue());
        assertTrue(server.rows("引用环境变量",4).stream().anyMatch(row->row.get(2).endsWith("_备份服务器")&&row.get(3).equals("gd_dbhost")));
    }

    @Test
    void workbookUsesDeliveredShellsInsteadOfReplacedInputInstall() throws Exception {
        byte[] input = ExecutionArchiveReaderTest.zip("params.sql", "UPDATE demo SET a=:ftp_password, id=:record_id;",
                "pre_install.sh", "local_path=/tmp\necho ${ftp_host} ${local_path}\n# ${comment_only}\n",
                "install.sh", "echo ${obsolete_input_param}\n");
        Map<String, byte[]> entries = ZipTestUtils.prepare(mvc,mapper,multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(input))
                .param("version", "T-BPS_V02.0D_B30").param("batchNo", "2611").param("environment", "T3"));
        JsonNode manifest = ZipTestUtils.metadata(entries);
        String params = manifest.get("customerParameters").toString();
        assertFalse(params.contains("TBPSD_BATCH_GAUSS_"));
        assertTrue(params.contains("ftp_password"));
        assertTrue(params.contains("record_id"));
        assertTrue(params.contains("ftp_host"));
        assertFalse(params.contains("local_path"));
        assertFalse(params.contains("comment_only"));
        assertFalse(params.contains("obsolete_input_param"));
        String sheet = ParameterWorkbookTest.xml(ZipTestUtils.entries(entries.get(
                "reldoc/环境参数_T-BPS_DFILE_T3_红字客户化.xlsx"))
                .get("xl/worksheets/sheet2.xml")).getDocumentElement().getTextContent();
        assertTrue(sheet.contains("ftp_password"));
        assertFalse(sheet.contains("obsolete_input_param"));
    }

    @Test
    void servesFrontendAndOnlyItsPublicAssets() throws Exception {
        mvc.perform(get("/index.html")).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/app.js")));
        mvc.perform(get("/app.js")).andExpect(status().isOk());
        mvc.perform(get("/app-core.js")).andExpect(status().isOk());
        mvc.perform(get("/workspace-view.js")).andExpect(status().isOk());
        mvc.perform(get("/vendor/vue-2.6.14.esm.js")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("2.6.14")));
        mvc.perform(get("/styles.css")).andExpect(status().isOk());
        mvc.perform(get("/package.json")).andExpect(status().isNotFound());
        mvc.perform(get("/babel.config.js")).andExpect(status().isNotFound());
        mvc.perform(get("/scripts/sync-vue.cjs")).andExpect(status().isNotFound());
    }

    @Test
    void allFourModulesDeliverClassifiedSqlScriptsTsfAndParameterWorkbook() throws Exception {
        for (ModuleType module : ModuleType.values()) {
            String version = "T-BPS_V" + module.getCode() + "_B30.1";
            List<String> sources = new ArrayList<>(Arrays.asList("wrapper/002_insert.sql", "INSERT INTO demo VALUES (:record_id);",
                    "wrapper/001_create.sql", "CREATE TABLE demo(id int);",
                    "wrapper/pre_install.sh", "#!/bin/bash\r\necho before\r\n",
                    "wrapper/install.sh", "echo OLD-INSTALL-MUST-NOT-BE-DELIVERED"));
            List<String> expectedComponents = new ArrayList<>();
            Set<String> artifacts = new HashSet<>();
            for (TsfModuleType component : TsfModuleType.values()) {
                if (!module.getEnglishName().equals(component.getRootDirSuffix())) continue;
                expectedComponents.add(component.getCode());
                if (artifacts.add(component.getArtifactName())) {
                    sources.add("wrapper/lib/" + component.getArtifactName());
                    sources.add("binary-source-" + component.getArtifactName());
                }
            }
            byte[] upload = ExecutionArchiveReaderTest.zip(sources.toArray(new String[0]));
            Map<String, byte[]> outer = ZipTestUtils.prepare(mvc,mapper,multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(upload))
                    .param("version", version).param("batchNo", "26年12月独立").param("environment", "T3"));
            assertFalse(outer.keySet().stream().anyMatch(name->name.toLowerCase(Locale.ROOT).endsWith(".json")));
            assertEquals(new HashSet<>(Arrays.asList("exe","reldoc")),ZipTestUtils.roots(outer));
            String root = "";
            assertTrue(outer.containsKey(root + "exe/"));
            assertTrue(outer.containsKey(root + "reldoc/"));
            assertFalse(outer.containsKey(root + "redoc/"));
            String workbookName = "环境参数_T-BPS_" + module.getEnglishName() + "_T3_红字客户化.xlsx";
            assertTrue(outer.containsKey(root + "reldoc/" + workbookName));
            org.w3c.dom.Document parameterSheet = ParameterWorkbookTest.xml(ZipTestUtils.entries(outer.get(root + "reldoc/" + workbookName))
                    .get("xl/worksheets/sheet2.xml"));
            assertTrue(parameterSheet.getDocumentElement().getTextContent().contains("record_id"));
            Map<String, byte[]> sql = ZipTestUtils.entries(outer.get(root + "exe/script/version_sql_26_12.zip"));
            assertFalse(sql.keySet().stream().anyMatch(name->name.toLowerCase(Locale.ROOT).endsWith(".json")));
            assertEquals(Collections.singleton("sqls"),ZipTestUtils.roots(sql));
            assertTrue(sql.containsKey("sqls/02_sql_ddl/001_create.sql"));
            assertTrue(sql.containsKey("sqls/03_sql_dml/002_insert.sql"));
            assertEquals("#!/bin/bash\necho before\n", new String(sql.get("sqls/pre_install.sh"), StandardCharsets.UTF_8));
            String install = new String(sql.get("sqls/install.sh"), StandardCharsets.UTF_8);
            assertFalse(install.contains("OLD-INSTALL"));
            assertFalse(install.contains("pre_install.sh"));
            assertTrue(install.contains("-v record_id=${record_id}"));
            assertTrue(install.indexOf("002_insert.sql") < install.indexOf("001_create.sql"));
            Map<String, byte[]> tsf = ZipTestUtils.entries(ZipTestUtils.tsfArchive(outer));
            assertFalse(outer.keySet().stream().anyMatch(name->name.startsWith("exe/tsf/")));
            assertFalse(tsf.keySet().stream().anyMatch(name->name.toLowerCase(Locale.ROOT).endsWith(".json")));
            Set<String> tsfRoots=new HashSet<>(Collections.singleton("tsf-package-list.txt"));
            for(TsfModuleType component:TsfModuleType.values())if(expectedComponents.contains(component.getCode()))tsfRoots.add(component.getFolderName());
            assertEquals(tsfRoots,ZipTestUtils.roots(tsf));
            assertEquals(expectedComponents.size() + 1, tsf.size());
            for (TsfModuleType component : TsfModuleType.values()) {
                if (!expectedComponents.contains(component.getCode())) continue;
                String entry = component.getFolderName() + "/" + component.getArtifactName();
                assertArrayEquals(("binary-source-" + component.getArtifactName()).getBytes(StandardCharsets.UTF_8), tsf.get(entry));
            }
            JsonNode manifest = ZipTestUtils.metadata(outer);
            assertEquals("26年12月独立", manifest.get("batchNo").asText());
            assertEquals("T3", manifest.get("environment").asText());
            assertEquals(mapper.valueToTree(expectedComponents), manifest.get("tsfModules"));
            String tsfPath = manifest.get("tsfArchive").asText();
            assertTrue(tsfPath.matches("exe/[0-9]{14}_T-BPS_" + module.getEnglishName() + "_tsf\\.zip"));
            assertTrue(outer.containsKey(tsfPath));
            assertEquals("wrapper/install.sh", manifest.get("replacedInstallScripts").get(0).asText());
        }
    }

    @Test
    void supportsSqlOnlyAllEnvironmentsAndSanitizesBatchOnlyInFilename() throws Exception {
        for (String environment : Arrays.asList("T1", "T2", "T3", "T4", "T5")) {
            String version = "T-BPS_V02.0D_SP01";
            Map<String, byte[]> entries = ZipTestUtils.prepare(mvc,mapper,multipart("/api/release/prepare")
                    .file(ExecutionArchiveReaderTest.upload(ExecutionArchiveReaderTest.zip("a.sql", "SELECT 1;")))
                    .param("version", version).param("batchNo", "26/12:独立").param("environment", environment));
            assertTrue(entries.containsKey("exe/script/version_sql_26_12_独立.zip"));
            assertFalse(entries.keySet().stream().anyMatch(path -> path.startsWith("exe/tsf/") || path.endsWith("_tsf.zip")));
            assertEquals("26/12:独立", ZipTestUtils.metadata(entries).get("batchNo").asText());
        }
    }

    @Test
    void rejectsUnknownAndWrongModuleArtifactsInsteadOfDroppingFiles() throws Exception {
        for (String name : Arrays.asList("other.jar", "notes.txt", "t20382-filego-bootstrap-1.0.0.jar")) {
            mvc.perform(multipart("/api/release/pack")
                    .file(ExecutionArchiveReaderTest.upload(ExecutionArchiveReaderTest.zip(name, "bytes")))
                    .param("version", "T-BPS_V02.0D_B30").param("batchNo", "2611").param("environment", "T1"))
                    .andExpect(status().isBadRequest()).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString(name)));
        }
    }

    @Test
    void acceptsNoEnvironmentAndLeavesGeneratedWorkbookCellsBlank() throws Exception {
        String version = "T-BPS_V02.0D_B30";
        byte[] input = ExecutionArchiveReaderTest.zip("a.sql", "SELECT :record_id;");
        Map<String, byte[]> release = ZipTestUtils.prepare(mvc, mapper, multipart("/api/release/prepare")
                .file(ExecutionArchiveReaderTest.upload(input)).param("version", version).param("batchNo", "2611"));
        JsonNode packaging = ZipTestUtils.metadata(release);
        assertEquals("", packaging.get("environment").asText());
        assertEquals("reldoc/环境参数_T-BPS_DFILE_红字客户化.xlsx", packaging.get("parameterWorkbook").asText());
        XlsxWorkbook customer = new XlsxWorkbook(release.get(packaging.get("parameterWorkbook").asText()));
        List<XlsxWorkbook.Row> parameterRows = customer.rows(customer.sheetNames().get(1), 7);
        XlsxWorkbook.Row parameter = parameterRows.stream().filter(row -> row.get(2).equals("record_id")).findFirst().get();
        assertEquals("", parameter.get(1));
        XlsxWorkbook groups = new XlsxWorkbook(release.get(packaging.get("serverGroupWorkbook").asText()));
        for (String sheet : Arrays.asList("服务器分组", "引用服务器IP", "引用环境变量")) {
            List<XlsxWorkbook.Row> rows = groups.rows(sheet, 10);
            assertTrue(rows.size() > 1);
            assertTrue(rows.subList(1, rows.size()).stream().allMatch(row -> row.get(1).isEmpty()), sheet);
        }
        mvc.perform(multipart("/api/release/deployflow/validate").file(ExecutionArchiveReaderTest.upload(input))
                .param("version", version).param("batchNo", "2611").param("environment", "")).andExpect(status().isOk());
        mvc.perform(multipart("/api/release/pack").file(ExecutionArchiveReaderTest.upload(input))
                .param("version", version).param("batchNo", "2611")).andExpect(status().isOk());
    }

    @Test
    void validatesRequiredInputEnvironmentVersionBatchAndMissingArchive() throws Exception {
        for (String[] fields : Arrays.asList(new String[]{"V1", "2611", "T1"},
                new String[]{"T-BPS_V02.0D_B30", "", "T1"},
                new String[]{"T-BPS_V02.0D_B30", "26\n11", "T1"},
                new String[]{"T-BPS_V02.0D_B30", "2611", "T6"})) {
            mvc.perform(multipart("/api/release/pack")
                    .file(ExecutionArchiveReaderTest.upload(ExecutionArchiveReaderTest.zip("a.sql", "SELECT 1")))
                    .param("version", fields[0]).param("batchNo", fields[1]).param("environment", fields[2]))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isString());
        }
        mvc.perform(multipart("/api/release/pack").param("version", "T-BPS_V02.0D_B30")
                .param("batchNo", "2611").param("environment", "T1"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isString());
        mvc.perform(multipart("/api/release/pack").file(ExecutionArchiveReaderTest.upload(new byte[]{1, 2})))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isString());
    }

    @Test
    void rejectsInvalidUtf8AndInputContainingOnlyAnObsoleteInstallScript() throws Exception {
        for (byte[] content : Arrays.asList(ExecutionArchiveReaderTest.zip("install.sh", "echo old"), new byte[]{1, 2, 3})) {
            mvc.perform(multipart("/api/release/pack").file(ExecutionArchiveReaderTest.upload(content))
                    .param("version", "T-BPS_V02.0D_B30").param("batchNo", "2611").param("environment", "T1"))
                    .andExpect(status().isBadRequest());
        }
        ByteArrayOutputStreamForTest.assertInvalidUtf8(mvc);
    }

    private static class ByteArrayOutputStreamForTest {
        static void assertInvalidUtf8(MockMvc mvc) throws Exception {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(bytes)) {
                zip.putNextEntry(new java.util.zip.ZipEntry("a.sql"));
                zip.write(new byte[]{(byte) 0xff, (byte) 0xfe});
                zip.closeEntry();
            }
            mvc.perform(multipart("/api/release/pack").file(ExecutionArchiveReaderTest.upload(bytes.toByteArray()))
                    .param("version", "T-BPS_V02.0D_B30").param("batchNo", "2611").param("environment", "T1"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("UTF-8")));
        }
    }
}
