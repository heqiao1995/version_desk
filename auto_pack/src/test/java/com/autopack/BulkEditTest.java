package com.autopack;

import com.autopack.service.*;
import com.autopack.service.WorkstationModel.*;
import com.autopack.util.XlsxTables;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import static org.junit.jupiter.api.Assertions.*;

/** List exports and imports, and batch edits of versions, production tasks and interface fields. */
class BulkEditTest {
    @TempDir Path root;
    private final ObjectMapper mapper = new ObjectMapper();
    private WorkstationStore store;private InterfaceCatalogService catalog;private WorkstationPackageReader reader;
    @BeforeEach void setup() throws Exception {catalog = new InterfaceCatalogService(mapper);reader = new WorkstationPackageReader(mapper, new InterfaceSqlParser());store = open();}
    @AfterEach void close() throws Exception {store.close();}
    private WorkstationStore open() throws IOException {return new WorkstationStore(root.resolve("data").toString(), mapper, catalog, reader);}

    @Test void exportedSheetReadsBackWithTheSameHeadersAndText() {
        List<String> headers = Arrays.asList("任务编号", "任务名称", "改造内容");
        List<List<String>> rows = Arrays.asList(Arrays.asList("M-1", "A & <B>", "第一行\n第二行"), Arrays.asList("M-2", "", "x"));
        byte[] bytes = XlsxTables.build("生产任务", headers, rows);
        XlsxTables.Table table = XlsxTables.read(bytes, "任务编号");
        assertEquals("生产任务", table.sheet);assertEquals(1, table.headerRow);assertEquals(headers, table.headers);assertEquals(2, table.rows.size());
        assertEquals(Arrays.asList("M-1", "A & <B>", "第一行\n第二行"), table.rows.get(0).get("values"));assertEquals(2, table.rows.get(0).get("row"));
        assertEquals(Arrays.asList("M-2", "", "x"), table.rows.get(1).get("values"));
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class, () -> XlsxTables.read(bytes, "版本号"));
        assertTrue(missing.getMessage().contains("版本号"));
        assertThrows(IllegalArgumentException.class, () -> XlsxTables.build("x", headers, Collections.singletonList(Arrays.asList("1", "2", "3", "4"))));
    }

    @Test void interfaceFieldEditsReplayPersistAndYieldToALaterImport() throws Exception {
        store.importBaseline("DFILE", new MockMultipartFile("file", "初版.xlsx", "application/octet-stream", WorkstationFixtures.baseline()));
        Map<String, String> fields = new LinkedHashMap<>();fields.put("文件名称", "页面改名");fields.put("文本正则", "^edited$");fields.put("备注", "新增的列");
        FieldEdit edit = new FieldEdit();edit.setApsysid("01OLD");edit.setFields(fields);
        long revision = revision();
        store.editInterfaces("DFILE", revision, Collections.singletonList(edit));
        Entry entry = entry("01OLD");
        assertEquals("页面改名", entry.getFields().get("文件名称"));assertEquals("^edited$", entry.getSql().get("fileregexp"));assertEquals("新增的列", entry.getFields().get("备注"));
        assertNotNull(entry.getLastEditedAt());assertTrue(entry.getVariants().stream().allMatch(row -> "页面改名".equals(row.get("文件名称"))));
        // A stale page, key fields and unknown interfaces are refused.
        ResponseStatusException stale = assertThrows(ResponseStatusException.class, () -> store.editInterfaces("DFILE", revision, Collections.singletonList(edit)));
        assertEquals(409, stale.getStatus().value());
        FieldEdit key = new FieldEdit();key.setApsysid("01OLD");key.setFields(Collections.singletonMap("文件类型", "X"));
        assertThrows(IllegalArgumentException.class, () -> store.editInterfaces("DFILE", revision(), Collections.singletonList(key)));
        FieldEdit unknown = new FieldEdit();unknown.setApsysid("01NOPE");unknown.setFields(Collections.singletonMap("文件名称", "X"));
        assertThrows(IllegalArgumentException.class, () -> store.editInterfaces("DFILE", revision(), Collections.singletonList(unknown)));
        // Kept across a restart.
        store.close();store = open();
        assertEquals("页面改名", entry("01OLD").getFields().get("文件名称"));
        // A later import of only the file name overwrites that field; the edited pattern stays.
        ImportPlan plan = store.prepareImport("DFILE", new MockMultipartFile("file", "更新.xlsx", "application/octet-stream", WorkstationFixtures.minimalImport()));
        store.confirmImport("DFILE", plan.getToken(), plan.getRevision());
        assertEquals("只更新名称", entry("01OLD").getFields().get("文件名称"));assertEquals("^edited$", entry("01OLD").getFields().get("文本正则"));
        assertNull(entry("01OLD").getLastEditedAt());
    }

    @Test void singleInterfaceEditKeepsIdenticalKeysInTheSameSheetIndependent() throws Exception {
        byte[] workbook = XlsxTables.build("BOCS-OSS", Arrays.asList("系统标识", "文件类型", "文件名称", "文本正则"),
                Arrays.asList(Arrays.asList("21", "CASQ", "第一行", "^first$"), Arrays.asList("21", "CASQ", "第二行", "^second$")));
        store.importBaseline("OFILE", new MockMultipartFile("file", "初版.xlsx", "application/octet-stream", workbook));
        FieldEdit edit = new FieldEdit();
        edit.setApsysid("21CASQ");edit.setSheet("BOCS-OSS");edit.setSourceRow("3");
        edit.setFields(Collections.singletonMap("文本正则", "^changed$"));
        long revision = ((Number)store.summary("OFILE", true).get("revision")).longValue();
        store.editInterfaces("OFILE", revision, Collections.singletonList(edit));
        store.close();store = open();
        Map<String,Object> summary = store.summary("OFILE", true);
        Entry entry = (Entry)((List<?>)summary.get("entries")).get(0);
        assertEquals("^first$", entry.getVariants().get(0).get("文本正则"));
        assertEquals("^changed$", entry.getVariants().get(1).get("文本正则"));
        assertEquals("^first$", entry.getFields().get("文本正则"));
        edit.setSourceRow("4");
        assertThrows(IllegalArgumentException.class, () -> store.editInterfaces("OFILE", ((Number)summary.get("revision")).longValue(), Collections.singletonList(edit)));
    }

    @Test void interfacesAreAddedAndDeletedOnThePageAndSurviveARestart() throws Exception {
        store.importBaseline("DFILE", new MockMultipartFile("file", "初版.xlsx", "application/octet-stream", WorkstationFixtures.baseline()));
        String system = entry("01OLD").getSystemName();
        Map<String, String> fields = new LinkedHashMap<>();fields.put("系统", system);fields.put("系统标识", "01");fields.put("文件类型", "NEWTYPE");fields.put("文件名称", "页面新增");
        FieldEdit add = new FieldEdit();add.setCreate(true);add.setFields(fields);
        store.editInterfaces("DFILE", revision(), Collections.singletonList(add));
        Entry created = entry("01NEWTYPE");
        assertEquals("页面新增", created.getFields().get("文件名称"));assertEquals(system, created.getSystemName());assertEquals("NEWTYPE", created.getFileType());assertFalse(created.isDeleted());assertNotNull(created.getLastEditedAt());
        // The same key again, or a missing system, is refused.
        assertThrows(IllegalArgumentException.class, () -> store.editInterfaces("DFILE", revision(), Collections.singletonList(add)));
        FieldEdit noType = new FieldEdit();noType.setCreate(true);noType.setFields(Collections.singletonMap("系统", system));
        assertThrows(IllegalArgumentException.class, () -> store.editInterfaces("DFILE", revision(), Collections.singletonList(noType)));
        // Delete, kept across a restart; adding it again brings it back.
        FieldEdit delete = new FieldEdit();delete.setApsysid("01NEWTYPE");delete.setDeleted(true);
        store.editInterfaces("DFILE", revision(), Collections.singletonList(delete));
        assertTrue(entry("01NEWTYPE").isDeleted());
        assertThrows(IllegalArgumentException.class, () -> store.editInterfaces("DFILE", revision(), Collections.singletonList(delete)));
        store.close();store = open();assertTrue(entry("01NEWTYPE").isDeleted());
        store.editInterfaces("DFILE", revision(), Collections.singletonList(add));assertFalse(entry("01NEWTYPE").isDeleted());
        FieldEdit old = new FieldEdit();old.setApsysid("01OLD");old.setDeleted(true);
        store.editInterfaces("DFILE", revision(), Collections.singletonList(old));assertTrue(entry("01OLD").isDeleted());
    }

    @Test void versionsAreEditedTogetherAndAnInvalidRowChangesNothing() throws Exception {
        String first = id(register(41)), second = id(register(42));
        VersionUpdate a = update(first, "2612", "T3", "备注一"), b = update(second, "2612", null, null);
        List<Map<String, Object>> result = store.updateVersions(versionRevision(), Arrays.asList(a, b));
        assertEquals(2, result.size());
        Map<String, Object> one = version(first), two = version(second);
        assertEquals("2612", one.get("batchNo"));assertEquals("T3", one.get("environment"));assertEquals("备注一", one.get("note"));
        assertEquals("2612", two.get("batchNo"));assertEquals("T1", two.get("environment"));assertNull(two.get("note"));
        // One invalid row: nothing is saved.
        VersionUpdate good = update(first, "2701", null, null), bad = update(second, "a/b", null, null);
        assertThrows(IllegalArgumentException.class, () -> store.updateVersions(versionRevision(), Arrays.asList(good, bad)));
        assertEquals("2612", version(first).get("batchNo"));
        assertThrows(ResponseStatusException.class, () -> store.updateVersions(versionRevision() - 1, Collections.singletonList(good)));
        // Linked tasks must exist in the production task ledger.
        VersionUpdate tasks = update(first, null, null, null);tasks.setTaskNos(Collections.singletonList("M-NONE"));
        assertThrows(IllegalArgumentException.class, () -> store.updateVersions(versionRevision(), Collections.singletonList(tasks)));
        store.replaceProductionTasks("产品管理.xlsx", "已排期", Collections.singletonList(task("2612", "M-1")));
        tasks.setTaskNos(Collections.singletonList("M-1"));store.updateVersions(versionRevision(), Collections.singletonList(tasks));
        assertEquals(Collections.singletonList("M-1"), version(first).get("taskNos"));
        // A published version can be edited too; the interface summary still replays.
        store.importBaseline("DFILE", new MockMultipartFile("file", "初版.xlsx", "application/octet-stream", WorkstationFixtures.baseline()));
        PublishRequest publish = new PublishRequest();publish.setRevision(store.preview(second).getRevision());store.publish(second, publish);
        store.updateVersions(versionRevision(), Collections.singletonList(update(second, "2702", null, "已发布后改批次")));
        assertEquals("2702", version(second).get("batchNo"));assertEquals(true, version(second).get("published"));assertEquals("x", entry("01OLD").getFields().get("营业时间"));
    }

    @Test void productionTasksAreEditedTogetherAndStayPendingUntilWrittenBack() throws Exception {
        store.replaceProductionTasks("产品管理.xlsx", "已排期", Arrays.asList(task("2611", "M-1"), task("2611", "M-2"), task("2612", "M-3")));
        List<ProductionTask> tasks = store.taskLedger().getTasks();
        Map<String, String> fields = new LinkedHashMap<>();fields.put("batchNo", "2701");fields.put("spDate", "2027-01-08");
        List<TaskUpdate> updates = new ArrayList<>();
        for (ProductionTask task : tasks.subList(0, 2)) {TaskUpdate update = new TaskUpdate();update.setId(task.getId());update.setFields(fields);updates.add(update);}
        Map<String, Object> result = store.updateProductionTasks(updates);
        assertEquals(2, ((Map<?, ?>) result.get("pending")).get("total"));
        List<ProductionTask> after = store.taskLedger().getTasks();
        assertEquals("2701", after.get(0).getBatchNo());assertEquals("2027-01-08", after.get(1).getSpDate());assertEquals("2612", after.get(2).getBatchNo());assertEquals("M-1", after.get(0).getTaskNo());
        // An invalid date or an unknown field: nothing is saved.
        TaskUpdate good = new TaskUpdate();good.setId(tasks.get(2).getId());good.setFields(Collections.singletonMap("name", "改名"));
        TaskUpdate bad = new TaskUpdate();bad.setId(tasks.get(0).getId());bad.setFields(Collections.singletonMap("spDate", "2027-02-30"));
        assertThrows(IllegalArgumentException.class, () -> store.updateProductionTasks(Arrays.asList(good, bad)));
        TaskUpdate number = new TaskUpdate();number.setId(tasks.get(0).getId());number.setFields(Collections.singletonMap("taskNo", "M-9"));
        assertThrows(IllegalArgumentException.class, () -> store.updateProductionTasks(Collections.singletonList(number)));
        assertNull(store.taskLedger().getTasks().get(2).getName());
    }

    @Test void selectedTaskDeletionIsAtomicAndRemainsPending() throws Exception {
        store.replaceProductionTasks("产品管理.xlsx", "已排期", Arrays.asList(task("2611", "M-1"), task("2611", "M-2"), task("2612", "M-3")));
        List<ProductionTask> original = store.taskLedger().getTasks();
        String first = original.get(0).getId(), last = original.get(2).getId();
        assertThrows(ResponseStatusException.class, () -> store.removeProductionTasks(Arrays.asList(first, "missing")));
        assertEquals(original, store.taskLedger().getTasks());
        Map<String,Object> result = store.removeProductionTasks(Arrays.asList(first, last));
        assertEquals(Collections.singletonList(original.get(1)), store.taskLedger().getTasks());
        assertEquals(2, ((List<?>)((Map<?,?>)result.get("pending")).get("removed")).size());
        assertEquals(original, store.taskLedger().getBase());
        store.discardProductionTaskEdits();
        assertEquals(original, store.taskLedger().getTasks());
    }

    @Test void taskBatchEditWritesOnlyTheCheckedFields() throws Exception {
        // Fields kept from the document as they were (a long name with a line break, untrimmed content) are not checked or rewritten.
        StringBuilder longName = new StringBuilder("第一行\n");for (int index = 0; index < 320; index++) longName.append('名');
        ProductionTask original = task("2611", "M-1");original.setName(longName.toString());original.setContent("  改造内容  ");original.setFeatureDate("待定");
        store.replaceProductionTasks("产品管理.xlsx", "已排期", Collections.singletonList(original));
        TaskUpdate update = new TaskUpdate();update.setId(store.taskLedger().getTasks().get(0).getId());update.setFields(Collections.singletonMap("spDate", "2027-03-01"));
        store.updateProductionTasks(Collections.singletonList(update));
        ProductionTask after = store.taskLedger().getTasks().get(0);
        assertEquals("2027-03-01", after.getSpDate());assertEquals("2611", after.getBatchNo());assertEquals("待定", after.getFeatureDate());
        assertEquals(longName.toString(), after.getName());assertEquals("  改造内容  ", after.getContent());
        // A checked field left empty clears that field only.
        update.setFields(Collections.singletonMap("batchNo", ""));store.updateProductionTasks(Collections.singletonList(update));
        assertNull(store.taskLedger().getTasks().get(0).getBatchNo());assertEquals("2027-03-01", store.taskLedger().getTasks().get(0).getSpDate());
        update.setFields(Collections.<String, String>emptyMap());
        assertThrows(IllegalArgumentException.class, () -> store.updateProductionTasks(Collections.singletonList(update)));
    }

    private static ProductionTask task(String batch, String no) {ProductionTask task = new ProductionTask();task.setBatchNo(batch);task.setTaskNo(no);return task;}
    private static VersionUpdate update(String id, String batch, String environment, String note) {VersionUpdate update = new VersionUpdate();update.setId(id);update.setBatchNo(batch);update.setEnvironment(environment);update.setNote(note);return update;}
    private long revision() {return ((Number) store.summary("DFILE", true).get("revision")).longValue();}
    @Test void checkedVersionsDownloadInOneZipAndDeleteTogether() throws Exception {
        String first = id(register(51)), second = id(register(52)), third = id(register(53));
        org.springframework.mock.web.MockHttpServletResponse one = new org.springframework.mock.web.MockHttpServletResponse();
        store.downloadVersions(Collections.singletonList(first), one);
        assertEquals("application/zip", one.getContentType());assertTrue(one.getHeader("Content-Disposition").contains("T-BPS_V02.0D_B51.zip"));
        org.springframework.mock.web.MockHttpServletResponse many = new org.springframework.mock.web.MockHttpServletResponse();
        store.downloadVersions(Arrays.asList(first, second, first), many);
        List<String> names = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(many.getContentAsByteArray()), StandardCharsets.UTF_8)) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {names.add(entry.getName());try (ZipInputStream inner = new ZipInputStream(new NonClosing(zip))) {assertNotNull(inner.getNextEntry());}}
        }
        assertEquals(Arrays.asList("T-BPS_V02.0D_B51.zip", "T-BPS_V02.0D_B52.zip"), names);
        // A published version refuses the whole delete; unpublished ones go together.
        store.importBaseline("DFILE", new MockMultipartFile("file", "初版.xlsx", "application/octet-stream", WorkstationFixtures.baseline()));
        PublishRequest publish = new PublishRequest();publish.setRevision(store.preview(third).getRevision());store.publish(third, publish);
        assertThrows(ResponseStatusException.class, () -> store.deleteVersions(versionRevision(), Arrays.asList(first, third)));
        assertEquals(3, store.versions().size());
        assertThrows(ResponseStatusException.class, () -> store.deleteVersions(versionRevision() - 1, Arrays.asList(first, second)));
        store.deleteVersions(versionRevision(), Arrays.asList(first, second));
        assertEquals(Collections.singletonList(third), store.versions().stream().map(item -> item.get("id")).collect(java.util.stream.Collectors.toList()));
    }
    private static final class NonClosing extends FilterInputStream {NonClosing(InputStream in) {super(in);} @Override public void close() {}}

    private long versionRevision() {List<Map<String, Object>> versions = store.versions();return ((Number) versions.get(0).get("revision")).longValue();}
    private Map<String, Object> version(String id) {return store.versions().stream().filter(item -> id.equals(item.get("id"))).findFirst().orElseThrow(AssertionError::new);}
    @SuppressWarnings("unchecked") private Entry entry(String id) {return ((List<Entry>) store.summary("DFILE", true).get("entries")).stream().filter(item -> item.getApsysid().equals(id)).findFirst().orElse(null);}
    private String id(Map<String, Object> record) {return record.get("id").toString();}
    private static byte[] zip(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {for (Map.Entry<String, byte[]> entry : entries.entrySet()) {zip.putNextEntry(new ZipEntry(entry.getKey()));zip.write(entry.getValue());zip.closeEntry();}}
        return output.toByteArray();
    }
    private Map<String, Object> register(int number) throws Exception {
        String version = "T-BPS_V02.0D_B" + number;Path temporary = Files.createDirectory(root.resolve("input-" + number));Path file = temporary.resolve("release.zip");
        Map<String, Object> info = new LinkedHashMap<>();info.put("version", Collections.singletonMap("version", version));info.put("batchNo", "2611");info.put("environment", "T1");info.put("sqlFiles", Collections.singletonList("a.sql"));
        Map<String, byte[]> entries = new LinkedHashMap<>();entries.put(version + "/exe/release-info.json", mapper.writeValueAsBytes(info));
        entries.put(version + "/exe/script/version_sql_27_1.zip", zip(Collections.singletonMap("sqls/dml/a.sql", "UPDATE wttfileregexp SET reserved2='x' WHERE apsysid='01OLD';".getBytes(StandardCharsets.UTF_8))));
        Files.write(file, zip(entries));
        try (ReleasePackService.ReleaseFile release = new ReleasePackService.ReleaseFile(file, version + ".zip", null)) {return store.register(UUID.randomUUID().toString(), release);}
    }
}
