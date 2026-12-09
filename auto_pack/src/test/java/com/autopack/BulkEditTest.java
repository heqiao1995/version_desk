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

    private static ProductionTask task(String batch, String no) {ProductionTask task = new ProductionTask();task.setBatchNo(batch);task.setTaskNo(no);return task;}
    private static VersionUpdate update(String id, String batch, String environment, String note) {VersionUpdate update = new VersionUpdate();update.setId(id);update.setBatchNo(batch);update.setEnvironment(environment);update.setNote(note);return update;}
    private long revision() {return ((Number) store.summary("DFILE", true).get("revision")).longValue();}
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
