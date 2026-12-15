package com.autopack;

import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Batch view: relations between supplements, SQL differences, skipped versions and production tasks. */
@SpringBootTest @AutoConfigureMockMvc
class ReleaseBatchTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    private String register(String version,String batch,byte[] code) throws Exception {
        MockMultipartHttpServletRequestBuilder request=multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(code));
        request.param("version",version).param("batchNo",batch).param("environment","T2");
        JsonNode prepared=mapper.readTree(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        JsonNode record=mapper.readTree(mvc.perform(post("/api/workstation/versions").contentType("application/json").content("{\"token\":\""+prepared.get("token").asText()+"\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        return record.get("id").asText();
    }
    private JsonNode batch(String batchNo) throws Exception {
        JsonNode all=mapper.readTree(mvc.perform(get("/api/workstation/batches")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        for(JsonNode item:all)if(batchNo.equals(item.get("batchNo").asText()))return item;
        throw new AssertionError("batch not listed: "+batchNo);
    }
    private JsonNode node(JsonNode batch,String id) {for(JsonNode item:batch.get("versions"))if(id.equals(item.get("id").asText()))return item;throw new AssertionError("version not in chain: "+id);}
    private org.springframework.test.web.servlet.ResultActions merge(String version,String... ids) throws Exception {
        StringBuilder list=new StringBuilder();for(String id:ids){if(list.length()>0)list.append(',');list.append('"').append(id).append('"');}
        return mvc.perform(post("/api/release/merge").contentType("application/json").content("{\"version\":\""+version+"\",\"versionIds\":["+list+"]}"));
    }
    private void relation(String id,String value) throws Exception {mvc.perform(put("/api/workstation/versions/"+id+"/relation").contentType("application/json").content("{\"relation\":\""+value+"\"}")).andExpect(status().isOk());}

    private void setVoided(String id,boolean voided) throws Exception {
        String url="/api/workstation/versions/"+id;
        long revision=mapper.readTree(mvc.perform(get(url+"/changes")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray()).get("revision").asLong();
        mvc.perform(post(url+(voided?"/void":"/restore")).contentType("application/json")
                .content("{\"revision\":"+revision+"}")).andExpect(status().isOk());
    }

    @Test void voidedFeaturesRemainRecoverableAndOverridesOnlyApplyToTheReviewedPredecessor() throws Exception {
        String batchNo="B作废恢复回归", base="T-BPS_V02.0D_B886";
        String first=register(base,batchNo,ExecutionArchiveReaderTest.zip("same.sql","SELECT 1;"));
        String last=register(base+".10",batchNo,ExecutionArchiveReaderTest.zip("same.sql","SELECT 10;"));
        String middle=register(base+".2",batchNo,ExecutionArchiveReaderTest.zip("same.sql","SELECT 2;"));
        String ptf=register("T-BPS_V02.0D_PTF886",batchNo,ExecutionArchiveReaderTest.zip("p.sql","SELECT 3;"));
        String sp=register("T-BPS_V02.0D_SP886",batchNo,ExecutionArchiveReaderTest.zip("s.sql","SELECT 4;"));
        relation(last,"override");
        assertTrue(node(batch(batchNo),middle).get("skipped").asBoolean());

        setVoided(middle,true);
        JsonNode changed=batch(batchNo);
        assertEquals(middle,changed.get("voidedVersions").get(0).get("id").asText());
        assertEquals(base,node(changed,last).get("predecessor").asText());
        assertEquals("pending",node(changed,last).get("relation").asText());
        assertFalse(node(changed,first).get("skipped").asBoolean());
        assertEquals(0,changed.get("skippedCount").asInt());
        merge("T-BPS_V02.0D_SP887",middle).andExpect(status().isBadRequest());

        setVoided(middle,false);
        JsonNode restored=batch(batchNo);
        assertEquals(0,restored.get("voidedVersions").size());
        assertEquals(base+".2",node(restored,last).get("predecessor").asText());
        assertEquals("override",node(restored,last).get("relation").asText());
        assertTrue(node(restored,middle).get("skipped").asBoolean());

        for(String id:new String[]{last,first,middle,ptf,sp})setVoided(id,true);
        JsonNode empty=batch(batchNo);
        assertTrue(empty.get("versions").isEmpty());
        assertEquals(0,empty.get("pendingCount").asInt());
        assertEquals(0,empty.get("skippedCount").asInt());
        assertTrue(empty.get("mergedVersions").isEmpty());
        JsonNode archived=empty.get("voidedVersions");
        assertEquals(java.util.Arrays.asList(first,middle,last),archived.findValuesAsText("id"));
        for(JsonNode row:archived){
            assertTrue(row.get("voided").asBoolean());
            assertFalse(row.get("published").asBoolean());
            assertTrue(row.get("voidedAt").isTextual());
            assertEquals(batchNo,row.get("batchNo").asText());
            assertEquals("DFILE",row.get("module").asText());
        }
        setVoided(middle,false);
        assertEquals("first",node(batch(batchNo),middle).get("relation").asText());
    }

    @Test void supplementsWithoutSharedChangesAreIncrementsAndFormattingOnlyChangesAreNotConflicts() throws Exception {
        String first=register("T-BPS_V02.0D_B81","2801批次",ExecutionArchiveReaderTest.zip("a.sql","SELECT :one;","c.sql","SELECT :keep;"));
        String second=register("T-BPS_V02.0D_B81.1","2801批次",ExecutionArchiveReaderTest.zip("b.sql","SELECT :two;","c.sql","SELECT   :keep ;  -- reformatted\n"));
        JsonNode batch=batch("2801批次");
        assertEquals("first",node(batch,first).get("relation").asText());
        JsonNode supplement=node(batch,second);
        assertEquals("increment",supplement.get("relation").asText());assertEquals("auto",supplement.get("relationSource").asText());assertEquals(0,supplement.get("conflicts").size());
        assertEquals(0,batch.get("pendingCount").asInt());
        merge("T-BPS_V02.0D_SP81",first,second).andExpect(status().isOk());
    }

    @Test void differingSqlIsListedForReviewAndOverrideSkipsThePreviousVersion() throws Exception {
        String first=register("T-BPS_V02.0D_B82","2802批次",ExecutionArchiveReaderTest.zip("a.sql","INSERT INTO t VALUES (1);\nUPDATE t SET v='a;b' WHERE id=1;"));
        String second=register("T-BPS_V02.0D_B82.1","2802批次",ExecutionArchiveReaderTest.zip("a.sql","INSERT INTO t VALUES (1);\nUPDATE t SET v='c' WHERE id=1;\nDELETE FROM t WHERE id=9;"));
        JsonNode batch=batch("2802批次");JsonNode supplement=node(batch,second);
        assertEquals("pending",supplement.get("relation").asText());assertEquals(1,batch.get("pendingCount").asInt());
        JsonNode diff=supplement.get("conflicts").get(0);
        assertEquals("a.sql",diff.get("name").asText());assertEquals("sql",diff.get("kind").asText());
        assertEquals(1,diff.get("removed").size());assertEquals(2,diff.get("added").size());
        assertTrue(diff.get("removed").get(0).asText().contains("'a;b'"));
        merge("T-BPS_V02.0D_SP82",first,second).andExpect(status().isBadRequest());

        relation(second,"override");
        batch=batch("2802批次");
        assertTrue(node(batch,first).get("skipped").asBoolean());assertEquals("T-BPS_V02.0D_B82.1",node(batch,first).get("skippedBy").asText());
        assertEquals("override",node(batch,second).get("relation").asText());assertEquals("manual",node(batch,second).get("relationSource").asText());
        merge("T-BPS_V02.0D_SP82",first,second).andExpect(status().isBadRequest());
        JsonNode merged=mapper.readTree(merge("T-BPS_V02.0D_SP82",second).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        try{assertEquals(1,merged.get("merge").get("fileCount").asInt());}
        finally{mvc.perform(delete("/api/release/prepared/"+merged.get("token").asText()));}
    }

    private String addTask(String batchNo,String no,String name) throws Exception {
        JsonNode ledger=mapper.readTree(mvc.perform(post("/api/workstation/tasks").contentType("application/json").content(mapper.writeValueAsString(task(batchNo,no,name))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        for(JsonNode task:ledger.get("tasks"))if(no.equals(task.get("taskNo").asText()))return task.get("id").asText();
        throw new AssertionError("task not added: "+no);
    }
    private static java.util.Map<String,String> task(String batchNo,String no,String name){java.util.Map<String,String> task=new java.util.LinkedHashMap<>();task.put("batchNo",batchNo);task.put("taskNo",no);task.put("name",name);return task;}

    @Test void batchTasksComeFromTheProductionTaskLedgerAndLinksFollowEditsAndPlannedDateIsOptional() throws Exception {
        String id=register("T-BPS_V02.0D_B83","2803批次",ExecutionArchiveReaderTest.zip("a.sql","SELECT :one;"));
        String module=batch("2803批次").get("module").asText();String path="/api/workstation/batches/"+module+"/2803批次";
        addTask("2803批次","M-283-1","国内上传");String second=addTask("2803批次","M-283-2","网关路由");addTask("2804批次","M-284-1","其他批次");
        mvc.perform(post("/api/workstation/tasks").contentType("application/json").content(mapper.writeValueAsString(task("2803批次","M-283-1","重复")))).andExpect(status().isBadRequest());
        JsonNode tasks=batch("2803批次").get("tasks");
        assertEquals(2,tasks.size());assertEquals("M-283-1",tasks.get(0).get("no").asText());assertTrue(tasks.get(0).get("inBatch").asBoolean());
        // A version may link tasks of another batch; they are listed after the batch's own tasks.
        mvc.perform(put("/api/workstation/versions/"+id+"/tasks").contentType("application/json").content("{\"taskNos\":[\"M-283-2\",\"M-284-1\"]}")).andExpect(status().isOk());
        mvc.perform(put("/api/workstation/versions/"+id+"/tasks").contentType("application/json").content("{\"taskNos\":[\"NOPE\"]}")).andExpect(status().isBadRequest());
        tasks=batch("2803批次").get("tasks");assertEquals(3,tasks.size());assertFalse(tasks.get(2).get("inBatch").asBoolean());
        // Renaming a task number carries over to the linked version; deleting a task keeps the link, shown as deleted.
        mvc.perform(put("/api/workstation/tasks/"+second).contentType("application/json").content(mapper.writeValueAsString(task("2803批次","M-283-20","网关路由")))).andExpect(status().isOk());
        assertEquals("M-283-20",node(batch("2803批次"),id).get("taskNos").get(0).asText());
        mvc.perform(delete("/api/workstation/tasks/"+second)).andExpect(status().isOk());
        JsonNode linked=node(batch("2803批次"),id).get("taskNos");assertEquals(2,linked.size());
        boolean deleted=false;for(JsonNode task:batch("2803批次").get("tasks"))if("M-283-20".equals(task.get("no").asText()))deleted=task.get("deleted").asBoolean();assertTrue(deleted);
        assertTrue(batch("2803批次").get("plannedDate").isNull());
        mvc.perform(put(path).contentType("application/json").content("{\"plannedDate\":\"2026-12-20\"}")).andExpect(status().isOk());
        assertEquals("2026-12-20",batch("2803批次").get("plannedDate").asText());
        mvc.perform(put(path).contentType("application/json").content("{\"plannedDate\":\"12/20\"}")).andExpect(status().isBadRequest());
        mvc.perform(put(path).contentType("application/json").content("{\"plannedDate\":\"\"}")).andExpect(status().isOk());
        assertTrue(batch("2803批次").get("plannedDate").isNull());
    }

    @Test void registeringLinksTasksAndRefusesUnknownNumbers() throws Exception {
        addTask("2805批次","M-285-1","登记时关联");
        MockMultipartHttpServletRequestBuilder request=multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(ExecutionArchiveReaderTest.zip("b.sql","SELECT 1;")));
        request.param("version","T-BPS_V02.0D_B85").param("batchNo","2805批次").param("environment","T1");
        String token=mapper.readTree(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).get("token").asText();
        mvc.perform(post("/api/workstation/versions").contentType("application/json").content("{\"token\":\""+token+"\",\"taskNos\":[\"M-NOPE\"]}")).andExpect(status().isBadRequest());
        JsonNode record=mapper.readTree(mvc.perform(post("/api/workstation/versions").contentType("application/json").content("{\"token\":\""+token+"\",\"taskNos\":[\"M-285-1\"]}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertEquals("M-285-1",record.get("taskNos").get(0).asText());
    }
}
