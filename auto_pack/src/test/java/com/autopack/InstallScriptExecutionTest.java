package com.autopack;

import com.autopack.dto.PackRequest;
import com.autopack.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Executes the delivered script with a gsql recorder; never connects to a database. */
class InstallScriptExecutionTest {
    @TempDir Path temp;

    @Test
    void usesRelativeSqlPathsAndEchoDecodingWithoutDoubleQuotes() throws Exception {
        String bash = findBash();
        assumeTrue(bash != null, "Bash is needed for the shell integration test");
        Path packageRoot = temp.resolve("release with spaces");
        Path sqlDir = packageRoot.resolve("sqls");
        Files.createDirectories(sqlDir.resolve("03_sql_dml"));
        String name = "update user's $(echo unsafe).sql";
        PackRequest request = PackRequest.builder().version("T-BPS_V02.1D_B30.1").batchNo("B1").moduleType("02.1D")
                .sqlFiles(Collections.singletonList(PackRequest.SqlFile.builder().name(name)
                        .content("UPDATE t SET host=:ftp_host, password=:'ftp_password', x=:value;").build())).build();
        Map<String, byte[]> outer = ZipTestUtils.entries(new PackService(new SqlTypeClassifier(), new InstallScriptGenerator())
                .executePack(request));
        Map<String, byte[]> zip = ZipTestUtils.entries(outer.get("exe/script/version_sql_B1.zip"));
        for (Map.Entry<String, byte[]> entry : zip.entrySet()) {
            Path path = packageRoot.resolve(entry.getKey());
            Files.createDirectories(path.getParent());
            Files.write(path, entry.getValue());
        }
        String script = new String(Files.readAllBytes(sqlDir.resolve("install.sh")), StandardCharsets.UTF_8);
        assertFalse(script.contains("AUTOPACK_SQL_ROOT"));
        assertFalse(script.contains("printf"));
        assertFalse(script.contains("\""));
        assertTrue(script.contains("`echo ${gd_db_passwd} | openssl enc -a -d`"));
        assertTrue(script.contains("-v ftp_host=${ftp_host}"));
        assertTrue(script.contains("-v value=${value}"));
        assertTrue(script.contains("-v ftp_password=`echo ${ftp_password} | openssl enc -a -d`"));
        Path capture = temp.resolve("captured args");
        Path wrapper = temp.resolve("run.sh");
        Files.write(wrapper, ("#!/bin/bash\n"
                + "gsql() { printf '%s\\0' \"$@\" > \"$AUTOPACK_TEST_CAPTURE\"; }\n"
                + "export -f gsql\n"
                + "bash \"$1\"\n").getBytes(StandardCharsets.UTF_8));
        ProcessBuilder builder = new ProcessBuilder(bash, bashPath(wrapper), bashPath(sqlDir.resolve("install.sh")));
        builder.directory(packageRoot.toFile());
        builder.environment().put("AUTOPACK_TEST_CAPTURE", bashPath(capture));
        builder.environment().put("gd_dbhost", "db-host");
        builder.environment().put("gd_db_port", "5432");
        builder.environment().put("gd_dbname", "demo_db");
        builder.environment().put("gd_db_user", "demo_user");
        builder.environment().put("gd_db_passwd", Base64.getEncoder().encodeToString("demo_password".getBytes(StandardCharsets.UTF_8)));
        builder.environment().put("ftp_host", "ftp.example.test");
        builder.environment().put("ftp_password", Base64.getEncoder().encodeToString("ftp_password".getBytes(StandardCharsets.UTF_8)));
        builder.environment().put("value", "demo_value");
        Path output = temp.resolve("shell-output.txt");
        builder.redirectErrorStream(true).redirectOutput(output.toFile());
        Process process = builder.start();
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("Generated script timed out");
        }
        assertEquals(0, process.exitValue(), new String(Files.readAllBytes(output), StandardCharsets.UTF_8));
        List<String> args = Arrays.asList(new String(Files.readAllBytes(capture), StandardCharsets.UTF_8).split("\u0000"));
        assertEquals("db-host", args.get(args.indexOf("-h") + 1));
        assertEquals("demo_user", args.get(args.indexOf("-U") + 1));
        assertEquals("demo_password", args.get(args.indexOf("-W") + 1));
        assertTrue(args.contains("ftp_host=ftp.example.test"));
        assertTrue(args.contains("ftp_password=ftp_password"));
        assertTrue(args.contains("value=demo_value"));
        String sqlPath = args.get(args.indexOf("-f") + 1);
        assertEquals("sqls/03_sql_dml/" + name, sqlPath);
        assertTrue(Files.isRegularFile(packageRoot.resolve(sqlPath)));
        assertFalse(Files.exists(temp.resolve("unsafe")));
    }

    private static String findBash() {
        String configured = System.getenv("AUTOPACK_TEST_BASH");
        if (configured != null && Files.isRegularFile(Paths.get(configured))) { return configured; }
        for (String path : Arrays.asList("/bin/bash", "C:/Program Files/Git/bin/bash.exe")) {
            if (Files.isRegularFile(Paths.get(path))) { return path; }
        }
        return null;
    }

    private static String bashPath(Path path) {
        String value = path.toAbsolutePath().toString().replace('\\', '/');
        return value.matches("^[A-Za-z]:/.*") ? "/" + Character.toLowerCase(value.charAt(0)) + value.substring(2) : value;
    }
}
