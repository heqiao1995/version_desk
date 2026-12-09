package com.autopack.util;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** SQL variables outside comments, literals, identifiers and dollar-quoted bodies. */
public final class SqlVariableUtils {
    private static final Pattern VARIABLE = Pattern.compile(":(?:'([A-Za-z_][A-Za-z0-9_]*)'|([A-Za-z_][A-Za-z0-9_]*))");
    private static final String[] SENSITIVE_SUFFIXES = { "_PASSWORD", "_PASSWD", "_FTPPASSWD" };

    private SqlVariableUtils() { }

    public static Set<String> extractVariables(String sqlContent) {
        Set<String> variables = new LinkedHashSet<>();
        if (sqlContent == null || sqlContent.isEmpty()) { return variables; }
        String masked = SqlTextUtils.maskQuotedAndComments(sqlContent);
        Matcher matcher = VARIABLE.matcher(sqlContent);
        while (matcher.find()) {
            int start = matcher.start();
            if (masked.charAt(start) != ':' || (start > 0 && sqlContent.charAt(start - 1) == ':')) {
                continue;
            }
            variables.add(matcher.group(1) == null ? matcher.group(2) : matcher.group(1));
        }
        return variables;
    }

    public static boolean isDbVariable(String variable, String dbPrefix, String moduleName) {
        if (variable == null) { return false; }
        // Preserve the legacy exception: gd_db_user is also passed with -v.
        if ("02.1D".equals(moduleName) && "gd_db_user".equalsIgnoreCase(variable)) { return false; }
        String name = variable.toUpperCase(Locale.ROOT);
        if ("02.1D".equals(moduleName) || "02.1H".equals(moduleName)) {
            String prefix = "02.1D".equals(moduleName) ? "GD_DB" : "GO_DB";
            return Arrays.asList(prefix + "HOST", prefix + "_PORT", prefix + "NAME",
                    prefix + "_USER", prefix + "_PASSWD").contains(name);
        }
        if (dbPrefix == null || dbPrefix.isEmpty()) { return false; }
        String prefix = dbPrefix.toUpperCase(Locale.ROOT).replaceAll("_+$", "") + "_";
        return Arrays.asList("HOST", "PORT", "SID", "USER", "PASSWORD").stream()
                .anyMatch(suffix -> name.equals(prefix + suffix));
    }

    public static boolean isSensitiveVariable(String variable) {
        if (variable == null) { return false; }
        String name = variable.toUpperCase(Locale.ROOT);
        return Arrays.stream(SENSITIVE_SUFFIXES).anyMatch(name::endsWith);
    }
}
