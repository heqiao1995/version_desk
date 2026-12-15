package com.autopack.service;

import com.autopack.util.XlsxWorkbook;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import javax.xml.stream.*;

/** Read-only XLSX difference for a changed delivery file. Formulas are displayed, never evaluated. */
final class WorkbookComparison {
    private static final int MAX_ARCHIVE = 10 * 1024 * 1024, MAX_XML = 12 * 1024 * 1024;
    private static final int MAX_CELLS = 50000, MAX_CHARACTERS = 2 * 1024 * 1024;
    private static final int MAX_LINES = 30, LINE_LENGTH = 320;

    private WorkbookComparison() {}

    static Map<String,Object> detail(Path left, Path right) {
        Difference diff = new Difference();
        try {
            Map<String,Map<String,String>> before = readWorkbook(left);
            Map<String,Map<String,String>> after = readWorkbook(right);
            Set<String> sheets = new LinkedHashSet<>(before.keySet());
            sheets.addAll(after.keySet());
            for (String sheet : sheets) {
                Map<String,String> oldCells = before.get(sheet), newCells = after.get(sheet);
                if (oldCells == null) diff.addSheet(sheet, true);
                if (newCells == null) diff.addSheet(sheet, false);
                if (oldCells == null) oldCells = Collections.emptyMap();
                if (newCells == null) newCells = Collections.emptyMap();
                for (Map.Entry<String,String> cell : oldCells.entrySet()) {
                    String changed = newCells.get(cell.getKey());
                    if (!cell.getValue().equals(changed)) {
                        diff.cells++;
                        diff.line(diff.removed, sheet + "!" + cell.getKey() + " = " + cell.getValue());
                        if (changed != null) diff.line(diff.added, sheet + "!" + cell.getKey() + " = " + changed);
                    }
                }
                for (Map.Entry<String,String> cell : newCells.entrySet()) {
                    if (!oldCells.containsKey(cell.getKey())) {
                        diff.cells++;
                        diff.line(diff.added, sheet + "!" + cell.getKey() + " = " + cell.getValue());
                    }
                }
            }
            if (diff.sheets == 0 && !new ArrayList<>(before.keySet()).equals(new ArrayList<>(after.keySet()))) {
                diff.line(diff.removed, "工作表顺序：" + String.join("、",before.keySet()));
                diff.line(diff.added, "工作表顺序：" + String.join("、",after.keySet()));
                diff.sheets++;
            }
            return diff.result(diff.sheets == 0 && diff.cells == 0
                    ? "工作表名称、顺序、单元格值及公式相同。文件差异可能来自格式、图片、文档属性或压缩信息。"
                    : "工作表差异 " + diff.sheets + " 处，单元格差异 " + diff.cells + " 处。");
        } catch (IOException | XMLStreamException | IllegalArgumentException ex) {
            Difference fallback = new Difference();
            fallback.truncated = true;
            return fallback.result("工作簿超出明细读取范围或无法解析，请下载文件核对。");
        }
    }

    private static final class Difference {
        final List<String> added = new ArrayList<>(), removed = new ArrayList<>();
        int cells, sheets;
        boolean truncated;

        void addSheet(String sheet, boolean isNew) {
            sheets++;
            line(isNew ? added : removed, "工作表：" + sheet);
        }
        void line(List<String> side, String text) {
            if (side.size() == MAX_LINES) { truncated = true; return; }
            if (text.length() > LINE_LENGTH) {
                text = text.substring(0, LINE_LENGTH) + "…";
                truncated = true;
            }
            side.add(text);
        }
        Map<String,Object> result(String summary) {
            Map<String,Object> result = new LinkedHashMap<>();
            result.put("summary", summary);
            result.put("addedLines", added);
            result.put("removedLines", removed);
            result.put("truncated", truncated);
            return result;
        }
    }

    private static Map<String,Map<String,String>> readWorkbook(Path path) throws IOException, XMLStreamException {
        require(Files.size(path) <= MAX_ARCHIVE);
        try (ZipFile zip = new ZipFile(path.toFile())) {
            require(zip.size() <= 1000);
            return new Reader(zip).sheets();
        }
    }

    @FunctionalInterface
    private interface ElementReader {
        void read(XMLStreamReader xml) throws XMLStreamException;
    }

    private static final class Reader {
        final ZipFile zip;
        final XMLInputFactory factory = XMLInputFactory.newFactory();
        final List<String> strings = new ArrayList<>();
        int xmlBytes, cells, characters;

        Reader(ZipFile zip) {
            this.zip = zip;
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
            factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
            factory.setXMLResolver((a,b,c,d) -> { throw new XMLStreamException("禁止外部 XML 引用"); });
        }

        Map<String,Map<String,String>> sheets() throws IOException, XMLStreamException {
            Map<String,String> relations = new HashMap<>(), sheetParts = new LinkedHashMap<>();
            String[] shared = {"xl/sharedStrings.xml"};
            part("xl/_rels/workbook.xml.rels", "Relationships", xml -> {
                if (!"Relationship".equals(xml.getLocalName()) || "External".equals(attr(xml,"TargetMode"))) return;
                String target = attr(xml,"Target"), type = attr(xml,"Type");
                String part = target.startsWith("/") ? target.substring(1) : "xl/" + target;
                require(relations.put(attr(xml,"Id"), part) == null);
                if (type.endsWith("/sharedStrings")) shared[0] = part;
            });
            part("xl/workbook.xml", "workbook", xml -> {
                if (!"sheet".equals(xml.getLocalName())) return;
                String id = null;
                for (int i = 0; i < xml.getAttributeCount(); i++) {
                    if ("id".equals(xml.getAttributeLocalName(i))) id = xml.getAttributeValue(i);
                }
                String name = attr(xml,"name"), part = relations.get(id);
                require(part != null && !name.isEmpty() && name.length() <= 31 && sheetParts.size() < 100);
                require(sheetParts.put(name, part) == null);
            });
            require(!sheetParts.isEmpty());
            if (zip.getEntry(shared[0]) != null) {
                part(shared[0], "sst", xml -> {
                    if (!"si".equals(xml.getLocalName())) return;
                    require(strings.size() < MAX_CELLS);
                    strings.add(richText(xml));
                });
            }
            Map<String,Map<String,String>> values = new LinkedHashMap<>();
            for (Map.Entry<String,String> sheet : sheetParts.entrySet()) values.put(sheet.getKey(), cells(sheet.getValue()));
            return values;
        }

        Map<String,String> cells(String path) throws IOException, XMLStreamException {
            Map<String,String> values = new LinkedHashMap<>();
            int[] position = {0, 0};
            part(path, "worksheet", xml -> {
                if ("row".equals(xml.getLocalName())) {
                    String r = attr(xml,"r");
                    position[0] = r.isEmpty() ? position[0] + 1 : Integer.parseInt(r);
                    require(position[0] >= 1 && position[0] <= 1048576);
                    position[1] = 0;
                } else if ("c".equals(xml.getLocalName())) {
                    require(++cells <= MAX_CELLS && position[0] > 0);
                    String ref = attr(xml,"r");
                    if (ref.isEmpty()) {
                        require(++position[1] <= 16384);
                        ref = column(position[1]) + position[0];
                    } else {
                        int i = 0, col = 0;
                        while (i < ref.length() && ref.charAt(i) >= 'A' && ref.charAt(i) <= 'Z') {
                            col = col * 26 + ref.charAt(i++) - 'A' + 1;
                            require(col <= 16384);
                        }
                        require(col > 0 && ref.substring(i).equals(String.valueOf(position[0])));
                        position[1] = col;
                    }
                    String value = cell(xml);
                    if (value != null) {
                        characters += value.length();
                        require(characters <= MAX_CHARACTERS && values.put(ref,value) == null);
                    }
                }
            });
            return values;
        }

        String cell(XMLStreamReader xml) throws XMLStreamException {
            String type = attr(xml,"t"), value = "", formula = null;
            while (xml.hasNext()) {
                int event = xml.next();
                if (event == XMLStreamConstants.END_ELEMENT && "c".equals(xml.getLocalName())) break;
                if (event != XMLStreamConstants.START_ELEMENT) continue;
                switch (xml.getLocalName()) {
                    case "f":
                        String kind = attr(xml,"t");
                        String metadata = kind.isEmpty() || "normal".equals(kind) ? "" :
                                " [" + kind + " " + attr(xml,"si") + " " + attr(xml,"ref") + "]";
                        formula = "=" + xml.getElementText() + metadata;
                        break;
                    case "v": value = xml.getElementText(); break;
                    case "is": value = richText(xml); break;
                    default: break;
                }
            }
            if (formula != null) return "公式 " + formula + (value.isEmpty() ? "" : "（缓存值 " + value + "）");
            if ("s".equals(type)) {
                int index = Integer.parseInt(value);
                require(index >= 0 && index < strings.size());
                value = strings.get(index);
            }
            if (value.isEmpty()) return null;
            switch (type) {
                case "s": case "str": case "inlineStr": return "文本 " + value;
                case "b": return "逻辑值 " + value;
                case "e": return "错误值 " + value;
                case "d": return "日期 " + value;
                default: return "数值 " + value;
            }
        }

        // Skip attachments/drawings and bound the bytes actually inflated, independently of ZIP metadata.
        void part(String name, String root, ElementReader element) throws IOException, XMLStreamException {
            ZipEntry entry = zip.getEntry(name);
            require(entry != null && !entry.isDirectory() && entry.getSize() <= MAX_XML - xmlBytes);
            try (InputStream data = new BufferedInputStream(zip.getInputStream(entry));
                 InputStream limited = new FilterInputStream(data) {
                     @Override public int read() throws IOException {
                         int result = super.read(); if (result >= 0) count(1); return result;
                     }
                     @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                         int result = super.read(bytes,offset,length); if (result > 0) count(result); return result;
                     }
                     void count(int size) { xmlBytes += size; require(xmlBytes <= MAX_XML); }
                 }) {
                XMLStreamReader xml = factory.createXMLStreamReader(limited);
                try {
                    String namespace = null;
                    while (xml.hasNext()) {
                        int event = xml.next();
                        require(event != XMLStreamConstants.DTD);
                        if (event != XMLStreamConstants.START_ELEMENT) continue;
                        if (namespace == null) {
                            namespace = xml.getNamespaceURI();
                            require(root.equals(xml.getLocalName()) && validNamespace(namespace,root));
                        } else if (namespace.equals(xml.getNamespaceURI())) {
                            element.read(xml);
                        }
                    }
                    require(namespace != null);
                } finally { xml.close(); }
            }
        }
    }

    private static boolean validNamespace(String namespace, String root) {
        if ("Relationships".equals(root)) return "http://schemas.openxmlformats.org/package/2006/relationships".equals(namespace);
        return XlsxWorkbook.NS.equals(namespace) || "http://purl.oclc.org/ooxml/spreadsheetml/main".equals(namespace);
    }

    private static String richText(XMLStreamReader xml) throws XMLStreamException {
        StringBuilder text = new StringBuilder();
        int depth = 1, phoneticDepth = 0;
        while (depth > 0 && xml.hasNext()) {
            int event = xml.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                depth++;
                if ("rPh".equals(xml.getLocalName())) phoneticDepth = depth;
                if (phoneticDepth == 0 && "t".equals(xml.getLocalName())) {
                    text.append(xml.getElementText());
                    require(text.length() <= 32767);
                    depth--;
                }
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                if (depth == phoneticDepth) phoneticDepth = 0;
                depth--;
            }
        }
        return text.toString();
    }

    private static String attr(XMLStreamReader xml, String name) {
        String value = xml.getAttributeValue(null,name);
        return value == null ? "" : value;
    }
    private static String column(int col) {
        StringBuilder name = new StringBuilder();
        for (int i = col; i > 0; i = (i - 1) / 26) name.append((char)('A' + (i - 1) % 26));
        return name.reverse().toString();
    }
    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("工作簿超出明细读取范围或结构无效");
    }
}
