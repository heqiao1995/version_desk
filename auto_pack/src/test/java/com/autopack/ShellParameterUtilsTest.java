package com.autopack;

import com.autopack.util.ShellParameterUtils;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ShellParameterUtilsTest {
    @Test
    void extractsLiveBracedReferencesAndDeduplicatesInFirstUseOrder() {
        String script = "#!/bin/bash\n# ${comment}\nlocal_value=ready\necho ${local_value} ${ftp_host}\n"
                + "echo \"${ftp_password}\" '${single_quoted}' \\${escaped}\n"
                + "echo ${ftp_host} ${ftp_port} # ${inline_comment}\n";
        assertEquals(Arrays.asList("ftp_host", "ftp_password", "ftp_port"),
                new ArrayList<>(ShellParameterUtils.extractExternalVariables(Collections.singletonList(script))));
    }

    @Test
    void assignmentsArePerScriptAndDefaultReferencesRemainCustomerInputs() {
        String first = "export TEMP_DIR=/tmp; echo ${TEMP_DIR}\nVALUE=${VALUE:-default}; echo ${VALUE}\n"
                + "for item in ${items}; do echo ${item}; done\nread -r entered; echo ${entered}\n";
        String second = "echo ${TEMP_DIR} ${VALUE} ${remote_user}";
        assertEquals(Arrays.asList("VALUE", "items", "TEMP_DIR", "remote_user"),
                new ArrayList<>(ShellParameterUtils.extractExternalVariables(Arrays.asList(first, second))));
    }

    @Test
    void assignmentsAfterKeywordsAndListOperatorsAndReadTargetsAreLocal() {
        String script = "if [ -n \"${MODE}\" ]; then TARGET=/a; else TARGET=/b; fi\necho ${TARGET}\n"
                + "for f in a b; do COUNT=1; done; echo ${COUNT}\n"
                + "[ -d /x ] && OK=yes; echo ${OK}\n"
                + "[ -d /y ] || MISSING=yes; echo ${MISSING}\n"
                + "while read first second; do echo ${first} ${second}; done < list.txt\n"
                + "cat list.txt | while read line; do echo ${line}; done\n"
                + "read -r answer; echo ${answer}\n"
                + "echo ${external_one} ${external_two}\n";
        assertEquals(Arrays.asList("MODE", "external_one", "external_two"),
                new ArrayList<>(ShellParameterUtils.extractExternalVariables(Collections.singletonList(script))));
        // A reference before the assignment in the same statement is still customer input.
        assertEquals(Collections.singletonList("BASE"),
                new ArrayList<>(ShellParameterUtils.extractExternalVariables(Collections.singletonList("[ -z \"${BASE}\" ] && BASE=/opt; echo ${BASE}"))));
    }

    @Test
    void recognizesPasswordNamesCaseInsensitivelyWithoutChangingSqlDecodingRules() {
        for (String key : Arrays.asList("ftp_passwd", "db_PASS", "PASSWORD_VALUE", "ftppasswd", "db_pwd")) {
            assertTrue(ShellParameterUtils.isPassword(key));
        }
        for (String key : Arrays.asList("ftp_host", "record_id", "ftp_port")) assertFalse(ShellParameterUtils.isPassword(key));
    }
    @Test void onlyCommandsThatActuallyRunCountAsMkdir() {
        for (String script : Arrays.asList("mkdir -p ${dir}\n", "set -e; mkdir /a", "[ -d /a ] || mkdir /a", "cd /x && /bin/mkdir -p b",
                "if [ ! -d /a ]; then mkdir /a; fi", "for d in a b; do mkdir \"$d\"; done", "sudo mkdir /a", "X=$(mkdir -p /a)"))
            assertTrue(ShellParameterUtils.runsCommand(script, "mkdir"), script);
        for (String script : Arrays.asList("echo \"please mkdir -p /a\"", "echo 'mkdir /a'", "# mkdir /a\nsh deploy.sh", "echo mkdir",
                "sh deploy.sh # then mkdir", "sh mkdir_logs.sh", "cp a b"))
            assertFalse(ShellParameterUtils.runsCommand(script, "mkdir"), script);
    }
}
