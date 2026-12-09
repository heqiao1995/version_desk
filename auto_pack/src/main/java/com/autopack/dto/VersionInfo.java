package com.autopack.dto;

import lombok.Value;

/** Parsed fields for version input in a frontend. Numbers remain strings. */
@Value
public class VersionInfo {
    String version;
    String productName;
    String moduleCode;
    String moduleName;
    String moduleEnglishName;
    String versionType;
    String versionTypeName;
    String versionNumber;
    String baseVersion;
    String supplementNumber;
}
