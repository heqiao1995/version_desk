package com.autopack.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Product configuration catalog entry. Deployment templates are managed separately. */
@Data
public class ProductProfile {
    private String code, name;
    private List<Module> modules = new ArrayList<>();
    private Map<String,String> directories = new LinkedHashMap<>();

    @Data
    public static class Module {
        private String code, englishName, name;
        private List<FileRule> fileRules = new ArrayList<>();
        private List<ArtifactRule> artifacts = new ArrayList<>();
    }

    @Data
    public static class FileRule {
        private String level, component, node;
        private List<String> names = new ArrayList<>();
    }

    @Data
    public static class ArtifactRule {
        private String component, fileName, directory;
    }
}
