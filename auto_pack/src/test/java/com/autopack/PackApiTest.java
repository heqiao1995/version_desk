package com.autopack;

import com.autopack.dto.PackRequest;
import com.autopack.dto.TsfPackRequest;
import com.autopack.service.TsfPackService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class PackApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @SpyBean TsfPackService tsfService;

    private PackRequest request() {
        return PackRequest.builder().version("T-BPS_V02.0D_SP01").batchNo("BATCH_20261116").moduleType("02.0D").build();
    }

    @Test
    void parsesVersionForFrontendAndRejectsInvalidOrMissingInput() throws Exception {
        mvc.perform(get("/api/version/parse").param("version", "T-BPS_V02.0D_B30.1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.productName").value("T-BPS"))
                .andExpect(jsonPath("$.moduleCode").value("02.0D"))
                .andExpect(jsonPath("$.moduleName").value("国内文本上下传"))
                .andExpect(jsonPath("$.moduleEnglishName").value("DFILE"))
                .andExpect(jsonPath("$.versionType").value("B"))
                .andExpect(jsonPath("$.versionTypeName").value("功能测试版本"))
                .andExpect(jsonPath("$.versionNumber").value("30.1"))
                .andExpect(jsonPath("$.baseVersion").value("T-BPS_V02.0D_B30"))
                .andExpect(jsonPath("$.supplementNumber").value("1"));
        mvc.perform(get("/api/version/parse").param("version", "V1.0"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isString());
        mvc.perform(get("/api/version/parse"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("version is required"));
    }

    @Test
    void rejectsVersionModuleConflictAndKeepsSqlWhenTsfConflicts() throws Exception {
        PackRequest request = request();
        request.setModuleType("02.1H");
        mvc.perform(post("/api/pack/execute").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(request))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.results[0].status").value("error"));
        request.setModuleType("02.0D");
        request.setTsfModules(Collections.singletonList("filegw_o"));
        request.setTsfModuleFiles(Collections.singletonMap("t20382-filego-bootstrap-1.0.0.jar", "YWJj"));
        mvc.perform(post("/api/pack/execute").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(request))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.results[0].status").value("success"))
                .andExpect(jsonPath("$.results[0].base64Content").isString())
                .andExpect(jsonPath("$.results[1].status").value("error"));
        request.setVersion("V02.0D_SP01");
        mvc.perform(post("/api/pack/execute").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(request))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.version").isString());
    }

    @Test
    void healthAndSqlOnlyReturnUsablePackage() throws Exception {
        mvc.perform(get("/api/pack/health")).andExpect(status().isOk());
        MvcResult result = mvc.perform(post("/api/pack/execute").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(request()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].fileName").value("T-BPS_V02.0D_SP01_sql_BATCH_20261116.zip"))
                .andReturn();
        JsonNode pack = mapper.readTree(result.getResponse().getContentAsByteArray()).get("results").get(0);
        byte[] zip = Base64.getDecoder().decode(pack.get("base64Content").asText());
        assertEquals(zip.length, pack.get("fileSize").asLong());
        Map<String, byte[]> outer = ZipTestUtils.entries(zip);
        assertEquals(Collections.singleton("exe/script/version_sql_BATCH_20261116.zip"), outer.keySet());
        Map<String, byte[]> inner = ZipTestUtils.entries(outer.get("exe/script/version_sql_BATCH_20261116.zip"));
        assertEquals(Collections.singleton("sqls/install.sh"), inner.keySet());
    }

    @Test
    void validatesRequiredNestedFieldsAndMalformedJson() throws Exception {
        for (String json : Arrays.asList("{}", "{", "null", "[]",
                "{\"version\":\"T-BPS_V02.0D_SP01\",\"batchNo\":\"B1\",\"moduleType\":\"02.0D\",\"sqlFiles\":[null]}",
                "{\"version\":\"T-BPS_V02.0D_SP01\",\"batchNo\":\"B1\",\"moduleType\":\"02.0D\",\"sqlFiles\":[{\"name\":\"a.sql\"}]}")) {
            mvc.perform(post("/api/pack/execute").contentType(MediaType.APPLICATION_JSON).content(json))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void rejectsInvalidModuleAndTraversalWith400() throws Exception {
        PackRequest request = request();
        request.setModuleType("invalid");
        mvc.perform(post("/api/pack/execute").contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(request)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.results[0].type").value("sql"));
        request.setModuleType("02.0D");
        request.setSqlFiles(Collections.singletonList(PackRequest.SqlFile.builder().name("../a.sql").content("SELECT 1").build()));
        mvc.perform(post("/api/pack/execute").contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(request)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void combinedSuccessReturnsTwoDecodableArchives() throws Exception {
        PackRequest request = request();
        request.setTsfModules(Collections.singletonList("tbpsd_batch"));
        request.setTsfModuleFiles(Collections.singletonMap("T-BPS-DBSE.zip", "YWJj"));
        MvcResult result = mvc.perform(post("/api/pack/execute").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(request))).andExpect(status().isOk())
                .andExpect(jsonPath("$.results[1].status").value("success")).andReturn();
        JsonNode results = mapper.readTree(result.getResponse().getContentAsByteArray()).get("results");
        assertEquals(2, results.size());
        assertTrue(results.get(1).get("fileName").asText().matches("[0-9]{14}_T-BPS_DFILE_tsf\\.zip"));
        assertEquals(2, ZipTestUtils.entries(Base64.getDecoder().decode(results.get(1).get("base64Content").asText())).size());
    }

    @Test
    void combinedMissingArtifactKeepsCompletedSqlAndReturns400() throws Exception {
        PackRequest request = request();
        request.setTsfModules(Collections.singletonList("tbpsd_ol"));
        mvc.perform(post("/api/pack/execute").contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(request)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.results[0].status").value("success"))
                .andExpect(jsonPath("$.results[0].base64Content").isString())
                .andExpect(jsonPath("$.results[1].type").value("tsf"))
                .andExpect(jsonPath("$.results[1].status").value("error"));
    }

    @Test
    void combinedInternalFailureKeepsSqlAndReturns500WithoutInternalDetails() throws Exception {
        doThrow(new IllegalStateException("private filesystem path")).when(tsfService).executeTsfPack(any());
        PackRequest request = request();
        request.setTsfModules(Collections.singletonList("tbpsd_batch"));
        mvc.perform(post("/api/pack/execute").contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(request)))
                .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.results[0].status").value("success"))
                .andExpect(jsonPath("$.results[1].errorMessage").value("Package generation failed"));
    }

    @Test
    void standaloneTsfReturnsZipAndAttachmentDownloadName() throws Exception {
        TsfPackRequest request = TsfPackRequest.builder().version("T-BPS_V02.0D_SP01")
                .modules(Collections.singletonList("tbpsd_batch"))
                .moduleFiles(Collections.singletonMap("T-BPS-DBSE.zip", "YWJj")).build();
        MvcResult result = mvc.perform(post("/api/tsf/pack").contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_OCTET_STREAM).content(mapper.writeValueAsBytes(request)))
                .andExpect(status().isOk()).andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.matchesPattern("attachment; filename=\"[0-9]{14}_T-BPS_DFILE_tsf\\.zip\"")))
                .andReturn();
        assertEquals(2, ZipTestUtils.entries(result.getResponse().getContentAsByteArray()).size());
    }

    @Test
    void standaloneTsfErrorsReturnJsonEvenWhenClientAcceptsBinary() throws Exception {
        for (String json : Arrays.asList("{}", "{", "{\"version\":\"T-BPS_V02.0D_SP01\",\"modules\":[\"tbpsd_ol\"]}")) {
            mvc.perform(post("/api/tsf/pack").contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_OCTET_STREAM).content(json))
                    .andExpect(status().isBadRequest()).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
        }
    }

    @Test
    void preservesHttpMethodAndContentNegotiationErrors() throws Exception {
        mvc.perform(get("/api/pack/execute")).andExpect(status().isMethodNotAllowed());
        mvc.perform(post("/api/pack/execute").contentType(MediaType.TEXT_PLAIN).content("{}"))
                .andExpect(status().isUnsupportedMediaType());
        mvc.perform(post("/api/pack/execute").contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_XML).content("{}"))
                .andExpect(status().isNotAcceptable());
    }
}
