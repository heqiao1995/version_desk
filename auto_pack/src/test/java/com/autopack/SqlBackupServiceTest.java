package com.autopack;

import com.autopack.dto.*;
import com.autopack.enums.ModuleType;
import com.autopack.service.*;
import com.autopack.util.ShellParameterUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.stream.Collectors;
import static org.junit.jupiter.api.Assertions.*;

class SqlBackupServiceTest {
    private final BackupSchemaCatalog catalog=new BackupSchemaCatalog(new ObjectMapper());
    private final SqlBackupService service=new SqlBackupService(catalog,new InstallScriptGenerator());
    SqlBackupServiceTest() throws Exception { }
    private PackRequest.SqlFile sql(String name,String content){return PackRequest.SqlFile.builder().name(name).content(content).build();}
    private SqlBackupService.Result generate(ModuleType module,String... contents) {
        List<PackRequest.SqlFile> files=new ArrayList<>();
        for(int i=0;i<contents.length;i++)files.add(sql("change"+i+".sql",contents[i]));
        return service.generate(module,"T-BPS_V"+module.getCode()+"_B30.1","27年1月独立批次",files,Collections.emptyList());
    }
    @Test void importedCatalogHasAllFourSchemasAndDifferentPrimaryKeys() {
        int[] counts={50,54,12,12};int i=0;
        for(ModuleType module:ModuleType.values()) {
            BackupSchemaCatalog.Schema schema=catalog.forModule(module);
            assertEquals(counts[i++],schema.getTables().size());
            assertEquals(64,schema.getSourceSha256().length());
            for(BackupSchemaCatalog.Table table:schema.getTables().values())for(String key:table.getPrimaryKey())assertTrue(table.hasColumn(key));
        }
        assertEquals(Arrays.asList("apsysid"),catalog.forModule(ModuleType.MOD_02_0D).getTables().get("wttfileregexp").getPrimaryKey());
        assertEquals(Arrays.asList("apsysid","filetype"),catalog.forModule(ModuleType.MOD_02_0H).getTables().get("wttfileregexp").getPrimaryKey());
    }
    @Test void exportsOldUpdateFieldsAndEveryDeleteColumnWithNullSafeQuoting() {
        SqlBackupService.Result result=generate(ModuleType.MOD_02_0D,
                "-- UPDATE ignored\nUPDATE tbpscn.bpsftpconf AS t SET ipaddr='new', sendway=NULL WHERE t.srvcde IN ('a','b');\nDELETE FROM wttfunction WHERE funcid='gone';");
        assertEquals(2,result.getReport().getBackedUpStatements());assertTrue(result.getReport().getIssues().isEmpty());
        String sh=result.getScript();assertTrue(sh.contains("quote_nullable(\"ipaddr\"::text)"));assertTrue(sh.contains("quote_nullable(\"sendway\"::text)"));
        assertTrue(sh.contains("' WHERE ' || '\"srvcde\" = ' || quote_nullable(\"srvcde\"::text)"));
        assertTrue(sh.contains("INSERT INTO \"tbpscn\".\"wttfunction\" (\"funcid\", \"funcgrpid\", \"functype\", \"entry\", \"target\", \"querystring\", \"description\") VALUES ("));
        assertFalse(sh.contains("'new'"));assertTrue(sh.contains("REPEATABLE READ READ ONLY"));assertTrue(sh.contains("-v ON_ERROR_STOP=1"));
        assertTrue(sh.contains("/appuser/install_backup/27年1月独立批次_backup"));assertTrue(sh.contains("mktemp -d"));
        assertEquals(Arrays.asList("restore_change0.sql"),result.getReport().getRestoreFiles());
    }
    @Test void overseasUsesBothPrimaryKeyColumnsAndItsOwnConnectionParameters() {
        SqlBackupService.Result result=generate(ModuleType.MOD_02_0H,"UPDATE wttfileregexp SET namerule='new' WHERE apsysid='01' AND filetype='DEMO';");
        assertEquals(1,result.getReport().getBackedUpStatements());
        assertTrue(result.getScript().contains("' AND \"filetype\" = ' || quote_nullable(\"filetype\"::text)"));
        assertTrue(result.getScript().contains("TBPSH_BATCH_GAUSS_PASSWORD"));assertFalse(result.getScript().contains("TBPSD_"));
        assertTrue(result.getScript().contains("source '/appuser/batch-dbse/ap/config/custom_init_Params.Conf'"));
    }
    @Test void allModuleDatabaseKeysAreFixedAndLocalVariablesDoNotPolluteCustomerParameters() {
        for(ModuleType module:ModuleType.values()) {
            String statement=module.getEnglishName().startsWith("FILEG")?"UPDATE bpsfg_bak_clean_file SET remark=NULL WHERE bak_date='20261201';":"UPDATE wttfileregexp SET namerule='test' WHERE apsysid='01';";
            String sh=generate(module,statement).getScript();
            Set<String> keys=ShellParameterUtils.extractExternalVariables(Collections.singletonList(sh));
            String prefix=module==ModuleType.MOD_02_0D?"TBPSD_BATCH_GAUSS_":"TBPSH_BATCH_GAUSS_";
            Set<String> expected=module.getEnglishName().startsWith("FILEG")
                    ?Arrays.stream(new String[]{"host","_port","name","_user","_passwd"}).map(s->(module==ModuleType.MOD_02_1D?"gd_db":"go_db")+s).collect(Collectors.toSet())
                    :Arrays.stream(new String[]{"HOST","PORT","SID","USER","PASSWORD"}).map(s->prefix+s).collect(Collectors.toSet());
            assertEquals(expected,keys);
        }
    }
    @Test void keepsBusinessVariablePassingAndPasswordDecoding() {
        String sh=generate(ModuleType.MOD_02_0D,"UPDATE bpsftpconf SET ipaddr='new' WHERE srvcde=:'record_id' AND ftppasswd=:ftp_password;").getScript();
        assertTrue(sh.contains("-v record_id=${record_id}"));assertTrue(sh.contains("-v ftp_password=`echo ${ftp_password} | openssl enc -a -d`"));
        assertTrue(sh.contains("\"srvcde\" = :'record_id'"));
    }
    @Test void pureInsertsDoNotCreateBackupAndUploadedScriptWinsIgnoringCase() {
        SqlBackupService.Result inserted=generate(ModuleType.MOD_02_0D,"INSERT INTO wttfunction VALUES ('x');");
        assertNull(inserted.getScript());assertEquals("none",inserted.getReport().getSource());assertEquals(1,inserted.getReport().getSkippedInserts());
        SqlBackupService.Result manual=service.generate(ModuleType.MOD_02_0D,"T-BPS_V02.0D_B30","2612",
                Collections.singletonList(sql("x.sql","UPDATE bpsftpconf SET ipaddr='new';")),
                Collections.singletonList(PackRequest.CustomScript.builder().name("PRE_INSTALL.SH").content("echo original").build()));
        assertNull(manual.getScript());assertEquals("manual",manual.getReport().getSource());assertEquals("PRE_INSTALL.SH",manual.getReport().getScriptName());
        assertNull(inserted.getUninstallScript());assertNull(manual.getUninstallScript());
        assertEquals("ROLLBACK_MANUAL_BACKUP",manual.getReport().getIssues().get(0).getCode());
    }
    @Test void automaticRollbackUsesTheExactRestorePlanAndOnlyFixedDatabaseParameters() {
        for(ModuleType module:ModuleType.values()) {
            String statement=module.getEnglishName().startsWith("FILEG")?"DELETE FROM bpsfg_bak_clean_file WHERE bak_date='a';":"DELETE FROM wttfileregexp WHERE apsysid='a';";
            SqlBackupService.Result result=generate(module,statement);
            String sh=result.getUninstallScript();assertNotNull(sh);
            assertEquals("auto",result.getReport().getRollbackSource());assertEquals("uninstall.sh",result.getReport().getRollbackScriptName());
            assertTrue(sh.contains("restore_change0.sql"));assertTrue(sh.contains("Multiple complete backups"));assertTrue(sh.contains("BACKUP_PLAN"));
            assertEquals(ShellParameterUtils.extractExternalVariables(Collections.singletonList(result.getScript())),ShellParameterUtils.extractExternalVariables(Collections.singletonList(sh)));
            assertFalse(sh.contains("-v record_id"));
        }
        SqlBackupService.Result first=generate(ModuleType.MOD_02_0D,"DELETE FROM bpsftpconf WHERE srvcde='a';");
        SqlBackupService.Result changed=generate(ModuleType.MOD_02_0D,"DELETE FROM bpsftpconf WHERE srvcde='b';");
        assertNotEquals(first.getUninstallScript(),changed.getUninstallScript());
    }
    @Test void manualUninstallWinsWithoutDisablingAutomaticBackup() {
        SqlBackupService.Result result=service.generate(ModuleType.MOD_02_0D,"T-BPS_V02.0D_B30","2612",
                Collections.singletonList(sql("x.sql","DELETE FROM bpsftpconf WHERE srvcde='a';")),
                Collections.singletonList(PackRequest.CustomScript.builder().name("UNINSTALL.SH").content("echo custom").build()));
        assertNotNull(result.getScript());assertNull(result.getUninstallScript());assertEquals("manual",result.getReport().getRollbackSource());
        assertEquals("UNINSTALL.SH",result.getReport().getRollbackScriptName());
    }
    @Test void unsupportedOrAmbiguousOperationsHaveLocationsWithoutLeakingSqlValues() {
        SqlBackupService.Result result=generate(ModuleType.MOD_02_0D,
                "-- comment\nALTER TABLE demo ADD a int;\nUPDATE bpsftpconf SET srvcde='secret-value' WHERE srvcde='old';\nDELETE FROM bpsftpconf2 WHERE srvcde='x';\nDELETE FROM bpsftpconf WHERE srvcde IN (SELECT srvcde FROM bpsftpconf);\nUPDATE other.bpsftpconf SET ipaddr='x';");
        assertNull(result.getScript());assertEquals(5,result.getReport().getIssues().size());
        assertEquals(2,result.getReport().getIssues().get(0).getLine());
        assertFalse(result.getReport().toString().contains("secret-value"));
    }
    @Test void disallowsChangedFilterDependenciesAndForeignSchemaSettings() {
        SqlBackupService.Result dependency=generate(ModuleType.MOD_02_0D,
                "UPDATE bpsftpconf SET ipaddr='new' WHERE srvcde='a';",
                "DELETE FROM bpsftpconf WHERE ipaddr='new';");
        assertNull(dependency.getScript());assertTrue(dependency.getReport().getIssues().stream().allMatch(i->i.getCode().equals("BACKUP_DEPENDENT_SQL")));
        SqlBackupService.Result wrong=generate(ModuleType.MOD_02_0D,"SET search_path=other; DELETE FROM bpsftpconf WHERE srvcde='a';");
        assertNull(wrong.getScript());assertEquals(2,wrong.getReport().getIssues().size());
        assertEquals(1,generate(ModuleType.MOD_02_0D,"SET search_path=tbpscn; DELETE FROM bpsftpconf WHERE srvcde='a';").getReport().getBackedUpStatements());
    }
    @Test void overlappingDeletesAreDeduplicatedAndDeletedRowsDoNotAlsoGetRestoreUpdates() {
        String sh=generate(ModuleType.MOD_02_0D,
                "UPDATE bpsftpconf SET ipaddr='new' WHERE srvcde IN ('a','b'); DELETE FROM bpsftpconf WHERE srvcde='a';",
                "DELETE FROM bpsftpconf WHERE srvcde IN ('a','c');").getScript();
        assertEquals(3,sh.split("SELECT ",-1).length-1);
        assertTrue(sh.contains("AND NOT COALESCE(((\"srvcde\" = 'a') OR (\"srvcde\" IN ('a', 'c'))), FALSE)"));
        assertTrue(sh.contains("AND NOT COALESCE(((\"srvcde\" = 'a')), FALSE)"));
    }
    @Test void lexerHandlesCommentsSemicolonsEscapedQuotesAndRejectsClientCommands() {
        SqlBackupService.Result result=generate(ModuleType.MOD_02_0D,
                "/* nested /* DELETE */ comment */ UPDATE \"bpsftpconf\" SET remark='new; value' WHERE srvcde='a;it''s--b';");
        assertEquals(1,result.getReport().getBackedUpStatements());assertTrue(result.getScript().contains("'a;it''s--b'"));
        assertNull(generate(ModuleType.MOD_02_0D,"\\i dangerous.sql\nDELETE FROM bpsftpconf WHERE srvcde='a';").getScript());
        assertNull(generate(ModuleType.MOD_02_0D,"DO $$ BEGIN DELETE FROM bpsftpconf; END $$;").getScript());
    }
    @Test void conditionalFormsAreReadOnlyAndUnfilteredStatementsWarn() {
        SqlBackupService.Result forms=generate(ModuleType.MOD_02_0D,"DELETE FROM bpsftpconf t WHERE (t.srvcde NOT IN ('a','b') OR t.port BETWEEN 10 AND 20) AND t.remark IS NOT NULL AND t.ipaddr LIKE '10.%';");
        assertEquals(1,forms.getReport().getBackedUpStatements());assertTrue(forms.getReport().getIssues().isEmpty());
        assertTrue(generate(ModuleType.MOD_02_0D,"DELETE FROM bpsftpconf;").getReport().getIssues().stream().anyMatch(i->i.getCode().equals("BACKUP_ALL_ROWS")));
        assertNull(generate(ModuleType.MOD_02_0D,"DELETE FROM bpsftpconf WHERE srvcde=unknown_function();").getScript());
        assertNull(generate(ModuleType.MOD_02_0D,"INSERT INTO bpsftpconf VALUES ('x') ON CONFLICT DO UPDATE SET port=1;").getScript());
    }
    @Test void heredocDelimiterCannotBeClosedByAnUploadedLiteral() {
        String sh=generate(ModuleType.MOD_02_0D,"DELETE FROM bpsftpconf WHERE srvcde='a\nAUTOPACK_BACKUP_QUERY_1\n$(touch should_not_run)';").getScript();
        assertTrue(sh.contains("<<'AUTOPACK_BACKUP_QUERY_1_'"));
    }
    @Test void totalStatementBudgetDoesNotLeaveAPartialAutomaticBackup() {
        StringBuilder first=new StringBuilder(),second=new StringBuilder();
        for(int i=0;i<501;i++) (i<250?first:second).append("DELETE FROM bpsftpconf WHERE srvcde='").append(i).append("';\n");
        SqlBackupService.Result result=generate(ModuleType.MOD_02_0D,first.toString(),second.toString());
        assertNull(result.getScript());assertEquals(0,result.getReport().getBackedUpStatements());
        assertTrue(result.getReport().getIssues().stream().anyMatch(i->i.getCode().equals("BACKUP_TOTAL_LIMIT")));
    }
    @Test void anonymousBlocksAndControlEndsAreReportedInsteadOfSilentlySkipped() {
        SqlBackupService.Result result=generate(ModuleType.MOD_02_0D,
                "BEGIN WORK;\nCOMMIT;\nSTART TRANSACTION ISOLATION LEVEL READ COMMITTED;\nEND;\n"
                +"BEGIN UPDATE wttfunction SET entry='x' WHERE funcid='a';\nEND IF;\nEND;\n/\nDELETE FROM wttfunction WHERE funcid='b';");
        List<SqlBackupReport.Issue> manual=result.getReport().getIssues().stream().filter(i->i.getCode().equals("BACKUP_MANUAL_REQUIRED")).collect(Collectors.toList());
        assertEquals(Arrays.asList(5,6),manual.stream().map(SqlBackupReport.Issue::getLine).collect(Collectors.toList()));
        assertTrue(manual.get(0).getMessage().contains("过程块"));
        // The DELETE after the "/" terminator is still analysed and backed up.
        assertEquals(1,result.getReport().getBackedUpStatements());
        assertTrue(result.getScript().contains("INSERT INTO \"tbpscn\".\"wttfunction\""));
    }
    @Test void lexicalProblemsReportTheLineWhereTheyStart() {
        SqlBackupService.Result result=generate(ModuleType.MOD_02_0D,"DELETE FROM bpsftpconf WHERE srvcde='a';\n\nUPDATE bpsftpconf SET remark='never closed;\nDELETE FROM bpsftpconf WHERE srvcde=1;");
        SqlBackupReport.Issue issue=result.getReport().getIssues().stream().filter(i->i.getCode().equals("BACKUP_LEXICAL")).findFirst().get();
        assertEquals(3,issue.getLine());
        assertEquals(4,generate(ModuleType.MOD_02_0D,"SELECT 1;\n/* a\n*/\nDELETE FROM bpsftpconf WHERE srvcde=$$x$$;").getReport().getIssues().get(0).getLine());
    }
    @Test void statementLimitDropsTheFilesInsertCountToo() {
        StringBuilder large=new StringBuilder();
        for(int i=0;i<10;i++) large.append("INSERT INTO wttfunction VALUES ('").append(i).append("');\n");
        for(int i=0;i<495;i++) large.append("SELECT ").append(i).append(";\n");
        SqlBackupService.Result result=generate(ModuleType.MOD_02_0D,large.toString(),"INSERT INTO wttfunction VALUES ('kept');");
        assertTrue(result.getReport().getIssues().stream().anyMatch(i->i.getCode().equals("BACKUP_STATEMENT_LIMIT")));
        assertEquals(1,result.getReport().getSkippedInserts());
    }
    @Test void harmlessSessionSettingsKeepTheSchemaContext() {
        SqlBackupService.Result result=generate(ModuleType.MOD_02_0D,
                "SET client_encoding TO 'UTF8';\nSET SESSION statement_timeout = 0;\nSET LOCAL lock_timeout = '5s';\nSET DateStyle = ISO, MDY;\nSET client_min_messages TO warning;\nDELETE FROM bpsftpconf WHERE srvcde='a';");
        assertEquals(1,result.getReport().getBackedUpStatements());assertTrue(result.getReport().getIssues().isEmpty(),result.getReport().getIssues().toString());
        for(String setting:Arrays.asList("SET role = admin;","SET SESSION AUTHORIZATION other;","SET statement_timeout;","SET timezone TO :tz;")) {
            SqlBackupService.Result blocked=generate(ModuleType.MOD_02_0D,setting+"\nDELETE FROM bpsftpconf WHERE srvcde='a';");
            assertNull(blocked.getScript(),setting);
        }
    }
    @Test void backupDirectoryVersionIsShellQuotedButKeepsTheUninstallNamePattern() {
        String sh=generate(ModuleType.MOD_02_0D,"DELETE FROM wttfunction WHERE funcid='gone';").getScript();
        assertTrue(sh.contains("mktemp -d \"${BACKUP_PARENT}/\"'T-BPS_V02.0D_B30.1'\"_$(date +%Y%m%d_%H%M%S)_XXXXXX\""),sh);
        assertTrue(sh.contains("if [ -n \"${BACKUP_DIR}\" ]; then echo FAILED > \"${BACKUP_DIR}/FAILED\"; fi"));
    }
    @Test void backupChecksBusinessVariablesBeforeCreatingTheBackupDirectory() {
        String sh=generate(ModuleType.MOD_02_0D,"UPDATE bpsftpconf SET ipaddr='new' WHERE srvcde=:'record_id' AND ftppasswd=:ftp_password;").getScript();
        int check=sh.indexOf(": \"${record_id:?Missing parameter record_id}\"");
        assertTrue(check>0);assertTrue(sh.contains(": \"${ftp_password:?Missing parameter ftp_password}\""));
        assertTrue(check<sh.indexOf("mkdir -p"));
        assertFalse(generate(ModuleType.MOD_02_0D,"DELETE FROM wttfunction WHERE funcid='gone';").getScript().contains("Missing parameter"));
    }
}
