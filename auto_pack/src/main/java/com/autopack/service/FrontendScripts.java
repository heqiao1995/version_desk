package com.autopack.service;

import java.util.regex.Pattern;

/**
 * Install and rollback scripts for the front-end dist.zip, written at the SQL archive root beside static/.
 * They follow the approved template; only the batch (the same suffix as version_sql_{batch}.zip) changes.
 * Run from the SQL archive root: {@code bash static_install.sh}.
 */
public final class FrontendScripts {
    public static final String INSTALL = "static_install.sh", UNINSTALL = "static_uninstall.sh";
    private static final String TARGET = "/appuser/web-front/bps/";
    /** Batches made of these characters are written exactly as in the template; anything else is single-quoted. */
    private static final Pattern PLAIN = Pattern.compile("[\\p{IsHan}A-Za-z0-9_.-]+");

    private FrontendScripts() {}

    public static boolean reserved(String name) {
        return INSTALL.equalsIgnoreCase(name) || UNINSTALL.equalsIgnoreCase(name);
    }

    public static String install(String batch) {
        String directory = "/appuser/install_backup/" + batch + "_backup", backup = directory + "/dist.zip_" + batch + "_backup";
        return "#!/bin/bash\n"
                + "\n"
                + "#备份存量的dist包\n"
                + "\n"
                + "mkdir -p -m 775 " + word(directory, batch) + "\n"
                + "if [ ! -f " + word(backup, batch) + " ]\n"
                + "then\n"
                + "    cp " + TARGET + "dist.zip " + word(backup, batch) + "\n"
                + "    echo " + text("备份存量静态包完成，文件名：" + backup, batch) + "\n"
                + "else\n"
                + "    echo \"已备份无需重新备份\"\n"
                + "fi\n"
                + "\n"
                + "echo \"开始安装版本dist包\"\n"
                + "cp -r static/dist.zip " + TARGET + "\n"
                + "cd " + TARGET + " && unzip -o -q dist.zip\n"
                + "chmod 775 -R " + TARGET + "\n"
                + "echo \"安装版本dist包完成\"\n";
    }

    public static String uninstall(String batch) {
        String backup = "/appuser/install_backup/" + batch + "_backup/dist.zip_" + batch + "_backup";
        return "#!/bin/bash\n"
                + "\n"
                + "#备份存量的dist包\n"
                + "\n"
                + "cp -r " + word(backup, batch) + " " + TARGET + "dist.zip\n"
                + "echo \"恢复备份包完成\"\n"
                + "\n"
                + "\n"
                + "echo \"开始解压dist包\"\n"
                + "cd " + TARGET + " && unzip -o -q dist.zip\n"
                + "chmod 775 -R " + TARGET + "\n"
                + "echo \"恢复dist包完成\"\n";
    }

    private static String word(String value, String batch) {
        return PLAIN.matcher(batch).matches() ? value : quote(value);
    }

    private static String text(String value, String batch) {
        return PLAIN.matcher(batch).matches() ? "\"" + value + "\"" : quote(value);
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }
}
