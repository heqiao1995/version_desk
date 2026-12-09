package com.autopack.service;

import com.autopack.dto.PackRequest;
import com.autopack.enums.ModuleType;
import com.autopack.util.FileUtils;
import com.autopack.util.SqlVariableUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;

/**
 * install.sh 脚本生成器
 * 
 * 根据模块类型和 SQL 文件内容，生成符合 T-DOCD 规范的 install.sh 脚本
 */
@Slf4j
@Service
public class InstallScriptGenerator {

    /**
     * 生成 install.sh 脚本内容
     *
     * @param moduleType   模块类型
     * @param sqlFiles     SQL 文件列表
     * @param customScripts 自定义脚本列表（目前仅打包，不注入到 install.sh）
     * @return install.sh 脚本内容
     */
    public String generateInstallScript(ModuleType moduleType,
                                        List<PackRequest.SqlFile> sqlFiles,
                                        List<PackRequest.CustomScript> customScripts) {
        StringBuilder sb = new StringBuilder();

        // 1. 生成头部
        generateHeader(sb, moduleType);

        // 2. 特殊处理：02.1H 无 SQL 文件
        if (moduleType == ModuleType.MOD_02_1H && (sqlFiles == null || sqlFiles.isEmpty())) {
            sb.append("echo Nothing to do...\n");
            log.info("Module {} has no SQL files, generated minimal install.sh", moduleType.getCode());
            return sb.toString();
        }

        // 3. 为每个 SQL 文件生成 gsql 命令
        if (sqlFiles != null && !sqlFiles.isEmpty()) {
            for (PackRequest.SqlFile sqlFile : sqlFiles) {
                String sqlContent = sqlFile.getContent();
                String sqlFileName = sqlFile.getName();
                // 优先使用分类器分配的目标路径，否则回退到模块默认前缀
                String sqlPrefix = sqlFile.getTargetSubDir() != null 
                        ? sqlFile.getTargetSubDir() 
                        : moduleType.getSqlPrefix();

                // 提取变量
                Set<String> variables = SqlVariableUtils.extractVariables(sqlContent);
                log.debug("Extracted variables from {}: {}", sqlFileName, variables);

                // 构建 gsql 命令
                String gsqlCmd = buildGsqlCommand(moduleType, sqlFileName, variables, sqlPrefix);
                sb.append(gsqlCmd).append("\n\n");
            }
        }

        log.info("Successfully generated install.sh for module {}", moduleType.getCode());
        return sb.toString();
    }

    /**
     * 生成脚本头部
     */
    private void generateHeader(StringBuilder sb, ModuleType moduleType) {
        sb.append("#!/bin/bash\n");
        sb.append("source /etc/profile\n");

        // 根据模块类型 source 对应的配置文件
        if (moduleType.getConfigPath() != null) {
            sb.append("source ").append(moduleType.getConfigPath()).append("\n");
        }
        sb.append("\n");
    }

    /**
     * 构建 gsql 命令
     */
    private String buildGsqlCommand(ModuleType moduleType, String sqlFileName, Set<String> variables, String sqlPrefix) {
        String logFileName = FileUtils.getFileNameWithoutExtension(sqlFileName) + ".log";
        String sqlPath = sqlPrefix + sqlFileName;

        // 构建数据库连接部分
        String hostPart = variable(getDbVarName(moduleType, "HOST"), false);
        String portPart = variable(getDbVarName(moduleType, "PORT"), false);
        String sidPart = variable(getDbVarName(moduleType, "SID"), false);
        log.debug("DB vars for {}: HOST={}, PORT={}, SID={}", moduleType.getCode(), getDbVarName(moduleType, "HOST"), getDbVarName(moduleType, "PORT"), getDbVarName(moduleType, "SID"));

        // 构建用户名部分
        String userPart;
        if (moduleType.isEncryptUser()) {
            String dbUserVar = getDbVarName(moduleType, "USER");
            userPart = variable(dbUserVar, true);
        } else {
            // 明文
            userPart = variable(getDbVarName(moduleType, "USER"), false);
        }

        // 构建密码部分
        String passPart;
        if (moduleType.isEncryptPass()) {
            String dbPassVar = getDbVarName(moduleType, "PASS");
            passPart = variable(dbPassVar, true);
        } else {
            passPart = variable(getDbVarName(moduleType, "PASS"), false);
        }

        // 组装命令
        StringBuilder cmd = new StringBuilder();
        cmd.append("gsql -h ")
           .append(hostPart)
           .append(" -p ")
           .append(portPart)
           .append(" -d ")
           .append(sidPart)
           .append(" -U ")
           .append(userPart)
           .append(" -W ")
           .append(passPart)
           .append(" -f ")
           .append(shellPath(sqlPath))
           .append(" -L ")
           .append(shellPath(logFileName));

        // 追加业务变量透传
        if (variables != null && !variables.isEmpty()) {
            for (String var : variables) {
                // 跳过 DB 连接变量
                if (SqlVariableUtils.isDbVariable(var, moduleType.getDbVarPrefix(), moduleType.getCode())) {
                    continue;
                }

                boolean isSensitive = SqlVariableUtils.isSensitiveVariable(var);
                if (isSensitive) {
                    cmd.append(" -v ").append(var).append("=").append(decodedVariable(var));
                } else {
                    cmd.append(" -v ").append(var).append("=${").append(var).append("}");
                }
            }
        }

        return cmd.toString();
    }

    private static String shellPath(String value) {
        if (value.matches("[A-Za-z0-9_./-]+")) {
            return value;
        }
        // Only unusual file names need single quoting; generated commands contain no double quotes.
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static String decodedVariable(String name) {
        return "`echo ${" + name + "} | openssl enc -a -d`";
    }

    private static String variable(String name, boolean decode) {
        return decode ? decodedVariable(name) : "${" + name + "}";
    }

    /**
     * 根据模块类型获取 DB 变量名
     *
     * 各模块变量命名规则：
     * - 02.0D/02.0H: {PREFIX}_{TYPE} 大写，如 TBPSD_BATCH_GAUSS_HOST
     * - 02.1D:      gd_dbhost / gd_db_port / gd_dbname / gd_db_user / gd_db_passwd (小写)
     * - 02.1H:      go_dbhost / go_db_port / go_dbname / go_db_user / go_db_passwd (小写)
     */
    String getDbVarName(ModuleType moduleType, String type) {
        // 02.1D 特殊处理：gd_dbhost / gd_db_port / gd_dbname / gd_db_user / gd_db_passwd
        if (moduleType == ModuleType.MOD_02_1D) {
            return mapGdDbVar(type);
        }

        // 02.1H 特殊处理：go_dbhost / go_db_port / go_dbname / go_db_user / go_db_passwd
        if (moduleType == ModuleType.MOD_02_1H) {
            return mapGoDbVar(type);
        }

        // 02.0D / 02.0H: {PREFIX}_{TYPE} 大写
        String prefix = moduleType.getDbVarPrefix();
        if (prefix == null || prefix.isEmpty()) {
            return "DB_" + type;
        }

        // 去掉前缀末尾的下划线，然后拼接类型（大写）
        String cleanPrefix = prefix.endsWith("_") ? prefix.substring(0, prefix.length() - 1) : prefix;
        return cleanPrefix + "_" + ("PASS".equals(type) ? "PASSWORD" : type);
    }

    /**
     * 02.1D 变量名映射：gd_dbhost / gd_db_port / gd_dbname / gd_db_user / gd_db_passwd
     */
    private String mapGdDbVar(String type) {
        switch (type) {
            case "HOST":   return "gd_dbhost";
            case "PORT":   return "gd_db_port";
            case "SID":    return "gd_dbname";  // SID → name
            case "USER":   return "gd_db_user";
            case "PASS":   return "gd_db_passwd"; // PASS → passwd
            default:       return "gd_db_" + type.toLowerCase();
        }
    }

    /**
     * 02.1H 变量名映射：go_dbhost / go_db_port / go_dbname / go_db_user / go_db_passwd
     */
    private String mapGoDbVar(String type) {
        switch (type) {
            case "HOST":   return "go_dbhost";
            case "PORT":   return "go_db_port";
            case "SID":    return "go_dbname";  // SID → name
            case "USER":   return "go_db_user";
            case "PASS":   return "go_db_passwd"; // PASS → passwd
            default:       return "go_db_" + type.toLowerCase();
        }
    }
}
