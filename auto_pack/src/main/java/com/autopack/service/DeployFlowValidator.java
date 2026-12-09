package com.autopack.service;

import com.autopack.dto.FlowValidationResult;
import com.autopack.util.XlsxWorkbook;
import com.autopack.util.XlsxWorkbook.Row;
import org.springframework.stereotype.Service;
import java.util.*;
import static com.autopack.service.DeployFlowTemplateService.*;

/** Structural checks use identifiers, rather than requiring user-defined stage/job names to match a template. */
@Service
public class DeployFlowValidator {
    public FlowValidationResult validate(XlsxWorkbook workbook, Set<String> standardStages, Set<String> jobTypes,
                                         Set<String> serverGroups) {
        FlowValidationResult report = new FlowValidationResult();
        List<Row> stages = read(workbook, STAGES, Arrays.asList("归属标准阶段", "执行阶段"), report);
        List<Row> jobs = read(workbook, JOBS, Arrays.asList("归属执行阶段", "作业类型", "作业名称"), report);
        List<Row> scripts = read(workbook, SCRIPTS, Arrays.asList("脚本作业名", "服务器分组名", "脚本包名"), report);
        Set<String> stageNames = new LinkedHashSet<>(), jobNames = new LinkedHashSet<>(), usedStages = new LinkedHashSet<>();
        Set<String> scriptJobs = new LinkedHashSet<>(), mappedScripts = new LinkedHashSet<>(), mappings = new HashSet<>();
        for (Row row : stages) {
            required(row, STAGES, 2, report);
            if (!standardStages.contains(row.get(0))) report.suggest("STANDARD_STAGE_RANGE", STAGES, row.number, "归属标准阶段超出参考范围：" + row.get(0));
            if (!stageNames.add(row.get(1))) report.error("DUPLICATE_STAGE", STAGES, row.number, "执行阶段名称重复：" + row.get(1));
        }
        for (Row row : jobs) {
            required(row, JOBS, 3, report); usedStages.add(row.get(0));
            if (!stageNames.contains(row.get(0))) report.error("UNKNOWN_STAGE", JOBS, row.number, "归属执行阶段未在阶段划分中定义：" + row.get(0));
            if (!jobTypes.contains(row.get(1))) report.suggest("JOB_TYPE_RANGE", JOBS, row.number, "作业类型超出参考范围：" + row.get(1));
            if (!jobNames.add(row.get(2))) report.error("DUPLICATE_JOB", JOBS, row.number, "作业名称重复：" + row.get(2));
            if ("脚本".equals(row.get(1))) scriptJobs.add(row.get(2));
        }
        for (String stage : stageNames) if (!usedStages.contains(stage)) report.error("EMPTY_STAGE", STAGES, 0, "执行阶段缺少作业：" + stage);
        for (Row row : scripts) {
            required(row, SCRIPTS, 2, report);
            if (!scriptJobs.contains(row.get(0))) report.error("UNKNOWN_SCRIPT_JOB", SCRIPTS, row.number, "脚本作业名未对应作业列表中的脚本作业：" + row.get(0));
            mappedScripts.add(row.get(0));
            if (!mappings.add(row.get(0) + "\u0000" + row.get(1))) report.error("DUPLICATE_SCRIPT_MAPPING", SCRIPTS, row.number, "脚本作业与服务器分组的引用重复");
            if (!serverGroups.contains(row.get(1))) report.error("UNKNOWN_SERVER_GROUP", SCRIPTS, row.number, "服务器分组不存在于本版本的脚本服务器分组中：" + row.get(1));
            boolean lifecycle = row.get(1).endsWith("_停服服务器") || row.get(1).endsWith("_启服服务器");
            if (!(lifecycle ? row.get(2).isEmpty() : "version_sql".equals(row.get(2))))
                report.error("SCRIPT_PACKAGE", SCRIPTS, row.number, lifecycle ? "启停服务器的脚本包名必须为空" : "脚本包名必须为 version_sql");
        }
        for (String job : scriptJobs) if (!mappedScripts.contains(job)) report.error("MISSING_SCRIPT_MAPPING", JOBS, 0, "脚本作业缺少附属信息：" + job);
        return report;
    }

    public void compareContent(XlsxWorkbook workbook, Set<String> expectedTsfJobs, Set<String> expectedScriptGroups,
                               boolean expectedBatchJob, FlowValidationResult report) {
        Set<String> actualTsf = new LinkedHashSet<>(), actualGroups = new LinkedHashSet<>(); boolean batch = false;
        List<Row> jobs, scripts;
        try { jobs = data(workbook, JOBS, 3); scripts = data(workbook, SCRIPTS, 3); }
        catch (IllegalArgumentException ex) { return; } // Structural check already records the unreadable sheet.
        for (Row row : jobs) {
            if ("TSF部署组".equals(row.get(1))) actualTsf.add(row.get(2));
            if ("批量".equals(row.get(1))) batch = true;
        }
        for (Row row : scripts) actualGroups.add(row.get(1));
        differences(expectedTsfJobs, actualTsf, JOBS, "TSF 作业", report);
        differences(expectedScriptGroups, actualGroups, SCRIPTS, "服务器脚本作业", report);
        if (batch != expectedBatchJob) report.suggest("BATCH_CONTENT", JOBS, 0, expectedBatchJob ? "版本含批处理制品，请补充批量作业" : "版本不含批处理制品，请删除批量作业");
        if (expectedTsfJobs.isEmpty()) {
            for (Row row : jobs) if (row.get(1).startsWith("TSF") && !"TSF部署组".equals(row.get(1)))
                report.suggest("NO_TSF", JOBS, row.number, "本版本无 TSF 包，请核对并删除 TSF 作业：" + row.get(2));
            try { for (Row row : data(workbook, STAGES, 2)) if ("应用发布".equals(row.get(1)))
                report.suggest("NO_TSF_STAGE", STAGES, row.number, "本版本无 TSF 包，请删除应用发布阶段及其发布作业");
            } catch (IllegalArgumentException ignored) { }
        }
    }
    private void differences(Set<String> expected, Set<String> actual, String sheet, String label, FlowValidationResult report) {
        for (String item : expected) if (!actual.contains(item)) report.suggest("MISSING_CONTENT", sheet, 0, "请补充本版本需要的" + label + "：" + item);
        for (String item : actual) if (!expected.contains(item)) report.suggest("EXTRA_CONTENT", sheet, 0, "请删除本版本未涉及的" + label + "：" + item);
    }
    private List<Row> read(XlsxWorkbook workbook, String sheet, List<String> header, FlowValidationResult report) {
        try {
            List<Row> rows = workbook.rows(sheet, header.size());
            if (rows.isEmpty() || rows.get(0).number != 1 || !rows.get(0).values.equals(header)) {
                report.error("HEADER", sheet, 1, "表头必须为：" + String.join("、", header)); return Collections.emptyList();
            }
            for (Row row : rows) for (String formula : row.formulas) report.error("FORMULA", sheet, row.number, formula + " 必须填写文本，不能使用公式");
            return rows.subList(1, rows.size());
        } catch (IllegalArgumentException ex) { report.error("WORKSHEET", sheet, 0, ex.getMessage()); return Collections.emptyList(); }
    }
    private void required(Row row, String sheet, int columns, FlowValidationResult report) {
        for (int i = 0; i < columns; i++) if (row.get(i).isEmpty()) report.error("REQUIRED", sheet, row.number, (char) ('A' + i) + " 列必填");
    }
    private List<Row> data(XlsxWorkbook workbook, String name, int width) {
        List<Row> rows = workbook.rows(name, width);
        return rows.isEmpty() ? rows : rows.subList(1, rows.size());
    }
}
