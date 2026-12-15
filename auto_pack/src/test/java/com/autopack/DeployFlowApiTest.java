package com.autopack;

import com.autopack.enums.*;
import com.autopack.service.DeployFlowTemplateService;
import com.autopack.util.XlsxWorkbook;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static com.autopack.service.DeployFlowTemplateService.*;

@SpringBootTest
@AutoConfigureMockMvc
class DeployFlowApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired DeployFlowTemplateService templates;

    private Map<String,byte[]> pack(String module, byte[] code, byte[] manual) throws Exception {
        org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder request=multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(code));
        request.param("version","T-BPS_V"+module+"_B30").param("batchNo","26/12独立").param("environment","T3");
        if(manual!=null) request.file(new MockMultipartFile("deployFlow","手工表.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",manual));
        return ZipTestUtils.prepare(mvc,mapper,request);
    }
    private String root(String module) { return ""; }
    private String flowName(String english) { return templates.fileName(english,"26_12独立"); }
    private XlsxWorkbook flow(Map<String,byte[]> zip,String module,String english) { return new XlsxWorkbook(zip.get(root(module)+"exe/deployflow/"+flowName(english))); }
    private JsonNode report(Map<String,byte[]> zip,String module) throws Exception { return ZipTestUtils.metadata(zip).get("deployFlowValidation"); }
    private XlsxWorkbook groups(Map<String,byte[]> zip) {
        return new XlsxWorkbook(zip.entrySet().stream().filter(entry->entry.getKey().contains("reldoc/脚本服务器分组__")).findFirst().get().getValue());
    }

    @Test void filtersPartialComponentsAndPreservesFixedSheetsAcrossFourModules() throws Exception {
        for(ModuleType module:ModuleType.values()) {
            TsfModuleType component=Arrays.stream(TsfModuleType.values()).filter(type->type.getRootDirSuffix().equals(module.getEnglishName()))
                    .filter(type->!type.getArtifactName().equals("T-BPS-DBSE.zip")).findFirst().get();
            byte[] code=ExecutionArchiveReaderTest.zip("stop.sql","UPDATE gateway_switch SET enabled=0;","deploy.sql","SELECT :record_id;",
                    "pre_install.sh",": ${sql_backup_dir}\n",component.getArtifactName(),"jar-bytes");
            Map<String,byte[]> zip=pack(module.getCode(),code,null);
            XlsxWorkbook book=flow(zip,module.getCode(),module.getEnglishName());
            for(String fixed:Arrays.asList("【填写说明】","附属信息-TSF启停","附属信息-TSF重启")) assertArrayEquals(templates.template(module.getEnglishName()).sheetBytes(fixed),book.sheetBytes(fixed));
            List<XlsxWorkbook.Row> jobs=book.rows(JOBS,3);
            long tsfCount=jobs.stream().filter(row->row.get(1).equals("TSF部署组")).count();
            assertEquals(module.getEnglishName().equals("OFILE")?4:2,tsfCount);
            assertFalse(jobs.stream().anyMatch(row->row.get(1).equals("批量")));
            Set<String> names=new HashSet<>();for(XlsxWorkbook.Row row:groups(zip).rows("服务器分组",10)) if(row.number>1) names.add(row.get(2));
            for(XlsxWorkbook.Row row:book.rows(SCRIPTS,3)) if(row.number>1) assertTrue(names.contains(row.get(1)),row.values.toString());
            assertTrue(report(zip,module.getCode()).get("packAllowed").asBoolean());
            assertEquals(0,report(zip,module.getCode()).get("errors").size());
            Map<String,byte[]> sql=ZipTestUtils.entries(zip.get(root(module.getCode())+"exe/script/version_sql_26_12独立.zip"));
            assertTrue(sql.keySet().stream().anyMatch(name->name.endsWith("/stop.sql")));
        }
    }

    @Test void sqlOnlyRemovesApplicationReleaseAndStandaloneLifecycleGroups() throws Exception {
        Map<String,byte[]> zip=pack("02.0D",ExecutionArchiveReaderTest.zip("a.sql","SELECT 1;"),null);
        XlsxWorkbook book=flow(zip,"02.0D","DFILE");
        assertFalse(book.rows(STAGES,2).stream().anyMatch(row->row.get(1).equals("应用发布")));
        assertFalse(book.rows(JOBS,3).stream().anyMatch(row->row.get(1).startsWith("TSF")));
        assertFalse(groups(zip).rows("服务器分组",10).stream().anyMatch(row->row.get(2).endsWith("_停服服务器")||row.get(2).endsWith("_启服服务器")));
        assertEquals(0,report(zip,"02.0D").get("errors").size());
        Set<String> stages=new HashSet<>(),used=new HashSet<>();
        for(XlsxWorkbook.Row row:book.rows(STAGES,2)) if(row.number>1) stages.add(row.get(1));
        for(XlsxWorkbook.Row row:book.rows(JOBS,3)) if(row.number>1) used.add(row.get(0));
        assertEquals(stages,used);
    }

    @Test void manualRuleAndContentIssuesNeverBlockPackingAndOriginalBytesAreDelivered() throws Exception {
        XlsxWorkbook manual=templates.template("DFILE");
        manual.replaceRows(STAGES,Collections.singletonList(Arrays.asList("自定义范围外阶段","部署")));
        manual.replaceRows(JOBS,Collections.singletonList(Arrays.asList("未定义阶段","自定义类型","任意名称")));
        manual.replaceRows(SCRIPTS,Collections.singletonList(Arrays.asList("孤立脚本","未定义服务器","wrong")));
        byte[] original=manual.bytes(), code=ExecutionArchiveReaderTest.zip("a.sql","SELECT 1;");
        String json=mvc.perform(multipart("/api/release/deployflow/validate").file(ExecutionArchiveReaderTest.upload(code))
                .file(new MockMultipartFile("deployFlow","手工表.xlsx","application/octet-stream",original))
                .param("version","T-BPS_V02.0D_B30").param("batchNo","26/12独立").param("environment","T3"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.packAllowed").value(true)).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(mapper.readTree(json).get("errors").size()>0);assertTrue(mapper.readTree(json).get("suggestions").size()>0);
        Map<String,byte[]> zip=pack("02.0D",code,original);
        assertArrayEquals(original,zip.get(root("02.0D")+"exe/deployflow/"+flowName("DFILE")));
        assertEquals("manual",report(zip,"02.0D").get("source").asText());
    }

    @Test void unreadableManualWorkbookIsReportedAndRetainedWithoutBlocking() throws Exception {
        byte[] original="damaged workbook".getBytes(StandardCharsets.UTF_8);
        Map<String,byte[]> zip=pack("02.0D",ExecutionArchiveReaderTest.zip("a.sql","SELECT 1;"),original);
        assertArrayEquals(original,zip.get(root("02.0D")+"exe/deployflow/"+flowName("DFILE")));
        assertEquals("WORKBOOK_UNREADABLE",report(zip,"02.0D").get("errors").get(0).get("code").asText());
    }

    @Test void directoryAndBatchShellsAddStagesAndMapDatabaseVariablesToActualConsumers() throws Exception {
        byte[] code=ExecutionArchiveReaderTest.zip("a.sql","SELECT :record_id;",
                "pre_install.sh",": ${TBPSH_BATCH_GAUSS_HOST} ${TBPSH_BATCH_GAUSS_PORT} ${TBPSH_BATCH_GAUSS_SID} ${TBPSH_BATCH_GAUSS_USER} ${TBPSH_BATCH_GAUSS_PASSWORD} ${sql_backup_dir}",
                "mkdir.sh","mkdir -p ${shared_dir}\n", "batch_install.sh",": ${ftp_password}","batch_uninstall.sh",": ${rollback_dir}");
        Map<String,byte[]> zip=pack("02.0H",code,null);
        XlsxWorkbook book=flow(zip,"02.0H","OFILE"), server=groups(zip);
        assertTrue(book.rows(STAGES,2).stream().anyMatch(row->row.get(1).equals("提前建立共享目录")&&row.get(0).equals("前置任务")));
        assertTrue(book.rows(STAGES,2).stream().anyMatch(row->row.get(1).equals("批量配置更新")&&row.get(0).equals("版本部署")));
        assertFalse(book.rows(STAGES,2).stream().anyMatch(row->row.get(1).equals("提前建立目录")||row.get(1).equals("批量脚本部署")));
        int backupRow=book.rows(STAGES,2).stream().filter(row->row.get(1).equals("安装前备份")).findFirst().get().number;
        int batchRow=book.rows(STAGES,2).stream().filter(row->row.get(1).equals("批量配置更新")).findFirst().get().number;
        int sqlRow=book.rows(STAGES,2).stream().filter(row->row.get(1).equals("正向SQL安装")).findFirst().get().number;
        assertTrue(backupRow<batchRow && batchRow<sqlRow,"Run backup before the added deployment phase");
        assertEquals(2,server.rows("服务器分组",10).stream().filter(row->row.get(2).contains("建目录服务器")).count());
        assertEquals(4,server.rows("服务器分组",10).stream().filter(row->row.get(6).equals("sh batch_install.sh")&&row.get(7).equals("sh batch_uninstall.sh")).count());
        assertTrue(server.rows("引用环境变量",4).stream().anyMatch(row->row.get(2).endsWith("_指令服务器")&&row.get(3).equals("record_id")));
        // OFILE batch jobs are named like the DFILE template.
        List<String> batchJobs=new ArrayList<>();
        for(XlsxWorkbook.Row row:book.rows(JOBS,3)) if(row.get(0).equals("批量配置更新")) batchJobs.add(row.get(2));
        assertEquals(Arrays.asList("机房1节点1参数更新","机房1节点2参数更新","机房2节点1参数更新","机房2节点2参数更新"),batchJobs);
        Map<String,String> batchMapping=new HashMap<>();
        for(XlsxWorkbook.Row row:book.rows(SCRIPTS,3)) if(row.get(0).endsWith("参数更新")) batchMapping.put(row.get(0),row.get(1));
        assertEquals("T-BPS_O-FILE_FJ批量服务器2",batchMapping.get("机房1节点2参数更新"));
        assertEquals("T-BPS_O-FILE_FK批量服务器1",batchMapping.get("机房2节点1参数更新"));
        List<String> directoryJobs=new ArrayList<>();
        for(XlsxWorkbook.Row row:book.rows(JOBS,3)) if(row.get(0).equals("提前建立共享目录")) directoryJobs.add(row.get(2));
        assertEquals(Arrays.asList("FJ机房建共享目录","FK机房建共享目录"),directoryJobs);
        assertTrue(book.rows(SCRIPTS,3).stream().anyMatch(row->row.get(0).equals("FK机房建共享目录")&&row.get(1).equals("T-BPS_O-FILE_FK建目录服务器")));
        assertEquals(0,server.rows("引用环境变量",4).stream().filter(row->row.get(3).startsWith("TBPSH_BATCH_GAUSS_")).count());
        assertTrue(server.rows("引用环境变量",4).stream().anyMatch(row->row.get(2).endsWith("_指令服务器")&&row.get(3).equals("sql_backup_dir")));
        assertEquals(0,report(zip,"02.0H").get("errors").size());
    }

    @Test void jarOnlyDoesNotCreateSqlDeploymentAndBatchArtifactCreatesBatchJob() throws Exception {
        Map<String,byte[]> jar=pack("02.0D",ExecutionArchiveReaderTest.zip("t20382-csptcn-bootstrap.jar","jar"),null);
        assertFalse(flow(jar,"02.0D","DFILE").rows(SCRIPTS,3).stream().anyMatch(row->row.get(1).endsWith("_指令服务器")));
        assertEquals(0,report(jar,"02.0D").get("errors").size());
        Map<String,byte[]> batch=pack("02.0D",ExecutionArchiveReaderTest.zip("T-BPS-DBSE.zip","artifact"),null);
        assertTrue(flow(batch,"02.0D","DFILE").rows(JOBS,3).stream().anyMatch(row->row.get(1).equals("批量")&&row.get(2).equals("批量作业")));
        assertEquals(0,report(batch,"02.0D").get("errors").size());
    }

    @Test void gatewaysRetainPendingStopJobForSqlAndJarOnlyWithoutBlocking() throws Exception {
        for(String[] module:new String[][]{{"02.1D","FILEGD","t20382-filegd-bootstrap-1.0.0.jar"},{"02.1H","FILEGO","t20382-filego-bootstrap-1.0.0.jar"}}) {
            for(boolean sql:Arrays.asList(true,false)) {
                String stopSql="UPDATE transfer_switch SET enabled=0;\n";
                byte[] code=sql?ExecutionArchiveReaderTest.zip("stop.sql",stopSql,"install.sql","SELECT 1;")
                        :ExecutionArchiveReaderTest.zip(module[2],"demo jar");
                Map<String,byte[]> zip=pack(module[0],code,null);
                XlsxWorkbook book=flow(zip,module[0],module[1]);
                assertTrue(book.rows(STAGES,2).stream().anyMatch(row->row.get(1).equals("停止文件收发")));
                assertTrue(book.rows(JOBS,3).stream().anyMatch(row->row.get(1).equals("脚本")&&row.get(2).equals("停止文件收发进程")));
                assertTrue(book.rows(SCRIPTS,3).stream().anyMatch(row->row.get(0).equals("停止文件收发进程")));
                JsonNode result=report(zip,module[0]);
                assertTrue(result.get("packAllowed").asBoolean());
                assertTrue(result.get("suggestions").toString().contains("停服脚本映射待完善"));
                assertFalse(groups(zip).rows("服务器分组",10).stream().anyMatch(row->row.get(2).endsWith("_停服服务器")||row.get(2).endsWith("_启服服务器")));
                if(sql) {
                    Map<String,byte[]> entries=ZipTestUtils.entries(zip.get(root(module[0])+"exe/script/version_sql_26_12独立.zip"));
                    assertArrayEquals(stopSql.getBytes(StandardCharsets.UTF_8),entries.entrySet().stream().filter(entry->entry.getKey().endsWith("/stop.sql")).findFirst().get().getValue());
                    String install=new String(entries.get("sqls/install.sh"),StandardCharsets.UTF_8);
                    assertTrue(install.indexOf("stop.sql")<install.indexOf("install.sql"));
                }
            }
        }
    }
}
