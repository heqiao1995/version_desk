package com.autopack.service;

import com.autopack.dto.VersionInfo;
import com.autopack.util.ShellParameterUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.w3c.dom.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Populates a sanitized, styled XLSX template. No Office or Node runtime is needed. */
@Service
public class ParameterWorkbookService {
    private static final String NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private final Map<String, byte[]> template = new LinkedHashMap<>();
    private final Map<String, String> remarks;
    private static final Map<String, String> WORDS = new HashMap<>();
    static {
        String[][] words = {{"ftp", "FTP"}, {"host", "主机地址"}, {"hostaddr", "主机地址"}, {"ip", "IP地址"},
                {"ipaddr", "IP地址"}, {"addr", "地址"}, {"address", "地址"}, {"port", "端口"}, {"server", "服务器"},
                {"user", "用户名"}, {"username", "用户名"}, {"password", "密码"}, {"passwd", "密码"},
                {"pass", "密码"}, {"pwd", "密码"}, {"path", "路径"}, {"dir", "目录"}, {"file", "文件"},
                {"name", "名称"}, {"record", "记录"}, {"id", "编号"}, {"timeout", "超时时间"},
                {"url", "URL地址"}, {"db", "数据库"}, {"dbhost", "数据库主机地址"}, {"dbname", "数据库名称"},
                {"sid", "数据库名称"}, {"gauss", "Gauss数据库"}, {"batch", "批处理"},
                {"tbpsd", "国内文本上下传"}, {"tbpsh", "海外文本上下传"}, {"gd", "国内文件网关"},
                {"go", "海外文件网关"}, {"ftppasswd", "FTP密码"}, {"ftpuser", "FTP用户名"},
                {"ftpserver", "FTP服务器"}, {"ftppath", "FTP路径"}};
        for (String[] word : words) WORDS.put(word[0], word[1]);
    }

    public ParameterWorkbookService(ObjectMapper mapper) throws IOException {
        try (InputStream input = new ClassPathResource("templates/customer-parameters.xlsx").getInputStream();
             ZipInputStream zip = new ZipInputStream(input)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) template.put(entry.getName(), read(zip));
        }
        try (InputStream input = new ClassPathResource("templates/parameter-remarks.json").getInputStream()) {
            remarks = mapper.readValue(input, new TypeReference<Map<String, String>>() { });
        }
    }

    public String fileName(VersionInfo version, String environment) {
        String environmentSuffix = environment.isEmpty() ? "" : "_" + environment;
        return "环境参数_" + version.getProductName() + "_" + version.getModuleEnglishName() + environmentSuffix + "_红字客户化.xlsx";
    }

    public String remark(String key) {
        if (remarks.containsKey(key)) return remarks.get(key);
        String[] tokens = key.replaceAll("([a-z0-9])([A-Z])", "$1_$2").split("_+");
        List<String> translated = new ArrayList<>();
        boolean uncertain = false;
        for (String token : tokens) {
            String text = WORDS.get(token.toLowerCase(Locale.ROOT));
            translated.add(text == null ? token : text);
            if (text == null) uncertain = true;
        }
        return String.join(" ", translated) + (uncertain ? "（含义待确认）" : "");
    }

    public byte[] generate(VersionInfo version, String environment, Collection<String> parameters) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            Document sheet = factory.newDocumentBuilder().parse(new ByteArrayInputStream(template.get("xl/worksheets/sheet2.xml")));
            Element data = (Element) sheet.getElementsByTagNameNS(NS, "sheetData").item(0);
            Element prototype = (Element) data.getElementsByTagNameNS(NS, "row").item(1).cloneNode(true);
            while (data.getElementsByTagNameNS(NS, "row").getLength() > 1) data.removeChild(data.getLastChild());
            int rowNumber = 2;
            for (String key : new LinkedHashSet<>(parameters)) {
                boolean password = ShellParameterUtils.isPassword(key);
                String[] values = {version.getProductName(), environment, key, "", password ? "是" : "否", remark(key),
                        password ? "密文，使用命令加密，示例：\n（echo \"XXXX\" | openssl enc -a -e）" : ""};
                Element row = (Element) prototype.cloneNode(true);
                row.setAttribute("r", String.valueOf(rowNumber));
                int height = Math.max(42, 15 * Math.max((key.length() + 39) / 40, (values[5].length() + 36) / 37));
                row.setAttribute("ht", String.valueOf(height));
                NodeList cells = row.getElementsByTagNameNS(NS, "c");
                for (int column = 0; column < values.length; column++) {
                    Element cell = (Element) cells.item(column);
                    cell.setAttribute("r", "" + (char) ('A' + column) + rowNumber);
                    cell.setAttribute("t", "inlineStr");
                    while (cell.hasChildNodes()) cell.removeChild(cell.getFirstChild());
                    Element inline = sheet.createElementNS(NS, "is");
                    Element text = sheet.createElementNS(NS, "t");
                    text.setAttributeNS(XMLConstants.XML_NS_URI, "xml:space", "preserve");
                    text.setTextContent(values[column]);
                    inline.appendChild(text); cell.appendChild(inline);
                }
                data.appendChild(row); rowNumber++;
            }
            TransformerFactory transformerFactory = TransformerFactory.newInstance();
            transformerFactory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            transformerFactory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
            Transformer transformer = transformerFactory.newTransformer();
            transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            ByteArrayOutputStream sheetBytes = new ByteArrayOutputStream();
            transformer.transform(new DOMSource(sheet), new StreamResult(sheetBytes));
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(result)) {
                for (Map.Entry<String, byte[]> entry : template.entrySet()) {
                    zip.putNextEntry(new ZipEntry(entry.getKey()));
                    zip.write(entry.getKey().equals("xl/worksheets/sheet2.xml") ? sheetBytes.toByteArray() : entry.getValue());
                    zip.closeEntry();
                }
            }
            return result.toByteArray();
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to generate customer parameter workbook", ex);
        }
    }

    private static byte[] read(InputStream input) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
        return bytes.toByteArray();
    }
}
