package com.autopack;

import com.autopack.service.ParameterWorkbookService;
import com.autopack.util.ReleaseVersion;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.w3c.dom.*;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ParameterWorkbookTest {
    private final ParameterWorkbookService service = new ParameterWorkbookService(new ObjectMapper());
    ParameterWorkbookTest() throws Exception { }

    static Document xml(byte[] bytes) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
    }

    static Element cell(Document sheet, String reference) {
        NodeList cells = sheet.getElementsByTagNameNS("*", "c");
        for (int i = 0; i < cells.getLength(); i++) {
            Element cell = (Element) cells.item(i);
            if (reference.equals(cell.getAttribute("r"))) return cell;
        }
        throw new AssertionError("Missing cell " + reference);
    }

    @Test
    void writesOnlyCurrentKeysAndBlankValuesWithCorrectFlagsRemarksAndRedColumns() throws Exception {
        List<String> keys = Arrays.asList("record_id", "ftp_password", "cicp_newline_ftpuser", "ftp_password");
        Map<String, byte[]> entries = ZipTestUtils.entries(service.generate(ReleaseVersion.parse("T-BPS_V02.0D_B30"), "T3", keys));
        Document instructions = xml(entries.get("xl/worksheets/sheet1.xml"));
        assertEquals("1、环境只支持填写环境编码,如：(EXP-CP、PRD、T2)", cell(instructions, "A1").getTextContent());
        Document sheet = xml(entries.get("xl/worksheets/sheet2.xml"));
        assertEquals(4, sheet.getElementsByTagNameNS("*", "row").getLength());
        assertEquals("T-BPS", cell(sheet, "A2").getTextContent());
        assertEquals("T3", cell(sheet, "B2").getTextContent());
        assertEquals("record_id", cell(sheet, "C2").getTextContent());
        assertEquals("否", cell(sheet, "E2").getTextContent());
        assertEquals("记录 编号", cell(sheet, "F2").getTextContent());
        assertEquals("ftp_password", cell(sheet, "C3").getTextContent());
        assertEquals("是", cell(sheet, "E3").getTextContent());
        assertTrue(cell(sheet, "G3").getTextContent().contains("openssl enc -a -e"));
        assertEquals("CICP接收查控文件的FTP用户", cell(sheet, "F4").getTextContent());
        for (int row = 2; row <= 4; row++) assertEquals("", cell(sheet, "D" + row).getTextContent());
        Document styles = xml(entries.get("xl/styles.xml"));
        Element xfs = (Element) styles.getElementsByTagNameNS("*", "cellXfs").item(0);
        Element fonts = (Element) styles.getElementsByTagNameNS("*", "fonts").item(0);
        for (String reference : Arrays.asList("B2", "D2", "B3", "D3")) {
            Element style = (Element) xfs.getChildNodes().item(Integer.parseInt(cell(sheet, reference).getAttribute("s")));
            Element font = (Element) fonts.getChildNodes().item(Integer.parseInt(style.getAttribute("fontId")));
            assertEquals("FFFF0000", ((Element) font.getElementsByTagNameNS("*", "color").item(0)).getAttribute("rgb"));
        }
        assertTrue(sheet.getElementsByTagNameNS("*", "f").getLength() == 0);
    }

    @Test
    void createsCorrectNamesForEveryModuleAndEnvironmentAndSupportsNoParameters() throws Exception {
        for (String[] module : new String[][]{{"02.0D", "DFILE"}, {"02.0H", "OFILE"}, {"02.1D", "FILEGD"}, {"02.1H", "FILEGO"}}) {
            for (String environment : Arrays.asList("T1", "T2", "T3", "T4", "T5")) {
                assertEquals("环境参数_T-BPS_" + module[1] + "_" + environment + "_红字客户化.xlsx",
                        service.fileName(ReleaseVersion.parse("T-BPS_V" + module[0] + "_SP01"), environment));
            }
        }
        Document sheet = xml(ZipTestUtils.entries(service.generate(ReleaseVersion.parse("T-BPS_V02.1H_SP01"), "T5", Collections.emptyList()))
                .get("xl/worksheets/sheet2.xml"));
        assertEquals(1, sheet.getElementsByTagNameNS("*", "row").getLength());
        assertEquals("参数KEY", cell(sheet, "C1").getTextContent());
        assertTrue(service.remark("custom_xyz").contains("custom xyz（含义待确认）"));
    }
}
