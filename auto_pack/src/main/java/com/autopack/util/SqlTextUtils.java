package com.autopack.util;

import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Masks SQL comments and quoted regions without changing character offsets or lines. */
public final class SqlTextUtils {
    private static final Pattern DOLLAR_TAG = Pattern.compile("\\$(?:[A-Za-z_][A-Za-z0-9_]*)?\\$");

    private SqlTextUtils() { }

    public static String maskQuotedAndComments(String sql) {
        char[] masked = sql.toCharArray();
        int i = 0;
        while (i < sql.length()) {
            int start = i;
            if (sql.startsWith("--", i)) {
                int end = sql.indexOf('\n', i + 2);
                i = end < 0 ? sql.length() : end;
            } else if (sql.startsWith("/*", i)) {
                int depth = 1;
                i += 2;
                while (i < sql.length() && depth > 0) {
                    if (sql.startsWith("/*", i)) { depth++; i += 2; }
                    else if (sql.startsWith("*/", i)) { depth--; i += 2; }
                    else { i++; }
                }
            } else if (sql.charAt(i) == '\'' || sql.charAt(i) == '"') {
                char quote = sql.charAt(i++);
                boolean escapes = quote == '\'' && start > 0
                        && (sql.charAt(start - 1) == 'E' || sql.charAt(start - 1) == 'e')
                        && (start < 2 || !isIdentifierPart(sql.charAt(start - 2)));
                while (i < sql.length()) {
                    if (escapes && sql.charAt(i) == '\\' && i + 1 < sql.length()) { i += 2; }
                    else if (sql.charAt(i++) == quote) {
                        if (i < sql.length() && sql.charAt(i) == quote) { i++; }
                        else { break; }
                    }
                }
            } else if (sql.charAt(i) == '$' && (i == 0 || !isIdentifierPart(sql.charAt(i - 1)))) {
                Matcher tag = DOLLAR_TAG.matcher(sql);
                tag.region(i, sql.length());
                if (!tag.lookingAt()) { i++; continue; }
                String delimiter = tag.group();
                int end = sql.indexOf(delimiter, tag.end());
                i = end < 0 ? sql.length() : end + delimiter.length();
            } else {
                i++;
                continue;
            }
            Arrays.fill(masked, start, i, ' ');
            for (int j = start; j < i; j++) {
                if (sql.charAt(j) == '\n' || sql.charAt(j) == '\r') { masked[j] = sql.charAt(j); }
            }
        }
        return new String(masked);
    }

    private static boolean isIdentifierPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }
}
