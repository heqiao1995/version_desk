package com.autopack.util;

import org.w3c.dom.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Bounded OOXML reader and template row editor. Untouched ZIP parts retain their original bytes. */
public final class XlsxWorkbook {
    public static final String NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private final Map<String, byte[]> parts = new LinkedHashMap<>();
    private final Map<String, String> sheets = new LinkedHashMap<>();
    private final List<String> strings = new ArrayList<>();
    private final Set<Integer> struckStrings = new HashSet<>();
    // Read-only caches: each part is parsed once per workbook; every write goes through store(), which drops them.
    private final Map<String, Document> parsed = new HashMap<>();
    private final Map<String, List<SheetRow>> positions = new HashMap<>();
    private final Map<String, Set<String>> struckBySheet = new HashMap<>();
    private Set<Integer> struckStyles;
    private long struckMergeCells;

    public XlsxWorkbook(byte[] bytes) {
        this(bytes,20);
    }
    public XlsxWorkbook(byte[] bytes,int maximumSheets) {
        if(maximumSheets<1||maximumSheets>100)throw new IllegalArgumentException("工作表上限无效");
        if (bytes.length > 10 * 1024 * 1024) throw new IllegalArgumentException("XLSX 不能超过 10 MB");
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry; int total = 0, count = 0;
            byte[] buffer = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (++count > 1000 || name.startsWith("/") || name.contains("..") || name.contains("\\") || parts.containsKey(name))
                    throw new IllegalArgumentException("XLSX 中包含重复、不安全路径或过多文件");
                ByteArrayOutputStream output = new ByteArrayOutputStream(); int read;
                while ((read = zip.read(buffer)) != -1) {
                    total += read;
                    if (total > 50 * 1024 * 1024) throw new IllegalArgumentException("XLSX 解压内容不能超过 50 MB");
                    output.write(buffer, 0, read);
                }
                if (!entry.isDirectory()) parts.put(name, output.toByteArray());
            }
            Document workbook = xml(required("xl/workbook.xml"));
            Map<String, String> relations = new HashMap<>();
            NodeList links = xml(required("xl/_rels/workbook.xml.rels")).getDocumentElement().getChildNodes();
            for (int i = 0; i < links.getLength(); i++) if (links.item(i) instanceof Element) {
                Element link = (Element) links.item(i);
                if ("External".equals(link.getAttribute("TargetMode"))) continue;
                relations.put(link.getAttribute("Id"), link.getAttribute("Target"));
            }
            NodeList nodes = workbook.getElementsByTagNameNS(NS, "sheet");
            if (nodes.getLength() > maximumSheets) throw new IllegalArgumentException("XLSX 工作表数量过多");
            for (int i = 0; i < nodes.getLength(); i++) {
                Element node = (Element) nodes.item(i);
                String target = relations.get(node.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id"));
                if (target == null || target.contains("..")) throw new IllegalArgumentException("XLSX 工作表引用无效");
                String part = target.startsWith("/") ? target.substring(1) : "xl/" + target;
                required(part);
                if (sheets.put(node.getAttribute("name"), part) != null) throw new IllegalArgumentException("XLSX 工作表名称重复");
            }
            if (parts.containsKey("xl/sharedStrings.xml")) {
                NodeList items = xml(parts.get("xl/sharedStrings.xml")).getElementsByTagNameNS(NS, "si");
                for (int i = 0; i < items.getLength(); i++) {strings.add(text((Element) items.item(i)));if(struck((Element)items.item(i)))struckStrings.add(i);}
            }
        } catch (IllegalArgumentException ex) { throw ex; }
        catch (Exception ex) { throw new IllegalArgumentException("无法读取 XLSX，请确认文件完整且未加密", ex); }
    }

    public List<String> sheetNames() { return new ArrayList<>(sheets.keySet()); }

    public byte[] sheetBytes(String name) { return required(sheetPart(name)).clone(); }

    public List<Row> rows(String name, int width) {
        List<Row> result = new ArrayList<>();
        for (SheetRow node : sheetRows(name)) {
            List<String> values = new ArrayList<>(Collections.nCopies(width, ""));
            List<String> formulas = new ArrayList<>();
            boolean nonempty = false;
            for (SheetCell cell : node.cells) {
                int col = cell.column;
                String value = value(cell.element);
                if (cell.element.getElementsByTagNameNS(NS, "f").getLength() > 0) { formulas.add(cell.ref); nonempty = true; }
                if (!value.trim().isEmpty()) {
                    nonempty = true;
                    if (col < 1 || col > width) throw new IllegalArgumentException(name + "!" + cell.ref + "：包含模板列之外的数据");
                }
                if (col >= 1 && col <= width) values.set(col - 1, value.trim());
            }
            if (nonempty) result.add(new Row(node.number, values, formulas));
            if (result.size() > 5000) throw new IllegalArgumentException(name + " 数据行不能超过 5000 行");
        }
        return result;
    }

    /** Row and column numbers per cell; a missing {@code r} attribute follows the previous row or cell, as Excel does. */
    private List<SheetRow> sheetRows(String name) {
        String part = sheetPart(name);
        List<SheetRow> cached = positions.get(part);
        if (cached != null) return cached;
        NodeList nodes = readOnly(part).getElementsByTagNameNS(NS, "row");
        List<SheetRow> result = new ArrayList<>();
        int previousRow = 0;
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            int number = node.hasAttribute("r") ? number(node.getAttribute("r"), name + " 的行号无效：") : previousRow + 1;
            previousRow = number;
            SheetRow row = new SheetRow(number);
            NodeList cells = node.getElementsByTagNameNS(NS, "c");
            int previousColumn = 0;
            for (int j = 0; j < cells.getLength(); j++) {
                Element cell = (Element) cells.item(j);
                String ref = cell.getAttribute("r"); int col;
                if (ref.isEmpty()) { col = previousColumn + 1; ref = column(col) + number; }
                else { col = 0; for (int k = 0; k < ref.length() && Character.isLetter(ref.charAt(k)); k++) col = col * 26 + ref.charAt(k) - 'A' + 1; }
                previousColumn = col;
                row.cells.add(new SheetCell(cell, col, ref));
            }
            result.add(row);
        }
        positions.put(part, result);
        return result;
    }
    private static int number(String value, String message) {
        try { int number = Integer.parseInt(value); if (number < 1) throw new NumberFormatException(); return number; }
        catch (NumberFormatException ex) { throw new IllegalArgumentException(message + value); }
    }
    private static final class SheetRow {
        final int number; final List<SheetCell> cells = new ArrayList<>();
        SheetRow(int number) { this.number = number; }
    }
    private static final class SheetCell {
        final Element element; final int column; final String ref;
        SheetCell(Element element, int column, String ref) { this.element = element; this.column = column; this.ref = ref; }
    }

    /** Read-only merged-cell expansion for the interface inventory; normal template readers are unchanged. */
    public List<Row> mergedRows(String name,int width) {
        List<Row> rows=rows(name,width);Map<Integer,Row> byNumber=new HashMap<>();for(Row row:rows)byNumber.put(row.number,row);
        NodeList merges=readOnly(sheetPart(name)).getElementsByTagNameNS(NS,"mergeCell");
        for(int i=0;i<merges.getLength();i++) {
            int[] bounds=bounds(((Element)merges.item(i)).getAttribute("ref"));
            if(bounds[1]>width||bounds[3]>10000)throw new IllegalArgumentException("接口汇总合并区域超出读取范围");
            Row anchor=byNumber.get(bounds[2]);if(anchor==null)continue;String value=anchor.get(bounds[0]-1);
            for(Row row:rows)if(row.number>=bounds[2]&&row.number<=bounds[3])for(int col=bounds[0];col<=bounds[1];col++)if(row.get(col-1).isEmpty())row.values.set(col-1,value);
        }return rows;
    }
    /** Upper bound for cells added by expanding struck merged regions, summed over the whole workbook. */
    static final int MAX_STRUCK_MERGE_CELLS = 200000;
    public Set<String> struckCells(String name) {
        String part=sheetPart(name);Set<String> cached=struckBySheet.get(part);if(cached!=null)return cached;
        Set<Integer> styles=struckStyles();Set<String> result=new HashSet<>();
        for(SheetRow row:sheetRows(name))for(SheetCell position:row.cells) {
            Element cell=position.element;boolean yes=struck(cell);String style=cell.getAttribute("s");
            if(!style.isEmpty()&&styles.contains(Integer.parseInt(style)))yes=true;
            if("s".equals(cell.getAttribute("t"))){NodeList value=cell.getElementsByTagNameNS(NS,"v");if(value.getLength()>0&&struckStrings.contains(Integer.parseInt(value.item(0).getTextContent())))yes=true;}
            if(yes)result.add(column(position.column)+row.number);
        }
        NodeList merges=readOnly(part).getElementsByTagNameNS(NS,"mergeCell");
        for(int i=0;i<merges.getLength();i++) {
            int[] b=bounds(((Element)merges.item(i)).getAttribute("ref"));if(b[1]>128||b[3]>10000)throw new IllegalArgumentException("合并区域过大");
            if(!result.contains(column(b[0])+b[2]))continue;
            long area=(long)(b[3]-b[2]+1)*(b[1]-b[0]+1);
            if(area>MAX_STRUCK_MERGE_CELLS-struckMergeCells)throw new IllegalArgumentException("XLSX 中带删除线的合并区域过多或过大（展开后超过 "+MAX_STRUCK_MERGE_CELLS+" 个单元格），请取消不必要的合并后重新导入");
            struckMergeCells+=area;
            for(int r=b[2];r<=b[3];r++)for(int c=b[0];c<=b[1];c++)result.add(column(c)+r);
        }
        Set<String> value=Collections.unmodifiableSet(result);struckBySheet.put(part,value);return value;
    }
    /** References (such as B7) of numeric cells formatted as dates or times, so their serial numbers can be shown as dates. */
    public Set<String> dateCells(String name) {
        Set<Integer> styles=dateStyles();Set<String> result=new HashSet<>();if(styles.isEmpty())return result;
        for(SheetRow row:sheetRows(name))for(SheetCell position:row.cells) {
            Element cell=position.element;String type=cell.getAttribute("t"),style=cell.getAttribute("s");
            if(style.isEmpty()||!(type.isEmpty()||"n".equals(type)))continue;
            if(styles.contains(Integer.parseInt(style)))result.add(column(position.column)+row.number);
        }
        return result;
    }
    private Set<Integer> dateStyles;
    private Set<Integer> dateStyles() {
        if(dateStyles!=null)return dateStyles;
        Set<Integer> styles=new HashSet<>();
        if(parts.containsKey("xl/styles.xml")) {
            Document doc=xml(parts.get("xl/styles.xml"));Map<Integer,String> custom=new HashMap<>();
            NodeList formats=doc.getElementsByTagNameNS(NS,"numFmt");
            for(int i=0;i<formats.getLength();i++){Element format=(Element)formats.item(i);try{custom.put(Integer.parseInt(format.getAttribute("numFmtId")),format.getAttribute("formatCode"));}catch(NumberFormatException ignored){}}
            NodeList xfContainers=doc.getElementsByTagNameNS(NS,"cellXfs");
            if(xfContainers.getLength()>0){NodeList nodes=((Element)xfContainers.item(0)).getElementsByTagNameNS(NS,"xf");
                for(int i=0;i<nodes.getLength();i++){String id=((Element)nodes.item(i)).getAttribute("numFmtId");if(id.isEmpty())continue;int format;try{format=Integer.parseInt(id);}catch(NumberFormatException ex){continue;}
                    if(dateFormat(format,custom.get(format)))styles.add(i);}}
        }
        dateStyles=styles;return styles;
    }
    /** Built-in date formats 14-22 and 45-47 (and the CJK ones 27-36, 50-58), or a custom code with date or time parts outside quotes and brackets. */
    static boolean dateFormat(int id,String code) {
        if(id>=14&&id<=22||id>=45&&id<=47||id>=27&&id<=36||id>=50&&id<=58)return true;
        if(code==null)return false;
        String plain=code.replaceAll("\"[^\"]*\"","").replaceAll("\\[[^\\]]*\\]","").replaceAll("\\\\.","").toLowerCase(Locale.ROOT);
        if(plain.contains("@")||plain.contains("general"))return false;
        return plain.matches(".*[ymdhs].*")&&!plain.matches(".*[0#?].*");
    }
    /** Cell style indexes whose font is struck through; styles.xml is parsed at most once per workbook. */
    private Set<Integer> struckStyles() {
        if(struckStyles!=null)return struckStyles;
        Set<Integer> fonts=new HashSet<>(),styles=new HashSet<>();
        if(parts.containsKey("xl/styles.xml")) {
            Document doc=xml(parts.get("xl/styles.xml"));NodeList fontContainers=doc.getElementsByTagNameNS(NS,"fonts"),xfContainers=doc.getElementsByTagNameNS(NS,"cellXfs");
            if(fontContainers.getLength()>0){NodeList nodes=((Element)fontContainers.item(0)).getElementsByTagNameNS(NS,"font");for(int i=0;i<nodes.getLength();i++)if(struck((Element)nodes.item(i)))fonts.add(i);}
            if(xfContainers.getLength()>0){NodeList nodes=((Element)xfContainers.item(0)).getElementsByTagNameNS(NS,"xf");for(int i=0;i<nodes.getLength();i++){String font=((Element)nodes.item(i)).getAttribute("fontId");if(!font.isEmpty()&&fonts.contains(Integer.parseInt(font)))styles.add(i);}}
        }
        struckStyles=styles;return styles;
    }
    private static boolean struck(Element element) {
        NodeList nodes=element.getElementsByTagNameNS(NS,"strike");
        for(int i=0;i<nodes.getLength();i++){String value=((Element)nodes.item(i)).getAttribute("val");if(!value.equals("0")&&!value.equalsIgnoreCase("false"))return true;}return false;
    }
    private static int[] bounds(String ref) {
        java.util.regex.Matcher matcher=java.util.regex.Pattern.compile("([A-Z]+)([1-9][0-9]*):([A-Z]+)([1-9][0-9]*)").matcher(ref);
        if(!matcher.matches())throw new IllegalArgumentException("XLSX 合并区域无效");int first=columnNumber(matcher.group(1)),last=columnNumber(matcher.group(3));int top=Integer.parseInt(matcher.group(2)),bottom=Integer.parseInt(matcher.group(4));
        if(first>last||top>bottom)throw new IllegalArgumentException("XLSX 合并区域无效");return new int[]{first,last,top,bottom};
    }
    private static int columnNumber(String label){int number=0;for(char c:label.toCharArray())number=number*26+c-'A'+1;return number;}
    private static String column(int number){StringBuilder name=new StringBuilder();for(int n=number;n>0;n=(n-1)/26)name.insert(0,(char)('A'+(n-1)%26));return name.toString();}

    public Set<String> listValues(String name) {
        Set<String> values = new LinkedHashSet<>();
        NodeList formulas = xml(required(sheetPart(name))).getElementsByTagNameNS(NS, "formula1");
        for (int i = 0; i < formulas.getLength(); i++) {
            String formula = formulas.item(i).getTextContent();
            if (formula.startsWith("\"") && formula.endsWith("\""))
                values.addAll(Arrays.asList(formula.substring(1, formula.length() - 1).split(",")));
        }
        return values;
    }

    public void replaceRows(String name, List<List<String>> values) {
        String part = sheetPart(name);
        Document doc = xml(required(part));
        Element data = (Element) doc.getElementsByTagNameNS(NS, "sheetData").item(0);
        NodeList original = data.getElementsByTagNameNS(NS, "row");
        int width = ((Element) original.item(0)).getElementsByTagNameNS(NS, "c").getLength();
        Element prototype = original.getLength() > 1 ? (Element) original.item(1).cloneNode(true) : null;
        while (data.getElementsByTagNameNS(NS, "row").getLength() > 1) data.removeChild(data.getLastChild());
        int number = 2;
        for (List<String> rowValues : values) {
            Element row = doc.createElementNS(NS, "row");
            if (prototype != null) {
                NamedNodeMap attrs = prototype.getAttributes();
                for (int i = 0; i < attrs.getLength(); i++) row.setAttribute(attrs.item(i).getNodeName(), attrs.item(i).getNodeValue());
            }
            row.setAttribute("r", String.valueOf(number));
            int lines = 1;
            for (String value : rowValues) lines = Math.max(lines, value.split("\n", -1).length);
            if (lines > 1) { row.setAttribute("ht",String.valueOf(Math.max(30,lines*18))); row.setAttribute("customHeight","1"); }
            for (int col = 0; col < rowValues.size(); col++) {
                Element cell = doc.createElementNS(NS, "c");
                if (prototype != null) {
                    NodeList oldCells = prototype.getElementsByTagNameNS(NS, "c");
                    for (int j = 0; j < oldCells.getLength(); j++) {
                        Element old = (Element) oldCells.item(j);
                        if (old.getAttribute("r").replaceAll("[0-9]", "").equals(column(col + 1)) && old.hasAttribute("s"))
                            cell.setAttribute("s", old.getAttribute("s"));
                    }
                }
                cell.setAttribute("r", column(col + 1) + number);
                cell.setAttribute("t", "inlineStr");
                Element inline = doc.createElementNS(NS, "is"), text = doc.createElementNS(NS, "t");
                text.setAttributeNS(XMLConstants.XML_NS_URI, "xml:space", "preserve");
                text.setTextContent(rowValues.get(col)); inline.appendChild(text); cell.appendChild(inline); row.appendChild(cell);
            }
            data.appendChild(row); number++;
        }
        NodeList dimensions = doc.getElementsByTagNameNS(NS, "dimension");
        if (dimensions.getLength() > 0) ((Element) dimensions.item(0)).setAttribute("ref", "A1:" + column(width) + (number - 1));
        store(part, serialize(doc));
        // Excel may carry a stale shared-string usage count; the shared-string table is still needed by untouched sheets.
    }

    /**
     * Edits data rows of a sheet in place. {@code updates} sets cells (1-based row and column numbers) and keeps each
     * cell's style; a {@link Number} is written as a number, a String as text, null clears the value. {@code appended}
     * rows are inserted after row {@code insertAfter}, styled like that row. {@code removed} rows are deleted and the
     * rows below move up. Merged regions, the dimension and the auto filter follow the moved rows; a merged region
     * whose top row is deleted keeps its value in the next remaining row. Sheets with formulas are only edited cell by
     * cell, since moving rows would leave their references pointing at the wrong cells.
     */
    public void editRows(String name, Map<Integer, Map<Integer, Object>> updates, List<Map<Integer, Object>> appended, int insertAfter, Set<Integer> removed) {
        String part = sheetPart(name);
        Document doc = xml(required(part));
        Element data = (Element) doc.getElementsByTagNameNS(NS, "sheetData").item(0);
        if (data == null) throw new IllegalArgumentException(name + " 工作表没有数据区");
        boolean moves = !appended.isEmpty() || !removed.isEmpty();
        if (moves && doc.getElementsByTagNameNS(NS, "f").getLength() > 0) throw new IllegalArgumentException("“" + name + "”工作表包含公式，不能自动增删行");
        TreeMap<Integer, Element> rows = new TreeMap<>();
        int previous = 0;
        for (Node node = data.getFirstChild(); node != null; node = node.getNextSibling()) if (isElement(node, "row")) {
            Element row = (Element) node;
            int number = row.hasAttribute("r") ? number(row.getAttribute("r"), name + " 的行号无效：") : previous + 1;
            row.setAttribute("r", String.valueOf(number)); previous = number; rows.put(number, row);
            int previousColumn = 0;
            for (Node c = row.getFirstChild(); c != null; c = c.getNextSibling()) if (isElement(c, "c")) {
                Element cell = (Element) c; String ref = cell.getAttribute("r");
                int col = ref.isEmpty() ? previousColumn + 1 : columnNumber(ref.replaceAll("[0-9]", ""));
                cell.setAttribute("r", column(col) + number); previousColumn = col;
            }
        }
        for (Map.Entry<Integer, Map<Integer, Object>> update : updates.entrySet()) {
            Element row = rows.get(update.getKey());
            if (row == null) throw new IllegalArgumentException(name + " 第 " + update.getKey() + " 行不存在");
            for (Map.Entry<Integer, Object> value : update.getValue().entrySet()) setCell(doc, cellAt(doc, row, update.getKey(), value.getKey()), value.getValue());
        }
        if (!moves) { store(part, serialize(doc)); return; }
        Element template = rows.get(insertAfter);
        if (!appended.isEmpty() && template == null) throw new IllegalArgumentException(name + " 第 " + insertAfter + " 行不存在");
        // Merged regions whose top row goes away hand their value to the next remaining row first.
        List<int[]> merges = new ArrayList<>();
        Element mergeContainer = child(doc.getDocumentElement(), "mergeCells");
        if (mergeContainer != null) for (Node node = mergeContainer.getFirstChild(); node != null; node = node.getNextSibling()) if (isElement(node, "mergeCell")) {
            int[] b = bounds(((Element) node).getAttribute("ref")); merges.add(b);
            if (!removed.contains(b[2])) continue;
            Element top = rows.get(b[2]); if (top == null) continue;
            Element anchor = existingCell(top, b[0]); Integer next = null;
            for (int r = b[2] + 1; r <= b[3]; r++) if (!removed.contains(r)) { next = r; break; }
            if (anchor == null || next == null || rows.get(next) == null) continue;
            Element target = cellAt(doc, rows.get(next), next, b[0]);
            for (Node old = target.getFirstChild(); old != null; old = target.getFirstChild()) target.removeChild(old);
            target.removeAttribute("t"); if (anchor.hasAttribute("t")) target.setAttribute("t", anchor.getAttribute("t"));
            for (Node content = anchor.getFirstChild(); content != null; content = content.getNextSibling()) target.appendChild(content.cloneNode(true));
        }
        int added = appended.size();
        java.util.function.IntUnaryOperator moved = old -> {
            int before = 0; for (int r : removed) if (r < old) before++;
            return old - before + (old > insertAfter ? added : 0);
        };
        for (int r : removed) { Element row = rows.remove(r); if (row != null) data.removeChild(row); }
        for (Map.Entry<Integer, Element> entry : rows.entrySet()) renumber(entry.getValue(), moved.applyAsInt(entry.getKey()));
        Node after = template == null ? null : template.getNextSibling();
        int first = template == null ? 0 : moved.applyAsInt(insertAfter);
        for (int i = 0; i < added; i++) {
            Element row = doc.createElementNS(NS, "row");
            NamedNodeMap attrs = template.getAttributes();
            for (int a = 0; a < attrs.getLength(); a++) { String key = attrs.item(a).getNodeName(); if (!key.equals("ht") && !key.equals("customHeight")) row.setAttribute(key, attrs.item(a).getNodeValue()); }
            int number = first + i + 1; row.setAttribute("r", String.valueOf(number));
            for (Node c = template.getFirstChild(); c != null; c = c.getNextSibling()) if (isElement(c, "c")) {
                Element old = (Element) c, cell = doc.createElementNS(NS, "c");
                cell.setAttribute("r", old.getAttribute("r").replaceAll("[0-9]", "") + number);
                if (old.hasAttribute("s")) cell.setAttribute("s", old.getAttribute("s"));
                row.appendChild(cell);
            }
            for (Map.Entry<Integer, Object> value : appended.get(i).entrySet()) setCell(doc, cellAt(doc, row, number, value.getKey()), value.getValue());
            data.insertBefore(row, after);
        }
        if (mergeContainer != null) {
            while (mergeContainer.hasChildNodes()) mergeContainer.removeChild(mergeContainer.getFirstChild());
            int count = 0;
            for (int[] b : merges) {
                Integer top = null, bottom = null;
                for (int r = b[2]; r <= b[3]; r++) if (!removed.contains(r)) { if (top == null) top = r; bottom = r; }
                if (top == null) continue;
                int newTop = moved.applyAsInt(top), newBottom = moved.applyAsInt(bottom);
                if (newTop == newBottom && b[0] == b[1]) continue;
                Element merge = doc.createElementNS(NS, "mergeCell");
                merge.setAttribute("ref", column(b[0]) + newTop + ":" + column(b[1]) + newBottom); mergeContainer.appendChild(merge); count++;
            }
            if (count == 0) mergeContainer.getParentNode().removeChild(mergeContainer); else mergeContainer.setAttribute("count", String.valueOf(count));
        }
        int last = 0; for (Node node = data.getFirstChild(); node != null; node = node.getNextSibling()) if (isElement(node, "row")) last = Math.max(last, Integer.parseInt(((Element) node).getAttribute("r")));
        for (String tag : Arrays.asList("dimension", "autoFilter")) {
            NodeList nodes = doc.getElementsByTagNameNS(NS, "dimension".equals(tag) ? "dimension" : "autoFilter");
            if (nodes.getLength() == 0) continue;
            Element element = (Element) nodes.item(0); String ref = element.getAttribute("ref");
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("([A-Z]+[0-9]+):([A-Z]+)[0-9]+").matcher(ref);
            if (matcher.matches()) element.setAttribute("ref", matcher.group(1) + ":" + matcher.group(2) + Math.max(last, 1));
        }
        store(part, serialize(doc));
    }
    private static void renumber(Element row, int number) {
        row.setAttribute("r", String.valueOf(number));
        for (Node c = row.getFirstChild(); c != null; c = c.getNextSibling()) if (isElement(c, "c")) { Element cell = (Element) c; cell.setAttribute("r", cell.getAttribute("r").replaceAll("[0-9]", "") + number); }
    }
    private static Element existingCell(Element row, int col) {
        for (Node c = row.getFirstChild(); c != null; c = c.getNextSibling()) if (isElement(c, "c") && columnNumber(((Element) c).getAttribute("r").replaceAll("[0-9]", "")) == col) return (Element) c;
        return null;
    }
    /** The cell in a column, created in column order when missing; a new cell takes the column's default style. */
    private static Element cellAt(Document doc, Element row, int number, int col) {
        Element existing = existingCell(row, col); if (existing != null) return existing;
        Element cell = doc.createElementNS(NS, "c"); cell.setAttribute("r", column(col) + number);
        Node before = null;
        for (Node c = row.getFirstChild(); c != null; c = c.getNextSibling()) if (isElement(c, "c") && columnNumber(((Element) c).getAttribute("r").replaceAll("[0-9]", "")) > col) { before = c; break; }
        Element cols = child(doc.getDocumentElement(), "cols");
        if (cols != null) for (Node node = cols.getFirstChild(); node != null; node = node.getNextSibling()) if (isElement(node, "col")) {
            Element definition = (Element) node;
            try { if (Integer.parseInt(definition.getAttribute("min")) <= col && Integer.parseInt(definition.getAttribute("max")) >= col && definition.hasAttribute("style")) cell.setAttribute("s", definition.getAttribute("style")); }
            catch (NumberFormatException ignored) { }
        }
        row.insertBefore(cell, before); return cell;
    }
    private static void setCell(Document doc, Element cell, Object value) {
        for (Node old = cell.getFirstChild(); old != null; old = cell.getFirstChild()) cell.removeChild(old);
        cell.removeAttribute("t");
        if (value == null || value instanceof String && ((String) value).isEmpty()) return;
        if (value instanceof Number) {
            Element v = doc.createElementNS(NS, "v"); double number = ((Number) value).doubleValue();
            v.setTextContent(number == Math.rint(number) && Math.abs(number) < 1e15 ? String.valueOf((long) number) : String.valueOf(number)); cell.appendChild(v); return;
        }
        cell.setAttribute("t", "inlineStr");
        Element inline = doc.createElementNS(NS, "is"), text = doc.createElementNS(NS, "t");
        text.setAttributeNS(XMLConstants.XML_NS_URI, "xml:space", "preserve"); text.setTextContent(String.valueOf(value));
        inline.appendChild(text); cell.appendChild(inline);
    }

    public byte[] bytes() {
        try {
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(result)) {
                for (Map.Entry<String, byte[]> part : parts.entrySet()) {
                    zip.putNextEntry(new ZipEntry(part.getKey())); zip.write(part.getValue()); zip.closeEntry();
                }
            }
            return result.toByteArray();
        } catch (IOException ex) { throw new IllegalStateException("无法保存 XLSX", ex); }
    }

    public void removeDataValidations(String name) {
        String part=sheetPart(name);Document doc=xml(required(part));
        NodeList nodes=doc.getElementsByTagNameNS(NS,"dataValidations");
        while(nodes.getLength()>0) nodes.item(0).getParentNode().removeChild(nodes.item(0));
        store(part,serialize(doc));
    }

    public void renameSheet(String oldName,String newName) {
        String part=sheetPart(oldName);
        if(newName.isEmpty()||newName.length()>31||newName.matches(".*[\\\\/?*\\[\\]:].*")) throw new IllegalArgumentException("工作表名称无效");
        Document doc=xml(required("xl/workbook.xml"));NodeList nodes=doc.getElementsByTagNameNS(NS,"sheet");
        for(int i=0;i<nodes.getLength();i++) {
            Element sheet=(Element)nodes.item(i);
            if(sheet.getAttribute("name").equals(oldName)) sheet.setAttribute("name",newName);
        }
        sheets.remove(oldName);sheets.put(newName,part);store("xl/workbook.xml",serialize(doc));
    }

    /** Expand only the populated template columns, keeping existing styles and wider columns. */
    public void fitTextColumns(String name,int width) {
        String part=sheetPart(name);Document doc=xml(required(part));
        Element cols=(Element)doc.getElementsByTagNameNS(NS,"cols").item(0);
        if(cols==null) return;
        double[] required=new double[width];Arrays.fill(required,12);
        for(Row row:rows(name,width)) for(int column=0;column<width;column++) {
            int units=0;
            for(char character:row.get(column).toCharArray()) units+=character>255?2:1;
            required[column]=Math.max(required[column],Math.min(80,units+4));
        }
        List<Element> original=new ArrayList<>();
        NodeList nodes=cols.getElementsByTagNameNS(NS,"col");
        for(int i=0;i<nodes.getLength();i++) original.add((Element)nodes.item(i).cloneNode(true));
        while(cols.hasChildNodes()) cols.removeChild(cols.getFirstChild());
        for(int column=1;column<=width;column++) {
            Element col=doc.createElementNS(NS,"col");double existing=0;
            for(Element old:original) if(Integer.parseInt(old.getAttribute("min"))<=column&&Integer.parseInt(old.getAttribute("max"))>=column) {
                col=(Element)old.cloneNode(true);if(old.hasAttribute("width")) existing=Double.parseDouble(old.getAttribute("width"));break;
            }
            col.setAttribute("min",String.valueOf(column));col.setAttribute("max",String.valueOf(column));
            col.setAttribute("width",String.valueOf(Math.max(existing,required[column-1])));col.setAttribute("customWidth","1");cols.appendChild(col);
        }
        store(part,serialize(doc));
    }

    private Document readOnly(String part) {
        Document doc = parsed.get(part);
        if (doc == null) { doc = xml(required(part)); parsed.put(part, doc); }
        return doc;
    }
    private void store(String part, byte[] bytes) {
        parts.put(part, bytes); parsed.remove(part); positions.remove(part); struckBySheet.remove(part);
    }

    private String sheetPart(String name) {
        String part = sheets.get(name);
        if (part == null) throw new IllegalArgumentException("缺少工作表：" + name);
        return part;
    }
    private byte[] required(String part) {
        byte[] bytes = parts.get(part);
        if (bytes == null) throw new IllegalArgumentException("XLSX 缺少文件：" + part);
        return bytes;
    }
    private String value(Element cell) {
        String type = cell.getAttribute("t");
        if ("inlineStr".equals(type)) { Element inline = child(cell, "is"); return inline == null ? "" : text(inline); }
        NodeList nodes = cell.getElementsByTagNameNS(NS, "v");
        if (nodes.getLength() == 0) return "";
        String value = nodes.item(0).getTextContent();
        if ("s".equals(type)) {
            int index=Integer.parseInt(value);
            if(index<0 || index>=strings.size()) throw new IllegalArgumentException("XLSX 字符串引用无效："+index);
            return strings.get(index);
        }
        return value;
    }
    /** Text of an {@code si} or {@code is} element: its own {@code t} and rich-text runs {@code r/t}; phonetic {@code rPh} hints are ignored. */
    private static String text(Element element) {
        StringBuilder text = new StringBuilder();
        for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!isElement(node, "t") && !isElement(node, "r")) continue;
            if (isElement(node, "t")) { text.append(node.getTextContent()); continue; }
            for (Node run = node.getFirstChild(); run != null; run = run.getNextSibling()) if (isElement(run, "t")) text.append(run.getTextContent());
        }
        return text.toString();
    }
    private static boolean isElement(Node node, String local) {
        return node instanceof Element && NS.equals(node.getNamespaceURI()) && local.equals(node.getLocalName());
    }
    private static Element child(Element parent, String local) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) if (isElement(node, local)) return (Element) node;
        return null;
    }
    private static Document xml(byte[] bytes) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance(); factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, ""); factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            return factory.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
        } catch (Exception ex) { throw new IllegalArgumentException("XLSX XML 内容无效", ex); }
    }
    private static byte[] serialize(Document doc) {
        try {
            TransformerFactory factory = TransformerFactory.newInstance();
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, ""); factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            factory.newTransformer().transform(new DOMSource(doc), new StreamResult(output)); return output.toByteArray();
        } catch (Exception ex) { throw new IllegalStateException("无法更新 XLSX 工作表", ex); }
    }
    public static final class Row {
        public final int number;
        public final List<String> values;
        public final List<String> formulas;
        Row(int number, List<String> values, List<String> formulas) { this.number = number; this.values = values; this.formulas = formulas; }
        public String get(int column) { return values.get(column); }
    }
}
