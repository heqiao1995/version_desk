package com.autopack;

import com.autopack.service.ConfigurationCatalogService;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest @AutoConfigureMockMvc
class SupplementReleaseTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired ConfigurationCatalogService catalog;
    private MockMultipartFile part(String name,String content) {return new MockMultipartFile("supplements",name,"application/octet-stream",content.getBytes(StandardCharsets.UTF_8));}
    private MockMultipartHttpServletRequestBuilder prepare(byte[] input) {
        MockMultipartHttpServletRequestBuilder request=multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(input));
        request.param("version","T-BPS_V02.0D_B30.1").param("batchNo","27年1月独立批次").param("environment","T3");
        return request;
    }
    private JsonNode response(MockMultipartHttpServletRequestBuilder request) throws Exception {
        return mapper.readTree(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }
    private byte[] download(JsonNode prepared) throws Exception {return mvc.perform(get(prepared.get("downloadUrl").asText())).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();}
    private void discard(JsonNode prepared) throws Exception {mvc.perform(delete("/api/release/prepared/"+prepared.get("token").asText())).andExpect(status().isNoContent());}

    @Test void initialMixedSupplementsOverwriteByBasenameIgnoringCaseAndRetainSqlOrder() throws Exception {
        byte[] base=ExecutionArchiveReaderTest.zip("one/a.sql","SELECT :obsolete;","b.sql","SELECT :second;","t20382-csptcn-bootstrap.jar","web-original");
        byte[] patch=ExecutionArchiveReaderTest.zip("other/A.SQL","SELECT :replacement;","new.sql","SELECT :new_parameter;");
        JsonNode prepared=response(prepare(base).file(new MockMultipartFile("supplements","patch.zip","application/zip",patch))
                .file(part("post_install.sh","echo ${post_dir}"))
                .file(part("T20382-LINECN-BOOTSTRAP.JAR","online-new")));
        try {
            assertEquals(1,prepared.get("changes").get("overwritten").size());
            assertEquals("A.SQL",prepared.get("changes").get("overwritten").get(0).asText());
            assertEquals(3,prepared.get("changes").get("added").size());
            assertEquals(6,prepared.get("inputs").size());
            Map<String,byte[]> release=ZipTestUtils.prepared(mvc,prepared);
            Map<String,byte[]> sql=ZipTestUtils.entries(release.get("exe/script/version_sql_27_1.zip"));
            String install=new String(sql.get("sqls/install.sh"),StandardCharsets.UTF_8);
            assertFalse(install.contains("obsolete"));assertTrue(install.contains("replacement"));
            assertTrue(install.indexOf("A.SQL")<install.indexOf("b.sql"));assertTrue(install.indexOf("b.sql")<install.indexOf("new.sql"));
            JsonNode manifest=ZipTestUtils.metadata(release);
            assertFalse(manifest.get("customerParameters").toString().contains("obsolete"));
            assertTrue(manifest.get("customerParameters").toString().contains("post_dir"));
            String customerXml=ParameterWorkbookTest.xml(ZipTestUtils.entries(release.get("reldoc/环境参数_T-BPS_DFILE_T3_红字客户化.xlsx")).get("xl/worksheets/sheet2.xml")).getDocumentElement().getTextContent();
            assertTrue(customerXml.contains("replacement"));assertTrue(customerXml.contains("post_dir"));assertFalse(customerXml.contains("obsolete"));
            Map<String,byte[]> tsf=ZipTestUtils.entries(ZipTestUtils.tsfArchive(release,"T-BPS_V02.0D_B30.1"));
            assertTrue(tsf.entrySet().stream().anyMatch(e->e.getKey().endsWith("/t20382-linecn-bootstrap.jar")&&Arrays.equals(e.getValue(),"online-new".getBytes(StandardCharsets.UTF_8))));
            assertTrue(tsf.entrySet().stream().anyMatch(e->e.getKey().endsWith("/t20382-csptcn-bootstrap.jar")&&Arrays.equals(e.getValue(),"web-original".getBytes(StandardCharsets.UTF_8))));
        } finally {discard(prepared);}
    }

    private MockMultipartHttpServletRequestBuilder prepareWithoutArchive() {
        MockMultipartHttpServletRequestBuilder request=multipart("/api/release/prepare");
        request.param("version","T-BPS_V02.0D_B30.1").param("batchNo","27年1月独立批次").param("environment","T3");
        return request;
    }

    @Test void looseFilesWithoutMainZipAreMergedOntoAnEmptyBase() throws Exception {
        JsonNode prepared=response(prepareWithoutArchive().file(part("a.sql","SELECT :first_param;")).file(part("b.sql","SELECT :second_param;")));
        try {
            assertEquals(2,prepared.get("inputs").size());
            assertEquals(2,prepared.get("changes").get("added").size());
            Map<String,byte[]> release=ZipTestUtils.prepared(mvc,prepared);
            String install=new String(ZipTestUtils.entries(release.get("exe/script/version_sql_27_1.zip")).get("sqls/install.sh"),StandardCharsets.UTF_8);
            assertTrue(install.indexOf("a.sql")>=0&&install.indexOf("a.sql")<install.indexOf("b.sql"));
            assertTrue(ZipTestUtils.metadata(release).get("sourceArchive").isNull());
        } finally {discard(prepared);}
    }

    @Test void zipSentAsFirstSupplementIsExtractedLikeTheMainArchive() throws Exception {
        byte[] code=ExecutionArchiveReaderTest.zip("dir/a.sql","SELECT :zipped;");
        JsonNode prepared=response(prepareWithoutArchive().file(new MockMultipartFile("supplements","code.zip","application/zip",code)).file(part("b.sql","SELECT :loose;")));
        try {
            assertEquals(2,prepared.get("inputs").size());
            String install=new String(ZipTestUtils.entries(ZipTestUtils.prepared(mvc,prepared).get("exe/script/version_sql_27_1.zip")).get("sqls/install.sh"),StandardCharsets.UTF_8);
            assertTrue(install.contains("a.sql"));assertTrue(install.contains("b.sql"));
        } finally {discard(prepared);}
    }

    @Test void prepareWithoutAnyExecutionUploadStillReportsMissingCode() throws Exception {
        String body=mvc.perform(prepareWithoutArchive()).andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(body.contains("请上传执行码"),body);
    }

    @Test void cachedPatchUploadsOnlyChangesPreservesConfigurationAndRollsBackFailures() throws Exception {
        byte[] customer=ConfigurationApiTest.customer(),manual="deliberately unreadable manual workbook".getBytes(StandardCharsets.UTF_8);
        MockMultipartHttpServletRequestBuilder request=prepare(ExecutionArchiveReaderTest.zip("a.sql","SELECT :original;","t20382-linecn-bootstrap.jar","keep-original-jar"));
        request.param("configurationVersion","v2612.1.0");
        JsonNode specs=catalog.forModule("DFILE").get("applicationFiles");String component=specs.get(0).get("componentCode").asText();
        for(JsonNode spec:specs) if(spec.get("componentCode").asText().equals(component)) request.file(new MockMultipartFile("applicationConfig_"+component+"_"+spec.get("node").asText(),spec.get("uploadName").asText(),"application/octet-stream","key: ${UNCHANGED}\r\n".getBytes(StandardCharsets.UTF_8)));
        request.file(new MockMultipartFile("parameterCustomization","customer.xlsx","application/octet-stream",customer));
        request.file(new MockMultipartFile("deployFlow","manual.xlsx","application/octet-stream",manual));
        JsonNode base=response(request),next=null;
        byte[] original=download(base);String endpoint="/api/release/prepared/"+base.get("token").asText()+"/supplement";
        try {
            mvc.perform(multipart(endpoint).file(part("wrong.jar","unknown"))).andExpect(status().isBadRequest());
            assertArrayEquals(original,download(base));
            next=response(multipart(endpoint).file(part("A.SQL","SELECT :first;"))
                    .file(new MockMultipartFile("supplements","more.zip","application/zip",ExecutionArchiveReaderTest.zip("folder/a.sql","SELECT :latest;","new.sql","SELECT :additional;"))));
            assertNotEquals(base.get("token"),next.get("token"));assertEquals(3,next.get("inputs").size());
            assertEquals("a.sql",next.get("changes").get("overwritten").get(0).asText());
            Map<String,byte[]> release=ZipTestUtils.prepared(mvc,next);String root="";
            assertTrue(ZipTestUtils.metadata(release).toString().contains("latest"));
            assertArrayEquals(manual,release.entrySet().stream().filter(e->e.getKey().contains("/deployflow/")&&e.getKey().endsWith(".xlsx")).findFirst().get().getValue());
            Map<String,byte[]> application=ZipTestUtils.entries(release.get(root+"exe/param/参数配置/应用级配置/参数客户化模板-应用级.zip"));
            assertArrayEquals(customer,application.get("参数客户化信息.xlsx"));
            assertTrue(application.entrySet().stream().filter(e->e.getKey().endsWith(".yml")).allMatch(e->Arrays.equals(e.getValue(),"key: ${UNCHANGED}\r\n".getBytes(StandardCharsets.UTF_8))));
            assertFalse(next.toString().contains("fake-private-value"));assertFalse(next.toString().contains("source-"));
            assertArrayEquals(original,download(base));
        } finally {discard(base);if(next!=null)discard(next);}
        mvc.perform(multipart(endpoint).file(part("new.sql","SELECT 1;"))).andExpect(status().isGone());
    }

    @Test void directDbseZipIsAnArtifactAndDuplicateNamesWithinOneSupplementZipRemainInvalid() throws Exception {
        JsonNode base=response(prepare(ExecutionArchiveReaderTest.zip("a.sql","SELECT 1;"))),next=null;
        String endpoint="/api/release/prepared/"+base.get("token").asText()+"/supplement";
        try {
            byte[] duplicate=ExecutionArchiveReaderTest.zip("one/a.sql","SELECT 1;","two/A.SQL","SELECT 2;");
            mvc.perform(multipart(endpoint).file(new MockMultipartFile("supplements","duplicate.zip","application/zip",duplicate))).andExpect(status().isBadRequest());
            next=response(multipart(endpoint).file(new MockMultipartFile("supplements","T-BPS-DBSE.zip","application/zip",ExecutionArchiveReaderTest.zip("README.txt","demo binary artifact"))));
            Map<String,byte[]> release=ZipTestUtils.prepared(mvc,next);JsonNode manifest=ZipTestUtils.metadata(release);
            assertEquals("tbpsd_batch",manifest.get("tsfModules").get(0).asText());
        } finally {discard(base);if(next!=null)discard(next);}
    }
}
