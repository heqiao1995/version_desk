package com.autopack.dto;

import lombok.Data;
import lombok.Value;
import java.util.*;

/** Contains locations and diagnostics, never uploaded SQL literals or database values. */
@Data
public class SqlBackupReport {
    private String source = "none";
    private String scriptName;
    private String rollbackSource = "none";
    private String rollbackScriptName;
    private String schema;
    private String schemaSha256;
    private int backedUpStatements;
    private int skippedInserts;
    private final List<String> restoreFiles = new ArrayList<>();
    private final List<Issue> issues = new ArrayList<>();
    public void warn(String code, String file, int line, String message) {
        issues.add(new Issue(code, file, line, message));
    }
    @Value public static class Issue { String code; String file; int line; String message; }
}
