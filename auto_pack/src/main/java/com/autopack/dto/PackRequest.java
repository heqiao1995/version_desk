package com.autopack.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import com.autopack.util.ReleaseVersion;

import javax.validation.Valid;
import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotNull;
import javax.validation.constraints.Pattern;
import java.util.List;
import java.util.Map;

/**
 * 打包请求 DTO
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PackRequest {

    /**
     * 完整发布版本号，如 T-BPS_V02.0D_B30.1
     */
    @NotBlank(message = "version is required")
    @Pattern(regexp = ReleaseVersion.REGEX, message = "version must follow T-BPS_V{module}_{B|SP|PTF}{number}")
    private String version;

    /**
     * 批次号，如 BATCH_20231027
     */
    @NotBlank(message = "batchNo is required")
    @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]*", message = "batchNo contains invalid characters")
    private String batchNo;

    /**
     * 模块类型: 02.0D, 02.0H, 02.1D, 02.1H
     */
    @NotBlank(message = "moduleType is required")
    private String moduleType;

    /**
     * SQL 文件列表
     */
    @Valid
    private List<@NotNull SqlFile> sqlFiles;

    /**
     * 自定义脚本文件列表（如 pre_install.sh, uninstall.sh）
     */
    @Valid
    private List<@NotNull CustomScript> customScripts;

    /**
     * TSF 模块列表（可选，用于同时生成 TSF 包）
     */
    private List<String> tsfModules;

    /**
     * TSF 模块文件内容映射（文件名 -> 文件字节内容的 Base64 编码）
     */
    private Map<String, String> tsfModuleFiles;

    /**
     * TSF 模块文件内容映射（文件名 -> 文件内容字符串）
     */
    private Map<String, String> tsfModuleFileContents;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SqlFile {
        /**
         * SQL 文件名
         */
        @NotBlank(message = "SQL file name is required")
        private String name;

        /**
         * SQL 文件内容
         */
        @NotNull(message = "SQL content is required")
        private String content;

        /**
         * 目标子目录路径（由 SqlTypeClassifier 自动分类后填充）
         * 例如: sqls/02_sql_ddl/ 或 sqls/03_sql_dml/
         */
        private String targetSubDir;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CustomScript {
        /**
         * 脚本文件名
         */
        @NotBlank(message = "script file name is required")
        private String name;

        /**
         * 脚本内容
         */
        @NotNull(message = "script content is required")
        private String content;
    }
}
