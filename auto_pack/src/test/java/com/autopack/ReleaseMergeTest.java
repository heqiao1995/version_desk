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
            Map<String,byte[]> tsf=ZipTestUtils.entries(ZipTestUtils.tsfArchive(release));
            assertTrue(tsf.entrySet().stream().anyMatch(e->e.getKey().endsWith("/t20382-csptcn-bootstrap.jar")&&Arrays.equals(e.getValue(),"web-original".getBytes(StandardCharsets.UTF_8))));
            // Registering the SP package makes the same version number unavailable again.
            mvc.perform(post("/api/workstation/versions").contentType("application/json").content("{\"token\":\""+merged.get("token").asText()+"\"}")).andExpect(status().isOk());
            merge("T-BPS_V02.0D_SP77",first,second).andExpect(status().isConflict());
        } finally {mvc.perform(delete("/api/release/prepared/"+merged.get("token").asText()));}
    }

    @Test void mergedSpCarriesTheLatestFrontendDistZip() throws Exception {
        String first=register("T-BPS_V02.0D_B85","2705批次",ExecutionArchiveReaderTest.zip("a.sql","SELECT :one;","dist.zip","frontend-old"));
        String second=register("T-BPS_V02.0D_B85.1","2705批次",ExecutionArchiveReaderTest.zip("b.sql","SELECT :two;"),loose("dist.zip","frontend-new"));
        mvc.perform(put("/api/workstation/versions/"+second+"/relation").contentType("application/json").content("{\"relation\":\"increment\"}")).andExpect(status().isOk());
        JsonNode merged=mapper.readTree(merge("T-BPS_V02.0D_SP85",first,second).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        try {
            Map<String,byte[]> sql=ZipTestUtils.entries(ZipTestUtils.prepared(mvc,merged).get("exe/script/version_sql_2705批次.zip"));
            assertEquals("frontend-new",new String(sql.get("static/dist.zip"),StandardCharsets.UTF_8));
            assertTrue(sql.containsKey("sqls/03_sql_dml/a.sql")||sql.keySet().stream().anyMatch(name->name.endsWith("/a.sql")));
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

    @Test void oneBatchSplitsIntoSeveralSpReleasesAndEachVersionNotesWhereItWent() throws Exception {
        String a=register("T-BPS_V02.0D_B81","2703批次",ExecutionArchiveReaderTest.zip("a.sql","SELECT :one;"));
        String b=register("T-BPS_V02.0D_B82","2703批次",ExecutionArchiveReaderTest.zip("b.sql","SELECT :two;"));
        for(String[] part:new String[][]{{"T-BPS_V02.0D_SP81",a},{"T-BPS_V02.0D_SP82",b}}) {
            JsonNode merged=mapper.readTree(merge(part[0],part[1]).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
            assertEquals(1,merged.get("merge").get("from").size());
            mvc.perform(post("/api/workstation/versions").contentType("application/json").content("{\"token\":\""+merged.get("token").asText()+"\"}")).andExpect(status().isOk());
        }
        JsonNode batches=mapper.readTree(mvc.perform(get("/api/workstation/batches")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        JsonNode batch=null;for(JsonNode item:batches)if("2703批次".equals(item.get("batchNo").asText()))batch=item;
        assertNotNull(batch);assertEquals(2,batch.get("mergedVersions").size());
        Map<String,String> into=new HashMap<>();for(JsonNode node:batch.get("versions"))into.put(node.get("version").asText(),node.get("mergedInto").toString());
        assertEquals("[\"T-BPS_V02.0D_SP81\"]",into.get("T-BPS_V02.0D_B81"));assertEquals("[\"T-BPS_V02.0D_SP82\"]",into.get("T-BPS_V02.0D_B82"));
    }

    @Test void versionsOfDifferentModulesAreNotMergedIntoOneRelease() throws Exception {
        String dfile=register("T-BPS_V02.0D_B83","2704批次",ExecutionArchiveReaderTest.zip("a.sql","SELECT :one;"));
        String ofile=register("T-BPS_V02.0H_B83","2704批次",ExecutionArchiveReaderTest.zip("b.sql","SELECT :two;"));
        String message=merge("T-BPS_V02.0D_SP83",dfile,ofile).andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(message.contains("不同产品模块"),message);assertTrue(message.contains("按模块分开合并"),message);
    }

    private void assertSqlConflict(String leftVersion, String rightVersion, String table, String key,
                                   String earlierInsert, String laterInsert) throws Exception {
        String batch = "SP合并主键测试-" + leftVersion;
        String earlyFile = "01-prior.sql", lateFile = "02-next.sql";
        String early = register(leftVersion, batch, ExecutionArchiveReaderTest.zip(earlyFile, "-- first version\n" + earlierInsert));
        String late = register(rightVersion, batch, ExecutionArchiveReaderTest.zip(lateFile, "-- later version\n\n" + laterInsert));
        JsonNode response = mapper.readTree(merge(leftVersion.replace("_B", "_SP"), late, early)
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsByteArray());
        String reason = response.path("error").asText();
        for (String detail : Arrays.asList(table, key, leftVersion, rightVersion, earlyFile, lateFile)) {
            assertTrue(reason.contains(detail), reason);
        }
        assertTrue(reason.matches("(?s).*第\\s*2\\s*行.*"), reason);
        assertTrue(reason.matches("(?s).*第\\s*3\\s*行.*"), reason);
    }

    @Test void dfileMergeReportsBothOriginsOfDuplicatePermissionsAndMenuKeys() throws Exception {
        assertSqlConflict("T-BPS_V02.0D_B831", "T-BPS_V02.0D_B832", "wttfunction", "9381",
                "INSERT INTO wttfunction(funcid,funcgrpid,functype,entry) VALUES ('9381',91,'4','FIRST上传');",
                "INSERT INTO wttfunction(functype,entry,funcid,funcgrpid) VALUES ('4','SECOND下载','9381',91);");
        assertSqlConflict("T-BPS_V02.0D_B833", "T-BPS_V02.0D_B834", "bptoption", "900100",
                "INSERT INTO bptoption(optionid,optionsn,label,value,description) VALUES ('900100',18,'甲','FIRST','UCFIRST');",
                "INSERT INTO bptoption(optionsn,optionid,label,value,description) VALUES (018,'900100','乙','SECOND','UCSECOND');");
    }

    @Test void dfileMergeReportsDuplicateCompositeRolePermissionKeysAcrossVersions() throws Exception {
        assertSqlConflict("T-BPS_V02.0D_B835", "T-BPS_V02.0D_B836", "wttrolefuncrelation", "9456",
                "INSERT INTO wttrolefuncrelation(roleid,funcid,adminflag) VALUES ('990001','9456','1');",
                "INSERT INTO wttrolefuncrelation(funcid,roleid,adminflag) VALUES ('9456','990001','0');");
    }

    @Test void dfileMergeChecksFinalFilesAndAllowsExplicitDeleteThenInsert() throws Exception {
        String firstVersion = "T-BPS_V02.0D_B837", secondVersion = firstVersion + ".1", batch = "SP最终脚本测试";
        String file = "01-reg.sql", obsolete = "INSERT INTO wttfunction(funcid,functype,entry) VALUES ('9401','4','obsolete');";
        String retained = "INSERT INTO wttfunction(funcid,functype,entry) VALUES ('9402','4','retained');";
        String laterSql = "INSERT INTO wttfunction(funcid,functype,entry) VALUES ('9401','4','first');\n"
                + "DELETE FROM wttfunction WHERE funcid='9401';\n"
                + "INSERT INTO wttfunction(funcid,functype,entry) VALUES ('9401','4','replacement');\n"
                + "SELECT 'wttfunction is documentation';\nSELECT 2;";
        String first = register(firstVersion, batch, ExecutionArchiveReaderTest.zip(file, obsolete));
        String second = register(secondVersion, batch, ExecutionArchiveReaderTest.zip(file, retained, "02-reinsert.sql", laterSql));
        mvc.perform(put("/api/workstation/versions/" + second + "/relation").contentType("application/json")
                .content("{\"relation\":\"increment\"}")).andExpect(status().isOk());
        JsonNode merged = mapper.readTree(merge("T-BPS_V02.0D_SP837", first, second).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
        try {
            assertEquals(firstVersion, merged.path("merge").path("overrides").get(0).path("from").asText());
            Map<String,byte[]> release = ZipTestUtils.prepared(mvc, merged);
            byte[] sqlPackage = release.entrySet().stream().filter(e -> e.getKey().startsWith("exe/script/") && e.getKey().endsWith(".zip"))
                    .findFirst().orElseThrow(() -> new AssertionError("Missing SQL package")).getValue();
            Map<String,byte[]> delivered = ZipTestUtils.entries(sqlPackage);
            for (String expected : Arrays.asList(file, "02-reinsert.sql")) {
                byte[] data = delivered.entrySet().stream().filter(e -> e.getKey().endsWith("/" + expected))
                        .findFirst().orElseThrow(() -> new AssertionError("Missing " + expected)).getValue();
                String contents = new String(data, StandardCharsets.UTF_8);
                assertEquals(expected.equals(file) ? retained : laterSql, contents.trim());
            }
        } finally {
            mvc.perform(delete("/api/release/prepared/" + merged.path("token").asText())).andExpect(status().isNoContent());
        }
    }

    @Test @org.springframework.test.annotation.DirtiesContext
    void publishedFeatureVersionCanBeMergedWithoutReapplyingItsInterfaceInsert() throws Exception {
        String ledger = "/api/workstation/interfaces/DFILE";
        mvc.perform(multipart(ledger + "/baseline").file(new MockMultipartFile("file", "初版.xlsx",
                "application/octet-stream", WorkstationFixtures.baseline()))).andExpect(status().isOk());
        String version = "T-BPS_V02.0D_B840";
        String sql = "INSERT INTO wttfileregexp(apsysid,fileregexp,script,isforauto) "
                + "VALUES ('01MERGED','^merged$','合并测试接口','0');";
        String id = register(version, "SP已发布来源测试", ExecutionArchiveReaderTest.zip("new-file.sql", sql));
        String record = "/api/workstation/versions/" + id;
        JsonNode review = mapper.readTree(mvc.perform(get(record + "/changes")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
        mvc.perform(post(record + "/publish").contentType("application/json")
                .content("{\"revision\":" + review.path("revision").asLong() + "}")).andExpect(status().isOk());
        JsonNode beforeMerge = mapper.readTree(mvc.perform(get(ledger)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
        assertTrue(beforeMerge.path("entries").findValuesAsText("apsysid").contains("01MERGED"));
        JsonNode merged = mapper.readTree(merge("T-BPS_V02.0D_SP840", id).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
        try {
            assertEquals(version, merged.path("merge").path("from").get(0).asText());
            JsonNode afterMerge = mapper.readTree(mvc.perform(get(ledger)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsByteArray());
            assertEquals(beforeMerge, afterMerge);
        } finally {
            mvc.perform(delete("/api/release/prepared/" + merged.path("token").asText())).andExpect(status().isNoContent());
        }
    }

    @Test void dfileConflictRulesDoNotRejectOtherModules() throws Exception {
        String sql = "INSERT INTO wttfunction(funcid,functype,entry) VALUES ('9403','4','other');";
        String batch = "SP海外规则隔离测试";
        String first = register("T-BPS_V02.0H_B838", batch, ExecutionArchiveReaderTest.zip("01-first.sql", sql));
        String second = register("T-BPS_V02.0H_B839", batch, ExecutionArchiveReaderTest.zip("02-second.sql", sql));
        JsonNode merged = mapper.readTree(merge("T-BPS_V02.0H_SP838", first, second).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
        mvc.perform(delete("/api/release/prepared/" + merged.path("token").asText())).andExpect(status().isNoContent());
    }

    private long currentRevision(String id) throws Exception {
        return mapper.readTree(mvc.perform(get("/api/workstation/versions/"+id+"/changes")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray()).get("revision").asLong();
    }

    private org.springframework.test.web.servlet.ResultActions registerPrepared(String token) throws Exception {
        return mvc.perform(post("/api/workstation/versions").contentType("application/json")
                .content(mapper.writeValueAsBytes(Collections.singletonMap("token",token))));
    }

    private void toggleVoid(String id,String action) throws Exception {
        mvc.perform(post("/api/workstation/versions/"+id+"/"+action).contentType("application/json")
                .content(mapper.writeValueAsBytes(Collections.singletonMap("revision",currentRevision(id))))).andExpect(status().isOk());
    }

    @Test void staleSpRegistrationRechecksVoidedSourceButAnAlreadyRegisteredTokenRemainsIdempotent() throws Exception {
        String source=register("T-BPS_V02.0D_B891","SP来源作废测试",ExecutionArchiveReaderTest.zip("feature.sql","SELECT 1;"));
        JsonNode prepared=mapper.readTree(merge("T-BPS_V02.0D_SP891",source).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        String token=prepared.get("token").asText();
        assertEquals(source,prepared.get("packaging").get("mergedFromIds").get(0).asText());
        toggleVoid(source,"void");
        String error=registerPrepared(token).andExpect(status().isConflict()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(error.contains("B891")&&error.contains("已作废")&&error.contains("重新合并"),error);
        toggleVoid(source,"restore");
        JsonNode registered=mapper.readTree(registerPrepared(token).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        toggleVoid(source,"void");
        JsonNode retried=mapper.readTree(registerPrepared(token).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertEquals(registered.get("id"),retried.get("id"));
    }

    @Test void staleSpCannotRegisterAfterDeletedSourceIsRecreatedWithTheSameVersionNumber() throws Exception {
        String version="T-BPS_V02.0D_B892",batch="SP来源删除测试";
        String original=register(version,batch,ExecutionArchiveReaderTest.zip("feature.sql","SELECT 2;"));
        JsonNode prepared=mapper.readTree(merge("T-BPS_V02.0D_SP892",original).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        mvc.perform(delete("/api/workstation/versions/"+original).param("revision",Long.toString(currentRevision(original)))).andExpect(status().isNoContent());
        String replacement=register(version,batch,ExecutionArchiveReaderTest.zip("feature.sql","SELECT 3;"));
        assertNotEquals(original,replacement);
        String error=registerPrepared(prepared.get("token").asText()).andExpect(status().isConflict())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(error.contains(version)&&error.contains("已删除")&&error.contains("重新合并"),error);
    }
}
