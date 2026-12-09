package com.autopack.enums;

import lombok.Getter;

import java.util.List;

/**
 * TSF 包业务模块类型枚举
 * 
 * 支持四种产品变体，通过 prefix 区分：
 * <ul>
 *   <li>tbpsd - 国内文本上下传 (02.0D)</li>
 *   <li>tbpso - 海外文本上下传 (02.0H)</li>
 * </ul>
 * 
 * 应用类型及文件映射：
 * <ul>
 *   <li>batch -> T-BPS-DBSE.zip</li>
 *   <li>cd    -> {prefix}-online-bootstrap.jar（海外文本上下传的 cd 模块）</li>
 *   <li>ol    -> {prefix}-linecn-bootstrap.jar（国内） / {prefix}-online-bootstrap.jar（海外）</li>
 *   <li>web   -> {prefix}-csptcn-bootstrap.jar（国内） / {prefix}-csptos-bootstrap.jar（海外）</li>
 *   <li>filegw -> t20382-file{gd/go}-bootstrap-1.0.0.jar</li>
 * </ul>
 */
@Getter
public enum TsfModuleType {

    // ==================== 国内文本上下传 (tbpsd-application) ====================

    /**
     * 国内文本上下传 - 批处理模块
     */
    TBPSD_BATCH(
            "tbpsd_batch",
            "tbpsd-application-batch",
            "T-BPS-DBSE.zip",
            "DFILE"
    ),

    /**
     * 国内文本上下传 - OLTP 模块
     */
    TBPSD_OL(
            "tbpsd_ol",
            "tbpsd-application-ol",
            "t20382-linecn-bootstrap.jar",
            "DFILE"
    ),

    /**
     * 国内文本上下传 - Web 模块
     */
    TBPSD_WEB(
            "tbpsd_web",
            "tbpsd-application-web",
            "t20382-csptcn-bootstrap.jar",
            "DFILE"
    ),

    // ==================== 海外文本上下传 (tbpso-application) ====================

    /**
     * 海外文本上下传 - 批处理模块
     */
    TBPSO_BATCH(
            "tbpso_batch",
            "tbpso-application-batch",
            "T-BPS-DBSE.zip",
            "OFILE"
    ),

    /**
     * 海外文本上下传 - CD 模块
     */
    TBPSO_CD(
            "tbpso_cd",
            "tbpso-application-cd",
            "t20382-online-bootstrap.jar",
            "OFILE"
    ),

    /**
     * 海外文本上下传 - OLTP 模块
     */
    TBPSO_OL(
            "tbpso_ol",
            "tbpso-application-ol",
            "t20382-online-bootstrap.jar",
            "OFILE"
    ),

    /**
     * 海外文本上下传 - Web 模块
     */
    TBPSO_WEB(
            "tbpso_web",
            "tbpso-application-web",
            "t20382-csptos-bootstrap.jar",
            "OFILE"
    ),

    // ==================== 文件网关 (service-filegw) ====================

    /**
     * 国内文件网关
     */
    FILEGW_D(
            "filegw_d",
            "tbpsd-service-filegw",
            "t20382-filegd-bootstrap-1.0.0.jar",
            "FILEGD"
    ),

    /**
     * 海外文件网关
     */
    FILEGW_O(
            "filegw_o",
            "tbpso-service-filegw",
            "t20382-filego-bootstrap-1.0.0.jar",
            "FILEGO"
    );

    /**
     * 模块标识（小写，用于 API 请求）
     */
    private final String code;

    /**
     * 文件夹名称
     */
    private final String folderName;

    /**
     * 核心文件名
     */
    private final String artifactName;

    /**
     * TSF 压缩包模块标识（用于生成 YYYYMMDDHHmmss_T-BPS_{suffix}_tsf.zip）
     */
    private final String rootDirSuffix;

    TsfModuleType(String code, String folderName, String artifactName, String rootDirSuffix) {
        this.code = code;
        this.folderName = folderName;
        this.artifactName = artifactName;
        this.rootDirSuffix = rootDirSuffix;
    }

    /**
     * 获取所有同组模块的根目录后缀（同一产品变体的所有模块共享同一个后缀）。
     * 没有组件时无法确定模块，直接报错，不返回默认值。
     */
    public static String getRootDirSuffix(List<TsfModuleType> moduleTypes) {
        if (moduleTypes == null || moduleTypes.isEmpty()) {
            throw new IllegalArgumentException("未选择 TSF 组件，无法确定 TSF 包所属模块");
        }
        String suffix = moduleTypes.get(0).getRootDirSuffix();
        if (moduleTypes.stream().anyMatch(type -> !suffix.equals(type.getRootDirSuffix()))) {
            throw new IllegalArgumentException("TSF 组件必须属于同一产品模块");
        }
        return suffix;
    }

    /**
     * 根据代码获取枚举
     */
    public static TsfModuleType fromCode(String code) {
        for (TsfModuleType type : values()) {
            if (type.getCode().equals(code)) {
                return type;
            }
        }
        throw new IllegalArgumentException("未知的 TSF 组件：" + code);
    }
}
