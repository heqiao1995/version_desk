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

/** Executes the delivered backup and rollback pair with a recording gsql, never a database. */
class SqlUninstallExecutionTest {
    @TempDir Path temp;
    private final String version="T-BPS_V02.1D_B30";
    private Path parent,backupScript,uninstallScript,runner,calls;
    private String bash;
    private void setup() throws Exception {
        bash=Files.isRegularFile(Paths.get("C:/Program Files/Git/bin/bash.exe"))?"C:/Program Files/Git/bin/bash.exe":"/bin/bash";
        assumeTrue(Files.isRegularFile(Paths.get(bash)),"Bash required");
        parent=Files.createDirectories(temp.resolve("backup with spaces"));calls=temp.resolve("calls.txt");
        List<PackRequest.SqlFile> files=new ArrayList<>();
        for(String name:Arrays.asList("first.sql","a user's $(touch INJECTED).sql","last.sql"))
            files.add(PackRequest.SqlFile.builder().name(name).content("UPDATE bpsfg_bak_clean_file SET remark='new' WHERE bak_date='a';").build());
        SqlBackupService.Result result=new SqlBackupService(new BackupSchemaCatalog(new ObjectMapper()),new InstallScriptGenerator())
                .generate(ModuleType.MOD_02_1D,version,"2612",files,Collections.emptyList());
        backupScript=write("pre_install.sh",result.getScript().replace("/appuser/install_backup/2612_backup",path(parent)));
        uninstallScript=write("uninstall.sh",result.getUninstallScript().replace("/appuser/install_backup/2612_backup",path(parent)));
        runner=write("runner.sh","#!/bin/bash\ngsql() {\n"
                +" if [ \"$TEST_MODE\" = backup ]; then cat >/dev/null; echo 'UPDATE demo SET a=NULL;'; return 0; fi\n"
                +" local item file=\n while [ \"$#\" -gt 0 ]; do item=$1; shift; if [ \"$item\" = -f ]; then file=$1; fi; done\n"
                +" echo \"$file\" >> \"$TEST_CALLS\"\n"
                +" if [ \"$TEST_FAIL\" = 1 ]; then return 7; fi\n}\nexport -f gsql\nbash \"$@\"\n");
    }
    private Path write(String name,String text) throws Exception {Path file=temp.resolve(name);Files.write(file,text.getBytes(StandardCharsets.UTF_8));return file;}
    private String execute(boolean backup,boolean failure,int expected,String... args) throws Exception {
        List<String> command=new ArrayList<>(Arrays.asList(bash,path(runner),path(backup?backupScript:uninstallScript)));command.addAll(Arrays.asList(args));
        ProcessBuilder builder=new ProcessBuilder(command).directory(temp.toFile());
        Map<String,String> env=builder.environment();env.put("gd_dbhost","db.test");env.put("gd_db_port","5432");env.put("gd_dbname","filegd");env.put("gd_db_user","plain_user");
        env.put("gd_db_passwd",Base64.getEncoder().encodeToString("decoded_pass".getBytes(StandardCharsets.UTF_8)));
        env.put("TEST_MODE",backup?"backup":"restore");env.put("TEST_FAIL",failure?"1":"0");env.put("TEST_CALLS",path(calls));
        Path output=temp.resolve("output.txt");builder.redirectErrorStream(true).redirectOutput(output.toFile());Process process=builder.start();
        if(!process.waitFor(30,TimeUnit.SECONDS)){process.destroyForcibly();fail("Script timeout");}
        String text=new String(Files.readAllBytes(output),StandardCharsets.UTF_8);assertEquals(expected,process.exitValue(),text);return text;
    }
    private Path backup() throws Exception {
        execute(true,false,0);
        try(java.util.stream.Stream<Path> paths=Files.list(parent)) {return paths.max(Comparator.comparing(p->p.getFileName().toString())).get();}
    }
    private List<String> recorded() throws Exception {return Files.exists(calls)?Files.readAllLines(calls,StandardCharsets.UTF_8):Collections.emptyList();}
    private Path duplicate(Path source,String name) throws Exception {
        Path target=Files.createDirectory(parent.resolve(name));
        try(java.util.stream.Stream<Path> files=Files.list(source)){for(Path file:files.collect(Collectors.toList()))Files.copy(file,target.resolve(file.getFileName()));}
        return target;
    }
    @Test void uniqueCompleteBackupRestoresOnlyListedFilesAndNeverEvaluatesFilenames() throws Exception {
        setup();Path directory=backup();Files.write(directory.resolve("unexpected.sql"),"SELECT 1;".getBytes(StandardCharsets.UTF_8));
        Path failed=duplicate(directory,version+"_failed");Files.createFile(failed.resolve("FAILED"));
        duplicate(directory,"T-BPS_V02.1D_B31_other");
        assertTrue(execute(false,false,0).contains("Restore complete"));assertEquals(3,recorded().size());
        assertTrue(recorded().get(1).endsWith("restore_a user's $(touch INJECTED).sql"));assertFalse(Files.exists(temp.resolve("INJECTED")));
        assertTrue(recorded().stream().noneMatch(s->s.endsWith("unexpected.sql")));
    }
    @Test void multipleCompleteBackupsRequireExplicitDirectoryAndNeverPickLatest() throws Exception {
        setup();Path first=backup();Path second=duplicate(first,version+"_second");
        assertTrue(execute(false,false,1).contains("Multiple complete backups"));assertTrue(recorded().isEmpty());
        execute(false,false,0,path(second));assertEquals(3,recorded().size());assertTrue(recorded().stream().allMatch(s->s.startsWith(path(second))));
    }
    @Test void noCompleteBackupFailsWithoutCallingDatabase() throws Exception {
        setup();assertTrue(execute(false,false,1).contains("No complete backup"));assertTrue(recorded().isEmpty());
    }
    @Test void explicitWrongVersionOrBatchAndFailedBackupAreRejected() throws Exception {
        setup();Path first=backup();Path wrong=duplicate(first,"T-BPS_V02.1D_B31_other");
        assertTrue(execute(false,false,1,path(wrong)).contains("another version"));
        Path outside=Files.createDirectory(temp.resolve("other batch")).resolve(first.getFileName());Files.createDirectory(outside);
        assertTrue(execute(false,false,1,path(outside)).contains("another batch"));
        Files.createFile(first.resolve("FAILED"));assertTrue(execute(false,false,1,path(first)).contains("incomplete or failed"));assertTrue(recorded().isEmpty());
    }
    @Test void validatesAllFilesAndMatchingPlanBeforeAnyRestore() throws Exception {
        setup();Path first=backup();Path missing=first.resolve("restore_last.sql");byte[] content=Files.readAllBytes(missing);Files.delete(missing);
        assertTrue(execute(false,false,1).contains("Missing or unreadable restore file"));assertTrue(recorded().isEmpty());Files.write(missing,content);
        Files.write(first.resolve("BACKUP_PLAN"),"wrong-plan".getBytes(StandardCharsets.UTF_8));
        assertTrue(execute(false,false,1).contains("does not match"));assertTrue(recorded().isEmpty());
        Files.delete(first.resolve("BACKUP_PLAN"));assertTrue(execute(false,false,1).contains("marker missing"));assertTrue(recorded().isEmpty());
    }
    @Test void databaseFailureStopsBeforeLaterFilesAndLeavesBackupIntact() throws Exception {
        setup();Path first=backup();assertTrue(execute(false,true,7).contains("RESTORE_FAILED"));
        assertEquals(1,recorded().size());assertTrue(Files.exists(first.resolve("COMPLETE")));assertFalse(Files.exists(first.resolve("FAILED")));
    }
    private static String path(Path path){String value=path.toAbsolutePath().toString().replace('\\','/');return value.matches("^[A-Za-z]:/.*")?"/"+Character.toLowerCase(value.charAt(0))+value.substring(2):value;}
}
