package com.autopack;

import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest @AutoConfigureMockMvc
class WorkstationApiTest {
    @Autowired MockMvc mvc;@Autowired ObjectMapper mapper;
    private JsonNode prepare(String sql) throws Exception {return mapper.readTree(mvc.perform(multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(ExecutionArchiveReaderTest.zip("a.sql",sql)))
            .param("version","T-BPS_V02.0D_B88").param("batchNo","27年1月独立批次").param("environment","T4")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());}
    private JsonNode register(JsonNode prepared) throws Exception {return mapper.readTree(mvc.perform(post("/api/workstation/versions").contentType("application/json").content("{\"token\":\""+prepared.get("token").asText()+"\"}"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andReturn().getResponse().getContentAsByteArray());}
    @Test void frontendAssetsUseOneBuildVersionAndCannotReuseStaleBrowserFiles() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk()).andExpect(forwardedUrl("index.html"));
        String html=mvc.perform(get("/index.html")).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andReturn().getResponse().getContentAsString();
        java.util.regex.Matcher match=java.util.regex.Pattern.compile("styles\\.css\\?v=([0-9]{14})").matcher(html);
        assertTrue(match.find(),"Frontend resources must have a generated build version");String version=match.group(1);
        assertTrue(html.contains("/app.js?v="+version));
        assertTrue(html.contains("href=\"/user-guide.html\""));
        for(String asset:new String[]{"index.html","styles.css","app.js","workstation-ui.js","configuration-ui.js","workspace-view.js","user-guide.html","user-guide.js","USER_GUIDE.md"}) {
            String body=mvc.perform(get("/"+asset).param("v",version)).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andReturn().getResponse().getContentAsString();
            assertFalse(body.contains("@frontend.asset.version@"),asset);
            if(asset.equals("app.js"))for(String dependency:new String[]{"app-core.js","configuration-ui.js","workspace-view.js","workstation-ui.js"})assertTrue(body.contains(dependency+"?v="+version),dependency);
            if(asset.equals("workstation-ui.js"))assertTrue(body.contains("app-core.js?v="+version));
            if(asset.equals("workspace-view.js"))assertTrue(body.contains("vendor/vue-2.6.14.esm.js?v="+version));
            if(asset.equals("configuration-ui.js"))assertTrue(body.contains("configuration-core.js?v="+version));
            if(asset.equals("user-guide.html"))assertTrue(body.contains("user-guide.js?v="+version));
            if(asset.equals("user-guide.js"))assertTrue(body.contains("/USER_GUIDE.md?v="+version));
        }
    }
    @Test void completedReleaseIsRegisteredAndProductionInventoryChangesOnlyAfterMarkingPublished() throws Exception {
        mvc.perform(multipart("/api/workstation/interfaces/DFILE/baseline").file(new MockMultipartFile("file","初版.xlsx","application/octet-stream",WorkstationFixtures.baseline()))).andExpect(status().isOk());
        JsonNode prepared=prepare("UPDATE wttfileregexp SET fileregexp='^changed$' WHERE apsysid='01OLD';"),registered=register(prepared);String id=registered.get("id").asText();
        assertFalse(registered.has("sourceToken"));assertFalse(registered.toString().contains("auto-pack-release-"));assertFalse(registered.get("published").asBoolean());assertEquals("T4",registered.get("environment").asText());assertEquals(id,register(prepared).get("id").asText());
        mvc.perform(delete("/api/release/prepared/"+prepared.get("token").asText())).andExpect(status().isNoContent());
        mvc.perform(get(registered.get("downloadUrl").asText())).andExpect(status().isOk()).andExpect(content().contentType("application/zip"));
        JsonNode plan=mapper.readTree(mvc.perform(get("/api/workstation/versions/"+id+"/changes")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());assertEquals(1,plan.get("changes").size());
        mvc.perform(post("/api/workstation/versions/"+id+"/publish").contentType("application/json").content("{\"revision\":"+(plan.get("revision").asLong()-1)+"}")).andExpect(status().isConflict());
        JsonNode published=mapper.readTree(mvc.perform(post("/api/workstation/versions/"+id+"/publish").contentType("application/json").content("{\"revision\":"+plan.get("revision").asLong()+"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.published").value(true)).andReturn().getResponse().getContentAsByteArray());
        mvc.perform(get("/api/workstation/interfaces/DFILE")).andExpect(status().isOk()).andExpect(jsonPath("$.scope").value("生产接口汇总"));
        mvc.perform(post("/api/workstation/versions/"+id+"/revoke").contentType("application/json").content("{\"revision\":"+published.get("revision").asLong()+"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.published").value(false));
    }
    @Test void invalidBaselineAndMissingVersionHaveExplicitErrorsAndSqlReviewDoesNotExecuteStatements() throws Exception {
        mvc.perform(multipart("/api/workstation/interfaces/DFILE/baseline").file(new MockMultipartFile("file","bad.xls","application/octet-stream",new byte[]{1}))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/workstation/interfaces/UNKNOWN")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/workstation/versions/not-an-id/changes")).andExpect(status().isNotFound());
        mvc.perform(post("/api/workstation/versions").contentType("application/json").content("{}")).andExpect(status().isBadRequest());
        JsonNode prepared=prepare("DELETE FROM wttfileregexp;"),record=register(prepared);String id=record.get("id").asText();
        JsonNode plan=mapper.readTree(mvc.perform(get("/api/workstation/versions/"+id+"/changes")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());assertTrue(plan.get("issues").size()>0);
        mvc.perform(post("/api/workstation/versions/"+id+"/publish").contentType("application/json").content("{\"revision\":"+plan.get("revision").asLong()+"}")).andExpect(status().isBadRequest());
        mvc.perform(delete("/api/workstation/versions/"+id).param("revision",plan.get("revision").asText())).andExpect(status().isNoContent());
        mvc.perform(delete("/api/release/prepared/"+prepared.get("token").asText())).andExpect(status().isNoContent());
    }
    @Test @org.springframework.test.annotation.DirtiesContext void importedWorkbookCanUpdatePublishedInventoryAfterPreviewAndDownloadItsOriginal() throws Exception {
        mvc.perform(multipart("/api/workstation/interfaces/DFILE/baseline").file(new MockMultipartFile("file","初版.xlsx","application/octet-stream",WorkstationFixtures.baseline()))).andExpect(status().isOk());
        JsonNode version=register(prepare("UPDATE wttfileregexp SET reserved2='10-11' WHERE apsysid='01OLD';"));String id=version.get("id").asText();
        mvc.perform(post("/api/workstation/versions/"+id+"/publish").contentType("application/json").content("{\"revision\":"+version.get("revision")+"}")).andExpect(status().isOk());
        byte[] bytes=WorkstationFixtures.importUpdate(true,false);
        JsonNode plan=mapper.readTree(mvc.perform(multipart("/api/workstation/interfaces/DFILE/imports/preview").file(new MockMultipartFile("file","更新.xlsx","application/octet-stream",bytes))).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andExpect(jsonPath("$.updated").value(1)).andReturn().getResponse().getContentAsByteArray());
        mvc.perform(get("/api/workstation/interfaces/DFILE")).andExpect(jsonPath("$.active").value(2));
        String path="/api/workstation/interfaces/DFILE/imports/"+plan.get("token").asText();
        JsonNode summary=mapper.readTree(mvc.perform(post(path+"/confirm").contentType("application/json").content("{\"revision\":"+plan.get("revision")+"}")).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(3)).andExpect(jsonPath("$.imports[0].name").value("更新.xlsx")).andReturn().getResponse().getContentAsByteArray());
        mvc.perform(get(path+"/download")).andExpect(status().isOk()).andExpect(content().bytes(bytes));
        mvc.perform(post("/api/workstation/versions/"+id+"/revoke").contentType("application/json").content("{\"revision\":"+summary.get("revision")+"}")).andExpect(status().isOk());
        JsonNode after=mapper.readTree(mvc.perform(get("/api/workstation/interfaces/DFILE")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertTrue(after.get("entries").toString().contains("^imported$"));assertTrue(after.get("entries").toString().contains("导入后的中文名"));
        mvc.perform(multipart("/api/workstation/interfaces/DFILE/imports/preview").file(new MockMultipartFile("file","bad.xls","application/octet-stream",new byte[]{1}))).andExpect(status().isBadRequest());
    }
}
