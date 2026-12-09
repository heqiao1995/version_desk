package com.autopack.enums;

/** Test environment attached to the release; no deployment is performed. */
public enum TestEnvironment {
    T1, T2, T3, T4, T5;

    public static TestEnvironment fromCode(String value) {
        try {
            return valueOf(value == null ? "" : value);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("测试环境必须为 T1、T2、T3、T4 或 T5");
        }
    }
}
