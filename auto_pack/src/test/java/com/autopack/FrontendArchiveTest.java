package com.autopack;

import com.autopack.service.FrontendScripts;
import com.autopack.util.XlsxWorkbook;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * The front-end build dist.zip goes unchanged into the SQL archive at static/dist.zip, for DFILE and OFILE only,
 * with generated static_install.sh / static_uninstall.sh at the archive root, static server groups and deploy jobs.
 */
@SpringBootTest
@AutoConfigureMockMvc
class FrontendArchiveTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    /** The approved scripts for batch 2701; only the batch changes between releases. */
    private static final String INSTALL_2701 = "#!/bin/bash\n\n#备份存量的dist包\n\n"
            + "mkdir -p -m 775 /appuser/install_backup/2701_backup\n"
            + "if [ ! -f /appuser/install_backup/2701_backup/dist.zip_2701_backup ]\n"
            + "then\n"
            + "    cp /appuser/web-front/bps/dist.zip /appuser/install_backup/2701_backup/dist.zip_2701_backup\n"
            + "    echo \"备份存量静态包完成，文件名：/appuser/install_backup/2701_backup/dist.zip_2701_backup\"\n"
            + "else\n"
            + "    echo \"已备份无需重新备份\"\n"
            + "fi\n\n"
            + "echo \"开始安装版本dist包\"\n"
            + "cp -r static/dist.zip /appuser/web-front/bps/\n"
            + "cd /appuser/web-front/bps/ && unzip -o -q dist.zip\n"
            + "chmod 775 -R /appuser/web-front/bps/\n"
            + "echo \"安装版本dist包完成\"\n";
    private static final String UNINSTALL_2701 = "#!/bin/bash\n\n#备份存量的dist包\n\n"
            + "cp -r /appuser/install_backup/2701_backup/dist.zip_2701_backup /appuser/web-front/bps/dist.zip\n"
            + "echo \"恢复备份包完成\"\n\n\n"
            + "echo \"开始解压dist包\"\n"
            + "cd /appuser/web-front/bps/ && unzip -o -q dist.zip\n"
            + "chmod 775 -R /appuser/web-front/bps/\n"
            + "echo \"恢复dist包完成\"\n";

    private static MockMultipartFile dist(byte[] bytes) {
        return new MockMultipartFile("supplements", "dist.zip", "application/zip", bytes);
    }

    private static Map<String,byte[]> sqlArchive(Map<String,byte[]> release, String batch) throws Exception {
        byte[] sql = release.get("exe/script/version_sql_" + batch + ".zip");
        assertNotNull(sql, "SQL archive missing: " + release.keySet());
        return ZipTestUtils.entries(sql);
    }

    private Map<String,byte[]> pack(String version, String batch, MockMultipartFile... parts) throws Exception {
        MockMultipartHttpServletRequestBuilder request = multipart("/api/release/prepare");
        for (MockMultipartFile part : parts) request.file(part);
        return ZipTestUtils.prepare(mvc, mapper, request.param("version", version).param("batchNo", batch));
    }

    private static MockMultipartFile sqlCode() throws Exception {
        return ExecutionArchiveReaderTest.upload(ExecutionArchiveReaderTest.zip("a.sql", "SELECT 1;"));
    }

    private static XlsxWorkbook flow(Map<String,byte[]> release) {
        return new XlsxWorkbook(release.entrySet().stream().filter(e -> e.getKey().startsWith("exe/deployflow/") && e.getKey().endsWith(".xlsx"))
                .findFirst().get().getValue());
    }

    @Test
    void uploadedDistZipIsStoredUnchangedBesideSqlsWithoutBeingExpanded() throws Exception {
        byte[] frontend = ExecutionArchiveReaderTest.zip("index.html", "<html></html>", "js/app.js", "x=1");
        Map<String,byte[]> release = pack("T-BPS_V02.0D_B30", "2612", sqlCode(), dist(frontend));
        Map<String,byte[]> sql = sqlArchive(release, "2612");
        assertArrayEquals(frontend, sql.get("static/dist.zip"));
        assertTrue(sql.containsKey("sqls/install.sh"));
        assertFalse(sql.keySet().stream().anyMatch(name -> name.endsWith("index.html")));
        assertFalse(new String(sql.get("sqls/install.sh"), StandardCharsets.UTF_8).contains("dist.zip"));
        assertEquals("static/dist.zip", ZipTestUtils.metadata(release).get("frontendArchive").asText());
    }

    @Test
    void frontendAloneStillProducesTheSqlArchiveForOfile() throws Exception {
        byte[] frontend = ExecutionArchiveReaderTest.zip("index.html", "<html></html>");
        Map<String,byte[]> sql = sqlArchive(pack("T-BPS_V02.0H_B30", "2612", dist(frontend)), "2612");
        assertArrayEquals(frontend, sql.get("static/dist.zip"));
        assertTrue(sql.containsKey("sqls/install.sh"));
        assertTrue(sql.containsKey("static_install.sh"));
    }

    @Test
    void distZipInsideTheMainArchiveIsTreatedTheSameWay() throws Exception {
        Map<String,byte[]> release = pack("T-BPS_V02.0D_B30", "2612",
                ExecutionArchiveReaderTest.upload(ExecutionArchiveReaderTest.zip("a.sql", "SELECT 1;", "web/dist.zip", "frontend-bytes")));
        assertEquals("frontend-bytes", new String(sqlArchive(release, "2612").get("static/dist.zip"), StandardCharsets.UTF_8));
    }

    @Test
    void gatewayModulesRejectDistZip() throws Exception {
        for (String version : new String[]{"T-BPS_V02.1D_B30", "T-BPS_V02.1H_B30"}) {
            mvc.perform(multipart("/api/release/prepare").file(sqlCode())
                    .file(dist(ExecutionArchiveReaderTest.zip("index.html", "x")))
                    .param("version", version).param("batchNo", "2612"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("dist.zip")));
        }
    }

    @Test
    void installAndUninstallScriptsSitAtTheSqlArchiveRootAndOnlyTheBatchChanges() throws Exception {
        Map<String,byte[]> sql = sqlArchive(pack("T-BPS_V02.0D_B30", "2701", dist(ExecutionArchiveReaderTest.zip("index.html", "x"))), "2701");
        assertEquals(INSTALL_2701, new String(sql.get("static_install.sh"), StandardCharsets.UTF_8));
        assertEquals(UNINSTALL_2701, new String(sql.get("static_uninstall.sh"), StandardCharsets.UTF_8));
        assertEquals(INSTALL_2701.replace("2701", "2812"), FrontendScripts.install("2812"));
        assertEquals(UNINSTALL_2701.replace("2701", "2812"), FrontendScripts.uninstall("2812"));
        assertFalse(sql.containsKey("sqls/static_install.sh"));
    }

    @Test
    void batchUsesTheSqlArchiveSuffixAndUnusualCharactersAreQuoted() throws Exception {
        Map<String,byte[]> sql = sqlArchive(pack("T-BPS_V02.0D_B30", "26年12月独立批次", dist(ExecutionArchiveReaderTest.zip("index.html", "x"))), "26_12");
        assertTrue(new String(sql.get("static_install.sh"), StandardCharsets.UTF_8).contains("mkdir -p -m 775 /appuser/install_backup/26_12_backup\n"));
        assertTrue(FrontendScripts.install("2699批次").contains("-f /appuser/install_backup/2699批次_backup/dist.zip_2699批次_backup ]"));
        String odd = FrontendScripts.install("27 01$(x)");
        assertTrue(odd.contains("mkdir -p -m 775 '/appuser/install_backup/27 01$(x)_backup'\n"), odd);
        assertTrue(odd.contains("echo '备份存量静态包完成，文件名：/appuser/install_backup/27 01$(x)_backup/dist.zip_27 01$(x)_backup'"), odd);
        assertTrue(FrontendScripts.uninstall("a'b").contains("cp -r '/appuser/install_backup/a'\\''b_backup/dist.zip_a'\\''b_backup' /appuser/web-front/bps/dist.zip"));
    }

    @Test
    void staticServerGroupsAndDeployJobsRunTheScriptsBeforeForwardSql() throws Exception {
        String[][] modules = {{"02.0D", "D-FILE", "正向SQL部署"}, {"02.0H", "O-FILE", "正向SQL安装"}};
        for (String[] module : modules) {
            Map<String,byte[]> release = pack("T-BPS_V" + module[0] + "_B30", "2701", sqlCode(), dist(ExecutionArchiveReaderTest.zip("index.html", "x")));
            String prefix = "T-BPS_" + module[1] + "_";
            XlsxWorkbook groups = new XlsxWorkbook(release.entrySet().stream().filter(e -> e.getKey().contains("reldoc/脚本服务器分组__")).findFirst().get().getValue());
            List<XlsxWorkbook.Row> staticRows = groups.rows("服务器分组", 10).stream().filter(row -> row.get(2).contains("静态服务器")).collect(Collectors.toList());
            assertEquals(Arrays.asList(prefix + "FJ静态服务器1", prefix + "FJ静态服务器2", prefix + "FK静态服务器1", prefix + "FK静态服务器2"),
                    staticRows.stream().map(row -> row.get(2)).collect(Collectors.toList()));
            for (XlsxWorkbook.Row row : staticRows) {
                assertEquals("sh static_install.sh", row.get(6));
                assertEquals("sh static_uninstall.sh", row.get(7));
            }
            assertTrue(groups.rows("引用服务器IP", 4).stream().anyMatch(row -> row.get(2).equals(prefix + "FK静态服务器2")));

            XlsxWorkbook book = flow(release);
            List<String> stages = book.rows("阶段划分", 2).stream().filter(row -> row.number > 1).map(row -> row.get(1)).collect(Collectors.toList());
            assertEquals(stages.indexOf(module[2]) - 1, stages.indexOf("静态资源部署"), stages.toString());
            assertTrue(book.rows("阶段划分", 2).stream().anyMatch(row -> row.get(0).equals("版本部署") && row.get(1).equals("静态资源部署")));
            List<String> jobs = book.rows("作业列表", 3).stream().filter(row -> row.get(0).equals("静态资源部署"))
                    .map(row -> row.get(1) + "/" + row.get(2)).collect(Collectors.toList());
            assertEquals(Arrays.asList("脚本/机房1节点1静态资源部署", "脚本/机房1节点2静态资源部署", "脚本/机房2节点1静态资源部署", "脚本/机房2节点2静态资源部署"), jobs);
            Map<String,String> mapping = new LinkedHashMap<>();
            for (XlsxWorkbook.Row row : book.rows("附属信息-脚本", 3)) if (row.get(0).contains("静态资源部署")) {
                mapping.put(row.get(0), row.get(1));
                assertEquals("version_sql", row.get(2));
            }
            assertEquals(prefix + "FJ静态服务器1", mapping.get("机房1节点1静态资源部署"));
            assertEquals(prefix + "FJ静态服务器2", mapping.get("机房1节点2静态资源部署"));
            assertEquals(prefix + "FK静态服务器1", mapping.get("机房2节点1静态资源部署"));
            assertEquals(prefix + "FK静态服务器2", mapping.get("机房2节点2静态资源部署"));
            assertEquals(0, ZipTestUtils.metadata(release).get("deployFlowValidation").get("errors").size(),
                    ZipTestUtils.metadata(release).get("deployFlowValidation").toString());
        }
    }

    @Test
    void withoutDistZipThereAreNoStaticScriptsGroupsOrStage() throws Exception {
        Map<String,byte[]> release = pack("T-BPS_V02.0D_B30", "2701", sqlCode());
        assertFalse(sqlArchive(release, "2701").keySet().stream().anyMatch(name -> name.startsWith("static")));
        assertFalse(flow(release).rows("阶段划分", 2).stream().anyMatch(row -> row.get(1).equals("静态资源部署")));
    }

    @Test
    void uploadedShellsCannotUseTheGeneratedScriptNames() throws Exception {
        for (String name : new String[]{"static_install.sh", "STATIC_UNINSTALL.sh"}) {
            mvc.perform(multipart("/api/release/prepare")
                    .file(ExecutionArchiveReaderTest.upload(ExecutionArchiveReaderTest.zip("a.sql", "SELECT 1;", name, "echo x")))
                    .param("version", "T-BPS_V02.0D_B30").param("batchNo", "2701"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString(name)));
        }
    }
}
