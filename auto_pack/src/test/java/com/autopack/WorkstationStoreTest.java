package com.autopack;

import com.autopack.service.*;
import com.autopack.service.WorkstationModel.*;
import com.autopack.util.XlsxTables;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.*;
import org.springframework.web.server.ResponseStatusException;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkstationStoreTest {
    @TempDir Path root;
    private final ObjectMapper mapper=new ObjectMapper();private WorkstationStore store;private InterfaceCatalogService catalog;private WorkstationPackageReader reader;private byte[] baselineBytes;
    @BeforeEach void setup() throws Exception {catalog=new InterfaceCatalogService(mapper);reader=new WorkstationPackageReader(mapper,new InterfaceSqlParser());store=new WorkstationStore(root.resolve("data").toString(),mapper,catalog,reader);}
    @AfterEach void close() throws Exception {store.close();}
    private void baseline() throws Exception {baselineBytes=WorkstationFixtures.baseline();store.importBaseline("DFILE",new MockMultipartFile("file","初版.xlsx","application/octet-stream",baselineBytes));}
    @Test void overseasSummaryPublishesOnlyDetailsWithTheMappedSystemName() throws Exception {
        byte[] xlsx=XlsxTables.build("全球统一支付平台",Arrays.asList("系统标识","文件类型","申请渠道"),
                Collections.singletonList(Arrays.asList("32","BPMT","C.WEB渠道+自动转发渠道")));
        ImportPlan preview=store.prepareImport("OFILE","海外初版.xlsx",xlsx);
        assertTrue(preview.getWarnings().isEmpty());
        Map<String,Object> result=store.confirmImport("OFILE",preview.getToken(),preview.getRevision());
        Entry row=(Entry)((List<?>)result.get("entries")).get(0);
        assertEquals("32BPMT",row.getApsysid());
        assertEquals("GUPP",row.getSystemGroup());
        assertEquals("C.WEB渠道+自动转发渠道",row.getFields().get("申请渠道"));
        assertEquals(Collections.emptyList(),result.get("forward"));
        assertEquals(Collections.emptyList(),result.get("permissions"));
    }
    private Map<String,Object> register(int number,String sql) throws Exception {
        return register(number,sql,false);
    }
    private Map<String,Object> register(int number,String sql,boolean privateMetadata) throws Exception {
        return register(number, "B"+number, sql, privateMetadata);
    }
    private Map<String,Object> register(int number,String suffix,String sql,boolean privateMetadata) throws Exception {
        String version="T-BPS_V02.0D_"+suffix;Path temporary=Files.createDirectory(root.resolve("input-"+number));Path file=temporary.resolve("release.zip");
        Map<String,Object> info=new LinkedHashMap<>();info.put("version",Collections.singletonMap("version",version));info.put("batchNo","27年1月独立批次");info.put("environment",number%2==0?"T1":"T5");info.put("sqlFiles",Collections.singletonList("a.sql"));
        byte[] sqlZip=zip(Collections.singletonMap("sqls/dml/a.sql",sql.getBytes(StandardCharsets.UTF_8)));Map<String,byte[]> entries=new LinkedHashMap<>();
        if(privateMetadata)Files.write(temporary.resolve("release-info.json"),mapper.writeValueAsBytes(info));else entries.put(version+"/exe/release-info.json",mapper.writeValueAsBytes(info));
        entries.put((privateMetadata?"":version+"/")+"exe/script/version_sql_27_1.zip",sqlZip);Files.write(file,zip(entries));
        try(ReleasePackService.ReleaseFile release=new ReleasePackService.ReleaseFile(file,version+".zip",null)){return store.register(UUID.randomUUID().toString(),release);}
    }
    private byte[] zip(Map<String,byte[]> entries) throws Exception {ByteArrayOutputStream output=new ByteArrayOutputStream();try(ZipOutputStream zip=new ZipOutputStream(output)){for(Map.Entry<String,byte[]> entry:entries.entrySet()){zip.putNextEntry(new ZipEntry(entry.getKey()));zip.write(entry.getValue());zip.closeEntry();}}return output.toByteArray();}
    private String id(Map<String,Object> record){return record.get("id").toString();}
    private long revision(){return ((Number)store.summary("DFILE",true).get("revision")).longValue();}
    @SuppressWarnings("unchecked") private List<Entry> entries(){return (List<Entry>)store.summary("DFILE",true).get("entries");}
    private Entry entry(String id){return entries().stream().filter(entry->entry.getApsysid().equals(id)).findFirst().orElse(null);}
    private PublishRequest request(String id,Map<String,Map<String,String>> overrides){PublishRequest request=new PublishRequest();request.setRevision(store.preview(id).getRevision());request.setOverrides(overrides);return request;}
    private Map<String,Map<String,String>> metadata(String id){Map<String,String> row=new LinkedHashMap<>();row.put("文件名称","新增测试文件");row.put("申请渠道","C.WEB渠道+自动转发渠道");return Collections.singletonMap(id,row);}

    private ProductionTask task(String number,String batch) {
        ProductionTask task=new ProductionTask();task.setTaskNo(number);task.setBatchNo(batch);task.setName("文件传输");return task;
    }
    @SuppressWarnings("unchecked")
    private List<TaskBatchWarning> batchWarnings(Map<String,Object> response) {
        return (List<TaskBatchWarning>)response.get("taskBatchWarnings");
    }
    private void editVersionBatch(String id,String batch) throws Exception {
        VersionUpdate edit=new VersionUpdate();edit.setId(id);edit.setBatchNo(batch);
        store.updateVersions(revision(),Collections.singletonList(edit));
    }

    @Test void changedTaskBatchWarnsForEachLinkedPublishedVersionUntilResolved() throws Exception {
        String number="M-1";
        store.addProductionTask(task(number,"2701"));
        String taskId=store.taskLedger().getTasks().get(0).getId();
        String feature=id(register(901,"SELECT 1;"));
        String formal=id(register(902,"SP902","SELECT 1;",false));
        String unpublished=id(register(903,"PTF903","SELECT 1;",false));
        String alreadyAligned=id(register(904,"SP904","SELECT 1;",false));
        for(String id:Arrays.asList(feature,formal,unpublished,alreadyAligned)) {
            store.setVersionTasks(id,Collections.singletonList(number));
            editVersionBatch(id,id.equals(alreadyAligned)?"2702":"2701");
            if(!id.equals(unpublished))store.publish(id,request(id,Collections.emptyMap()));
        }
        // Creating links, publishing, or just editing a task name does not report historical differences.
        ProductionTask renamed=task(number,"2701");renamed.setName("新名称");
        assertTrue(batchWarnings(store.updateProductionTask(taskId,renamed)).isEmpty());
        List<TaskBatchWarning> alerts=batchWarnings(store.updateProductionTask(taskId,task("M-9","2702")));
        assertEquals(2,alerts.size());
        Set<String> versionIds=new HashSet<>();
        for(TaskBatchWarning alert:alerts) {
            versionIds.add(alert.getVersionId());
            assertEquals("M-9",alert.getTaskNo());assertEquals(taskId,alert.getTaskId());
            assertEquals("2701",alert.getPreviousBatchNo());assertEquals("2702",alert.getNewBatchNo());
            assertEquals("2701",alert.getVersionBatchNo());
            assertEquals(alert.getVersionId().equals(feature)?"T-BPS_V02.0D_B901":"T-BPS_V02.0D_SP902",alert.getVersion());
        }
        assertEquals(new HashSet<>(Arrays.asList(feature,formal)),versionIds);
        TaskUpdate edit=new TaskUpdate();edit.setId(taskId);edit.setFields(Collections.singletonMap("batchNo","2703"));
        assertEquals(3,batchWarnings(store.updateProductionTasks(Collections.singletonList(edit))).size());
        store.close();store=new WorkstationStore(root.resolve("data").toString(),mapper,catalog,reader);
        List<TaskBatchWarning> persisted=batchWarnings(store.productionTasks());
        assertEquals(3,persisted.size());
        for(TaskBatchWarning alert:persisted) {
            assertEquals("2702",alert.getPreviousBatchNo());assertEquals("2703",alert.getNewBatchNo());
        }
        editVersionBatch(feature,"2703");
        assertEquals(2,batchWarnings(store.productionTasks()).size());
        store.setVersionTasks(formal,Collections.emptyList());
        store.setVersionTasks(formal,Collections.singletonList("M-9"));
        assertEquals(alreadyAligned,batchWarnings(store.productionTasks()).get(0).getVersionId());
        store.revoke(alreadyAligned,revision());
        store.publish(alreadyAligned,request(alreadyAligned,Collections.emptyMap()));
        assertTrue(batchWarnings(store.productionTasks()).isEmpty());
    }

    private void writeTaskSheet(Path file,String batch) throws Exception {
        Files.write(file,XlsxTables.build("已排期",Arrays.asList("批次","任务编号","任务名称"),
                Collections.singletonList(Arrays.asList(batch,"M-1","文件传输"))));
    }

    @Test void documentChangesCreateRemindersOnlyOnApplyAndSurviveUnchangedSyncs() throws Exception {
        Path file=root.resolve("tasks.xlsx");
        DocumentSettings settings=new DocumentSettings(root.resolve("data").toString(),mapper,"","tasks.xlsx",true);
        DocumentSettings.Update local=new DocumentSettings.Update();local.setType("file");local.setFile(file.toString());local.setAutoSync(true);
        writeTaskSheet(file,"2701");settings.update(DocumentSettings.TASKS,local);
        DocumentSyncService sync=new DocumentSyncService(settings,new DocumentFetcher(),new ProductionTaskParser(),store);
        assertTrue(batchWarnings(sync.syncTasks()).isEmpty());
        String id=id(register(911,"SP911","SELECT 1;",false));
        store.setVersionTasks(id,Collections.singletonList("M-1"));editVersionBatch(id,"2701");
        store.publish(id,request(id,Collections.emptyMap()));
        writeTaskSheet(file,"2702");
        String token=(String)sync.compare(DocumentSettings.TASKS).get("token");
        assertTrue(batchWarnings(store.productionTasks()).isEmpty());
        List<TaskBatchWarning> first=batchWarnings(sync.apply(DocumentSettings.TASKS,token));
        assertEquals(1,first.size());assertEquals("2701",first.get(0).getPreviousBatchNo());
        List<TaskBatchWarning> same=batchWarnings(sync.syncTasks());
        assertEquals(1,same.size());assertEquals("2701",same.get(0).getPreviousBatchNo());
        assertEquals(store.taskLedger().getTasks().get(0).getId(),same.get(0).getTaskId());
        writeTaskSheet(file,"2703");sync.scheduled();
        List<TaskBatchWarning> scheduled=batchWarnings(store.productionTasks());
        assertEquals(1,scheduled.size());assertEquals("2702",scheduled.get(0).getPreviousBatchNo());
        assertEquals("2703",scheduled.get(0).getNewBatchNo());assertEquals("2701",scheduled.get(0).getVersionBatchNo());
        writeTaskSheet(file,"2701");sync.scheduled();
        assertTrue(batchWarnings(store.productionTasks()).isEmpty());
    }

    @Test void formalAndPatchReleasesOnlyRecordStatusAndDoNotRequireABaseline() throws Exception {
        String sp=id(register(801,"SP80.1","UPDATE wttfileregexp SET fileregexp=now() WHERE apsysid='01OLD';",true));
        String ptf=id(register(802,"PTF80","INSERT INTO wttfileregexp(apsysid) VALUES('01NEW');",false));
        for(String id:Arrays.asList(sp,ptf)) {
            Plan plan=store.preview(id);
            assertEquals(false,plan.getVersion().get("updatesInterfaces"));
            assertFalse(plan.isBaselineRequired());assertFalse(plan.isBlocked());
            assertTrue(plan.getChanges().isEmpty());assertTrue(plan.getOperations().isEmpty());assertTrue(plan.getIssues().isEmpty());
            PublishRequest request=request(id,Collections.emptyMap());
            assertEquals(true,store.publish(id,request).get("published"));
            long revision=revision();
            store.publish(id,request);assertEquals(revision,revision());
        }
        store.close();store=new WorkstationStore(root.resolve("data").toString(),mapper,catalog,reader);
        // Both status-only records can coexist without replay sequences and a baseline can still be installed.
        baseline();
        List<Entry> before=entries();
        for(String id:Arrays.asList(sp,ptf)) {
            assertEquals(false,store.preview(id).getVersion().get("updatesInterfaces"));
            assertEquals(false,store.revoke(id,revision()).get("published"));
            assertEquals(before,entries());
        }
    }

    @Test void featureSupplementsUpdateTheLedgerOnceEvenIfFormalAndPatchPackagesContainTheirSql() throws Exception {
        baseline();List<Entry> initial=entries();
        String sql="INSERT INTO wttfileregexp(apsysid,fileregexp) VALUES ('01NEW','^new$');";
        String feature=id(register(803,"B80.1",sql,false));
        String formal=id(register(804,"SP80",sql,false));
        String patch=id(register(805,"PTF80.1",sql,false));
        assertEquals(true,store.preview(feature).getVersion().get("updatesInterfaces"));
        store.publish(feature,request(feature,metadata("01NEW")));
        List<Entry> featureLedger=entries();
        for(String id:Arrays.asList(formal,patch)){
            assertTrue(store.preview(id).getErrors().isEmpty());
            store.publish(id,request(id,Collections.emptyMap()));
            assertEquals(featureLedger,entries());
            VersionUpdate edit = new VersionUpdate();
            edit.setId(id);edit.setBatchNo("2702");
            store.updateVersions(revision(),Collections.singletonList(edit));
            assertEquals(featureLedger,entries());
        }
        store.revoke(patch,revision());
        assertEquals(featureLedger,entries());
        store.revoke(feature,revision());
        assertEquals(initial,entries());
        assertEquals(true,store.preview(formal).getVersion().get("published"));
    }

    @Test void publishedLegacyFormalReleaseKeepsItsLedgerEventUntilExplicitlyRevoked() throws Exception {
        baseline();
        String id=id(register(806,"UPDATE wttfileregexp SET reserved2='11-12' WHERE apsysid='01OLD';"));
        store.publish(id,request(id,Collections.emptyMap()));
        store.close();
        Path index=root.resolve("data/index.json");
        com.fasterxml.jackson.databind.node.ObjectNode saved=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(index.toFile());
        com.fasterxml.jackson.databind.node.ObjectNode version=(com.fasterxml.jackson.databind.node.ObjectNode)saved.get("versions").get(id);
        version.put("version","T-BPS_V02.0D_SP80");
        version.remove("statusOnlyPublication");
        mapper.writeValue(index.toFile(),saved);
        store=new WorkstationStore(root.resolve("data").toString(),mapper,catalog,reader);
        assertEquals("11-12",entry("01OLD").getFields().get("营业时间"));
        assertEquals(true,store.preview(id).getVersion().get("updatesInterfaces"));
        assertEquals(1,store.preview(id).getChanges().size());
        assertEquals(false,store.revoke(id,revision()).get("updatesInterfaces"));
        assertEquals("08-18",entry("01OLD").getFields().get("营业时间"));
        store.publish(id,request(id,Collections.emptyMap()));
        assertEquals("08-18",entry("01OLD").getFields().get("营业时间"));
        assertTrue(store.preview(id).getChanges().isEmpty());
    }
    @Test void privateMetadataSurvivesSourceCleanupAndRestartWithoutEnteringTheDownload() throws Exception {
        String id=id(register(92,"UPDATE wttfileregexp SET reserved2='new' WHERE apsysid='01OLD';",true));
        assertFalse(Files.exists(root.resolve("input-92")));assertTrue(Files.isRegularFile(root.resolve("data/versions/"+id+"/release-info.json")));
        MockHttpServletResponse before=new MockHttpServletResponse();store.download(id,before);byte[] bytes=before.getContentAsByteArray();
        assertTrue(ZipTestUtils.entries(bytes).keySet().stream().noneMatch(name->name.endsWith(".json")));
        store.close();store=new WorkstationStore(root.resolve("data").toString(),mapper,catalog,reader);
        assertEquals("T-BPS_V02.0D_B92",store.versions().get(0).get("version"));
        MockHttpServletResponse after=new MockHttpServletResponse();store.download(id,after);assertArrayEquals(bytes,after.getContentAsByteArray());
    }

    @Test void initialImportPreservesMergedIdentifiersStrikesLeadingZerosAndAutomaticChannelRules() throws Exception {
        baseline();assertEquals(3,entries().size());assertEquals("PE",entry("01FORWARD").getSystemCode());assertTrue(entry("01DELETED").isDeleted());
        assertEquals(Collections.singletonList("0738"),entry("01OLD").getPermissionIds());assertTrue(entry("01FORWARD").getPermissionIds().isEmpty());
        assertEquals(2,((List<?>)store.summary("DFILE",true).get("forward")).size());assertEquals(1,((List<?>)store.summary("DFILE",true).get("permissions")).size());assertArrayEquals(baselineBytes,store.baseline("DFILE"));
    }
    @Test void previewSeparatesBlockingErrorsFromMetadataTheUserCanFillOnThePage() throws Exception {
        String duplicate = id(register(501,"INSERT INTO wttfileregexp(apsysid) VALUES('01OLD');"));
        assertTrue(store.preview(duplicate).isBlocked());
        baseline();
        assertTrue(store.preview(duplicate).isBlocked());
        String missingName = id(register(502,"INSERT INTO wttfileregexp(apsysid) VALUES('01NEWT');"));
        Plan editable = store.preview(missingName);
        assertFalse(editable.isBlocked());
        assertFalse(editable.getErrors().isEmpty());
    }
    @Test void anUnpublishedLegacyRecordIsRecheckedFromItsArchiveBeforePreviewAndPublish() throws Exception {
        baseline();
        String id = id(register(550, "UPDATE wttfileregexp SET fileregexp='^new-rule$' WHERE apsysid='01OLD';", true));
        store.close();
        Path index = root.resolve("data/index.json");
        com.fasterxml.jackson.databind.node.ObjectNode saved = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(index.toFile());
        com.fasterxml.jackson.databind.node.ObjectNode record = (com.fasterxml.jackson.databind.node.ObjectNode) saved.get("versions").get(id);
        record.remove("dfileAnalysisVersion");
        record.putArray("operations");
        record.putArray("issues").addObject().put("message", "旧解析结果");
        mapper.writeValue(index.toFile(), saved);
        store = new WorkstationStore(root.resolve("data").toString(), mapper, catalog, reader);
        long revisionBefore = revision();
        Plan plan = store.preview(id);
        assertFalse(plan.isBlocked());
        assertEquals(1, plan.getChanges().size());
        assertEquals(revisionBefore, revision());
        assertNotEquals("^new-rule$", entry("01OLD").getFields().get("文本正则"));
        PublishRequest confirm = new PublishRequest();
        confirm.setRevision(revisionBefore);
        store.publish(id, confirm);
        assertEquals("^new-rule$", entry("01OLD").getFields().get("文本正则"));
    }
    @Test void directlyRegisteredPackageCannotPublishDuplicateMenuKeys() throws Exception {
        baseline();
        String id = id(register(552, "INSERT INTO wttrolefuncrelation(roleid,funcid,adminflag) VALUES ('999999','0190','1');\n"
                + "INSERT INTO wttrolefuncrelation(roleid,funcid,adminflag) VALUES ('999999','0190','1');"));
        Plan plan = store.preview(id);
        assertTrue(plan.isBlocked());
        assertTrue(plan.getErrors().stream().anyMatch(message -> message.contains("0190") && message.contains("第 2 行")));
        assertThrows(IllegalArgumentException.class, () -> store.publish(id, request(id, Collections.emptyMap())));
    }
    @Test void publicationIsReviewedAtomicIdempotentAndRevokeRestoresTheInitialProductionInventory() throws Exception {
        baseline();List<Entry> initial=entries();Map<String,Object> registered=register(31,"UPDATE wttfileregexp SET fileregexp='^changed$',reserved2='09-17' WHERE apsysid='01OLD';DELETE FROM wttfileregexp WHERE apsysid='01FORWARD';INSERT INTO wttfileregexp(apsysid,fileregexp,reserved2) VALUES('01NEW','^new$','全天');INSERT INTO wttfunction(funcid,funcgrpid,entry) VALUES('0740','91','NEW上传');");String id=id(registered);
        assertFalse((Boolean)registered.get("published"));assertEquals(initial,entries());assertEquals(3,store.preview(id).getChanges().size());assertFalse(store.preview(id).getErrors().isEmpty());
        assertThrows(IllegalArgumentException.class,()->store.publish(id,request(id,Collections.emptyMap())));assertEquals(initial,entries());
        PublishRequest request=request(id,metadata("01NEW"));store.publish(id,request);assertEquals("^changed$",entry("01OLD").getFields().get("文本正则"));assertTrue(entry("01FORWARD").isDeleted());assertEquals(Collections.singletonList("0740"),entry("01NEW").getPermissionIds());
        long after=revision();store.publish(id,request);assertEquals(after,revision());assertNull(store.summary("OFILE",true).get("baseline"));
        assertEquals(409,assertThrows(ResponseStatusException.class,()->store.importBaseline("DFILE",new MockMultipartFile("file","x.xlsx","application/octet-stream",WorkstationFixtures.baseline()))).getRawStatusCode());
        store.revoke(id,after);assertEquals(initial,entries());long undone=revision();store.revoke(id,undone);assertEquals(undone,revision());
        assertThrows(ResponseStatusException.class,()->store.delete(id,revision()));
    }
    @Test void laterDependentVersionsBlockRevokeAndIndependentChangesRemainReplayable() throws Exception {
        baseline();String first=id(register(40,"INSERT INTO wttfileregexp(apsysid,fileregexp) VALUES('01NEW','^new$');"));store.publish(first,request(first,metadata("01NEW")));
        String second=id(register(41,"UPDATE wttfileregexp SET reserved2='10-12' WHERE apsysid='01NEW';"));store.publish(second,request(second,Collections.emptyMap()));
        long before=revision();assertEquals(409,assertThrows(ResponseStatusException.class,()->store.revoke(first,before)).getRawStatusCode());assertEquals(before,revision());assertEquals("10-12",entry("01NEW").getFields().get("营业时间"));
        store.revoke(second,revision());store.revoke(first,revision());assertNull(entry("01NEW"));
    }
    @Test void unsupportedSqlCannotPartiallyPublishAndCompletedPackagesSurviveStoreRestart() throws Exception {
        baseline();String broken=id(register(51,"UPDATE wttfileregexp SET reserved2='changed' WHERE apsysid='01OLD';DELETE FROM wttfileregexp WHERE apsysid LIKE '01%';"));
        assertFalse(store.preview(broken).getIssues().isEmpty());assertThrows(IllegalArgumentException.class,()->store.publish(broken,request(broken,Collections.emptyMap())));assertEquals("08-18",entry("01OLD").getFields().get("营业时间"));
        MockHttpServletResponse first=new MockHttpServletResponse();store.download(broken,first);byte[] bytes=first.getContentAsByteArray();assertTrue(bytes.length>0);
        assertThrows(IOException.class,()->new WorkstationStore(root.resolve("data").toString(),mapper,catalog,reader));
        store.close();store=new WorkstationStore(root.resolve("data").toString(),mapper,catalog,reader);MockHttpServletResponse second=new MockHttpServletResponse();store.download(broken,second);assertArrayEquals(bytes,second.getContentAsByteArray());assertEquals("08-18",entry("01OLD").getFields().get("营业时间"));
        store.delete(broken,revision());assertEquals(404,assertThrows(ResponseStatusException.class,()->store.preview(broken)).getRawStatusCode());
    }
    @Test void sharedConfigurationIdentifiersKeepEverySystemPermissionAndForwardingGroup() throws Exception {
        store.importBaseline("DFILE",new MockMultipartFile("file","共享初版.xlsx","application/octet-stream",WorkstationFixtures.sharedBaseline()));
        assertEquals(3,entries().size());assertEquals(2,entry("01OLD").getSystemNames().size());
        assertEquals(2,((List<?>)store.summary("DFILE",true).get("permissions")).size());assertEquals(4,((List<?>)store.summary("DFILE",true).get("forward")).size());
        String version=id(register(60,"UPDATE wttfunction SET entry='OLD新的中文名称' WHERE funcid='0738';"));store.publish(version,request(version,Collections.emptyMap()));
        assertEquals(2,((List<?>)store.summary("DFILE",true).get("permissions")).size());assertEquals("OLD新的中文名称",entry("01OLD").getPermissionNames().get("0738"));
        store.revoke(version,revision());assertEquals("OLD上传",entry("01OLD").getPermissionNames().get("0738"));
    }
    private ImportPlan importPreview(byte[] bytes) throws Exception {return store.prepareImport("DFILE",new MockMultipartFile("file","更新.xlsx","application/octet-stream",bytes));}

    @Test void editingSharedPermissionReplaysInOrderAndRejectsAnUnrelatedRow() throws Exception {
        store.importBaseline("DFILE", new MockMultipartFile("file", "shared.xlsx", "application/octet-stream", WorkstationFixtures.sharedBaseline()));
        FieldEdit edit = new FieldEdit();
        edit.setApsysid("01FORWARD");
        edit.setFuncid("0738");
        edit.getFields().put("权限分组ID", "008");
        edit.getFields().put("权限名称", "页面调整");
        long before = revision();
        assertThrows(IllegalArgumentException.class, () -> store.editInterfaces("DFILE", before, Collections.singletonList(edit)));
        edit.setApsysid("01OLD");
        edit.getFields().put("权限ID", "0001");
        assertThrows(IllegalArgumentException.class, () -> store.editInterfaces("DFILE", before, Collections.singletonList(edit)));
        edit.getFields().remove("权限ID");
        Map<String,Object> result = store.editInterfaces("DFILE", before, Collections.singletonList(edit));
        List<?> rows = (List<?>) result.get("permissions");
        assertEquals(2, rows.size());
        for (Object item : rows) {
            Map<?,?> permission = (Map<?,?>) item;
            assertEquals("0738", permission.get("funcid"));
            assertEquals("008", permission.get("funcgrpid"));
            assertEquals("页面调整", permission.get("entry"));
        }
        assertNotNull(entry("01OLD").getLastEditedAt());
        assertFalse(entry("01OLD").getFields().containsKey("权限名称"));
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> store.editInterfaces("DFILE", before, Collections.singletonList(edit))).getRawStatusCode());

        String version = id(register(62, "UPDATE wttfunction SET entry='新版本名称' WHERE funcid='0738';"));
        store.publish(version, request(version, Collections.emptyMap()));
        assertEquals("新版本名称", entry("01OLD").getPermissionNames().get("0738"));
        store.revoke(version, revision());
        store.close();
        store = new WorkstationStore(root.resolve("data").toString(), mapper, catalog, reader);
        assertEquals("页面调整", entry("01OLD").getPermissionNames().get("0738"));
        assertEquals("008", entry("01OLD").getPermissionGroups().get("0738"));
        ImportPlan later = importPreview(WorkstationFixtures.sharedBaseline());
        store.confirmImport("DFILE", later.getToken(), later.getRevision());
        assertEquals("OLD上传", entry("01OLD").getPermissionNames().get("0738"));
        assertEquals("91", entry("01OLD").getPermissionGroups().get("0738"));
    }

    @Test void forwardEditTargetsOnlyTheDisplayedSourceVariantAndUpdatesBothViews() throws Exception {
        store.importBaseline("DFILE", new MockMultipartFile("file", "shared.xlsx", "application/octet-stream", WorkstationFixtures.sharedBaseline()));
        List<?> before = (List<?>) store.summary("DFILE", false).get("forward");
        Entry shared = before.stream().map(Entry.class::cast).filter(row -> "共享系统".equals(row.getSystemName()) && "01OLD".equals(row.getApsysid())).findFirst().get();
        FieldEdit change = new FieldEdit();
        change.setApsysid(shared.getApsysid());
        change.setSheet(shared.getFields().get("_sheet"));
        change.setSourceRow(shared.getFields().get("_row"));
        change.getFields().put("文件名称", "指定系统的转发文件");
        store.editInterfaces("DFILE", revision(), Collections.singletonList(change));
        assertEquals(1, entry("01OLD").getVariants().stream().filter(row -> "指定系统的转发文件".equals(row.get("文件名称"))).count());
        List<?> after = (List<?>) store.summary("DFILE", false).get("forward");
        for (Object item : after) {
            Entry row = (Entry) item;
            if ("01OLD".equals(row.getApsysid())) assertEquals("共享系统".equals(row.getSystemName()) ? "指定系统的转发文件" : "原文件", row.getFields().get("文件名称"));
        }
    }

    @Test void permissionBatchMergesCompatibleValuesAndRejectsConflictsAtomically() throws Exception {
        store.importBaseline("DFILE", new MockMultipartFile("file", "shared.xlsx", "application/octet-stream", WorkstationFixtures.sharedBaseline()));
        FieldEdit group = new FieldEdit();
        group.setApsysid("01OLD");
        group.setFuncid("0738");
        group.getFields().put("权限分组ID", "007");
        FieldEdit name = new FieldEdit();
        name.setApsysid("01OLD");
        name.setFuncid("0738");
        name.getFields().put("权限分组ID", "006");
        name.getFields().put("权限名称", "共享权限名称");
        List<FieldEdit> request = Arrays.asList(group, name);
        long before = revision();
        String conflict = assertThrows(IllegalArgumentException.class, () -> store.editInterfaces("DFILE", before, request)).getMessage();
        assertTrue(conflict.contains("0738") && conflict.contains("权限分组ID"), conflict);
        assertEquals(before, revision());
        assertEquals("OLD上传", entry("01OLD").getPermissionNames().get("0738"));
        assertEquals("91", entry("01OLD").getPermissionGroups().get("0738"));

        name.getFields().put("权限分组ID", "007");
        name.setApsysid("01FORWARD");
        assertThrows(IllegalArgumentException.class, () -> store.editInterfaces("DFILE", before, request));
        assertEquals(before, revision());
        name.setApsysid("01OLD");
        List<?> rows = (List<?>) store.editInterfaces("DFILE", before, request).get("permissions");
        assertEquals(2, rows.size());
        for (Object item : rows) {
            Map<?,?> row = (Map<?,?>) item;
            assertEquals("0738", row.get("funcid"));
            assertEquals("007", row.get("funcgrpid"));
            assertEquals("共享权限名称", row.get("entry"));
        }
    }

    @Test void forwardBatchUsesEachSourceRowAndRejectsStaleOrInvalidTargetsTogether() throws Exception {
        store.importBaseline("DFILE", new MockMultipartFile("file", "shared.xlsx", "application/octet-stream", WorkstationFixtures.sharedBaseline()));
        List<FieldEdit> request = new ArrayList<>();
        Map<String,String> expected = new HashMap<>();
        for (Map<String,String> source : entry("01OLD").getVariants()) {
            FieldEdit item = new FieldEdit();
            item.setApsysid("01OLD");
            item.setSheet(source.get("_sheet"));
            item.setSourceRow(source.get("_row"));
            String value = "转发文件 " + request.size();
            item.getFields().put("文件名称", value);
            expected.put(item.getSheet(), value);
            request.add(item);
        }
        assertEquals(2, request.size());
        long before = revision();
        FieldEdit last = request.get(1);
        String actualRow = last.getSourceRow();
        last.setSourceRow("999");
        assertThrows(IllegalArgumentException.class, () -> store.editInterfaces("DFILE", before, request));
        assertEquals(before, revision());
        assertTrue(entry("01OLD").getVariants().stream().allMatch(source -> "原文件".equals(source.get("文件名称"))));

        last.setSourceRow(actualRow);
        List<?> forward = (List<?>) store.editInterfaces("DFILE", before, request).get("forward");
        int checked = 0;
        for (Object item : forward) {
            Entry row = (Entry) item;
            if ("01OLD".equals(row.getApsysid())) {
                assertEquals(expected.get(row.getFields().get("_sheet")), row.getFields().get("文件名称"));
                checked++;
            }
        }
        assertEquals(2, checked);
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> store.editInterfaces("DFILE", before, request)).getRawStatusCode());
    }
    @Test void importPreviewDoesNotMutateAndConfirmedImportMergesRowsAndPermissionsWithHistory() throws Exception {
        baseline();List<Entry> before=entries();byte[] bytes=WorkstationFixtures.importUpdate(true,false);ImportPlan plan=importPreview(bytes);
        assertEquals(before,entries());assertEquals(1,plan.getAdded());assertEquals(1,plan.getUpdated());assertEquals(0,plan.getDeleted());assertEquals(2,plan.getRetained());
        store.confirmImport("DFILE",plan.getToken(),plan.getRevision());assertEquals("导入后的中文名",entry("01OLD").getFields().get("文件名称"));assertEquals(Collections.singletonList("0741"),entry("01OLD").getPermissionIds());
        assertNotNull(entry("01FORWARD"));assertTrue(entry("01DELETED").isDeleted());assertNotNull(entry("01NEW"));assertEquals(plan.getToken(),entry("01OLD").getLastImportId());assertArrayEquals(bytes,store.importedFile("DFILE",plan.getToken()));
        long revision=revision();store.confirmImport("DFILE",plan.getToken(),plan.getRevision());assertEquals(revision,revision());
        store.close();store=new WorkstationStore(root.resolve("data").toString(),mapper,catalog,reader);assertEquals(Collections.singletonList("0741"),entry("01OLD").getPermissionIds());assertEquals(1,((List<?>)store.summary("DFILE",true).get("imports")).size());
        assertThrows(ResponseStatusException.class,()->store.importBaseline("DFILE",new MockMultipartFile("file","初版.xlsx","application/octet-stream",baselineBytes)));
    }
    @Test void revokeOldVersionRetainsLaterImportedValuesAndIndependentVersionEffectsAreRestored() throws Exception {
        baseline();String first=id(register(70,"UPDATE wttfileregexp SET fileregexp='^version$',reserved2='12-13' WHERE apsysid='01OLD';INSERT INTO wttfileregexp(apsysid,fileregexp) VALUES('01NEW','^version-new$');UPDATE wttfileregexp SET reserved2='10-11' WHERE apsysid='01FORWARD';"));store.publish(first,request(first,metadata("01NEW")));
        ImportPlan plan=importPreview(WorkstationFixtures.importUpdate(false,false));store.confirmImport("DFILE",plan.getToken(),plan.getRevision());assertTrue((Boolean)store.versions().get(0).get("published"));
        assertEquals("^imported$",entry("01OLD").getFields().get("文本正则"));assertEquals(Collections.singletonList("0738"),entry("01OLD").getPermissionIds());
        store.revoke(first,revision());assertNotNull(entry("01NEW"));assertEquals("^new$",entry("01NEW").getSql().get("fileregexp"));assertEquals("^imported$",entry("01OLD").getSql().get("fileregexp"));assertEquals("全天",entry("01FORWARD").getFields().get("营业时间"));
        String later=id(register(71,"UPDATE wttfileregexp SET fileregexp='^later$' WHERE apsysid='01OLD';"));store.publish(later,request(later,Collections.emptyMap()));assertEquals("^later$",entry("01OLD").getSql().get("fileregexp"));store.revoke(later,revision());assertEquals("^imported$",entry("01OLD").getSql().get("fileregexp"));
    }
    @Test void importHonorsDeletionStrikesAndRejectsStalePreviewWithoutPartialWrites() throws Exception {
        baseline();ImportPlan stale=importPreview(WorkstationFixtures.importUpdate(true,true));String unrelated=id(register(80,"SELECT 1;"));
        assertEquals(409,assertThrows(ResponseStatusException.class,()->store.confirmImport("DFILE",stale.getToken(),stale.getRevision())).getRawStatusCode());assertFalse(entry("01OLD").isDeleted());
        ImportPlan fresh=importPreview(WorkstationFixtures.importUpdate(true,true));assertEquals(1,fresh.getDeleted());store.confirmImport("DFILE",fresh.getToken(),fresh.getRevision());assertTrue(entry("01OLD").isDeleted());assertTrue(entry("01OLD").getPermissionIds().isEmpty());assertNotNull(entry("01FORWARD"));
        assertEquals(410,assertThrows(ResponseStatusException.class,()->store.confirmImport("DFILE",UUID.randomUUID().toString(),revision())).getRawStatusCode());assertFalse(store.preview(unrelated).getVersion().get("published").equals(true));
    }
    @Test void firstImportCanCreateBaselineAndIdenticalReimportHasNoBusinessChanges() throws Exception {
        ImportPlan first=importPreview(WorkstationFixtures.baseline());assertTrue(first.isInitial());assertNull(store.summary("DFILE",true).get("baseline"));store.confirmImport("DFILE",first.getToken(),first.getRevision());assertEquals(3,entries().size());
        ImportPlan second=importPreview(store.baseline("DFILE"));assertFalse(second.isInitial());assertTrue(second.getChanges().isEmpty(),second.getChanges().toString());assertEquals(3,second.getUnchanged());
    }
    @Test void absentColumnsKeepCurrentValuesAndLaterPermissionSqlSupersedesImportedAssociations() throws Exception {
        baseline();ImportPlan small=importPreview(WorkstationFixtures.minimalImport());store.confirmImport("DFILE",small.getToken(),small.getRevision());assertEquals("只更新名称",entry("01OLD").getFields().get("文件名称"));assertEquals("^old$",entry("01OLD").getSql().get("fileregexp"));assertEquals("08-18",entry("01OLD").getFields().get("营业时间"));assertEquals(Collections.singletonList("0738"),entry("01OLD").getPermissionIds());
        ImportPlan full=importPreview(WorkstationFixtures.importUpdate(true,false));store.confirmImport("DFILE",full.getToken(),full.getRevision());assertEquals(Collections.singletonList("0741"),entry("01OLD").getPermissionIds());
        String later=id(register(90,"UPDATE wttfunction SET entry='OLD恢复上传' WHERE funcid='0738';"));store.publish(later,request(later,Collections.emptyMap()));assertTrue(entry("01OLD").getPermissionIds().contains("0738"));store.revoke(later,revision());assertEquals(Collections.singletonList("0741"),entry("01OLD").getPermissionIds());
    }
    @Test void versionCanRestoreAnImportedDeletedInterfaceAndItsForwardingRows() throws Exception {
        baseline();ImportPlan plan=importPreview(WorkstationFixtures.importUpdate(false,true));store.confirmImport("DFILE",plan.getToken(),plan.getRevision());
        String later=id(register(91,"INSERT INTO wttfileregexp(apsysid,fileregexp) VALUES('01OLD','^restored$');"));store.publish(later,request(later,metadata("01OLD")));assertFalse(entry("01OLD").isDeleted());assertTrue(((List<Entry>)store.summary("DFILE",true).get("forward")).stream().anyMatch(entry->entry.getApsysid().equals("01OLD")));
        store.revoke(later,revision());assertTrue(entry("01OLD").isDeleted());
    }
    @Test void identicalSharedInventoryDoesNotCopyOptionalColumnsBetweenSystems() throws Exception {
        byte[] bytes=WorkstationFixtures.sharedDistinctColumns();store.importBaseline("DFILE",new MockMultipartFile("file","共享初版.xlsx","application/octet-stream",bytes));
        ImportPlan plan=importPreview(bytes);assertTrue(plan.getChanges().isEmpty(),plan.getChanges().toString());store.confirmImport("DFILE",plan.getToken(),plan.getRevision());
        assertFalse(entry("01OLD").getVariants().stream().filter(row->row.get("_sheet").equals("共享系统")).findFirst().get().containsKey("文本格式"));assertEquals(2,entry("01OLD").getSystemNames().size());
    }
    @Test void damagedIndexRecoversFromPreviousGenerationAndNewerPackagesAreQuarantinedNotDeleted() throws Exception {
        baseline();String first=id(register(61,"UPDATE wttfileregexp SET reserved2='a' WHERE apsysid='01OLD';"));
        String second=id(register(62,"UPDATE wttfileregexp SET reserved2='b' WHERE apsysid='01OLD';"));
        Path data=root.resolve("data");assertTrue(Files.isRegularFile(data.resolve("index.json.bak")));
        store.close();Files.write(data.resolve("index.json"),new byte[0]);
        store=new WorkstationStore(data.toString(),mapper,catalog,reader);
        assertEquals(Collections.singletonList(first),store.versions().stream().map(v->v.get("id").toString()).collect(java.util.stream.Collectors.toList()));
        try(java.util.stream.Stream<Path> files=Files.list(data)){assertTrue(files.anyMatch(p->p.getFileName().toString().startsWith("index.json.corrupt-")));}
        assertFalse(Files.exists(data.resolve("versions/"+second)));
        try(java.util.stream.Stream<Path> moved=Files.list(data.resolve("orphans"))){assertTrue(moved.anyMatch(p->p.getFileName().toString().startsWith(second)&&Files.isRegularFile(p.resolve("release.zip"))));}
        store.delete(first,revision());assertTrue(store.versions().isEmpty());
        store.close();store=new WorkstationStore(data.toString(),mapper,catalog,reader);assertTrue(store.versions().isEmpty());
    }
    @Test void startupRefusesWhenBothIndexGenerationsAreUnreadable() throws Exception {
        baseline();register(63,"UPDATE wttfileregexp SET reserved2='a' WHERE apsysid='01OLD';");store.close();Path data=root.resolve("data");
        Files.write(data.resolve("index.json"),"{".getBytes(StandardCharsets.UTF_8));Files.write(data.resolve("index.json.bak"),"{".getBytes(StandardCharsets.UTF_8));
        IOException failure=assertThrows(IOException.class,()->new WorkstationStore(data.toString(),mapper,catalog,reader));
        assertTrue(failure.getMessage().contains("index.json.bak"));assertTrue(Files.isRegularFile(data.resolve("index.json")));
    }
    @SuppressWarnings("unchecked") private Set<String> cachedModules() throws Exception {java.lang.reflect.Field field=WorkstationStore.class.getDeclaredField("cache");field.setAccessible(true);return new HashSet<>(((Map<String,?>)field.get(store)).keySet());}
    @Test void commitsOnlyInvalidateTheLedgerCacheOfAffectedModules() throws Exception {
        baseline();store.summary("DFILE",true);store.summary("OFILE",true);assertEquals(new HashSet<>(Arrays.asList("DFILE","OFILE")),cachedModules());
        String id=id(register(93,"UPDATE wttfileregexp SET reserved2='11-12' WHERE apsysid='01OLD';"));
        assertEquals(new HashSet<>(Arrays.asList("DFILE","OFILE")),cachedModules(),"an unpublished registration changes no ledger");
        store.publish(id,request(id,Collections.emptyMap()));assertEquals(Collections.singleton("OFILE"),cachedModules());assertEquals("11-12",entry("01OLD").getFields().get("营业时间"));
        store.revoke(id,revision());assertEquals(Collections.singleton("OFILE"),cachedModules());assertEquals("08-18",entry("01OLD").getFields().get("营业时间"));
        ImportPlan plan=importPreview(WorkstationFixtures.minimalImport());store.summary("OFILE",true);store.confirmImport("DFILE",plan.getToken(),plan.getRevision());
        // confirmImport returns the refreshed DFILE summary, so DFILE is cached again from the new state; OFILE was never dropped.
        assertTrue(cachedModules().contains("OFILE"));assertEquals("只更新名称",entry("01OLD").getFields().get("文件名称"));
    }
    @Test void nullOverrideValuesAreRejectedAsBadRequests() throws Exception {
        baseline();String id=id(register(94,"INSERT INTO wttfileregexp(apsysid,fileregexp) VALUES('01NEW','^new$');"));
        Map<String,Map<String,String>> overrides=new HashMap<>();overrides.put("01NEW",null);
        IllegalArgumentException failure=assertThrows(IllegalArgumentException.class,()->store.publish(id,request(id,overrides)));
        assertTrue(failure.getMessage().contains("不能为空"),failure.getMessage());
    }
    @Test void versionsAreOrderedByInstantNotByTimestampText() throws Exception {
        String early=id(register(95,"SELECT 1;")),late=id(register(96,"SELECT 1;"));store.close();Path index=root.resolve("data/index.json");
        com.fasterxml.jackson.databind.node.ObjectNode json=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(index.toFile());
        // As text "…:00Z" sorts after "…:00.500Z", although it is half a second earlier.
        ((com.fasterxml.jackson.databind.node.ObjectNode)json.get("versions").get(early)).put("createdAt","2026-12-07T10:00:00Z");
        ((com.fasterxml.jackson.databind.node.ObjectNode)json.get("versions").get(late)).put("createdAt","2026-12-07T10:00:00.500Z");
        mapper.writeValue(index.toFile(),json);store=new WorkstationStore(root.resolve("data").toString(),mapper,catalog,reader);
        assertEquals(Arrays.asList(late,early),store.versions().stream().map(v->v.get("id").toString()).collect(java.util.stream.Collectors.toList()));
    }
    @Test void startupRefusesDuplicateReplaySequences() throws Exception {
        baseline();String first=id(register(97,"UPDATE wttfileregexp SET reserved2='a' WHERE apsysid='01OLD';")),second=id(register(98,"UPDATE wttfileregexp SET reserved2='b' WHERE apsysid='01OLD';"));
        store.publish(first,request(first,Collections.emptyMap()));store.publish(second,request(second,Collections.emptyMap()));store.close();
        Path index=root.resolve("data/index.json");com.fasterxml.jackson.databind.node.ObjectNode json=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(index.toFile());
        long sequence=json.get("versions").get(first).get("publicationSequence").asLong();
        ((com.fasterxml.jackson.databind.node.ObjectNode)json.get("versions").get(second)).put("publicationSequence",sequence);mapper.writeValue(index.toFile(),json);
        IOException failure=assertThrows(IOException.class,()->new WorkstationStore(root.resolve("data").toString(),mapper,catalog,reader));
        assertTrue(failure.getMessage().contains("序号 "+sequence+" 重复"),failure.getMessage());
        ((com.fasterxml.jackson.databind.node.ObjectNode)json.get("versions").get(second)).put("publicationSequence",sequence+1);mapper.writeValue(index.toFile(),json);
        store=new WorkstationStore(root.resolve("data").toString(),mapper,catalog,reader);assertEquals("b",entry("01OLD").getFields().get("营业时间"));
    }
    @Test void deleteSucceedsWhenThePackageDirectoryCannotBeRemoved() throws Exception {
        String id=id(register(99,"SELECT 1;"));Path zip=root.resolve("data/versions/"+id+"/release.zip");
        // On Windows an open file cannot be deleted; elsewhere the deletion simply succeeds.
        try(java.nio.channels.FileChannel open=java.nio.channels.FileChannel.open(zip,StandardOpenOption.READ)){store.delete(id,revision());}
        assertTrue(store.versions().isEmpty());
        store.close();store=new WorkstationStore(root.resolve("data").toString(),mapper,catalog,reader);
        assertFalse(Files.exists(root.resolve("data/versions/"+id)));assertTrue(store.versions().isEmpty());
    }
    @Test void updatesOfMissingPermissionOrFtpRowsWarnWithoutCreatingRecords() throws Exception {
        baseline();String id=id(register(64,"UPDATE wttfunction SET entry='不存在' WHERE funcid='9999';UPDATE bpsftpconf SET remark='x' WHERE srvcde='NOPE';INSERT INTO wttfunction(funcid,funcgrpid,entry) VALUES('0738','91','重复');"));
        List<String> warnings=store.preview(id).getWarnings();
        assertTrue(warnings.stream().anyMatch(w->w.contains("wttfunction 9999")&&w.contains("影响 0 行")),warnings.toString());
        assertTrue(warnings.stream().anyMatch(w->w.contains("bpsftpconf NOPE")&&w.contains("影响 0 行")),warnings.toString());
        assertTrue(warnings.stream().anyMatch(w->w.contains("wttfunction 0738")&&w.contains("主键冲突")),warnings.toString());
        store.publish(id,request(id,Collections.emptyMap()));
        @SuppressWarnings("unchecked") List<Map<String,Object>> permissions=(List<Map<String,Object>>)store.summary("DFILE",true).get("permissions");
        assertTrue(permissions.stream().noneMatch(row->"9999".equals(row.get("funcid"))));
        assertTrue(permissions.stream().anyMatch(row->"0738".equals(row.get("funcid"))&&"重复".equals(row.get("entry"))));
    }
    @Test void voidedVersionsCannotBePublishedAndPublishedVersionsMustBeRevokedBeforeVoiding() throws Exception {
        baseline();String id=id(register(95,"UPDATE wttfileregexp SET reserved2='x' WHERE apsysid='01OLD';"));
        Map<String,Object> voided=store.setVoided(id,revision(),true);assertEquals("voided",voided.get("status"));assertNotNull(voided.get("voidedAt"));
        assertEquals(409,assertThrows(ResponseStatusException.class,()->store.publish(id,request(id,Collections.emptyMap()))).getRawStatusCode());
        assertEquals("unpublished",store.setVoided(id,revision(),false).get("status"));
        store.publish(id,request(id,Collections.emptyMap()));
        assertEquals(409,assertThrows(ResponseStatusException.class,()->store.setVoided(id,revision(),true)).getRawStatusCode());
        store.revoke(id,revision());assertEquals("voided",store.setVoided(id,revision(),true).get("status"));
    }
}
