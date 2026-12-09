package com.autopack.enums;

import lombok.Getter;

/** Release categories encoded in a T-BPS version name. */
@Getter
public enum VersionType {
    B("功能测试版本"),
    SP("正式版本"),
    PTF("BUG修复版本/补丁版本");

    private final String description;

    VersionType(String description) {
        this.description = description;
    }
}
