package com.autopack;

import com.autopack.enums.ModuleType;
import com.autopack.util.XlsxWorkbook;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest @AutoConfigureMockMvc
class SqlBackupApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    private String text(byte[] bytes){assertNotNull(bytes);return new String(bytes,StandardCharsets.UTF_8);}
    private Map<String,byte[]> pack(String version,byte[] input) throws Exception {
        return ZipTestUtils.prepare(mvc,mapper,multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(input))
                .param("version",version).param("batchNo","27年1月独立批次").param("environment","T3"));
    }
    private Set<String> keys(XlsxWorkbook book,String sheet,int column,String group) {
        Set<String> result=new HashSet<>();
        for(XlsxWorkbook.Row row:book.rows(sheet,12))if(group==null||row.get(2).equals(group))result.add(row.get(column));
        return result;
    }
    @Test void allModulesDeliverBackupScriptAndSynchronizedWorkbooksAndFlow() throws Exception {
        for(ModuleType module:ModuleType.values()) {
            boolean gateway=module.getEnglishName().startsWith("FILEG");
            String update=gateway?"UPDATE bpsfg_bak_clean_file SET remark='new' WHERE bak_date=:'record_id';":"UPDATE wttfileregexp SET namerule='new' WHERE apsysid=:'record_id';";
            String version="T-BPS_V"+module.getCode()+"_B30.1",root="";
            Map<String,byte[]> release=pack(version,ExecutionArchiveReaderTest.zip("001_change.sql",update));
            Map<String,byte[]> sql=ZipTestUtils.entries(release.get(root+"exe/script/version_sql_27_1.zip"));
            assertTrue(text(sql.get("sqls/pre_install.sh")).contains("quote_nullable"));
            assertTrue(text(sql.get("sqls/uninstall.sh")).contains("Multiple complete backups"));
            JsonNode report=ZipTestUtils.metadata(release).get("sqlBackup");
            assertEquals("auto",report.get("source").asText());assertEquals(1,report.get("backedUpStatements").asInt());
            assertEquals("auto",report.get("rollbackSource").asText());
            JsonNode manifest=ZipTestUtils.metadata(release);
            assertTrue(manifest.get("shellScripts").toString().contains("pre_install.sh"));
            assertTrue(manifest.get("shellScripts").toString().contains("uninstall.sh"));
            assertTrue(manifest.get("customerParameters").toString().contains("record_id"));
            assertFalse(manifest.get("customerParameters").toString().contains("BACKUP_DIR"));
            assertFalse(manifest.get("customerParameters").toString().contains("RESTORE_FILES"));
            String customerPath=manifest.get("parameterWorkbook").asText(),serverPath=manifest.get("serverGroupWorkbook").asText();
            XlsxWorkbook customer=new XlsxWorkbook(release.get(root+customerPath));
            assertTrue(keys(customer,customer.sheetNames().get(1),2,null).contains("record_id"));
            XlsxWorkbook groups=new XlsxWorkbook(release.get(root+serverPath));
            String label=gateway?(module==ModuleType.MOD_02_1D?"国内网关":"海外网关"):(module==ModuleType.MOD_02_0D?"D-FILE":"O-FILE");
            String backupGroup="T-BPS_"+label+"_备份服务器";
            assertTrue(keys(groups,"服务器分组",2,null).contains(backupGroup));
            String instructionGroup="T-BPS_"+label+"_指令服务器";
            assertTrue(groups.rows("服务器分组",12).stream().anyMatch(row->row.get(2).equals(instructionGroup)&&row.get(7).equals("sh uninstall.sh")));
            Set<String> dbKeys=keys(groups,"引用环境变量",3,backupGroup);
            if(gateway) {
                assertEquals(5,dbKeys.size());
                assertTrue(dbKeys.stream().anyMatch(k->k.endsWith("_passwd")));
                assertTrue(keys(groups,"引用环境变量",3,instructionGroup).containsAll(dbKeys));
            } else {
                // DFILE / OFILE database parameters are maintained in the deployment platform and are not referenced.
                assertEquals(Collections.emptySet(),dbKeys);
                assertFalse(keys(groups,"引用环境变量",3,instructionGroup).stream().anyMatch(k->k.contains("_BATCH_GAUSS_")));
                assertFalse(keys(customer,customer.sheetNames().get(1),2,null).stream().anyMatch(k->k.contains("_BATCH_GAUSS_")));
            }
            XlsxWorkbook flow=new XlsxWorkbook(release.get(root+manifest.get("deployFlowWorkbook").asText()));
            assertTrue(keys(flow,"附属信息-脚本",1,null).contains(backupGroup));
            assertTrue(keys(flow,"附属信息-脚本",1,null).contains(instructionGroup));
            assertEquals(0,manifest.get("deployFlowValidation").get("errors").size());
        }
    }
    @Test void manualScriptIsPreservedAndMissingCoverageAppearsInPageReport() throws Exception {
        String root="";
        Map<String,byte[]> manual=pack("T-BPS_V02.0D_B30.1",ExecutionArchiveReaderTest.zip("a.sql","DELETE FROM bpsftpconf WHERE srvcde='x';","PRE_INSTALL.SH","#!/bin/bash\necho keep-this\n"));
        Map<String,byte[]> inner=ZipTestUtils.entries(manual.get(root+"exe/script/version_sql_27_1.zip"));
        assertEquals("#!/bin/bash\necho keep-this\n",text(inner.get("sqls/PRE_INSTALL.SH")));assertFalse(inner.containsKey("sqls/pre_install.sh"));
        assertFalse(inner.containsKey("sqls/uninstall.sh"));
        assertEquals("manual",ZipTestUtils.metadata(manual).get("sqlBackup").get("source").asText());
        JsonNode prepared=mapper.readTree(mvc.perform(multipart("/api/release/prepare")
                .file(ExecutionArchiveReaderTest.upload(ExecutionArchiveReaderTest.zip("a.sql","ALTER TABLE demo ADD x int;\nDELETE FROM bpsftpconf2 WHERE srvcde='x';")))
                .param("version","T-BPS_V02.0D_B30.1").param("batchNo","2612").param("environment","T3"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        try {
            assertTrue(prepared.get("validation").get("packAllowed").asBoolean());
            assertEquals(2,prepared.get("validation").get("suggestions").size());
            assertEquals("a.sql",prepared.get("validation").get("suggestions").get(0).get("sheet").asText());
            assertEquals(1,prepared.get("validation").get("suggestions").get(0).get("row").asInt());
        } finally {mvc.perform(delete("/api/release/prepared/"+prepared.get("token").asText())).andExpect(status().isNoContent());}
    }
    @Test void supplementRegeneratesFromFinalSqlAndCanReplaceGeneratedBackupWithManualScript() throws Exception {
        JsonNode base=mapper.readTree(mvc.perform(multipart("/api/release/prepare")
                .file(ExecutionArchiveReaderTest.upload(ExecutionArchiveReaderTest.zip("a.sql","UPDATE bpsftpconf SET ipaddr='new' WHERE srvcde=:'old_id';")))
                .param("version","T-BPS_V02.0D_B30.1").param("batchNo","2612").param("environment","T3"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        List<String> tokens=new ArrayList<>();tokens.add(base.get("token").asText());
        try {
            JsonNode next=mapper.readTree(mvc.perform(multipart("/api/release/prepared/"+base.get("token").asText()+"/supplement")
                    .file(new MockMultipartFile("supplements","A.SQL","application/octet-stream","UPDATE bpsftpconf SET remark=NULL WHERE srvcde=:'new_id';".getBytes(StandardCharsets.UTF_8))))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
            tokens.add(next.get("token").asText());
            Map<String,byte[]> release=ZipTestUtils.prepared(mvc,next);
            String root="";
            Map<String,byte[]> sql=ZipTestUtils.entries(release.get(root+"exe/script/version_sql_2612.zip"));
            assertTrue(text(sql.get("sqls/pre_install.sh")).contains("-v new_id=${new_id}"));
            assertTrue(sql.containsKey("sqls/uninstall.sh"));
            assertFalse(text(sql.get("sqls/pre_install.sh")).contains("old_id"));
            JsonNode manifest=ZipTestUtils.metadata(release);
            assertTrue(manifest.get("customerParameters").toString().contains("new_id"));assertFalse(manifest.get("customerParameters").toString().contains("old_id"));
            JsonNode last=mapper.readTree(mvc.perform(multipart("/api/release/prepared/"+next.get("token").asText()+"/supplement")
                    .file(new MockMultipartFile("supplements","pre_install.sh","application/octet-stream","echo manual\n".getBytes(StandardCharsets.UTF_8))))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
            tokens.add(last.get("token").asText());
            release=ZipTestUtils.prepared(mvc,last);
            sql=ZipTestUtils.entries(release.get(root+"exe/script/version_sql_2612.zip"));assertEquals("echo manual\n",text(sql.get("sqls/pre_install.sh")));
            assertFalse(sql.containsKey("sqls/uninstall.sh"));
        } finally {for(String token:tokens)mvc.perform(delete("/api/release/prepared/"+token)).andExpect(status().isNoContent());}
    }
    @Test void uploadedUninstallIsDeliveredAndReferencedWithoutOverwrite() throws Exception {
        String version="T-BPS_V02.0D_B30.1",root="";
        Map<String,byte[]> release=pack(version,ExecutionArchiveReaderTest.zip("a.sql","DELETE FROM bpsftpconf WHERE srvcde='a';","UNINSTALL.SH","echo manual rollback\r\n"));
        Map<String,byte[]> sql=ZipTestUtils.entries(release.get(root+"exe/script/version_sql_27_1.zip"));
        assertEquals("echo manual rollback\n",text(sql.get("sqls/UNINSTALL.SH")));assertFalse(sql.containsKey("sqls/uninstall.sh"));assertTrue(sql.containsKey("sqls/pre_install.sh"));
        JsonNode info=ZipTestUtils.metadata(release);assertEquals("manual",info.get("sqlBackup").get("rollbackSource").asText());
        XlsxWorkbook groups=new XlsxWorkbook(release.get(root+info.get("serverGroupWorkbook").asText()));
        assertTrue(groups.rows("服务器分组",12).stream().anyMatch(row->row.get(7).equals("sh UNINSTALL.SH")));
    }
}
