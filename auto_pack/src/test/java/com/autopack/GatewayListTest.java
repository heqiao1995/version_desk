package com.autopack;

import com.autopack.service.*;
import com.autopack.service.GatewayModel.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import static org.junit.jupiter.api.Assertions.*;

/** The file gateway interface lists (FILEGD / FILEGO): reading the two sheets of a module, struck rows, imports matched by key, and page edits. */
class GatewayListTest {
    @TempDir Path root;
    private final ObjectMapper mapper = new ObjectMapper();

    // ---- a small workbook: style 0 plain, 1 struck through, 2 date (numFmt 14)
    private static final class Cell {final String value;final int style;final String formula;Cell(String value, int style, String formula) {this.value = value;this.style = style;this.formula = formula;}}
    private static Cell c(String value) {return new Cell(value, 0, null);}
    private static Cell x(String value) {return new Cell(value, 1, null);}
    private static Cell d(String serial) {return new Cell(serial, 2, null);}
    private static Cell f(String value, String formula) {return new Cell(value, 0, formula);}
    private static String esc(String text) {return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");}
    private static String column(int number) {StringBuilder name = new StringBuilder();for (int n = number; n > 0; n = (n - 1) / 26) name.insert(0, (char) ('A' + (n - 1) % 26));return name.toString();}
    private static String sheetXml(List<List<Cell>> rows) {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?><worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>");
        for (int r = 0; r < rows.size(); r++) {
            xml.append("<row r=\"").append(r + 1).append("\">");
            for (int i = 0; i < rows.get(r).size(); i++) {
                Cell cell = rows.get(r).get(i);if (cell == null) continue;String ref = column(i + 1) + (r + 1);
                if (cell.formula != null) xml.append("<c r=\"").append(ref).append("\" t=\"str\"><f>").append(esc(cell.formula)).append("</f><v>").append(esc(cell.value)).append("</v></c>");
                else if (cell.style == 2) xml.append("<c r=\"").append(ref).append("\" s=\"2\"><v>").append(cell.value).append("</v></c>");
                else xml.append("<c r=\"").append(ref).append("\" s=\"").append(cell.style).append("\" t=\"inlineStr\"><is><t>").append(esc(cell.value)).append("</t></is></c>");
            }
            xml.append("</row>");
        }
        return xml.append("</sheetData></worksheet>").toString();
    }
    static byte[] workbook(Map<String, List<List<Cell>>> sheets) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            StringBuilder book = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?><workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets>");
            StringBuilder rels = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">");
            int index = 1;
            for (Map.Entry<String, List<List<Cell>>> sheet : sheets.entrySet()) {
                book.append("<sheet name=\"").append(esc(sheet.getKey())).append("\" sheetId=\"").append(index).append("\" r:id=\"rId").append(index).append("\"/>");
                rels.append("<Relationship Id=\"rId").append(index).append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet").append(index).append(".xml\"/>");
                put(zip, "xl/worksheets/sheet" + index + ".xml", sheetXml(sheet.getValue()));index++;
            }
            put(zip, "xl/workbook.xml", book.append("</sheets></workbook>").toString());put(zip, "xl/_rels/workbook.xml.rels", rels.append("</Relationships>").toString());
            put(zip, "xl/styles.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><fonts count=\"2\"><font><sz val=\"11\"/></font><font><strike/><sz val=\"11\"/></font></fonts>"
                    + "<cellXfs count=\"3\"><xf numFmtId=\"0\" fontId=\"0\"/><xf numFmtId=\"0\" fontId=\"1\"/><xf numFmtId=\"14\" fontId=\"0\" applyNumberFormat=\"1\"/></cellXfs></styleSheet>");
        }
        return output.toByteArray();
    }
    private static void put(ZipOutputStream zip, String name, String content) throws IOException {zip.putNextEntry(new ZipEntry(name));zip.write(content.getBytes(StandardCharsets.UTF_8));zip.closeEntry();}

    /** 申请明细-国内: three rows, the second struck through, a helper formula column (struck everywhere, as in the real workbook), duplicate and error-only columns. */
    static Map<String, List<List<Cell>>> sample(String secondName) {
        Map<String, List<List<Cell>>> sheets = new LinkedHashMap<>();
        sheets.put("申请明细-国内", Arrays.asList(
                Arrays.asList(c("类型"), c("批转联接口订阅系统"), c("批转联接口订阅系统标识（2位）"), c("批转联接口英文名称"), c("\n批转联接口中文名称"), c("是否当天回盘"), c("申请批次"), c("功能版本日期"), c("状态"), c("订阅系统&接口英文名"), c("是否当天回盘"), c("删除")),
                Arrays.asList(c("新增"), c("T-BPS"), c("PE"), c("SWFA"), c("跨境资料"), c("否"), c("2507"), d("45747"), c("生效"), new Cell("T-BPSSWFA2507", 1, "B2&D2&G2"), c("0"), c("#REF!")),
                Arrays.asList(x("删除"), x("CIMS-CIMS"), x("18"), x("OTHB"), x(secondName), x("#N/A"), x("2507"), x("2025-03-31"), x("删除"), new Cell("CIMS-CIMSOTHB2507", 1, "B3&D3&G3"), c("#N/A"), c("#NAME?")),
                Arrays.asList(c("新增"), c("T-BPS"), c("83"), c("BCPL"), c("BIC信息\u00a0"), c("是"), c("2511"), c("45865"), c("生效"), new Cell("T-BPSBCPL2511", 1, "B4&D4&G4"), c("0"), c("#REF!")),
                // A template row holding formula results only is not a record.
                Arrays.asList(null, null, null, null, null, null, null, null, null, f("", "B5&D5&G5"))));
        sheets.put("涉及系统-国内", Arrays.asList(
                Arrays.asList(c("批转联接口订阅系统"), c("批转联接口订阅系统标识（2位）"), c("新增批次"), c("用户名"), c("状态")),
                Arrays.asList(c("T-OJC"), c("KE"), c("2506"), f("ftpKE", "\"ftp\"&B2"), null),
                Arrays.asList(x("CCSS-CCSS"), x("93"), x("2507"), f("ftp93", "\"ftp\"&B3"), x("删除"))));
        sheets.put("申请明细-海外-系统订阅", Arrays.asList(
                Arrays.asList(c("批转联接口订阅系统"), c("批转联接口订阅系统标识（2位）"), c("批转联接口英文名称"), c("状态"), c("申请批次")),
                Arrays.asList(c("G2CIF"), c("40"), c("RELA"), c("己审批"), c("2511")),
                Arrays.asList(c("T-BPS"), c("14"), c("OTHB"), c("己删除"), c("2511"))));
        sheets.put("涉及系统-海外", Arrays.asList(
                Arrays.asList(c("总体部唯一标识文档中查询出来的系统名称"), c("接口订阅系统"), c("订阅系统标识（2位）"), c("申请批次"), null, c("批转联接口订阅系统")),
                Arrays.asList(c("AMLMAS"), c("AMLMAS-O-RTM"), c("90"), c("2511"), null, c("G2CIF"))));
        sheets.put("批转联订阅清单-国内", Arrays.asList(
                Arrays.asList(c("批转联接口id"), c("批转联接口订阅系统"), c("批转联接口英文名称"), c("批转联接口发布系统"), c("发布批次名称"), c("订阅批次名称"), c("是否当天回盘"), c("订阅系统&接口英文名"), null),
                Arrays.asList(c("20211007_bind_007"), c("T-BPS"), c("FCUS"), c("核心银行系统-国内"), c("2510"), c("2512"), c("否"), f("#N/A", "B2&C2"), c("#N/A")),
                Arrays.asList(c("20211007_bind_012"), c("CIMS-CIMS"), c("BACC\u00a0"), c("信用卡发卡"), c("oasis-1.1"), c("2511"), c("是"), f("CIMS-CIMSBACC", "B3&C3"), c("#N/A"))));
        sheets.put("其他", Collections.singletonList(Collections.singletonList(c("忽略"))));
        return sheets;
    }
    private GatewayListService service() throws IOException {return new GatewayListService(root.toString(), mapper);}
    private static Sheet sheet(GatewayState state, String key) {return state.getSheets().stream().filter(item -> item.getKey().equals(key)).findFirst().get();}

    @Test void eachModuleReadsItsTwoSheetsRowByRowAndStruckRowsAreDeleted() throws Exception {
        GatewayListService gateway = service();
        Preview preview = gateway.preview("FILEGD", "网关.xlsx", workbook(sample("旧中文名")));
        assertTrue(preview.isInitial());assertEquals(7, preview.getAdded());
        GatewayState state = gateway.confirm("FILEGD", preview.getToken(), preview.getRevision());
        assertEquals(1, state.getRevision());assertEquals("网关.xlsx", state.getSource().getName());
        assertEquals(Arrays.asList("批转联订阅清单", "申请明细", "涉及系统"), state.getSheets().stream().map(Sheet::getTitle).collect(java.util.stream.Collectors.toList()));
        assertEquals("申请明细-国内", sheet(state, "apply").getSheetName());
        // 批转联订阅清单: rows keyed by the interface id; Excel errors are blank; filters on both systems, both batches and the same-day return.
        Sheet subscription = sheet(state, "subscription");
        assertEquals(2, subscription.getRows().size());assertEquals(Collections.singletonList("批转联接口id"), subscription.getKeyColumns());assertEquals("批转联接口id", subscription.getMatchColumn());
        assertEquals(Arrays.asList("订阅系统", "发布系统", "订阅批次", "发布批次", "是否当天回盘"), subscription.getFilters().stream().map(Filter::getLabel).collect(java.util.stream.Collectors.toList()));
        assertEquals(Arrays.asList("批转联接口订阅系统", "批转联接口发布系统", "订阅批次名称", "发布批次名称", "是否当天回盘"), subscription.getFilters().stream().map(Filter::getColumn).collect(java.util.stream.Collectors.toList()));
        assertEquals("", subscription.getRows().get(0).getValues().get("订阅系统&接口英文名"), "#N/A is blank");
        assertTrue(subscription.getColumns().stream().noneMatch(column -> column.getName().startsWith("列")), "the column of errors only is left out");
        assertEquals("BACC", subscription.getRows().get(1).getValues().get("批转联接口英文名称"), "a non-breaking space is dropped");
        Sheet apply = sheet(state, "apply");
        assertEquals("批转联接口英文名称", apply.getMatchColumn());
        assertEquals(Arrays.asList("订阅系统", "批次", "状态"), apply.getFilters().stream().map(Filter::getLabel).collect(java.util.stream.Collectors.toList()));
        assertEquals("", apply.getRows().get(1).getValues().get("是否当天回盘（K列）"), "an Excel error in a cell is blank");
        assertEquals("BIC信息", apply.getRows().get(2).getValues().get("批转联接口中文名称"));
        assertEquals(Arrays.asList("类型", "批转联接口订阅系统", "批转联接口订阅系统标识（2位）", "批转联接口英文名称", "批转联接口中文名称", "是否当天回盘", "申请批次", "功能版本日期", "状态", "订阅系统&接口英文名", "是否当天回盘（K列）"),
                apply.getColumns().stream().map(Column::getName).collect(java.util.stream.Collectors.toList()));
        assertTrue(apply.getColumns().get(9).isFormula());assertFalse(apply.getColumns().get(10).isFormula());
        assertEquals(3, apply.getRows().size());
        // The struck helper formula column does not make a row deleted; the struck row is.
        assertEquals(Arrays.asList(false, true, false), apply.getRows().stream().map(Record::isDeleted).collect(java.util.stream.Collectors.toList()));
        assertEquals("2025-03-31", apply.getRows().get(0).getValues().get("功能版本日期"));
        assertEquals("2025-07-27", apply.getRows().get(2).getValues().get("功能版本日期"), "a serial number in a date column becomes a date");
        assertEquals(Arrays.asList("批转联接口订阅系统标识（2位）", "批转联接口英文名称", "申请批次"), apply.getKeyColumns());
        assertEquals("批转联接口订阅系统", apply.getSystemColumn());assertEquals("申请批次", apply.getBatchColumn());assertEquals("状态", apply.getStatusColumn());
        Sheet systems = sheet(state, "systems");
        assertEquals(Arrays.asList(false, true), systems.getRows().stream().map(Record::isDeleted).collect(java.util.stream.Collectors.toList()));
        assertTrue(systems.getColumns().stream().filter(column -> column.getName().equals("用户名")).findFirst().get().isFormula());
        // FILEGO is kept apart and reads the overseas sheets of the same workbook.
        assertNull(gateway.list("FILEGO").getSource());
        Preview abroad = gateway.preview("FILEGO", "网关.xlsx", workbook(sample("旧中文名")));assertEquals(3, abroad.getAdded());
        GatewayState overseasState = gateway.confirm("FILEGO", abroad.getToken(), abroad.getRevision());
        assertEquals("申请明细-海外-系统订阅", overseasState.getSheets().get(0).getSheetName());assertEquals(2, sheet(overseasState, "apply").getRows().size());
        assertEquals(Arrays.asList(false, true), sheet(overseasState, "apply").getRows().stream().map(Record::isDeleted).collect(java.util.stream.Collectors.toList()), "a 状态 of 己删除 marks the row deleted although nothing is struck through");
        Sheet overseas = sheet(overseasState, "systems");
        assertEquals("接口订阅系统", overseas.getSystemColumn(), "涉及系统 sheets filter by their own 订阅系统 column, not the side table");assertEquals(5, overseas.getColumns().size(), "an empty headless column is left out");
        assertEquals(Arrays.asList("接口订阅系统", "订阅系统标识（2位）"), overseas.getKeyColumns());
        // Saved: a new service reads the same list.
        assertEquals(state.getRevision(), service().list("FILEGD").getRevision());
        assertArrayEquals(gateway.source("FILEGD", null), service().source("FILEGD", null));assertEquals("网关.xlsx", gateway.sourceName("FILEGD", null));
        assertThrows(IllegalArgumentException.class, () -> gateway.list("DFILE"));
    }

    @Test void aMissingSheetIsNamed() throws Exception {
        Map<String, List<List<Cell>>> sheets = sample("x");sheets.remove("涉及系统-海外");
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> service().preview("FILEGO", "a.xlsx", workbook(sheets)));
        assertTrue(error.getMessage().contains("涉及系统-海外"), error.getMessage());
        assertEquals(7, service().preview("FILEGD", "a.xlsx", workbook(sheets)).getAdded(), "the domestic module does not need the overseas sheets");
    }

    @Test void anImportMatchesRowsByKeyKeepsTheirIdsAndOverwritesPageEdits() throws Exception {
        GatewayListService gateway = service();
        Preview first = gateway.preview("FILEGD", "a.xlsx", workbook(sample("旧中文名")));GatewayState state = gateway.confirm("FILEGD", first.getToken(), first.getRevision());
        Sheet apply = sheet(state, "apply");String id = apply.getRows().get(1).getId();
        // Page edit: a field of the struck row, and restore it.
        Edit edit = new Edit();edit.setSheet("apply");edit.setId(id);edit.getFields().put("状态", "生效");edit.setDeleted(false);
        state = gateway.edit("FILEGD", state.getRevision(), Collections.singletonList(edit));
        Record edited = sheet(state, "apply").getRows().get(1);
        assertEquals("生效", edited.getValues().get("状态"));assertFalse(edited.isDeleted());assertNotNull(edited.getEditedAt());
        long revision = state.getRevision();
        assertThrows(ResponseStatusException.class, () -> gateway.edit("FILEGD", revision - 1, Collections.singletonList(edit)));
        Edit formula = new Edit();formula.setSheet("apply");formula.setId(id);formula.getFields().put("订阅系统&接口英文名", "x");
        assertThrows(IllegalArgumentException.class, () -> gateway.edit("FILEGD", revision, Collections.singletonList(formula)));
        Edit unknown = new Edit();unknown.setSheet("apply");unknown.setId(id);unknown.getFields().put("没有的列", "x");
        assertThrows(IllegalArgumentException.class, () -> gateway.edit("FILEGD", revision, Collections.singletonList(unknown)));
        // A new workbook: one name changed, a row added on the systems sheet.
        Map<String, List<List<Cell>>> next = sample("新中文名");
        List<List<Cell>> systems = new ArrayList<>(next.get("涉及系统-国内"));systems.add(Arrays.asList(c("CIMS-CIMS"), c("18"), c("2608"), f("ftp18", "\"ftp\"&B4"), null));next.put("涉及系统-国内", systems);
        Preview preview = gateway.preview("FILEGD", "b.xlsx", workbook(next));
        assertEquals(1, preview.getAdded());assertEquals(1, preview.getChanged());assertEquals(0, preview.getRemoved());assertEquals(1, preview.getEdited());
        Change change = preview.getChanges().stream().filter(item -> item.getAction().equals("修改")).findFirst().get();
        assertEquals("18 · OTHB · 2507", change.getKey());
        assertTrue(change.getFields().contains(Arrays.asList("批转联接口中文名称", "旧中文名", "新中文名")));
        assertTrue(change.getFields().contains(Arrays.asList("状态", "生效", "删除")));assertTrue(change.getFields().contains(Arrays.asList("已删除", "否", "是")));
        assertTrue(preview.getWarnings().get(0).contains("页面上修改过"));
        GatewayState after = gateway.confirm("FILEGD", preview.getToken(), preview.getRevision());
        Record row = sheet(after, "apply").getRows().get(1);
        assertEquals(id, row.getId());assertTrue(row.isDeleted());assertNull(row.getEditedAt());assertEquals("新中文名", row.getValues().get("批转联接口中文名称"));
        assertEquals(2, after.getImports().size());assertEquals("b.xlsx", after.getImports().get(0).getName());
        // An expired or used token.
        assertThrows(ResponseStatusException.class, () -> gateway.confirm("FILEGD", preview.getToken(), after.getRevision()));
        assertThrows(ResponseStatusException.class, () -> gateway.confirm("FILEGO", preview.getToken(), 0), "a preview belongs to its module");
    }

    @Test void recordsAreAddedAndDeletedOnThePage() throws Exception {
        GatewayListService gateway = service();
        Preview preview = gateway.preview("FILEGD", "a.xlsx", workbook(sample("旧中文名")));GatewayState state = gateway.confirm("FILEGD", preview.getToken(), preview.getRevision());
        Edit add = new Edit();add.setSheet("apply");add.setCreate(true);add.getFields().put("批转联接口英文名称", "NEWF");add.getFields().put("申请批次", "2612");
        state = gateway.edit("FILEGD", state.getRevision(), Collections.singletonList(add));
        Sheet apply = sheet(state, "apply");Record added = apply.getRows().get(apply.getRows().size() - 1);
        assertEquals(4, apply.getRows().size());assertEquals("NEWF", added.getValues().get("批转联接口英文名称"));assertEquals("", added.getValues().get("状态"));assertFalse(added.isDeleted());assertNotNull(added.getEditedAt());
        assertTrue(added.getRow() > apply.getRows().get(2).getRow());assertNotNull(added.getId());
        Edit formula = new Edit();formula.setSheet("apply");formula.setCreate(true);formula.getFields().put("订阅系统&接口英文名", "x");
        long revision = state.getRevision();
        assertThrows(IllegalArgumentException.class, () -> gateway.edit("FILEGD", revision, Collections.singletonList(formula)));
        Edit empty = new Edit();empty.setSheet("apply");empty.setCreate(true);
        assertThrows(IllegalArgumentException.class, () -> gateway.edit("FILEGD", revision, Collections.singletonList(empty)));
        Edit delete = new Edit();delete.setSheet("apply");delete.setId(added.getId());delete.setDeleted(true);
        state = gateway.edit("FILEGD", state.getRevision(), Collections.singletonList(delete));
        assertTrue(sheet(state, "apply").getRows().get(3).isDeleted());
        assertEquals(4, sheet(service().list("FILEGD"), "apply").getRows().size(), "kept across a restart");
    }

    /** A file gateway module on the document paths page: a local file is compared through the gateway preview and confirmed on the gateway list. */
    @Test void aFileGatewayDocumentIsComparedFromALocalFileAndConfirmedOnTheGatewayList() throws Exception {
        Path data = root.resolve("sync");Path file = root.resolve("gw.xlsx");Files.write(file, workbook(sample("旧中文名")));
        WorkstationStore store = new WorkstationStore(data.toString(), mapper, new InterfaceCatalogService(mapper), new WorkstationPackageReader(mapper, new InterfaceSqlParser()));
        try {
            DocumentSettings settings = new DocumentSettings(data.toString(), mapper, "", "T-BPS产品管理.xlsx", true);
            GatewayListService gateway = new GatewayListService(data.toString(), mapper);
            DocumentSyncService sync = new DocumentSyncService(settings, new DocumentFetcher(), new ProductionTaskParser(), store, gateway);
            DocumentSettings.Update update = new DocumentSettings.Update();update.setType("file");update.setFile(file.toString());settings.update("interfaces-FILEGD", update);
            assertNull(sync.status("interfaces-FILEGD").get("current"));
            Map<String, Object> result = sync.compare("interfaces-FILEGD");
            Preview plan = (Preview) result.get("plan");
            assertEquals(true, result.get("gateway"));assertEquals(false, result.get("same"));assertTrue(plan.isInitial());assertEquals(7, plan.getAdded());
            assertNull(gateway.list("FILEGD").getSource(), "compare must not write");
            gateway.confirm("FILEGD", plan.getToken(), plan.getRevision());
            assertEquals("gw.xlsx", ((Map<?, ?>) sync.status("interfaces-FILEGD").get("current")).get("name"));
            assertEquals(true, sync.compare("interfaces-FILEGD").get("same"));
            assertNull(gateway.list("FILEGO").getSource(), "the other module is untouched");
        } finally {store.close();}
    }

    /** The real workbook, when it is available locally (not part of the repository). */
    @Test void theBpsGatewayWorkbookReadsAsExpected() throws Exception {
        Path file = Paths.get("target/gw-input/gateway.xlsx");
        Assumptions.assumeTrue(Files.isRegularFile(file), "target/gw-input/gateway.xlsx not present");
        GatewayListService gateway = service();Map<String, int[]> counts = new LinkedHashMap<>();
        for (String module : Arrays.asList("FILEGD", "FILEGO")) {
            Preview preview = gateway.preview(module, "BPS文件网关文件清单-汇总.xlsx", Files.readAllBytes(file));
            GatewayState state = gateway.confirm(module, preview.getToken(), preview.getRevision());
            for (Sheet sheet : state.getSheets()) counts.put(module + "-" + sheet.getKey(), new int[]{sheet.getRows().size(), (int) sheet.getRows().stream().filter(Record::isDeleted).count(), sheet.getColumns().size()});
        }
        counts.forEach((key, value) -> System.out.println("gateway " + key + " rows=" + value[0] + " deleted=" + value[1] + " columns=" + value[2]));
        assertEquals(152, counts.get("FILEGD-apply")[0]);assertEquals(41, counts.get("FILEGD-apply")[1]);
        assertEquals(3, counts.get("FILEGO-apply")[1], "the 3 rows whose 状态 is 己删除");assertEquals(0, counts.get("FILEGO-systems")[1]);
        assertEquals(312, counts.get("FILEGD-subscription")[0]);
    }
}
