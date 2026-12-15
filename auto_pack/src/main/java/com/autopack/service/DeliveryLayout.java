package com.autopack.service;

import com.autopack.dto.ProductProfile;
import com.autopack.enums.TsfModuleType;
import lombok.Data;

import java.util.*;

/** Directories are relative to the fixed exe/ or reldoc/ roots. */
@Data
public class DeliveryLayout {
    private Map<String,String> directories = new LinkedHashMap<>();
    private Map<String,ProductProfile.ArtifactRule> artifacts = new LinkedHashMap<>();

    static Map<String,String> defaults() {
        Map<String,String> result = new LinkedHashMap<>();
        result.put("sql", "script");
        result.put("tsf", "");
        result.put("flow", "deployflow");
        result.put("configuration", "param/参数配置");
        result.put("documents", "");
        return result;
    }

    String directory(String role) {
        String relative = directories.getOrDefault(role, defaults().get(role));
        return ("documents".equals(role) ? "reldoc/" : "exe/") + (relative.isEmpty() ? "" : relative + "/");
    }

    ProductProfile.ArtifactRule artifact(TsfModuleType component) {
        ProductProfile.ArtifactRule rule = artifacts.get(component.getCode());
        if (rule != null) return rule;
        ProductProfile.ArtifactRule preset = new ProductProfile.ArtifactRule();
        preset.setComponent(component.getCode());
        preset.setFileName(component.getArtifactName());
        preset.setDirectory(component.getFolderName());
        return preset;
    }

    static Map<String,String> checkedDirectories(Map<String,String> proposed) {
        Map<String,String> defaults = defaults();
        if (proposed == null) return defaults;
        if (!defaults.keySet().containsAll(proposed.keySet())) throw new IllegalArgumentException("存在未知的交付目录用途");
        proposed.forEach((role,path) -> defaults.put(role, checkedPath(path, true)));
        return defaults;
    }

    static String checkedPath(String text, boolean nested) {
        String path = text == null ? "" : text.trim();
        if (path.isEmpty() && nested) return "";
        if (path.length() > 220 || (!nested && path.contains("/"))) throw new IllegalArgumentException("交付目录无效：" + path);
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.endsWith(".") || part.endsWith(" ") || part.matches(".*[\\\\:*?\"<>|].*")
                    || part.chars().anyMatch(Character::isISOControl)
                    || part.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\\..*)?")) {
                throw new IllegalArgumentException("交付目录须为安全的相对路径：" + path);
            }
        }
        return path;
    }
}
