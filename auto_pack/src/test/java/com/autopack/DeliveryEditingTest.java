package com.autopack;

import com.autopack.util.XlsxWorkbook;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest @AutoConfigureMockMvc
class DeliveryEditingTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired com.autopack.service.ConfigurationCatalogService configurationCatalog;
    private final List<String> tokens=new ArrayList<>();
    @org.junit.jupiter.api.AfterEach void cleanup() throws Exception {for(String token:tokens)mvc.perform(delete("/api/release/prepared/"+token));}
    private JsonNode read(MvcResult result) throws Exception {JsonNode node=mapper.readTree(result.getResponse().getContentAsByteArray());if(node.has("token"))tokens.add(node.get("token").asText());return node;}
    private JsonNode prepare(String code,byte[] zip) throws Exception {
        return read(mvc.perform(multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(zip))
                .param("version","T-BPS_V"+code+"_B30.1").param("batchNo","27年1月独立批次").param("environment","T3"))
                .andExpect(status().isOk()).andReturn());
    }
    private JsonNode remove(JsonNode base,String... names) throws Exception {
        return read(mvc.perform(post("/api/release/prepared/"+base.get("token").asText()+"/remove-files")
                .contentType("application/json").content(mapper.writeValueAsBytes(Collections.singletonMap("names",Arrays.asList(names)))))
                .andExpect(status().isOk()).andReturn());
    }
    private byte[] download(JsonNode node) throws Exception {return mvc.perform(get(node.get("downloadUrl").asText())).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();}
    private Map<String,byte[]> entries(JsonNode node) throws Exception {return ZipTestUtils.prepared(mvc,node);}
    private List<JsonNode> flatten(JsonNode nodes){List<JsonNode> result=new ArrayList<>();for(JsonNode node:nodes){result.add(node);result.addAll(flatten(node.path("children")));}return result;}
    private String text(byte[] bytes){assertNotNull(bytes);return new String(bytes,StandardCharsets.UTF_8);}
    private JsonNode manifest(Map<String,byte[]> zip,String code) throws Exception {return ZipTestUtils.metadata(zip);}

    @Test void treeUsesActualNestedArchivePathsAndKeepsGeneratedInstallReadOnly() throws Exception {
        JsonNode prepared=prepare("02.0H",ExecutionArchiveReaderTest.zip("folder/a.sql","SELECT :record_id;","install.sh","echo replaced;","t20382-online-bootstrap.jar","not-a-real-jar-do-not-inflate"));
        Set<String> treeRoots=new HashSet<>();prepared.get("deliveryTree").forEach(n->treeRoots.add(n.get("name").asText()));
        assertEquals(new HashSet<>(Arrays.asList("exe","reldoc")),treeRoots);
        List<JsonNode> nodes=flatten(prepared.get("deliveryTree"));
        Set<String> paths=nodes.stream().map(n->n.get("path").asText()).collect(Collectors.toSet());String root="";
        assertTrue(paths.contains(root+"exe/script/version_sql_27_1.zip!/sqls/03_sql_dml/a.sql"));
        assertTrue(nodes.stream().anyMatch(n->n.get("type").asText().equals("archive")&&n.get("path").asText().matches("exe/[0-9]{14}_T-BPS_OFILE_tsf\\.zip")));
        assertFalse(nodes.stream().anyMatch(n->n.get("type").asText().equals("directory")&&n.get("name").asText().matches("[0-9]{14}_T-BPS_.*_tsf")));
        JsonNode manifest=manifest(entries(prepared),"02.0H");assertTrue(paths.contains(root+manifest.get("tsfArchive").asText()));
        assertEquals(2,nodes.stream().filter(n->n.path("sourceName").asText().equals("t20382-online-bootstrap.jar")).count());
        for(JsonNode n:nodes)if(n.get("name").asText().equals("install.sh"))assertTrue(n.get("sourceName").isNull());
        Map<String,byte[]> zip=entries(prepared);
        for(String path:zip.keySet())assertTrue(paths.contains(path.replaceAll("/$","")),path);
        assertTrue(nodes.stream().anyMatch(n->n.get("name").asText().matches("脚本服务器分组__T-BPS_O-FILE_[0-9]{6}_[0-9]{6}\\.xlsx")));
        assertFalse(prepared.toString().contains("auto-pack-release-"));
    }

    @Test void removingSqlShellAndJarRebuildsScriptsCustomerParametersGroupsAndFlow() throws Exception {
        JsonNode base=prepare("02.0D",ExecutionArchiveReaderTest.zip("keep.sql","SELECT :keep_param;",
                "remove.sql","UPDATE bpsftpconf SET ipaddr='new' WHERE srvcde=:'removed_param';",
                "create_dir.sh","mkdir -p ${obsolete_dir}\n","t20382-linecn-bootstrap.jar","small-jar"));
        byte[] original=download(base);
        JsonNode next=remove(base,"REMOVE.SQL","create_dir.sh","t20382-linecn-bootstrap.jar");
        Map<String,byte[]> zip=entries(next);String root="";JsonNode info=manifest(zip,"02.0D");
        Map<String,byte[]> sql=ZipTestUtils.entries(zip.get(root+"exe/script/version_sql_27_1.zip"));
        assertFalse(sql.containsKey("sqls/pre_install.sh"));assertFalse(sql.containsKey("sqls/uninstall.sh"));assertFalse(sql.keySet().stream().anyMatch(n->n.endsWith("remove.sql")||n.endsWith("create_dir.sh")));
        assertTrue(text(sql.get("sqls/install.sh")).contains("keep_param"));assertFalse(text(sql.get("sqls/install.sh")).contains("removed_param"));
        assertEquals(0,info.get("tsfModules").size());assertTrue(info.get("tsfArchive").isNull());assertFalse(zip.keySet().stream().anyMatch(n->n.startsWith("exe/tsf/")||n.endsWith("_tsf.zip")));
        assertFalse(info.get("customerParameters").toString().contains("obsolete_dir"));assertFalse(info.get("customerParameters").toString().contains("removed_param"));
        XlsxWorkbook customer=new XlsxWorkbook(zip.get(root+info.get("parameterWorkbook").asText()));
        assertFalse(customer.rows(customer.sheetNames().get(1),7).stream().map(r->r.values.toString()).collect(Collectors.joining()).contains("removed_param"));
        XlsxWorkbook groups=new XlsxWorkbook(zip.get(root+info.get("serverGroupWorkbook").asText()));
        String groupText=groups.rows("服务器分组",12).stream().map(r->r.values.toString()).collect(Collectors.joining());
        for(String role:Arrays.asList("备份服务器","建目录服务器","停服服务器","启服服务器"))assertFalse(groupText.contains(role),role);
        XlsxWorkbook flow=new XlsxWorkbook(zip.get(root+info.get("deployFlowWorkbook").asText()));
        String stages=flow.rows("阶段划分",2).stream().map(r->r.values.toString()).collect(Collectors.joining());assertFalse(stages.contains("应用发布"));assertFalse(stages.contains("安装前备份"));
        assertEquals(3,next.get("changes").get("removed").size());assertEquals(1,next.get("inputs").size());assertArrayEquals(original,download(base));
    }

    @Test void deletingOverseasOnlineArtifactRemovesBothCdAndOlAndKeepsWeb() throws Exception {
        JsonNode base=prepare("02.0H",ExecutionArchiveReaderTest.zip("t20382-online-bootstrap.jar","online","t20382-csptos-bootstrap.jar","web"));
        JsonNode next=remove(base,"t20382-online-bootstrap.jar");Map<String,byte[]> zip=entries(next);JsonNode info=manifest(zip,"02.0H");
        assertEquals(1,info.get("tsfModules").size());assertTrue(info.get("tsfModules").get(0).asText().contains("web"));
        assertFalse(flatten(next.get("deliveryTree")).stream().anyMatch(n->n.path("sourceName").asText().equals("t20382-online-bootstrap.jar")));
    }

    @Test void deletingManualBackupRegeneratesAnUnselectableBackupFromRemainingSql() throws Exception {
        JsonNode next=remove(prepare("02.0D",ExecutionArchiveReaderTest.zip("a.sql","DELETE FROM bpsftpconf WHERE srvcde=:'record_id';","pre_install.sh","echo manual")),"pre_install.sh");
        JsonNode info=manifest(entries(next),"02.0D");assertEquals("auto",info.get("sqlBackup").get("source").asText());
        JsonNode backup=flatten(next.get("deliveryTree")).stream().filter(n->n.get("name").asText().equals("pre_install.sh")).findFirst().get();assertTrue(backup.get("sourceName").isNull());assertEquals(1,next.get("inputs").size());
        JsonNode rollback=flatten(next.get("deliveryTree")).stream().filter(n->n.get("name").asText().equals("uninstall.sh")).findFirst().get();assertTrue(rollback.get("sourceName").isNull());
    }

    @Test void deletingManualRollbackRegeneratesFromCurrentAutomaticBackupPlan() throws Exception {
        JsonNode base=prepare("02.0D",ExecutionArchiveReaderTest.zip("a.sql","DELETE FROM bpsftpconf WHERE srvcde='a';","UNINSTALL.SH","echo old rollback"));
        JsonNode next=remove(base,"uninstall.sh");Map<String,byte[]> zip=entries(next);JsonNode info=manifest(zip,"02.0D");
        assertEquals("auto",info.get("sqlBackup").get("rollbackSource").asText());
        Map<String,byte[]> sql=ZipTestUtils.entries(zip.get("exe/script/version_sql_27_1.zip"));
        assertTrue(sql.containsKey("sqls/uninstall.sh"));assertFalse(sql.containsKey("sqls/UNINSTALL.SH"));
        JsonNode node=flatten(next.get("deliveryTree")).stream().filter(n->n.get("name").asText().equals("uninstall.sh")).findFirst().get();assertTrue(node.get("sourceName").isNull());
    }

    @Test void invalidAndAllFileDeletionsPreserveOriginalDownload() throws Exception {
        JsonNode base=prepare("02.0D",ExecutionArchiveReaderTest.zip("a.sql","SELECT 1;"));byte[] original=download(base);
        for(List<String> names:Arrays.asList(Collections.singletonList("a.sql"),Collections.singletonList("install.sh"),Collections.singletonList("../a.sql"),Arrays.asList("a.sql","A.SQL"),Collections.<String>emptyList()))
            mvc.perform(post("/api/release/prepared/"+base.get("token").asText()+"/remove-files").contentType("application/json").content(mapper.writeValueAsBytes(Collections.singletonMap("names",names)))).andExpect(status().isBadRequest());
        assertArrayEquals(original,download(base));
        mvc.perform(post("/api/release/prepared/not-a-token/remove-files").contentType("application/json").content("{\"names\":[\"a.sql\"]}")).andExpect(status().isGone());
    }

    @Test void replayedDeletionOrderSurvivesNewMetadataAndAllowsLaterReintroduction() throws Exception {
        byte[] main=ExecutionArchiveReaderTest.zip("a.sql","SELECT :obsolete;","keep.sql","SELECT 1;");
        String removals="[{\"afterSupplement\":0,\"names\":[\"a.sql\"]},{\"afterSupplement\":1,\"names\":[\"c.sql\"]}]";
        JsonNode node=read(mvc.perform(multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(main))
                .file(new MockMultipartFile("supplements","readd.zip","application/zip",ExecutionArchiveReaderTest.zip("A.SQL","SELECT :replacement;","c.sql","SELECT :removed_again;")))
                .param("version","T-BPS_V02.0D_B30.1").param("batchNo","新批次").param("environment","T4").param("sourceRemovals",removals))
                .andExpect(status().isOk()).andReturn());
        assertEquals(2,node.get("inputs").size());JsonNode info=manifest(entries(node),"02.0D");
        assertTrue(info.get("customerParameters").toString().contains("replacement"));assertFalse(info.get("customerParameters").toString().contains("obsolete"));assertFalse(info.get("customerParameters").toString().contains("removed_again"));
        assertEquals("新批次",info.get("batchNo").asText());assertEquals("T4",info.get("environment").asText());
        mvc.perform(multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(main)).param("version","T-BPS_V02.0D_B30.1").param("batchNo","2612").param("environment","T3").param("sourceRemovals","[{\"afterSupplement\":9,\"names\":[\"a.sql\"]}]"))
                .andExpect(status().isBadRequest());
    }

    @Test void manualWorkflowIsPreservedAndOnlyGetsDifferencesAsAdvice() throws Exception {
        byte[] manual="user-authored-workflow-original".getBytes(StandardCharsets.UTF_8);
        JsonNode base=read(mvc.perform(multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(ExecutionArchiveReaderTest.zip("a.sql","SELECT 1;","cleanup.sh","echo ${CUSTOM_DIR}")))
                .file(new MockMultipartFile("deployFlow","manual.xlsx","application/octet-stream",manual))
                .param("version","T-BPS_V02.0D_B30.1").param("batchNo","2612").param("environment","T3")).andExpect(status().isOk()).andReturn());
        JsonNode next=remove(base,"cleanup.sh");Map<String,byte[]> zip=entries(next);JsonNode info=manifest(zip,"02.0D");
        assertArrayEquals(manual,zip.get(info.get("deployFlowWorkbook").asText()));assertTrue(next.get("validation").get("packAllowed").asBoolean());assertTrue(next.get("validation").get("errors").size()>0);
    }

    @Test void parameterConfigurationArchivesHaveActualChildrenAndSurviveSourceDeletion() throws Exception {
        JsonNode specs=configurationCatalog.forModule("DFILE").get("applicationFiles");String component=specs.get(0).get("componentCode").asText();
        org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder request=multipart("/api/release/prepare")
                .file(ExecutionArchiveReaderTest.upload(ExecutionArchiveReaderTest.zip("keep.sql","SELECT 1;","remove.sql","SELECT :gone;")));
        request.param("version","T-BPS_V02.0D_B30.1").param("batchNo","2612").param("environment","T3").param("configurationVersion","v2612.1.0");
        byte[] customer=ConfigurationApiTest.customer();
        request.file(new MockMultipartFile("parameterCustomization","customer.xlsx","application/octet-stream",customer));
        for(JsonNode spec:specs)if(spec.get("componentCode").asText().equals(component))request.file(new MockMultipartFile(
                "applicationConfig_"+component+"_"+spec.get("node").asText(),spec.get("uploadName").asText(),"application/octet-stream","key: ${CFG_PARAM}\r\n".getBytes(StandardCharsets.UTF_8)));
        JsonNode base=read(mvc.perform(request).andExpect(status().isOk()).andReturn());JsonNode next=remove(base,"remove.sql","keep.sql");
        List<JsonNode> nodes=flatten(next.get("deliveryTree"));assertTrue(nodes.stream().anyMatch(n->n.get("path").asText().contains("/param/")&&n.get("name").asText().endsWith(".yml")));
        Map<String,byte[]> zip=entries(next);String root="exe/param/参数配置/应用级配置/";
        assertFalse(zip.keySet().stream().anyMatch(name->name.startsWith("exe/script/")));
        assertEquals(0,next.get("inputs").size());
        Map<String,byte[]> application=ZipTestUtils.entries(zip.get(root+"参数客户化模板-应用级.zip"));assertArrayEquals(customer,application.get("参数客户化信息.xlsx"));
        for(Map.Entry<String,byte[]> entry:application.entrySet())if(entry.getKey().endsWith(".yml"))assertEquals("key: ${CFG_PARAM}\r\n",text(entry.getValue()));
    }

    @Test void gatewayTreesUseTheirActualModuleNamesAndKeepTheirJarWhenSqlIsRemoved() throws Exception {
        for(String[] module:new String[][]{{"02.1D","t20382-filegd-bootstrap-1.0.0.jar","FILEGD"},{"02.1H","t20382-filego-bootstrap-1.0.0.jar","FILEGO"}}) {
            JsonNode next=remove(prepare(module[0],ExecutionArchiveReaderTest.zip("a.sql","SELECT :removed;",module[1],"gateway")),"a.sql");
            List<JsonNode> nodes=flatten(next.get("deliveryTree"));assertTrue(nodes.stream().anyMatch(n->n.get("name").asText().matches("[0-9]{14}_T-BPS_"+module[2]+"_tsf\\.zip")));
            assertEquals(1,nodes.stream().filter(n->n.path("sourceName").asText().equals(module[1])).count());
            assertFalse(manifest(entries(next),module[0]).get("customerParameters").toString().contains("removed"));
        }
    }
}
