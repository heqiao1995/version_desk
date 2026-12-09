package com.autopack.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** List exports and imports. {@link #build}: a one-sheet workbook of text cells: a bold, frozen, filterable header row and the given rows, for list exports. */
public final class XlsxTables {
    private XlsxTables() {}
    public static final int MAX_ROWS = 20000, MAX_COLUMNS = 128, MAX_CELL = 32000;

    public static byte[] build(String sheet, List<String> headers, List<List<String>> rows) {
        if (headers == null || headers.isEmpty() || headers.size() > MAX_COLUMNS) throw new IllegalArgumentException("导出的列数应为 1-" + MAX_COLUMNS);
        if (rows == null || rows.size() > MAX_ROWS) throw new IllegalArgumentException("一次最多导出 " + MAX_ROWS + " 行");
        String name = sheet == null || sheet.trim().isEmpty() ? "Sheet1" : sheet.trim().replaceAll("[\\\\/?*\\[\\]:]", "_");
        if (name.length() > 31) name = name.substring(0, 31);
        StringBuilder data = new StringBuilder();
        data.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><worksheet xmlns=\"").append(XlsxWorkbook.NS).append("\">");
        data.append("<sheetViews><sheetView workbookViewId=\"0\"><pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/></sheetView></sheetViews><cols>");
        for (int column = 0; column < headers.size(); column++) {
            int width = width(headers.get(column));
            for (List<String> row : rows) if (row != null && column < row.size()) width = Math.max(width, width(row.get(column)));
            data.append("<col min=\"").append(column + 1).append("\" max=\"").append(column + 1).append("\" width=\"").append(Math.min(60, width + 2)).append("\" customWidth=\"1\"/>");
        }
        data.append("</cols><sheetData>");
        row(data, 1, headers, 1);
        for (int index = 0; index < rows.size(); index++) {
            List<String> row = rows.get(index);
            if (row == null || row.size() > headers.size()) throw new IllegalArgumentException("第 " + (index + 2) + " 行的列数和表头不一致");
            row(data, index + 2, row, 0);
        }
        String last = column(headers.size()) + (rows.size() + 1);
        data.append("</sheetData><autoFilter ref=\"A1:").append(last).append("\"/></worksheet>");
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream(); ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            put(zip, "[Content_Types].xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/><Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/><Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/></Types>");
            put(zip, "_rels/.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>");
            put(zip, "xl/workbook.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><workbook xmlns=\"" + XlsxWorkbook.NS + "\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets><sheet name=\"" + escape(name) + "\" sheetId=\"1\" r:id=\"rId1\"/></sheets><definedNames><definedName name=\"_xlnm._FilterDatabase\" localSheetId=\"0\" hidden=\"1\">'" + escape(name.replace("'", "''")) + "'!$A$1:$" + column(headers.size()) + "$" + (rows.size() + 1) + "</definedName></definedNames></workbook>");
            put(zip, "xl/_rels/workbook.xml.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/><Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/></Relationships>");
            put(zip, "xl/styles.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><styleSheet xmlns=\"" + XlsxWorkbook.NS + "\"><fonts count=\"2\"><font><sz val=\"11\"/><name val=\"等线\"/></font><font><b/><sz val=\"11\"/><name val=\"等线\"/></font></fonts><fills count=\"3\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill><fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFEEF0F8\"/></patternFill></fill></fills><borders count=\"1\"><border/></borders><cellStyleXfs count=\"1\"><xf/></cellStyleXfs><cellXfs count=\"2\"><xf applyAlignment=\"1\"><alignment vertical=\"top\" wrapText=\"1\"/></xf><xf fontId=\"1\" fillId=\"2\" applyFont=\"1\" applyFill=\"1\"/></cellXfs></styleSheet>");
            put(zip, "xl/worksheets/sheet1.xml", data.toString());
            zip.finish();
            return bytes.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("生成导出文件失败", ex);
        }
    }
    /** A table read back from an uploaded workbook: the header row and the data rows below it. */
    public static final class Table {
        public String sheet;public int headerRow;public List<String> headers = new java.util.ArrayList<>();public List<Map<String, Object>> rows = new java.util.ArrayList<>();
    }
    /**
     * Finds, in the first sheets, the first row (within the first 10 rows) that has a cell equal to {@code key}, and
     * returns it as headers with the non-empty rows below. Cells are text as Excel stores them (dates as serial numbers).
     */
    public static Table read(byte[] bytes, String key) {
        if (key == null || key.trim().isEmpty()) throw new IllegalArgumentException("缺少用于匹配的字段名");
        XlsxWorkbook workbook = new XlsxWorkbook(bytes, 20);
        for (String sheet : workbook.sheetNames()) {
            List<XlsxWorkbook.Row> rows = workbook.rows(sheet, MAX_COLUMNS);
            for (XlsxWorkbook.Row header : rows) {
                if (header.number > 10) break;
                if (!header.values.contains(key.trim())) continue;
                Table table = new Table();table.sheet = sheet;table.headerRow = header.number;
                int width = 0;for (int i = 0; i < header.values.size(); i++) if (!header.get(i).isEmpty()) width = i + 1;
                table.headers.addAll(header.values.subList(0, width));
                for (XlsxWorkbook.Row row : rows) {
                    if (row.number <= header.number) continue;
                    List<String> values = new java.util.ArrayList<>(row.values.subList(0, width));
                    if (values.stream().allMatch(String::isEmpty)) continue;
                    Map<String, Object> item = new java.util.LinkedHashMap<>();item.put("row", row.number);item.put("values", values);table.rows.add(item);
                }
                return table;
            }
        }
        throw new IllegalArgumentException("没有找到包含“" + key.trim() + "”列的表头（须在某个工作表的前 10 行）");
    }
    private static void row(StringBuilder data, int number, List<String> values, int style) {
        data.append("<row r=\"").append(number).append("\">");
        for (int column = 0; column < values.size(); column++) {
            String value = values.get(column) == null ? "" : values.get(column);
            if (value.length() > MAX_CELL) throw new IllegalArgumentException("单元格内容过长（第 " + number + " 行）");
            if (value.isEmpty() && style == 0) continue;
            data.append("<c r=\"").append(column(column + 1)).append(number).append("\" t=\"inlineStr\"");
            if (style > 0) data.append(" s=\"").append(style).append("\"");
            data.append("><is><t xml:space=\"preserve\">").append(escape(value)).append("</t></is></c>");
        }
        data.append("</row>");
    }
    private static int width(String value) {
        int width = 0, line = 0;
        if (value == null) return 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\n') { width = Math.max(width, line); line = 0; } else line += c > 255 ? 2 : 1;
        }
        return Math.max(width, line);
    }
    private static void put(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));zip.write(content.getBytes(StandardCharsets.UTF_8));zip.closeEntry();
    }
    /** XML text; characters not allowed in XML 1.0 are dropped. */
    static String escape(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '&') out.append("&amp;"); else if (c == '<') out.append("&lt;"); else if (c == '>') out.append("&gt;"); else if (c == '"') out.append("&quot;");
            else if (c < 0x20 && c != '\n' && c != '\t' && c != '\r') continue;
            else out.append(c);
        }
        return out.toString();
    }
    private static String column(int number) {
        StringBuilder result = new StringBuilder();
        for (int n = number; n > 0; n = (n - 1) / 26) result.insert(0, (char) ('A' + (n - 1) % 26));
        return result.toString();
    }
}
