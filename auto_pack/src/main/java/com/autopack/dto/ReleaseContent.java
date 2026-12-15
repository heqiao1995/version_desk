package com.autopack.dto;

import com.autopack.enums.TsfModuleType;
import lombok.Value;
import java.util.*;

/** Actual delivered files, after regenerating install.sh. Shells are never executed during analysis. */
@Value
public class ReleaseContent {
    VersionInfo version;
    String batchFileName;
    String environment;
    List<String> sqlFiles;
    Map<String, String> shells;
    List<TsfModuleType> components;
    /** dist.zip is delivered, so static_install.sh / static_uninstall.sh run on the static server groups. */
    boolean frontend;
    public boolean hasTsf() { return !components.isEmpty(); }
    public boolean isGateway() { return version.getModuleEnglishName().startsWith("FILEG"); }
    public String groupPrefix() {
        String module = version.getModuleEnglishName();
        String label = "DFILE".equals(module) ? "D-FILE" : "OFILE".equals(module) ? "O-FILE" : "FILEGD".equals(module) ? "国内网关" : "海外网关";
        return version.getProductName() + "_" + label + "_";
    }
}
