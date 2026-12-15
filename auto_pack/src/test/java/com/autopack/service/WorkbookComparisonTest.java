package com.autopack.service;

import com.autopack.util.XlsxTables;
import com.autopack.util.XlsxWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkbookComparisonTest {
    @TempDir Path dir;
    private static final String NS = XlsxWorkbook.NS;
    private static final String EMPTY = "<sheetData/>";
    private static final String SHARED = "<sst xmlns=\"" + NS + "\"><si><r><t>版本</t></r><r><t>号</t></r>" +
            "<rPh sb=\"0\" eb=\"1\"><t>ban</t></rPh></si></sst>";

    private Path workbook(String shared, String... namesAndXml) throws Exception {
        Path file = Files.createTempFile(dir, "compare-", ".xlsx");
        StringBuilder sheets = new StringBuilder(), rels = new StringBuilder();
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (int i = 0; i < namesAndXml.length; i += 2) {
                String name = namesAndXml[i], path = "worksheets/sheet" + i + ".xml";
                sheets.append("<sheet name=\"").append(name).append("\" r:id=\"r").append(i).append("\"/>");
                rels.append("<Relationship Id=\"r").append(i).append("\" Target=\"").append(path).append("\"/>");
                entry(zip, "xl/" + path, "<worksheet xmlns=\"" + NS + "\">" + namesAndXml[i+1] + "</worksheet>");
            }
            entry(zip,"xl/workbook.xml","<workbook xmlns=\"" + NS + "\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets>" + sheets + "</sheets></workbook>");
            entry(zip,"xl/_rels/workbook.xml.rels","<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" + rels + "</Relationships>");
            if (shared != null) entry(zip,"xl/sharedStrings.xml",shared);
        }
        return file;
    }

    private static void entry(ZipOutputStream zip, String part, String xml) throws IOException {
        zip.putNextEntry(new ZipEntry(part));
        zip.write(xml.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    @Test void reportsCoordinatesAndFormulasAndIncludesAddedAndDeletedEmptySheets() throws Exception {
        String before = "<sheetData><row r=\"3\"><c r=\"B3\" t=\"s\"><v>0</v></c><c><f>SUM(A1:A2)</f><v>10</v></c>" +
                "<c r=\"AA3\"><v>17</v></c></row></sheetData>";
        String after = "<sheetData><row r=\"3\"><c r=\"B3\" t=\"inlineStr\"><is><t>版本号</t></is></c><c><f>SUM(A1:A3)</f><v>10</v></c>" +
                "<c r=\"AA3\"><v>18</v></c></row></sheetData>";
        Map<String,Object> diff = WorkbookComparison.detail(
                workbook(SHARED,"详情",before,"旧空表",EMPTY),workbook(null,"详情",after,"新空表",EMPTY));
        assertEquals("工作表差异 2 处，单元格差异 2 处。",diff.get("summary"));
        assertEquals(Arrays.asList("详情!C3 = 公式 =SUM(A1:A2)（缓存值 10）","详情!AA3 = 数值 17","工作表：旧空表"),diff.get("removedLines"));
        assertEquals(Arrays.asList("详情!C3 = 公式 =SUM(A1:A3)（缓存值 10）","详情!AA3 = 数值 18","工作表：新空表"),diff.get("addedLines"));
        assertEquals(false,diff.get("truncated"));
    }

    @Test void distinguishesReorderedSheetsAndFileOnlyChanges() throws Exception {
        Path left = workbook(null,"A","<sheetViews/>" + EMPTY,"B",EMPTY);
        Map<String,Object> ordered = WorkbookComparison.detail(left,workbook(null,"B",EMPTY,"A",EMPTY));
        assertEquals(Collections.singletonList("工作表顺序：B、A"),ordered.get("addedLines"));
        Map<String,Object> formatting = WorkbookComparison.detail(left,workbook(null,"A",EMPTY,"B",EMPTY));
        assertTrue(formatting.get("summary").toString().contains("格式"));
        assertEquals(Collections.emptyList(),formatting.get("removedLines"));
        assertEquals(false,formatting.get("truncated"));
    }

    @Test void corruptOrOversizeFilesFallbackAndExternalEntitiesAreNeverRead() throws Exception {
        Path valid = workbook(null,"S",EMPTY);
        Path oversized = Files.createTempFile(dir,"large-",".xlsx");
        try (RandomAccessFile file = new RandomAccessFile(oversized.toFile(),"rw")) { file.setLength(11 * 1024 * 1024L); }
        Path corrupt = Files.write(dir.resolve("short.xlsx"),new byte[]{1,2,3});
        String blockedXml = "<!DOCTYPE sst [<!ENTITY x SYSTEM \"file:///missing-workbook-entity\">]><sst xmlns=\"" + NS + "\"><si><t>&x;</t></si></sst>";
        for (Path file : Arrays.asList(oversized,corrupt,workbook(blockedXml,"S",EMPTY))) {
            Map<String,Object> diff = WorkbookComparison.detail(valid,file);
            assertEquals(true,diff.get("truncated"));
            assertTrue(diff.get("summary").toString().contains("下载文件核对"));
            assertEquals(Collections.emptyList(),diff.get("addedLines"));
        }
    }

    @Test void boundsDetailLinesAndTextButCountsAllChanges() throws Exception {
        List<List<String>> values = new ArrayList<>();
        char[] text = new char[400]; Arrays.fill(text,'长');
        for (int i=0; i<40; i++) values.add(Collections.singletonList(new String(text)));
        Path left = Files.write(dir.resolve("left.xlsx"),XlsxTables.build("S",Collections.singletonList("标题"),Collections.emptyList()));
        Path right = Files.write(dir.resolve("right.xlsx"),XlsxTables.build("S",Collections.singletonList("标题"),values));
        Map<String,Object> diff = WorkbookComparison.detail(left,right);
        assertEquals("工作表差异 0 处，单元格差异 40 处。",diff.get("summary"));
        assertEquals(true,diff.get("truncated"));
        List<?> lines = (List<?>)diff.get("addedLines");
        assertEquals(30,lines.size());
        assertTrue(lines.get(0).toString().endsWith("…"));
    }
}
