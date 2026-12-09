package com.autopack.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import com.autopack.util.ReleaseVersion;

import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotEmpty;
import javax.validation.constraints.Pattern;
import java.util.List;
import java.util.Map;

/**
 * TSF 包打包请求 DTO
 * 
 * TSF 包结构：
 * <pre>
 * YYYYMMDDHHmmss_T-BPS_DFILE_tsf.zip（下列组件目录直接位于 ZIP 根目录）
 * ├── tbpsd-application-batch/
 * │   └── T-BPS-DBSE.zip
 * ├── tbpsd-application-ol/
 * │   └── t20382-linecn-bootstrap.jar
 * ├── tbpsd-application-web/
 * │   └── t20382-csptcn-bootstrap.jar
 * └── tsf-package-list.txt
 * </pre>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TsfPackRequest {

    /**
     * 完整发布版本号，如 T-BPS_V02.0D_SP01
     */
    @NotBlank(message = "version is required")
    @Pattern(regexp = ReleaseVersion.REGEX, message = "version must follow T-BPS_V{module}_{B|SP|PTF}{number}")
    private String version;

    /**
     * 模块代码见 TsfModuleType；同一请求只允许同一产品变体。
     * 未选择的模块不打包，已选择但缺少制品的模块报错。
     */
    @NotEmpty(message = "at least one module is required")
    private List<String> modules;

    /**
     * 模块文件内容映射（文件名 -> 文件字节内容的 Base64 编码）
     * 用于在内存中构建 ZIP，无需上传物理文件
     */
    private Map<String, String> moduleFiles;

    /**
     * 模块文件内容映射（文件名 -> 文件内容字符串）
     * 简化版：适用于文本类文件
     */
    private Map<String, String> moduleFileContents;

    /**
     * 模块文件 DTO
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ModuleFile {
        /**
         * 文件名（如 T-BPS-DBSE.zip）
         */
        private String name;

        /**
         * 文件内容（Base64 编码，适用于二进制文件如 zip/jar）
         */
        private String contentBase64;

        /**
         * 文件内容（字符串，适用于文本文件）
         */
        private String contentText;
    }
}
