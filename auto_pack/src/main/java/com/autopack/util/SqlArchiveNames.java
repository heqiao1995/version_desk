package com.autopack.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** SQL ZIP naming only; the original batch remains available to documents and flows. */
public final class SqlArchiveNames {
    private static final Pattern INDEPENDENT = Pattern.compile("^([0-9]{2})年(0?[1-9]|1[0-2])月独立(?:批次)?$");

    private SqlArchiveNames() { }

    public static String batchSuffix(String batch) {
        String value = batch.trim();
        Matcher match = INDEPENDENT.matcher(value);
        if (match.matches()) {
            return match.group(1) + "_" + Integer.parseInt(match.group(2));
        }
        return safeFileName(value);
    }

    /** Batch text as a file-name part: Windows-illegal characters and trailing dots/spaces become underscores. */
    public static String safeFileName(String batch) {
        return batch.trim().replaceAll("[\\\\/:*?\"<>|]", "_").replaceAll("[. ]+$", "_");
    }
}
