package com.autopack.service;

import com.autopack.enums.ModuleType;
import com.autopack.util.XlsxWorkbook;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import java.io.*;
import java.util.*;

/** Original module-specific flow templates. Only the three editable data sheets are populated. */
@Service
public class DeployFlowTemplateService {
    public static final String STAGES = "阶段划分", JOBS = "作业列表", SCRIPTS = "附属信息-脚本";
    private final Map<String, byte[]> templates = new LinkedHashMap<>();

    public DeployFlowTemplateService() throws IOException {
        for (ModuleType module : ModuleType.values()) {
            try (InputStream input = new ClassPathResource("templates/deployflow/" + module.getEnglishName() + ".xlsx").getInputStream()) {
                ByteArrayOutputStream output = new ByteArrayOutputStream(); byte[] buffer = new byte[8192]; int read;
                while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
                templates.put(module.getEnglishName(), output.toByteArray());
            }
        }
    }
    public XlsxWorkbook template(String module) {
        byte[] bytes = templates.get(module);
        if (bytes == null) throw new IllegalArgumentException("不支持的流程编排模块：" + module);
        return new XlsxWorkbook(bytes);
    }
    public String fileName(String module, String batch) {
        // Flow filenames follow these four flow attachments; server group display labels are a separate mapping.
        String label = "DFILE".equals(module) ? "D-FILE" : "OFILE".equals(module) ? "O-FILE" : module;
        return "T-BPS_" + label + "_" + batch + "_流程编排.xlsx";
    }
    public byte[] populate(String module, List<List<String>> stages, List<List<String>> jobs, List<List<String>> scripts) {
        XlsxWorkbook workbook = template(module);
        workbook.replaceRows(STAGES, stages); workbook.replaceRows(JOBS, jobs); workbook.replaceRows(SCRIPTS, scripts);
        workbook.removeDataValidations(STAGES); workbook.removeDataValidations(JOBS);
        workbook.fitTextColumns(STAGES,2); workbook.fitTextColumns(JOBS,3); workbook.fitTextColumns(SCRIPTS,3);
        return workbook.bytes();
    }
}
