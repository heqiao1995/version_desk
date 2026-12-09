package com.autopack;

import com.autopack.dto.PackRequest;
import com.autopack.enums.ModuleType;
import com.autopack.service.InstallScriptGenerator;
import com.autopack.service.SqlTypeClassifier;
import com.autopack.util.SqlVariableUtils;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * InstallScriptGenerator 单元测试
 */
class InstallScriptGeneratorTest {

    private final InstallScriptGenerator generator = new InstallScriptGenerator();
    private final SqlTypeClassifier classifier = new SqlTypeClassifier();

    @Test
    void testCustomerParametersUseBracesAndSensitiveParametersUseDecodingForAllModules() {
        PackRequest.SqlFile file = PackRequest.SqlFile.builder().name("customer_params.sql")
                .content("UPDATE t SET host=:'ftp_host', port=:ftp_port, secret=:'ftp_password' WHERE id=:record_id;")
                .build();
        for (ModuleType type : ModuleType.values()) {
            String script = generator.generateInstallScript(type, Arrays.asList(file), null);
            assertTrue(script.contains("-v record_id=${record_id}"), type.getCode());
            assertTrue(script.contains("-v ftp_host=${ftp_host}"), type.getCode());
            assertTrue(script.contains("-v ftp_port=${ftp_port}"), type.getCode());
            assertTrue(script.contains("-v ftp_password=`echo ${ftp_password} | openssl enc -a -d`"), type.getCode());
            assertFalse(script.contains("-v record_id=$record_id"), type.getCode());
            assertFalse(script.contains("\""), type.getCode());
        }
    }

    @Test
    void testGenerate_02_0D_Module() {
        // 准备 SQL 文件
        PackRequest.SqlFile sqlFile = PackRequest.SqlFile.builder()
                .name("test_update.sql") 
                .content("UPDATE table1 SET col1 = :'bl_newline_ftpserver' WHERE id = :record_id")
                .build();

        String result = generator.generateInstallScript(
                ModuleType.MOD_02_0D,
                Arrays.asList(sqlFile),
                null
        );

        assertNotNull(result);
        assertTrue(result.contains("#!/bin/bash"));
        assertTrue(result.contains("source /etc/profile"));
        assertTrue(result.contains("bpsBIConfig.Conf"));
        assertTrue(result.contains("gsql"));
        assertTrue(result.contains("test_update.sql"));
        System.out.println("=== 02.0D install.sh ===");
        System.out.println(result);
    }

    @Test
    void testGenerate_02_1H_NoSql() {
        String result = generator.generateInstallScript(
                ModuleType.MOD_02_1H,
                null,
                null
        );

        assertNotNull(result);
        assertTrue(result.contains("#!/bin/bash"));
        assertTrue(result.contains("Nothing to do..."));
        assertFalse(result.contains("gsql"));
        System.out.println("=== 02.1H no SQL install.sh ===");
        System.out.println(result);
    }

    @Test
    void testGenerate_02_1D_Module() {
        PackRequest.SqlFile sqlFile = PackRequest.SqlFile.builder()
                .name("1.2611-dml.sql")
                .content("INSERT INTO t_gateway VALUES (:gw_id, :'ftp_password')")
                .build();

        String result = generator.generateInstallScript(
                ModuleType.MOD_02_1D,
                Arrays.asList(sqlFile),
                null
        );

        assertNotNull(result);
        assertTrue(result.contains("gsql"));
        // 02.1D 变量名应为: gd_dbhost / gd_db_port / gd_dbname / gd_db_user / gd_db_passwd
        assertTrue(result.contains("${gd_dbhost}"), "Missing ${gd_dbhost}");
        assertTrue(result.contains("${gd_db_port}"), "Missing ${gd_db_port}");
        assertTrue(result.contains("${gd_dbname}"), "Missing ${gd_dbname}");
        assertTrue(result.contains("${gd_db_user}"), "Missing ${gd_db_user}");
        assertTrue(result.contains("${gd_db_passwd}"), "Missing ${gd_db_passwd}");
        // 用户名明文，密码加密
        assertTrue(result.contains("-U ${gd_db_user}"), "User should be plaintext");
        assertTrue(result.contains("${gd_db_passwd}") && result.contains("openssl"), "Pass should be encrypted");
        // SQL 路径: sqls/
        assertTrue(result.contains("-f sqls/1.2611-dml.sql"));
        System.out.println("=== 02.1D install.sh ===");
        System.out.println(result);
    }

    @Test
    void testGenerate_02_1H_Module() {
        PackRequest.SqlFile sqlFile = PackRequest.SqlFile.builder()
                .name("3.2608-dml-reback_of.sql")
                .content("UPDATE table SET col = :reb_status")
                .build();

        String result = generator.generateInstallScript(
                ModuleType.MOD_02_1H,
                Arrays.asList(sqlFile),
                null
        );

        assertNotNull(result);
        assertTrue(result.contains("gsql"));
        // 02.1H 变量名应为: go_dbhost / go_db_port / go_dbname / go_db_user / go_db_passwd
        assertTrue(result.contains("${go_dbhost}"), "Missing ${go_dbhost}");
        assertTrue(result.contains("${go_db_port}"), "Missing ${go_db_port}");
        assertTrue(result.contains("${go_dbname}"), "Missing ${go_dbname}");
        assertTrue(result.contains("${go_db_user}"), "Missing ${go_db_user}");
        assertTrue(result.contains("${go_db_passwd}"), "Missing ${go_db_passwd}");
        // 用户名明文，密码加密
        assertTrue(result.contains("-U ${go_db_user}"), "User should be plaintext");
        assertTrue(result.contains("${go_db_passwd}") && result.contains("openssl"), "Pass should be encrypted");
        // SQL 路径: sqls/
        assertTrue(result.contains("-f sqls/3.2608-dml-reback_of.sql"));
        System.out.println("=== 02.1H install.sh ===");
        System.out.println(result);
    }

    @Test
    void testExtractVariables() {
        String sql = "SELECT * FROM users WHERE name = :'user_name' AND age > :min_age";
        Set<String> vars = SqlVariableUtils.extractVariables(sql);

        assertEquals(2, vars.size());
        assertTrue(vars.contains("user_name"));
        assertTrue(vars.contains("min_age"));
    }

    @Test
    void testIsSensitiveVariable() {
        assertTrue(SqlVariableUtils.isSensitiveVariable("ftp_password"));
        assertTrue(SqlVariableUtils.isSensitiveVariable("db_passwd"));
        assertTrue(SqlVariableUtils.isSensitiveVariable("upload_ftppasswd"));
        assertFalse(SqlVariableUtils.isSensitiveVariable("user_name"));
        assertFalse(SqlVariableUtils.isSensitiveVariable("record_id"));
    }

    // ==================== SqlTypeClassifier 测试 ====================

    @Test
    void testSqlTypeClassifier_DDL() {
        PackRequest.SqlFile ddlFile = PackRequest.SqlFile.builder()
                .name("create_table.sql")
                .content("CREATE TABLE t_test (id INT, name VARCHAR(100))")
                .build();

        Map<String, List<PackRequest.SqlFile>> result = classifier.classify(Arrays.asList(ddlFile));

        assertEquals(1, result.size());
        assertTrue(result.containsKey("sqls/02_sql_ddl/"));
        assertEquals(1, result.get("sqls/02_sql_ddl/").size());
        System.out.println("=== DDL classification ===");
        System.out.println(result);
    }

    @Test
    void testSqlTypeClassifier_DML() {
        PackRequest.SqlFile dmlFile = PackRequest.SqlFile.builder()
                .name("update_data.sql")
                .content("UPDATE t_test SET name = 'hello' WHERE id = 1")
                .build();

        Map<String, List<PackRequest.SqlFile>> result = classifier.classify(Arrays.asList(dmlFile));

        assertEquals(1, result.size());
        assertTrue(result.containsKey("sqls/03_sql_dml/"));
        assertEquals(1, result.get("sqls/03_sql_dml/").size());
        System.out.println("=== DML classification ===");
        System.out.println(result);
    }

    @Test
    void testSqlTypeClassifier_Mixed() {
        PackRequest.SqlFile ddlFile = PackRequest.SqlFile.builder()
                .name("create_table.sql")
                .content("CREATE TABLE t_test (id INT)")
                .build();
        PackRequest.SqlFile dmlFile = PackRequest.SqlFile.builder()
                .name("insert_data.sql")
                .content("INSERT INTO t_test VALUES (1)")
                .build();

        Map<String, List<PackRequest.SqlFile>> result = classifier.classify(Arrays.asList(ddlFile, dmlFile));

        assertEquals(2, result.size());
        assertTrue(result.containsKey("sqls/02_sql_ddl/"));
        assertTrue(result.containsKey("sqls/03_sql_dml/"));
        System.out.println("=== Mixed classification ===");
        System.out.println(result);
    }

    @Test
    void testSqlTypeClassifier_AlreadyAssignedPath() {
        // 文件名已包含路径标识，不应重新分类
        PackRequest.SqlFile file = PackRequest.SqlFile.builder()
                .name("02_sql_ddl_create_table.sql")
                .content("DROP TABLE t_test")  // 虽然是 DROP，但文件名已有标识
                .build();

        Map<String, List<PackRequest.SqlFile>> result = classifier.classify(Arrays.asList(file));

        assertEquals(1, result.size());
        assertTrue(result.containsKey("sqls/02_sql_ddl/"));
        System.out.println("=== Already assigned path ===");
        System.out.println(result);
    }

    @Test
    void testSqlTypeClassifier_WithComments() {
        // SQL 中包含注释，应正确识别
        PackRequest.SqlFile sqlFile = PackRequest.SqlFile.builder()
                .name("alter_table.sql")
                .content("-- This is a comment\nALTER TABLE t_test ADD COLUMN age INT")
                .build();

        Map<String, List<PackRequest.SqlFile>> result = classifier.classify(Arrays.asList(sqlFile));

        assertEquals(1, result.size());
        assertTrue(result.containsKey("sqls/02_sql_ddl/"));
    }

    @Test
    void testGenerate_WithClassifiedPaths() {
        // 模拟分类后的场景：targetSubDir 已设置
        PackRequest.SqlFile ddlFile = PackRequest.SqlFile.builder()
                .name("create_table.sql")
                .content("CREATE TABLE t_test (id INT)")
                .targetSubDir("sqls/02_sql_ddl/")
                .build();
        PackRequest.SqlFile dmlFile = PackRequest.SqlFile.builder()
                .name("insert_data.sql")
                .content("INSERT INTO t_test VALUES (1)")
                .targetSubDir("sqls/03_sql_dml/")
                .build();

        String result = generator.generateInstallScript(
                ModuleType.MOD_02_1D,
                Arrays.asList(ddlFile, dmlFile),
                null
        );

        assertNotNull(result);
        assertTrue(result.contains("sqls/02_sql_ddl/create_table.sql"));
        assertTrue(result.contains("sqls/03_sql_dml/insert_data.sql"));
        System.out.println("=== Generated with classified paths ===");
        System.out.println(result);
    }
}
