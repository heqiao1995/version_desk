package com.autopack.enums;

import lombok.Getter;

/**
 * T-BPS 产品模块（版本号中的模块编码）。
 *
 * <pre>
 * 编码   中文名称        英文名  install.sh 头部 source 的配置文件                         数据库五参数（用户名/密码是否 Base64 解码）
 * 02.0D  国内文本上下传  DFILE   /appuser/batch-dbse/ap/config/bpsBIConfig.Conf            TBPSD_BATCH_GAUSS_HOST/PORT/SID/USER/PASSWORD（用户名、密码均解码）
 * 02.0H  海外文本上下传  OFILE   /appuser/batch-dbse/ap/config/custom_init_Params.Conf     TBPSH_BATCH_GAUSS_HOST/PORT/SID/USER/PASSWORD（用户名、密码均解码）
 * 02.1D  国内文件网关    FILEGD  （无）                                                     gd_dbhost/gd_db_port/gd_dbname/gd_db_user/gd_db_passwd（用户名明文、密码解码）
 * 02.1H  海外文件网关    FILEGO  （无）                                                     go_dbhost/go_db_port/go_dbname/go_db_user/go_db_passwd（用户名明文、密码解码）
 * </pre>
 *
 * SQL 由 SqlTypeClassifier 整文件归入 sqls/02_sql_ddl/ 或 sqls/03_sql_dml/；sqlPrefix 仅在未分类时作为回退目录。
 * 变量名由 InstallScriptGenerator.getDbVarName 拼接，文本模块的 "PASS" 输出为 *_PASSWORD。
 */
@Getter
public enum ModuleType {

    /**
     * 02.0D - 国内文本上下传
     */
    MOD_02_0D(
            "02.0D",
            "国内文本上下传",
            "/appuser/batch-dbse/ap/config/bpsBIConfig.Conf",
            "TBPSD_BATCH_GAUSS_",
            true,   // encryptUser
            true,   // encryptPass
            "sqls/03_sql_dml/"
    ),

    /**
     * 02.0H - 海外文本上下传
     */
    MOD_02_0H(
            "02.0H",
            "海外文本上下传",
            "/appuser/batch-dbse/ap/config/custom_init_Params.Conf",
            "TBPSH_BATCH_GAUSS_",
            true,   // encryptUser
            true,   // encryptPass
            "sqls/03_sql_dml/"
    ),

    /**
     * 02.1D - 国内文件网关
     * 变量命名: gd_dbhost / gd_db_port / gd_dbname / gd_db_user / gd_db_passwd
     */
    MOD_02_1D(
            "02.1D",
            "国内文件网关",
            null,     // 无配置文件
            "gd_db",
            false,    // 用户名明文
            true,     // 密码加密
            "sqls/"
    ),

    /**
     * 02.1H - 海外文件网关
     * 变量命名: go_dbhost / go_db_port / go_dbname / go_db_user / go_db_passwd
     */
    MOD_02_1H(
            "02.1H",
            "海外文件网关",
            null,     // 无配置文件
            "go_db",
            false,    // 用户名明文
            true,     // 密码加密
            "sqls/"
    );

    /**
     * 模块标识
     */
    private final String code;

    /**
     * 模块名称
     */
    private final String name;

    public String getEnglishName() {
        switch (this) {
            case MOD_02_0D: return "DFILE";
            case MOD_02_0H: return "OFILE";
            case MOD_02_1D: return "FILEGD";
            case MOD_02_1H: return "FILEGO";
            default: throw new IllegalStateException("Unknown module: " + this);
        }
    }

    /**
     * 后台已维护的数据库五参数（DFILE、OFILE），不写入脚本服务器分组的“引用环境变量”和红字客户化参数表。
     * 网关模块返回空集合，保持原有引用。
     */
    public java.util.Set<String> backendDatabaseParameters() {
        if (this != MOD_02_0D && this != MOD_02_0H) return java.util.Collections.emptySet();
        java.util.Set<String> keys = new java.util.LinkedHashSet<>();
        for (String type : java.util.Arrays.asList("HOST", "PORT", "SID", "USER", "PASSWORD")) keys.add(dbVarPrefix + type);
        return java.util.Collections.unmodifiableSet(keys);
    }

    /** 只有文本上下传（DFILE、OFILE）交付前端代码 dist.zip，放在 SQL 包的 static/ 下。 */
    public boolean hasFrontend() {
        return this == MOD_02_0D || this == MOD_02_0H;
    }

    /**
     * 配置文件路径 (source 的配置文件)
     */
    private final String configPath;

    /**
     * DB 变量前缀
     */
    private final String dbVarPrefix;

    /**
     * DB User 是否加密
     */
    private final boolean encryptUser;

    /**
     * DB Pass 是否加密
     */
    private final boolean encryptPass;

    /**
     * SQL 子目录前缀
     */
    private final String sqlPrefix;

    ModuleType(String code, String name, String configPath, String dbVarPrefix,
               boolean encryptUser, boolean encryptPass, String sqlPrefix) {
        this.code = code;
        this.name = name;
        this.configPath = configPath;
        this.dbVarPrefix = dbVarPrefix;
        this.encryptUser = encryptUser;
        this.encryptPass = encryptPass;
        this.sqlPrefix = sqlPrefix;
    }

    /**
     * 根据代码获取枚举
     */
    public static ModuleType fromCode(String code) {
        for (ModuleType type : values()) {
            if (type.getCode().equals(code)) {
                return type;
            }
        }
        throw new IllegalArgumentException("Unknown module type: " + code);
    }
}
