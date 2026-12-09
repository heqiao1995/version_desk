package com.autopack;

import com.autopack.dto.FlowValidationResult;
import com.autopack.service.DeployFlowTemplateService;
import com.autopack.service.DeployFlowValidator;
import com.autopack.util.XlsxWorkbook;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;
import static com.autopack.service.DeployFlowTemplateService.*;

class DeployFlowWorkbookTest {
    private final DeployFlowTemplateService templates = new DeployFlowTemplateService();
    private final DeployFlowValidator validator = new DeployFlowValidator();
    private final Set<String> groups = new LinkedHashSet<>(Arrays.asList("T-BPS_D-FILE_指令服务器", "T-BPS_D-FILE_停服服务器"));
    DeployFlowWorkbookTest() throws Exception { }

    private List<String> row(String... values) { return Arrays.asList(values); }
    private XlsxWorkbook flow(List<List<String>> stages, List<List<String>> jobs, List<List<String>> scripts) {
        return new XlsxWorkbook(templates.populate("DFILE", stages, jobs, scripts));
    }
    private FlowValidationResult check(XlsxWorkbook book) {
        XlsxWorkbook template = templates.template("DFILE");
        return validator.validate(book, template.listValues(STAGES), template.listValues(JOBS), groups);
    }
    private XlsxWorkbook valid() {
        return flow(Collections.singletonList(row("版本部署", "自定义阶段")),
                Collections.singletonList(row("自定义阶段", "脚本", "自定义 SQL 安装作业")),
                Collections.singletonList(row("自定义 SQL 安装作业", "T-BPS_D-FILE_指令服务器", "version_sql")));
    }
    private boolean error(FlowValidationResult result, String code) { return result.getErrors().stream().anyMatch(issue -> issue.getCode().equals(code)); }

    @Test void onlyEditsThreeDataSheetsAndPreservesOtherZipPartsInAllModules() {
        for (String module : Arrays.asList("DFILE", "OFILE", "FILEGD", "FILEGO")) {
            XlsxWorkbook original = templates.template(module);
            byte[] output = templates.populate(module, Collections.singletonList(row("版本部署", "SQL安装")),
                    Collections.singletonList(row("SQL安装", "脚本", "安装")), Collections.singletonList(row("安装", "演示服务器", "version_sql")));
            XlsxWorkbook updated = new XlsxWorkbook(output);
            assertEquals(original.sheetNames(), updated.sheetNames());
            for (String sheet : Arrays.asList("【填写说明】", "附属信息-TSF启停", "附属信息-TSF重启"))
                assertArrayEquals(original.sheetBytes(sheet), updated.sheetBytes(sheet));
            assertEquals("SQL安装", updated.rows(STAGES, 2).get(1).get(1));
            assertTrue(updated.listValues(STAGES).isEmpty());
            assertTrue(updated.listValues(JOBS).isEmpty());
            assertEquals(2, updated.rows(JOBS, 3).size());
        }
    }

    @Test void customNamesRemainValidAndContentComparisonUsesServerReferences() {
        XlsxWorkbook book = valid(); FlowValidationResult result = check(book);
        validator.compareContent(book, Collections.emptySet(), Collections.singleton("T-BPS_D-FILE_指令服务器"), false, result);
        assertTrue(result.isRulesValid(), result.toString()); assertTrue(result.isContentMatches());
    }

    @Test void reportsInvalidEnumAndDuplicateNamesWithExactSheetAndRow() {
        XlsxWorkbook book = flow(Arrays.asList(row("错误枚举", "重复"), row("版本部署", "重复")),
                Arrays.asList(row("重复", "脚本", "安装"), row("不存在阶段", "非法类型", "安装")),
                Collections.singletonList(row("安装", "T-BPS_D-FILE_指令服务器", "version_sql")));
        FlowValidationResult result = check(book);
        for (String code : Arrays.asList("DUPLICATE_STAGE", "UNKNOWN_STAGE", "DUPLICATE_JOB")) assertTrue(error(result, code), code);
        assertTrue(result.getSuggestions().stream().anyMatch(issue -> issue.getCode().equals("JOB_TYPE_RANGE") && issue.getRow()==3 && issue.getSheet().equals(JOBS)));
        assertTrue(result.isPackAllowed());
    }

    @Test void checksOrphanScriptReferencesAndPackageNameRules() {
        XlsxWorkbook book = flow(Collections.singletonList(row("版本部署", "部署")),
                Collections.singletonList(row("部署", "脚本", "缺失映射的作业")),
                Arrays.asList(row("孤立作业", "T-BPS_D-FILE_指令服务器", ""), row("孤立作业", "T-BPS_D-FILE_停服服务器", "version_sql"), row("孤立作业", "未定义服务器", "version_sql")));
        FlowValidationResult result = check(book);
        for (String code : Arrays.asList("UNKNOWN_SCRIPT_JOB", "UNKNOWN_SERVER_GROUP", "SCRIPT_PACKAGE", "MISSING_SCRIPT_MAPPING")) assertTrue(error(result, code), code);
    }

    @Test void separatesVersionDifferencesFromStructuralErrors() {
        XlsxWorkbook book = valid(); FlowValidationResult result = check(book);
        validator.compareContent(book, Collections.singleton("nmfjg02-tbpsd-application-web-d01"), groups, true, result);
        assertTrue(result.isRulesValid()); assertFalse(result.isContentMatches());
        assertEquals(3, result.getSuggestions().size());
    }

    @Test void rejectsMalformedWorkbookAndExternalEntityXml() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new XlsxWorkbook(new byte[]{1,2,3}));
        Map<String, byte[]> parts = ZipTestUtils.entries(templates.template("DFILE").bytes());
        parts.put("xl/workbook.xml", "<!DOCTYPE workbook [<!ENTITY e SYSTEM 'file:///never-read'>]><workbook>&e;</workbook>".getBytes(StandardCharsets.UTF_8));
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(output)) {
            for (Map.Entry<String,byte[]> part : parts.entrySet()) { zip.putNextEntry(new java.util.zip.ZipEntry(part.getKey())); zip.write(part.getValue()); zip.closeEntry(); }
        }
        assertThrows(IllegalArgumentException.class, () -> new XlsxWorkbook(output.toByteArray()));
    }
}
