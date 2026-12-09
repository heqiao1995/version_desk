package com.autopack;

import com.autopack.util.XlsxWorkbook;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.jupiter.api.Assertions.*;

class XlsxWorkbookTest {
    private static final String NS = XlsxWorkbook.NS;

    static byte[] workbook(String sheetXml, String sharedStrings) throws Exception {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("xl/workbook.xml", "<workbook xmlns=\"" + NS + "\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets><sheet name=\"S\" sheetId=\"1\" r:id=\"r1\"/></sheets></workbook>");
        files.put("xl/_rels/workbook.xml.rels", "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"r1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/></Relationships>");
        files.put("xl/styles.xml", "<styleSheet xmlns=\"" + NS + "\"><fonts count=\"2\"><font/><font><strike/></font></fonts><cellXfs count=\"2\"><xf fontId=\"0\"/><xf fontId=\"1\"/></cellXfs></styleSheet>");
        if (sharedStrings != null) files.put("xl/sharedStrings.xml", "<sst xmlns=\"" + NS + "\">" + sharedStrings + "</sst>");
        files.put("xl/worksheets/sheet1.xml", "<worksheet xmlns=\"" + NS + "\">" + sheetXml + "</worksheet>");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, String> file : files.entrySet()) { zip.putNextEntry(new ZipEntry(file.getKey())); zip.write(file.getValue().getBytes(StandardCharsets.UTF_8)); zip.closeEntry(); }
        }
        return out.toByteArray();
    }
    private static String inline(String ref, String text, String style) {
        return "<c" + (ref == null ? "" : " r=\"" + ref + "\"") + (style == null ? "" : " s=\"" + style + "\"") + " t=\"inlineStr\"><is><t>" + text + "</t></is></c>";
    }

    @Test
    void missingRowAndCellReferencesFollowDocumentOrder() throws Exception {
        String sheet = "<sheetData><row>" + inline(null, "a", null) + inline(null, "b", null) + "</row>"
                + "<row r=\"5\">" + inline("C5", "c", null) + inline(null, "d", "1") + "</row>"
                + "<row>" + inline(null, "e", null) + "</row></sheetData>";
        XlsxWorkbook workbook = new XlsxWorkbook(workbook(sheet, null));
        List<XlsxWorkbook.Row> rows = workbook.rows("S", 5);
        assertEquals(Arrays.asList(1, 5, 6), Arrays.asList(rows.get(0).number, rows.get(1).number, rows.get(2).number));
        assertEquals(Arrays.asList("a", "b", "", "", ""), rows.get(0).values);
        assertEquals(Arrays.asList("", "", "c", "d", ""), rows.get(1).values);
        assertEquals("e", rows.get(2).get(0));
        assertEquals(Collections.singleton("D5"), workbook.struckCells("S"));
        assertEquals(rows.get(1).values, workbook.mergedRows("S", 5).get(1).values);
    }

    @Test
    void richTextKeepsRunsButIgnoresPhoneticHints() throws Exception {
        String shared = "<si><r><t>中</t></r><r><rPr><b/></rPr><t>文</t></r><rPh sb=\"0\" eb=\"1\"><t>ちゅう</t></rPh></si><si><t>名称</t><rPh sb=\"0\" eb=\"2\"><t>めいしょう</t></rPh></si>";
        String sheet = "<sheetData><row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c>"
                + "<c r=\"C1\" t=\"inlineStr\"><is><t>行</t><rPh sb=\"0\" eb=\"1\"><t>ぎょう</t></rPh></is></c></row></sheetData>";
        assertEquals(Arrays.asList("中文", "名称", "行"), new XlsxWorkbook(workbook(sheet, shared)).rows("S", 3).get(0).values);
    }

    @Test
    void replacedRowsUseRealColumnNamesBeyondZ() throws Exception {
        StringBuilder header = new StringBuilder("<sheetData><row r=\"1\">");
        List<String> values = new ArrayList<>();
        for (int i = 0; i < 28; i++) { header.append(inline(null, "h" + i, null)); values.add("v" + i); }
        header.append("</row></sheetData>");
        XlsxWorkbook workbook = new XlsxWorkbook(workbook(header.toString(), null));
        workbook.replaceRows("S", Collections.singletonList(values));
        String xml = new String(workbook.sheetBytes("S"), StandardCharsets.UTF_8);
        assertTrue(xml.contains("r=\"AB2\""), xml);
        assertFalse(xml.contains("r=\"[2\""), xml);
        List<XlsxWorkbook.Row> rows = new XlsxWorkbook(workbook.bytes()).rows("S", 28);
        assertEquals("v27", rows.get(1).get(27));
        assertEquals("h27", rows.get(0).get(27));
    }

    @Test
    void struckMergedRegionsHaveACellBudget() throws Exception {
        String struck = "<sheetData><row r=\"1\">" + inline("A1", "x", "1") + "</row></sheetData>";
        XlsxWorkbook small = new XlsxWorkbook(workbook(struck + "<mergeCells><mergeCell ref=\"A1:B3\"/></mergeCells>", null));
        assertEquals(6, small.struckCells("S").size());
        XlsxWorkbook large = new XlsxWorkbook(workbook(struck + "<mergeCells><mergeCell ref=\"A1:DX2000\"/></mergeCells>", null));
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> large.struckCells("S"));
        assertTrue(failure.getMessage().contains("200000"), failure.getMessage());
    }

    @Test
    void oversizeMessageIsNotTiedToTheFlowWorkbook() {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> new XlsxWorkbook(new byte[10 * 1024 * 1024 + 1]));
        assertEquals("XLSX 不能超过 10 MB", failure.getMessage());
    }
}
