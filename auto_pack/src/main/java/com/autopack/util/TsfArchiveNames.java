package com.autopack.util;

import com.autopack.dto.VersionInfo;
import java.time.Clock;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/** The timestamp belongs to the ZIP filename, not to a directory inside it. */
public final class TsfArchiveNames {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private TsfArchiveNames() { }
    public static String fileName(String version) { return fileName(version,Clock.systemUTC()); }
    public static String fileName(String version,Clock clock) {
        VersionInfo info=ReleaseVersion.parse(version);
        return ZonedDateTime.now(clock.withZone(ZONE)).format(FORMAT)+"_"+info.getProductName()+"_"+info.getModuleEnglishName()+"_tsf.zip";
    }
}
