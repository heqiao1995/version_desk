package com.autopack.util;

import com.autopack.dto.VersionInfo;
import com.autopack.enums.ModuleType;
import com.autopack.enums.VersionType;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shared parser used by the preview endpoint and both packaging services. */
public final class ReleaseVersion {
    public static final String REGEX = "T-BPS_V(02\\.0D|02\\.0H|02\\.1D|02\\.1H)_(B|SP|PTF)([0-9]+)(?:\\.([0-9]+))?";
    private static final Pattern PATTERN = Pattern.compile(REGEX);

    private ReleaseVersion() { }

    public static VersionInfo parse(String version) {
        Matcher match = PATTERN.matcher(version == null ? "" : version);
        if (!match.matches()) {
            throw new IllegalArgumentException("version must match T-BPS_V{02.0D|02.0H|02.1D|02.1H}_{B|SP|PTF}{number}, e.g. T-BPS_V02.0D_B30.1");
        }
        ModuleType module = ModuleType.fromCode(match.group(1));
        VersionType type = VersionType.valueOf(match.group(2));
        String base = "T-BPS_V" + module.getCode() + "_" + type.name() + match.group(3);
        String supplement = match.group(4);
        String number = match.group(3) + (supplement == null ? "" : "." + supplement);
        return new VersionInfo(version, "T-BPS", module.getCode(), module.getName(),
                module.getEnglishName(), type.name(), type.getDescription(), number, base, supplement);
    }
}
