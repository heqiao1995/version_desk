package com.autopack.service;

import com.autopack.dto.PackRequest;
import com.autopack.util.SqlTextUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SQL 类型识别服务
 * 
 * 根据 SQL 文件内容自动识别是 DDL 还是 DML，并分配到对应目录：
 * - DDL → sqls/02_sql_ddl/
 * - DML → sqls/03_sql_dml/
 * 
 * 如果文件名中已包含路径标识（如 02_sql_ddl、03_sql_dml），则不再重新识别。
 */
@Slf4j
@Service
public class SqlTypeClassifier {

    /**
     * 判断文件名是否已经包含子目录路径标识
     */
    private static final Pattern PATH_INDICATOR = Pattern.compile("(?i)(02_sql_ddl|03_sql_dml|sql_ddl|sql_dml)");

    /**
     * DDL 关键字集合
     */
    private static final Set<String> DDL_KEYWORDS = new HashSet<>(Arrays.asList(
            "CREATE", "ALTER", "DROP", "TRUNCATE", "RENAME", "COMMENT", "GRANT", "REVOKE"
    ));

    /**
     * DML 关键字集合
     */
    private static final Set<String> DML_KEYWORDS = new HashSet<>(Arrays.asList(
            "INSERT", "UPDATE", "DELETE", "SELECT"
    ));

    /**
     * 对 SQL 文件列表进行分类，返回分类后的映射
     * 
     * @param sqlFiles SQL 文件列表
     * @return Map<目标路径, List<SqlFile>>
     */
    public Map<String, List<PackRequest.SqlFile>> classify(List<PackRequest.SqlFile> sqlFiles) {
        if (sqlFiles == null || sqlFiles.isEmpty()) {
            return Collections.emptyMap();
        }

        Map<String, List<PackRequest.SqlFile>> result = new LinkedHashMap<>();

        for (PackRequest.SqlFile sqlFile : sqlFiles) {
            String fileName = sqlFile.getName();
            String content = sqlFile.getContent();

            // 1. 检查文件名是否已包含路径标识
            String targetPath = extractPathFromFileName(fileName);
            if (targetPath != null) {
                result.computeIfAbsent(targetPath, k -> new ArrayList<>()).add(sqlFile);
                log.debug("SQL file {} already has path indicator: {}", fileName, targetPath);
                continue;
            }

            // 2. 根据内容识别 SQL 类型
            String sqlType = identifySqlType(content);
            switch (sqlType) {
                case "DDL":
                    result.computeIfAbsent("sqls/02_sql_ddl/", k -> new ArrayList<>()).add(sqlFile);
                    log.debug("SQL file {} identified as DDL: {}", fileName, targetPath);
                    break;
                case "DML":
                    result.computeIfAbsent("sqls/03_sql_dml/", k -> new ArrayList<>()).add(sqlFile);
                    log.debug("SQL file {} identified as DML: {}", fileName, targetPath);
                    break;
                default:
                    // 默认归入 DML
                    result.computeIfAbsent("sqls/03_sql_dml/", k -> new ArrayList<>()).add(sqlFile);
                    log.warn("SQL file {} could not be classified, defaulting to DML", fileName);
                    break;
            }
        }

        return result;
    }

    /**
     * 从文件名中提取已分配的路径标识
     * 例如: "02_sql_ddl_create_table.sql" → "sqls/02_sql_ddl/"
     */
    private String extractPathFromFileName(String fileName) {
        Matcher matcher = PATH_INDICATOR.matcher(fileName);
        if (!matcher.find()) {
            return null;
        }

        String match = matcher.group(1).toLowerCase();
        if (match.contains("ddl")) {
            return "sqls/02_sql_ddl/";
        } else if (match.contains("dml")) {
            return "sqls/03_sql_dml/";
        }
        return null;
    }

    /**
     * 根据 SQL 内容识别类型
     * 
     * @param content SQL 文件内容
     * @return "DDL" 或 "DML"
     */
    private String identifySqlType(String content) {
        if (content == null || content.trim().isEmpty()) {
            return "DML"; // 空内容默认 DML
        }

        // 移除注释和空白
        String cleaned = removeComments(content);
        cleaned = cleaned.replace('\uFEFF', ' ').trim().toUpperCase(Locale.ROOT);

        // 按行分析，找到第一个有效语句的关键词
        String[] lines = cleaned.split("\\n");
        for (String line : lines) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("--") || line.startsWith("#")) {
                continue;
            }

            // 提取第一个单词（忽略分号）
            String firstWord = line.replaceAll("[;\\s].*", "").trim();

            if (DDL_KEYWORDS.contains(firstWord)) {
                return "DDL";
            }
            if (DML_KEYWORDS.contains(firstWord)) {
                return "DML";
            }
        }

        return "DML"; // 默认 DML
    }

    /**
     * 移除 SQL 中的注释
     */
    private String removeComments(String sql) {
        return SqlTextUtils.maskQuotedAndComments(sql);
    }
}
