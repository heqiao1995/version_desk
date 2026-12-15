package com.autopack;

import com.autopack.service.SystemSettings;
import com.autopack.service.SystemSettingsWorkbook;
import com.autopack.service.SystemSettingsWorkbook.Scope;
import com.autopack.util.XlsxTables;
import com.autopack.util.XlsxWorkbook;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SystemSettingsWorkbookTest {
    @TempDir Path workspace;
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void importsPortableProductsAndBuiltInRulesWithoutSaving() throws Exception {
        SystemSettings settings = new SystemSettings(workspace.toString(), mapper);
        SystemSettingsWorkbook workbook = new SystemSettingsWorkbook(settings, mapper);
        List<String> headers = new XlsxWorkbook(workbook.template()).rows("系统配置", 11).get(0).values;
        byte[] xlsx = XlsxTables.build("系统配置", headers, Arrays.asList(
                row("JAR", "FIN-A", "", "03.2D", "", "", "web", "", "ledger.jar", "ledger-web"),
                row("应用级", "FIN-A", "", "03.2D", "", "", "web", "FJ", "ledger.yml\nlegacy.yml", ""),
                row("模块", "FIN-A", "", "03.2D", "LEDGER", "台账", "", "", "", ""),
                row("产品", "FIN-A", "财务", "", "", "", "", "", "", ""),
                row("目录", "FIN-A", "", "", "", "", "flow", "", "", "deployment"),
                row("目录", "T-BPS", "", "", "", "", "tsf", "", "", "deployment/artifacts"),
                row("JAR", "T-BPS", "", "02.0D", "", "", "tbpsd_web", "", "custom-web.jar", "web")
        ));
        JsonNode draft = mapper.valueToTree(workbook.preview(upload(xlsx)).get("settings"));
        JsonNode product = draft.path("products").get(0);
        assertEquals("FIN-A", product.path("code").asText());
        assertEquals("deployment", product.path("directories").path("flow").asText());
        assertEquals("legacy.yml", product.path("modules").get(0).path("fileRules").get(0).path("names").get(1).asText());
        assertEquals("ledger.jar", product.path("modules").get(0).path("artifacts").get(0).path("fileName").asText());
        assertEquals("deployment/artifacts", draft.path("directories").path("tsf").asText());
        assertTrue(draft.path("artifacts").path("DFILE").toString().contains("custom-web.jar"));
        assertEquals(4, draft.path("modules").size());
        assertFalse(Files.exists(workspace.resolve("system-settings.json")));
        assertEquals(0, mapper.valueToTree(settings.view()).path("products").size());

        JsonNode exportedDefaults = mapper.valueToTree(workbook.preview(upload(workbook.export())).get("settings"));
        assertEquals(mapper.valueToTree(settings.view()), exportedDefaults);
    }

    @Test void rejectsInvalidPathsAndDuplicateWorkbookRows() throws Exception {
        SystemSettings settings = new SystemSettings(workspace.toString(), mapper);
        SystemSettingsWorkbook workbook = new SystemSettingsWorkbook(settings, mapper);
        List<String> headers = new XlsxWorkbook(workbook.template()).rows("系统配置", 11).get(0).values;
        List<String> invalid = row("目录", "T-BPS", "", "", "", "", "sql", "", "", "../outside");
        byte[] invalidPath = XlsxTables.build("系统配置", headers, java.util.Collections.singletonList(invalid));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> workbook.preview(upload(invalidPath))).getMessage().contains("相对路径"));
        List<String> valid = row("目录", "T-BPS", "", "", "", "", "sql", "", "", "sql/script");
        byte[] duplicates = XlsxTables.build("系统配置", headers, Arrays.asList(valid, valid));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> workbook.preview(upload(duplicates))).getMessage().contains("第 3 行"));
    }

    @Test void scopedExportsRoundTripOnlyTheirTableAndReportTouchedKeys() throws Exception {
        SystemSettings settings = new SystemSettings(workspace.toString(), mapper);
        SystemSettingsWorkbook workbook = new SystemSettingsWorkbook(settings, mapper);
        Map<String,Object> modules = workbook.preview(upload(workbook.export(Scope.MODULES)), Scope.MODULES);
        assertEquals(4, modules.get("rows"));
        assertTrue(((List<?>) modules.get("keys")).containsAll(Arrays.asList("02.0D", "02.0H", "02.1D", "02.1H")));
        Map<String,Object> types = workbook.preview(upload(workbook.export(Scope.VERSION_TYPES)), Scope.VERSION_TYPES);
        assertEquals(3, types.get("rows"));
        assertTrue(((List<?>) types.get("keys")).containsAll(Arrays.asList("B", "SP", "PTF")));
        Map<String,Object> files = workbook.preview(upload(workbook.export(Scope.FILENAMES)), Scope.FILENAMES);
        assertEquals(files.get("rows"), ((List<?>) files.get("keys")).size());
        assertTrue(((List<?>) files.get("keys")).contains("customizationName"));

        List<String> headers = new XlsxWorkbook(workbook.template()).rows("系统配置", 11).get(0).values;
        List<String> change = row("文件级", "T-BPS", "", "02.0D", "", "", "tbpsd_ol", "FJ", "changed+log4j2.xml", "", "custom-fj");
        byte[] partial = XlsxTables.build("系统配置", headers, Collections.singletonList(change));
        Map<String,Object> preview = workbook.preview(upload(partial), Scope.FILENAMES);
        assertEquals(Collections.singletonList("DFILE|fileConfig_tbpsd_ol_fj"), preview.get("keys"));
        JsonNode rule=mapper.valueToTree(preview.get("settings")).path("modules").get(0).path("configuration").path("fileFiles").get(0);
        assertEquals("custom-fj",rule.path("publicationConfigName").asText());
        assertEquals("changed+log4j2.xml",rule.path("uploadName").asText());
        assertFalse(rule.has("uploadAliases"));
        assertFalse(Files.exists(workspace.resolve("system-settings.json")));
    }

    @Test void oldWorkbookMapsShortXmlAliasIntoPublicationNameAndNewTemplateExportsJustThePrimary() throws Exception {
        SystemSettings settings=new SystemSettings(workspace.toString(),mapper);
        SystemSettingsWorkbook workbook=new SystemSettingsWorkbook(settings,mapper);
        List<String> headers=new XlsxWorkbook(workbook.template()).rows("系统配置",11).get(0).values;
        String primary="training+log4j2.xml", key="DFILE|fileConfig_tbpsd_ol_fj";
        List<String> oldRow=row("文件级","T-BPS","","02.0D","","","tbpsd_ol","FJ",primary+"\n原短名.XML","");
        byte[] old=XlsxTables.build("系统配置",headers.subList(0,10),Collections.singletonList(oldRow));
        JsonNode imported=mapper.valueToTree(workbook.preview(upload(old),Scope.FILENAMES).get("settings"))
                .path("modules").get(0).path("configuration").path("fileFiles").get(0);
        assertEquals(primary,imported.path("uploadName").asText());
        assertEquals("原短名",imported.path("publicationConfigName").asText());
        assertFalse(imported.has("uploadAliases"));
        assertThrows(IllegalArgumentException.class,()->workbook.preview(upload(
                XlsxTables.build("系统配置",headers,Collections.singletonList(oldRow))),Scope.FILENAMES));
        SystemSettings.Values draft=new SystemSettings.Values();
        draft.getUploadNames().put(key,Collections.singletonList(primary));
        draft.getPublicationConfigNames().put(key,"原短名");
        settings.save(draft);
        XlsxWorkbook.Row exported=new XlsxWorkbook(workbook.export(Scope.FILENAMES)).rows("系统配置",11).stream()
                .filter(r->primary.equals(r.get(8))).findFirst().get();
        assertEquals("原短名",exported.get(10));
    }

    @Test void scopedImportRejectsMixedTablesAndOtherProducts() throws Exception {
        SystemSettingsWorkbook workbook = new SystemSettingsWorkbook(new SystemSettings(workspace.toString(), mapper), mapper);
        List<String> headers = new XlsxWorkbook(workbook.template()).rows("系统配置", 11).get(0).values;
        List<String> nativeModule = row("模块", "T-BPS", "", "02.0D", "DFILE", "国内文本", "", "", "", "");
        List<String> foreignModule = row("模块", "LEDGER", "", "01.1", "APP", "台账", "", "", "", "");
        List<String> wrongType = row("版本类型", "", "", "B", "", "测试", "", "", "", "");
        for (List<String> other : Arrays.asList(foreignModule, wrongType)) {
            byte[] mixed = XlsxTables.build("系统配置", headers, Arrays.asList(nativeModule, other));
            String message = assertThrows(IllegalArgumentException.class, () -> workbook.preview(upload(mixed), Scope.MODULES)).getMessage();
            assertTrue(message.contains("第 3 行") && message.contains("T-BPS模块"), message);
        }
        assertThrows(IllegalArgumentException.class, () -> Scope.fromParameter("typo"));
        assertFalse(Files.exists(workspace.resolve("system-settings.json")));
    }

    private static List<String> row(String... values) { return Arrays.asList(values); }

    private static MockMultipartFile upload(byte[] data) {
        return new MockMultipartFile("file", "settings.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", data);
    }
}
