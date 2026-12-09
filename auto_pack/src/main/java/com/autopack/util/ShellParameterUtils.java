package com.autopack.util;

import java.util.*;
import java.util.regex.*;

/** Static inspection only: never sources or executes uploaded scripts. */
public final class ShellParameterUtils {
    private static final Pattern REFERENCE = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)(?=[}:?+%#/=\\[\\-])");
    private static final Pattern ASSIGNMENT = Pattern.compile("^\\s*(?:(?:export|local|readonly)\\s+|declare\\s+(?:-[A-Za-z]+\\s+)?)?([A-Za-z_][A-Za-z0-9_]*)=");
    private static final Pattern LOOP = Pattern.compile("^\\s*for\\s+([A-Za-z_][A-Za-z0-9_]*)\\s");
    /** Keywords and grouping that may precede a simple command, e.g. "then X=1", "do X=1", "while read a b". */
    private static final Pattern KEYWORD_PREFIX = Pattern.compile("^(?:(?:then|do|else|elif|if|while|until)\\s+|[!{(]\\s*)*");
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private ShellParameterUtils() { }

    public static Set<String> extractExternalVariables(List<String> scripts) {
        Set<String> result = new LinkedHashSet<>();
        for (String script : scripts) {
            Set<String> assigned = new HashSet<>();
            for (String statement : statements(script)) {
                Matcher reference = REFERENCE.matcher(statement);
                while (reference.find()) {
                    if (!assigned.contains(reference.group(1))) result.add(reference.group(1));
                }
                // "a && X=1", "a || X=1" and "cmd | while read line" hold several commands; each may assign.
                for (String command : statement.split("&&|\\|\\||\\|")) {
                    String trimmed = KEYWORD_PREFIX.matcher(command.trim()).replaceFirst("");
                    Matcher assignment = ASSIGNMENT.matcher(trimmed);
                    if (assignment.find()) assigned.add(assignment.group(1));
                    Matcher loop = LOOP.matcher(trimmed);
                    if (loop.find()) assigned.add(loop.group(1));
                    if (trimmed.startsWith("read ")) {
                        for (String word : trimmed.substring(5).trim().split("\\s+")) {
                            if (NAME.matcher(word).matches()) assigned.add(word);
                        }
                    }
                    if (trimmed.startsWith("unset ")) {
                        for (String word : trimmed.substring(6).trim().split("\\s+")) assigned.remove(word);
                    }
                }
            }
        }
        return result;
    }

    /** Remove literal/comment text and split ordinary shell statements. */
    private static List<String> statements(String script) {
        List<String> statements = new ArrayList<>();
        if (script == null) return statements;
        StringBuilder current = new StringBuilder();
        boolean single = false, quoted = false, comment = false;
        int braces = 0;
        for (int i = 0; i < script.length(); i++) {
            char c = script.charAt(i);
            if (comment) {
                if (c != '\n') continue;
                comment = false;
            }
            if (c == '\\' && !single && i + 1 < script.length()) {
                char next = script.charAt(i + 1);
                if (!quoted || "$`\"\\\n".indexOf(next) >= 0) {
                    current.append(' '); i++; continue;
                }
            }
            if (c == '\'' && !quoted) { single = !single; current.append(' '); continue; }
            if (single) { current.append(' '); continue; }
            if (c == '"') { quoted = !quoted; current.append(c); continue; }
            if (!quoted && braces == 0 && c == '#' && (current.length() == 0
                    || Character.isWhitespace(current.charAt(current.length() - 1)))) { comment = true; continue; }
            if (c == '{' && i > 0 && script.charAt(i - 1) == '$') braces++;
            if (c == '}' && braces > 0) braces--;
            if (!quoted && braces == 0 && (c == '\n' || c == ';')) {
                statements.add(current.toString()); current.setLength(0);
            } else current.append(c);
        }
        statements.add(current.toString());
        return statements;
    }

    private static final Pattern COMMAND_PREFIX = Pattern.compile(
            "^(?:(?:if|then|do|else|elif|while|until|sudo|exec|command|time|!|[A-Za-z_][A-Za-z0-9_]*=\\S*)\\s+)*");

    /**
     * True when the script actually runs the command (e.g. mkdir) in command position.
     * Comments, quoted text such as echo "please mkdir" and arguments like "echo mkdir" do not count.
     */
    public static boolean runsCommand(String script, String command) {
        Pattern target = Pattern.compile("(?:\\S*/)?" + Pattern.quote(command) + "(?:\\s.*)?", Pattern.DOTALL);
        for (String statement : statements(script)) {
            String code = statement.replaceAll("\"[^\"]*\"", "\"\"");
            for (String segment : code.split("&&|\\|\\||[|(){}]")) {
                String words = COMMAND_PREFIX.matcher(segment.trim()).replaceFirst("");
                if (target.matcher(words).matches()) return true;
            }
        }
        return false;
    }

    public static boolean isPassword(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        return lower.contains("pass") || lower.contains("pwd");
    }
}
