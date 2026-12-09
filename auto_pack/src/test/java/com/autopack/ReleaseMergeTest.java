package com.autopack;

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
class ReleaseMergeTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    private String register(String version,String batch,byte[] code,MockMultipartFile... supplements) throws Exception {
        MockMultipartHttpServletRequestBuilder request=multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(code));
        for(MockMultipartFile part:supplements)request.file(part);
        request.param("version",version).param("batchNo",batch).param("environment","T2");
        JsonNode prepared=mapper.readTree(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        JsonNode record=mapper.readTree(mvc.perform(post("/api/workstation/versions").contentType("application/json").content("{\"token\":\""+prepared.get("token").asText()+"\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        return record.get("id").asText();
    }
    private MockMultipartFile loose(String name,String content) {return new MockMultipartFile("supplements",name,"application/octet-stream",content.getBytes(StandardCharsets.UTF_8));}
    private org.springframework.test.web.servlet.ResultActions merge(String version,String... ids) throws Exception {
        StringBuilder list=new StringBuilder();for(String id:ids){if(list.length()>0)list.append(',');list.append('"').append(id).append('"');}
        return mvc.perform(post("/api/release/merge").contentType("application/json").content("{\"version\":\""+version+"\",\"versionIds\":["+list+"]}"));
    }

    @Test void featureVersionsAndSupplementsOfOneBatchMergeIntoSpInVersionOrder() throws Exception {
        String first=register("T-BPS_V02.0D_B77","2699批次",ExecutionArchiveReaderTest.zip("a.sql","SELECT :first_one;","b.sql","SELECT :second;","t20382-csptcn-bootstrap.jar","web-original"));
        String second=register("T-BPS_V02.0D_B77.1","2699批次",ExecutionArchiveReaderTest.zip("a.sql","SELECT :replacement;","c.sql","SELECT :third;"),loose("post_install.sh","echo ${post_dir}"));
        // Same-named a.sql differs between the two versions, so the conflict must be reviewed before the merge.
        mvc.perform(put("/api/workstation/versions/"+second+"/relation").contentType("application/json").content("{\"relation\":\"increment\"}")).andExpect(status().isOk());
        // The request lists the supplement first; the merge still follows version order.
        JsonNode merged=mapper.readTree(merge("T-BPS_V02.0D_SP77",second,first).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        try {
            JsonNode summary=merged.get("merge");
            assertEquals("T-BPS_V02.0D_B77",summary.get("from").get(0).asText());assertEquals("T-BPS_V02.0D_B77.1",summary.get("from").get(1).asText());
            assertEquals(5,summary.get("fileCount").asInt());assertEquals(1,summary.get("overrides").size());
            assertEquals("a.sql",summary.get("overrides").get(0).get("file").asText());assertEquals("T-BPS_V02.0D_B77",summary.get("overrides").get(0).get("from").asText());
            assertEquals("T-BPS_V02.0D_B77.1",summary.get("overrides").get(0).get("by").asText());
            Map<String,byte[]> release=ZipTestUtils.prepared(mvc,merged);
            String install=new String(ZipTestUtils.entries(release.get("exe/script/version_sql_2699批次.zip")==null?release.entrySet().stream().filter(e->e.getKey().startsWith("exe/script/")&&e.getKey().endsWith(".zip")).findFirst().get().getValue():release.get("exe/script/version_sql_2699批次.zip")).get("sqls/install.sh"),StandardCharsets.UTF_8);
            assertTrue(install.contains("replacement"));assertFalse(install.contains("first_one"));
            assertTrue(install.indexOf("a.sql")<install.indexOf("b.sql"));assertTrue(install.indexOf("b.sql")<install.indexOf("c.sql"));
            JsonNode manifest=ZipTestUtils.metadata(release);
            assertEquals("T-BPS_V02.0D_SP77",manifest.get("version").get("version").asText());assertEquals("2699批次",manifest.get("batchNo").asText());
            assertEquals(2,manifest.get("mergedFrom").size());assertTrue(manifest.get("customerParameters").toString().contains("post_dir"));
            Map<String,byte[]> tsf=ZipTestUtils.entries(ZipTestUtils.tsfArchive(release,"T-BPS_V02.0D_SP77"));
            assertTrue(tsf.entrySet().stream().anyMatch(e->e.getKey().endsWith("/t20382-csptcn-bootstrap.jar")&&Arrays.equals(e.getValue(),"web-original".getBytes(StandardCharsets.UTF_8))));
            // Registering the SP package makes the same version number unavailable again.
            mvc.perform(post("/api/workstation/versions").contentType("application/json").content("{\"token\":\""+merged.get("token").asText()+"\"}")).andExpect(status().isOk());
            merge("T-BPS_V02.0D_SP77",first,second).andExpect(status().isConflict());
        } finally {mvc.perform(delete("/api/release/prepared/"+merged.get("token").asText()));}
    }

    @Test void mergeRejectsWrongTargetMixedBatchesAndUnknownVersions() throws Exception {
        String a=register("T-BPS_V02.0D_B78","2701批次",ExecutionArchiveReaderTest.zip("a.sql","SELECT :one;"));
        String b=register("T-BPS_V02.0D_B79","2702批次",ExecutionArchiveReaderTest.zip("b.sql","SELECT :two;"));
        String ptf=register("T-BPS_V02.0D_PTF80","2701批次",ExecutionArchiveReaderTest.zip("c.sql","SELECT :three;"));
        merge("T-BPS_V02.0D_B90",a).andExpect(status().isBadRequest());
        merge("T-BPS_V02.0D_SP78",a,b).andExpect(status().isBadRequest());
        merge("T-BPS_V02.0D_SP78",a,ptf).andExpect(status().isBadRequest());
        merge("T-BPS_V02.0H_SP78",a).andExpect(status().isBadRequest());
        merge("T-BPS_V02.0D_SP78").andExpect(status().isBadRequest());
        merge("T-BPS_V02.0D_SP78","00000000-0000-0000-0000-000000000000").andExpect(status().isNotFound());
    }
}
