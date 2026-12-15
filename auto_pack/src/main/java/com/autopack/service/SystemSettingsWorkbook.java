package com.autopack.service;

import com.autopack.dto.ProductProfile;
import com.autopack.enums.ModuleType;
import com.autopack.util.XlsxTables;
import com.autopack.util.XlsxWorkbook;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class SystemSettingsWorkbook {
    private static final String SHEET = "系统配置", BUILT_IN = "T-BPS";
    private static final List<String> HEADERS = Arrays.asList("配置项", "产品编码", "产品名称", "版本标识", "模块英文名",
            "中文名或说明", "组件或目录用途", "节点", "上传文件名", "交付目录", "文件级配置名称");
    private static final List<String> TYPES = Arrays.asList("产品", "模块", "目录", "JAR", "文件级", "应用级", "版本类型", "客户化表");
    private final SystemSettings settings;
    private final ObjectMapper mapper;

    public enum Scope {
        ALL(null, "系统配置"),
        MODULES("modules", "T-BPS模块"),
        VERSION_TYPES("versionTypes", "T-BPS版本类型"),
        FILENAMES("filenames", "T-BPS参数配置文件名");

        private final String parameter;
        private final String title;

        Scope(String parameter, String title) {
            this.parameter = parameter;
            this.title = title;
        }

        public static Scope fromParameter(String parameter) {
            if (parameter == null) return ALL;
            for (Scope scope : values()) if (parameter.equals(scope.parameter)) return scope;
            throw new IllegalArgumentException("未知的系统配置表范围：" + parameter);
        }

        public String title() { return title; }

        boolean includes(String type, String product) {
            if (this == ALL) return true;
            boolean builtIn = BUILT_IN.equalsIgnoreCase(product);
            if (this == MODULES) return builtIn && "模块".equals(type);
            if (this == VERSION_TYPES) return (builtIn || product.isEmpty()) && "版本类型".equals(type);
            if ("客户化表".equals(type)) return builtIn || product.isEmpty();
            return builtIn && ("文件级".equals(type) || "应用级".equals(type));
        }
    }

    public byte[] template() { return XlsxTables.build(SHEET, HEADERS, Collections.emptyList()); }

    public byte[] export() { return export(Scope.ALL); }

    public byte[] export(Scope scope) {
        JsonNode view = mapper.valueToTree(settings.view());
        List<List<String>> rows = new ArrayList<>();
        rows.add(row("产品", BUILT_IN, BUILT_IN, "", "", "", "", "", "", ""));
        for (JsonNode module : view.path("modules")) {
            String code = module.path("code").asText();
            rows.add(row("模块", BUILT_IN, "", code, module.path("module").asText(), module.path("name").asText(), "", "", "", ""));
            for (String level : Arrays.asList("file", "application")) for (JsonNode spec : module.path("configuration").path(level + "Files")) {
                List<String> names = new ArrayList<>(Collections.singletonList(spec.path("uploadName").asText()));
                spec.path("uploadAliases").forEach(alias -> names.add(alias.asText()));
                List<String> line=files(BUILT_IN, code, level, spec.path("componentCode").asText(), spec.path("node").asText(), names);
                if ("file".equals(level)) {
                    line=new ArrayList<>(line);
                    line.add(spec.path("publicationConfigName").asText());
                }
                rows.add(line);
            }
            view.path("artifacts").path(module.path("module").asText()).forEach(rule ->
                    rows.add(row("JAR", BUILT_IN, "", code, "", "", rule.path("component").asText(), "", rule.path("fileName").asText(), rule.path("directory").asText())));
        }
        view.path("directories").fields().forEachRemaining(field -> rows.add(directory(BUILT_IN, field.getKey(), field.getValue().asText())));
        for (JsonNode item : view.path("products")) {
            ProductProfile product = mapper.convertValue(item, ProductProfile.class);
            String productCode = product.getCode();
            rows.add(row("产品", productCode, product.getName(), "", "", "", "", "", "", ""));
            product.getDirectories().forEach((role, path) -> rows.add(directory(productCode, role, path)));
            for (ProductProfile.Module module : product.getModules()) {
                rows.add(row("模块", productCode, "", module.getCode(), module.getEnglishName(), module.getName(), "", "", "", ""));
                for (ProductProfile.FileRule rule : module.getFileRules()) rows.add(files(productCode, module.getCode(), rule.getLevel(), rule.getComponent(), rule.getNode(), rule.getNames()));
                for (ProductProfile.ArtifactRule rule : module.getArtifacts()) {
                    rows.add(row("JAR", productCode, "", module.getCode(), "", "", rule.getComponent(), "", rule.getFileName(), rule.getDirectory()));
                }
            }
        }
        view.path("versionTypes").fields().forEachRemaining(field -> rows.add(row("版本类型", "", "", field.getKey(), "", field.getValue().asText(), "", "", "", "")));
        rows.add(row("客户化表", "", "", "", "", "", "", "", view.path("customizationName").asText(""), ""));
        if (scope != Scope.ALL) rows.removeIf(row -> !scope.includes(row.get(0), row.get(1)));
        return XlsxTables.build(SHEET, HEADERS, rows);
    }

    public Map<String,Object> preview(MultipartFile file) throws IOException {
        return preview(file, Scope.ALL);
    }

    public Map<String,Object> preview(MultipartFile file, Scope scope) throws IOException {
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename();
        if (file.isEmpty() || !name.toLowerCase(Locale.ROOT).endsWith(".xlsx") || file.getSize() > 10 * 1024 * 1024) {
            throw new IllegalArgumentException("请上传非空的系统配置 XLSX，文件最大 10 MB");
        }
        List<XlsxWorkbook.Row> rows = new XlsxWorkbook(file.getBytes()).rows(SHEET, HEADERS.size());
        if (rows.isEmpty()) throw new IllegalArgumentException("系统配置表为空");
        List<String> header=rows.get(0).values;
        boolean legacy=header.get(10).isEmpty() && header.subList(0,10).equals(HEADERS.subList(0,10));
        if (!legacy && !header.equals(HEADERS)) throw new IllegalArgumentException("请使用系统配置模板，保留工作表名称和表头");
        List<XlsxWorkbook.Row> data = rows.stream().skip(1).filter(row -> row.values.stream().anyMatch(value -> !value.trim().isEmpty())).collect(Collectors.toList());
        if (data.isEmpty()) throw new IllegalArgumentException("系统配置表没有可导入的内容");
        if (data.size() > XlsxTables.MAX_ROWS) throw new IllegalArgumentException("配置行数超出 XLSX 导入上限");
        for (XlsxWorkbook.Row row : data) {
            String type = row.get(0).trim();
            if (!TYPES.contains(type)) throw rowError(row, "未知配置项：" + type);
            if (!scope.includes(type, row.get(1).trim())) throw rowError(row, "该配置项不属于当前表「" + scope.title() + "」");
        }
        SystemSettings.Values draft = settings.snapshot();
        if (draft.getProducts() == null) draft.setProducts(new ArrayList<>());
        if (draft.getDelivery() == null) draft.setDelivery(new DeliveryLayout());
        Map<String,ProductProfile> profiles = new LinkedHashMap<>();
        for (ProductProfile profile : draft.getProducts()) profiles.put(profile.getCode(), profile);
        Set<String> keys = new HashSet<>();
        List<String> importedKeys = new ArrayList<>();
        for (String type : TYPES) for (XlsxWorkbook.Row line : data) if (type.equals(line.get(0).trim())) {
            try {
                String key = merge(draft, profiles, keys, type, line, legacy);
                if (scope != Scope.ALL) importedKeys.add(key);
            } catch (IllegalArgumentException ex) { throw rowError(line, ex.getMessage()); }
        }
        draft.setProducts(new ArrayList<>(profiles.values()));
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("rows", data.size());
        result.put("settings", settings.preview(draft));
        if (scope != Scope.ALL) result.put("keys", importedKeys);
        return result;
    }

    // Returns the draft row key used by the three individual T-BPS tables.
    private String merge(SystemSettings.Values draft, Map<String,ProductProfile> profiles, Set<String> keys, String type, XlsxWorkbook.Row line, boolean legacy) {
        boolean nativeFile="文件级".equals(type) && BUILT_IN.equalsIgnoreCase(line.get(1).trim());
        if (!line.get(10).isEmpty() && (legacy || !nativeFile))
            throw new IllegalArgumentException("文件级配置名称仅用于 T-BPS 文件级配置行");
        if ("版本类型".equals(type)) {
            String code = upper(line.get(3), "版本类型");
            unique(keys, type + "|" + code);
            draft.getVersionTypeNames().put(code, line.get(5));
            return code;
        }
        if ("客户化表".equals(type)) {
            unique(keys, type);draft.setCustomizationName(line.get(8));return "customizationName";
        }
        String productCode = upper(line.get(1), "产品编码");
        boolean builtIn = BUILT_IN.equals(productCode);
        if ("产品".equals(type)) {
            unique(keys, type + "|" + productCode);
            if (builtIn) {
                if (!BUILT_IN.equals(line.get(2).trim())) throw new IllegalArgumentException("内置产品名称为 T-BPS");
            } else {
                ProductProfile product = profiles.computeIfAbsent(productCode, code -> {
                    ProductProfile value = new ProductProfile();value.setCode(code);return value;
                });
                product.setName(line.get(2));
            }
            return null;
        }
        ProductProfile product = profiles.get(productCode);
        if (!builtIn && product == null) throw new IllegalArgumentException("缺少产品：" + productCode);
        if ("目录".equals(type)) {
            String role = line.get(6).trim();
            if (!DeliveryLayout.defaults().containsKey(role)) throw new IllegalArgumentException("未知目录用途：" + role);
            unique(keys, type + "|" + productCode + "|" + role);
            (builtIn ? draft.getDelivery().getDirectories() : product.getDirectories()).put(role, line.get(9).trim());
            return null;
        }
        String moduleCode = upper(line.get(3), "版本标识");
        String location = productCode + "|" + moduleCode;
        ModuleType nativeModule = builtIn ? ModuleType.fromCode(moduleCode) : null;
        ProductProfile.Module module = builtIn ? null : product.getModules().stream().filter(item -> moduleCode.equals(item.getCode())).findFirst().orElse(null);
        if ("模块".equals(type)) {
            unique(keys, type + "|" + location);
            String english = upper(line.get(4), "模块英文名");
            if (builtIn) {
                if (!english.equals(nativeModule.getEnglishName())) throw new IllegalArgumentException("内置模块的版本标识和英文名固定");
                draft.getModuleNames().put(moduleCode, line.get(5));
            } else {
                if (module == null) { module = new ProductProfile.Module();module.setCode(moduleCode);product.getModules().add(module); }
                module.setEnglishName(english);module.setName(line.get(5));
            }
            return moduleCode;
        }
        if (!builtIn && module == null) throw new IllegalArgumentException("缺少模块：" + location);
        String component = SystemSettings.identifier(line.get(6), "组件");
        if ("JAR".equals(type)) {
            unique(keys, type + "|" + location + "|" + component.toLowerCase(Locale.ROOT));
            ProductProfile.ArtifactRule rule = new ProductProfile.ArtifactRule();
            rule.setComponent(component);rule.setFileName(line.get(8));rule.setDirectory(line.get(9));
            if (builtIn) {
                com.autopack.enums.TsfModuleType tsf = com.autopack.enums.TsfModuleType.fromCode(component);
                if (!tsf.getRootDirSuffix().equals(nativeModule.getEnglishName())) throw new IllegalArgumentException("JAR 组件和版本标识不匹配");
                draft.getDelivery().getArtifacts().put(component, rule);
            } else {
                module.getArtifacts().removeIf(item -> item.getComponent().equalsIgnoreCase(component));module.getArtifacts().add(rule);
            }
            return null;
        }
        String node = upper(line.get(7), "节点");
        String level = "文件级".equals(type) ? "file" : "application";
        unique(keys, type + "|" + location + "|" + component.toLowerCase(Locale.ROOT) + "|" + node);
        List<String> names = Arrays.stream(line.get(8).split("\\r?\\n")).map(String::trim).filter(value -> !value.isEmpty()).collect(Collectors.toList());
        if (builtIn) {
            String slot = nativeModule.getEnglishName() + "|" + level + "Config_" + component.toLowerCase(Locale.ROOT) + "_" + node.toLowerCase(Locale.ROOT);
            if (nativeFile && legacy) SystemSettings.importLegacyFileRule(draft,slot,names);
            else {
                draft.getUploadNames().put(slot, names);
                if (nativeFile && !line.get(10).isEmpty()) draft.getPublicationConfigNames().put(slot,line.get(10));
            }
            return slot;
        } else {
            module.getFileRules().removeIf(rule -> rule.getLevel().equals(level) && rule.getComponent().equalsIgnoreCase(component) && rule.getNode().equals(node));
            ProductProfile.FileRule rule = new ProductProfile.FileRule();rule.setLevel(level);rule.setComponent(component);rule.setNode(node);rule.setNames(names);
            module.getFileRules().add(rule);
        }
        return null;
    }

    private static List<String> directory(String product, String role, String path) { return row("目录", product, "", "", "", "", role, "", "", path); }
    private static List<String> files(String product, String module, String level, String component, String node, List<String> names) {
        return row("file".equals(level) ? "文件级" : "应用级", product, "", module, "", "", component, node, String.join("\n", names), "");
    }
    private static List<String> row(String... values) { return Arrays.asList(values); }
    private static String upper(String value, String label) { return SystemSettings.identifier(value, label).toUpperCase(Locale.ROOT); }
    private static void unique(Set<String> keys, String key) { if (!keys.add(key)) throw new IllegalArgumentException("模板中配置重复：" + key); }
    private static IllegalArgumentException rowError(XlsxWorkbook.Row row, String message) { return new IllegalArgumentException("系统配置第 " + row.number + " 行：" + message); }
}
