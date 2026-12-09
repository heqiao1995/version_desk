package com.autopack;

import com.autopack.dto.PackRequest;
import com.autopack.enums.ModuleType;
import com.autopack.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Exercises delivered Bash with a gsql recorder; no database or /appuser directory is touched. */
class SqlBackupExecutionTest {
    @TempDir Path temp;
    private Path run(boolean failure) throws Exception {
        String bash=Files.isRegularFile(Paths.get("C:/Program Files/Git/bin/bash.exe"))?"C:/Program Files/Git/bin/bash.exe":"/bin/bash";
        assumeTrue(Files.isRegularFile(Paths.get(bash)),"Bash required");
        String sql="UPDATE bpsfg_bak_clean_file SET remark='new' WHERE bak_date='a\nAUTOPACK_BACKUP_QUERY_1\n$(touch SHOULD_NOT_EXIST)';";
        SqlBackupService service=new SqlBackupService(new BackupSchemaCatalog(new ObjectMapper()),new InstallScriptGenerator());
        String script=service.generate(ModuleType.MOD_02_1D,"T-BPS_V02.1D_B30","2612",
                Collections.singletonList(PackRequest.SqlFile.builder().name("a user's $(touch FILENAME_INJECTION).sql").content(sql).build()),Collections.emptyList()).getScript();
        // Redirect the production backup directory only in this test copy.
        Path root=temp.resolve("backup with spaces");Files.createDirectories(root);
        script=script.replace("/appuser/install_backup/2612_backup",path(root));
        Path source=temp.resolve("pre_install.sh");Files.write(source,script.getBytes(StandardCharsets.UTF_8));
        Path runner=temp.resolve("run.sh");
        Files.write(runner,("#!/bin/bash\ngsql() {\n"
                +" echo \"$*\" > \"$TEST_ARGS\"\n cat > \"$TEST_QUERY\"\n"
                +" if [ \"$TEST_FAIL\" = 1 ]; then return 3; fi\n"
                +" echo \"UPDATE test SET a=NULL;\"\n}\nexport -f gsql\nbash \"$1\"\n").getBytes(StandardCharsets.UTF_8));
        ProcessBuilder builder=new ProcessBuilder(bash,path(runner),path(source));builder.directory(temp.toFile());
        builder.environment().put("gd_dbhost","db.test");builder.environment().put("gd_db_port","5432");builder.environment().put("gd_dbname","filegd");
        builder.environment().put("gd_db_user","plain_user");builder.environment().put("gd_db_passwd",Base64.getEncoder().encodeToString("decoded_pass".getBytes(StandardCharsets.UTF_8)));
        builder.environment().put("TEST_ARGS",path(temp.resolve("args.txt")));builder.environment().put("TEST_QUERY",path(temp.resolve("query.txt")));
        builder.environment().put("TEST_FAIL",failure?"1":"0");
        Path output=temp.resolve("output.txt");builder.redirectErrorStream(true).redirectOutput(output.toFile());
        Process process=builder.start();if(!process.waitFor(30,TimeUnit.SECONDS)){process.destroyForcibly();fail("Backup script timeout");}
        String log=new String(Files.readAllBytes(output),StandardCharsets.UTF_8);
        assertEquals(failure?3:0,process.exitValue(),log);
        assertFalse(Files.exists(temp.resolve("SHOULD_NOT_EXIST")));assertFalse(Files.exists(temp.resolve("FILENAME_INJECTION")));
        String args=new String(Files.readAllBytes(temp.resolve("args.txt")),StandardCharsets.UTF_8);
        assertTrue(args.contains("-U plain_user"));assertTrue(args.contains("-W decoded_pass"));assertTrue(args.contains("ON_ERROR_STOP=1"));
        String query=new String(Files.readAllBytes(temp.resolve("query.txt")),StandardCharsets.UTF_8);
        assertTrue(query.contains("$(touch SHOULD_NOT_EXIST)"));assertTrue(query.contains("READ ONLY"));
        try(java.util.stream.Stream<Path> children=Files.list(root)) {return children.findFirst().get();}
    }
    @Test void successAtomicallyFinishesRestoreFileAndDoesNotExecuteUploadedText() throws Exception {
        Path directory=run(false);assertTrue(Files.exists(directory.resolve("COMPLETE")));assertFalse(Files.exists(directory.resolve("FAILED")));
        List<Path> files;try(java.util.stream.Stream<Path> children=Files.list(directory)){files=children.filter(p->p.toString().endsWith(".sql")).collect(Collectors.toList());}
        assertEquals(1,files.size());String content=new String(Files.readAllBytes(files.get(0)),StandardCharsets.UTF_8);
        assertEquals("BEGIN;\nUPDATE test SET a=NULL;\nCOMMIT;\n",content);
    }
    @Test void gsqlFailureStopsScriptAndLeavesAnExplicitFailureMarker() throws Exception {
        Path directory=run(true);assertTrue(Files.exists(directory.resolve("FAILED")));assertFalse(Files.exists(directory.resolve("COMPLETE")));
        try(java.util.stream.Stream<Path> children=Files.list(directory)){assertFalse(children.anyMatch(p->p.toString().endsWith(".sql")));}
    }
    @Test void missingBusinessVariableFailsBeforeCreatingAnyBackupDirectory() throws Exception {
        String bash=Files.isRegularFile(Paths.get("C:/Program Files/Git/bin/bash.exe"))?"C:/Program Files/Git/bin/bash.exe":"/bin/bash";
        assumeTrue(Files.isRegularFile(Paths.get(bash)),"Bash required");
        SqlBackupService service=new SqlBackupService(new BackupSchemaCatalog(new ObjectMapper()),new InstallScriptGenerator());
        String script=service.generate(ModuleType.MOD_02_1D,"T-BPS_V02.1D_B30","2612",
                Collections.singletonList(PackRequest.SqlFile.builder().name("a.sql").content("UPDATE bpsfg_bak_clean_file SET remark='new' WHERE bak_date=:'record_id';").build()),Collections.emptyList()).getScript();
        Path root=temp.resolve("backup");script=script.replace("/appuser/install_backup/2612_backup",path(root));
        Path source=temp.resolve("pre_install.sh");Files.write(source,script.getBytes(StandardCharsets.UTF_8));
        Path runner=temp.resolve("run.sh");
        Files.write(runner,"#!/bin/bash\ngsql() { echo called > \"$TEST_ARGS\"; }\nexport -f gsql\nbash \"$1\"\n".getBytes(StandardCharsets.UTF_8));
        ProcessBuilder builder=new ProcessBuilder(bash,path(runner),path(source));builder.directory(temp.toFile());
        builder.environment().put("gd_dbhost","db.test");builder.environment().put("gd_db_port","5432");builder.environment().put("gd_dbname","filegd");
        builder.environment().put("gd_db_user","plain_user");builder.environment().put("gd_db_passwd",Base64.getEncoder().encodeToString("decoded_pass".getBytes(StandardCharsets.UTF_8)));
        builder.environment().put("record_id","");builder.environment().put("TEST_ARGS",path(temp.resolve("args.txt")));
        Path output=temp.resolve("output.txt");builder.redirectErrorStream(true).redirectOutput(output.toFile());
        Process process=builder.start();if(!process.waitFor(30,TimeUnit.SECONDS)){process.destroyForcibly();fail("Backup script timeout");}
        String log=new String(Files.readAllBytes(output),StandardCharsets.UTF_8);
        assertNotEquals(0,process.exitValue(),log);assertTrue(log.contains("Missing parameter record_id"),log);
        assertFalse(Files.exists(root));assertFalse(Files.exists(temp.resolve("args.txt")));
    }
    private static String path(Path path){String value=path.toAbsolutePath().toString().replace('\\','/');return value.matches("^[A-Za-z]:/.*")?"/"+Character.toLowerCase(value.charAt(0))+value.substring(2):value;}
}
