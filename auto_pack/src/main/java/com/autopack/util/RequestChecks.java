package com.autopack.util;

/** Shared checks for HTTP requests and direct service calls. */
public final class RequestChecks {
    private RequestChecks() { }

    public static void required(Object value, String field) {
        if (value == null) { throw new IllegalArgumentException(field + " 不能为空"); }
    }

    public static void identifier(String value, String field) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._-]*")) {
            throw new IllegalArgumentException(field + " 须以字母或数字开头，只能包含字母、数字、'.'、'_' 或 '-'");
        }
    }

    public static void fileName(String name, String field) {
        if (name == null || name.trim().isEmpty() || name.equals(".") || name.equals("..")
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || name.indexOf(':') >= 0 || name.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(field + " 须为文件名，不能包含路径或控制字符");
        }
    }
}
