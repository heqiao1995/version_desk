package com.autopack.service;

import com.autopack.dto.ProductProfile;
import com.autopack.dto.VersionInfo;
import com.autopack.enums.ModuleType;
import com.autopack.enums.TestEnvironment;
import com.autopack.enums.TsfModuleType;
import com.autopack.enums.VersionType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class SystemSettings {
    @Data public static class Values {
        private long revision;
        private Map<String,String> moduleNames = new LinkedHashMap<>();
        private Map<String,String> versionTypeNames = new LinkedHashMap<>();
        private Map<String,List<String>> uploadNames = new LinkedHashMap<>();
        private Map<String,String> publicationConfigNames = new LinkedHashMap<>();
        private String customizationName;
        private List<ProductProfile> products;
        private DeliveryLayout delivery;
    }

    private final Path file;
    private final ObjectMapper mapper;
    private final JsonNode defaults;
    private volatile Values values;

    public SystemSettings(@Value("${autopack.workstation-directory:./data/workstation}") String directory, ObjectMapper mapper) throws IOException {
        this.mapper = mapper;
        file = Paths.get(directory).toAbsolutePath().normalize().resolve("system-settings.json");
        try (InputStream input = new ClassPathResource("templates/configuration/catalog.json").getInputStream()) {
            defaults = mapper.readTree(input);
        }
        if (Files.isRegularFile(file)) {
            Values stored = mapper.readValue(file.toFile(), Values.class);
            migrateStoredFileNames(stored);
            values = validate(stored);
        } else values = new Values();
    }

    public synchronized Map<String,Object> view() {
        return view(values);
    }

    synchronized Values snapshot() {
        return mapper.convertValue(values, Values.class);
    }

    Map<String,Object> preview(Values draft) {
        return view(validate(draft));
    }

    private Map<String,Object> view(Values current) {
        List<Map<String,Object>> modules = new ArrayList<>();
        for (ModuleType module : ModuleType.values()) {
            Map<String,Object> row = new LinkedHashMap<>();
            row.put("code", module.getCode());
            row.put("module", module.getEnglishName());
            row.put("name", current.getModuleNames().getOrDefault(module.getCode(), module.getName()));
            row.put("configuration", catalog(module.getEnglishName(), defaults.get(module.getEnglishName()), current));
            modules.add(row);
        }
        Map<String,String> types = new LinkedHashMap<>();
        for (VersionType type : VersionType.values()) types.put(type.name(), current.getVersionTypeNames().getOrDefault(type.name(), type.getDescription()));
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("revision", current.getRevision());
        result.put("modules", modules);
        result.put("versionTypes", types);
        result.put("testEnvironments", TestEnvironment.values());
        result.put("customizationName", current.getCustomizationName());
        result.put("products", mapper.valueToTree(current.getProducts() == null ? Collections.emptyList() : current.getProducts()));
        DeliveryLayout delivery = delivery(current);
        result.put("directories", delivery.getDirectories());
        Map<String,List<ProductProfile.ArtifactRule>> artifacts = new LinkedHashMap<>();
        for (TsfModuleType type : TsfModuleType.values()) if (type.getArtifactName().endsWith(".jar")) {
            artifacts.computeIfAbsent(type.getRootDirSuffix(), key -> new ArrayList<>()).add(delivery.artifact(type));
        }
        result.put("artifacts", artifacts);
        return result;
    }

    public synchronized Map<String,Object> save(Values update) throws IOException {
        if (update == null) throw new IllegalArgumentException("系统配置不能为空");
        if (update.getRevision() != values.getRevision()) throw new ResponseStatusException(HttpStatus.CONFLICT, "系统配置已被修改，请重新进入页面后再编辑");
        if (update.getProducts() == null) update.setProducts(values.getProducts());
        if (update.getDelivery() == null) update.setDelivery(values.getDelivery());
        if (update.getPublicationConfigNames() != null)
            values.getPublicationConfigNames().forEach(update.getPublicationConfigNames()::putIfAbsent);
        Values next = validate(update);
        next.setRevision(values.getRevision() + 1);
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "system-settings-", ".tmp");
        try {
            mapper.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), next);
            try { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException ex) { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
        values = next;
        return view();
    }

    public DeliveryLayout delivery() { return delivery(values); }

    private DeliveryLayout delivery(Values current) {
        DeliveryLayout result = current.getDelivery() == null ? new DeliveryLayout() : mapper.convertValue(current.getDelivery(), DeliveryLayout.class);
        result.setDirectories(DeliveryLayout.checkedDirectories(result.getDirectories()));
        return result;
    }

    public VersionInfo describe(VersionInfo info) {
        Values current = values;
        return new VersionInfo(info.getVersion(), info.getProductName(), info.getModuleCode(),
                current.getModuleNames().getOrDefault(info.getModuleCode(), info.getModuleName()), info.getModuleEnglishName(),
                info.getVersionType(), current.getVersionTypeNames().getOrDefault(info.getVersionType(), info.getVersionTypeName()),
                info.getVersionNumber(), info.getBaseVersion(), info.getSupplementNumber());
    }

    public ObjectNode catalog(String module) {
        JsonNode definition = defaults.get(module);
        if (definition == null) throw new IllegalArgumentException("不支持的参数配置模块：" + module);
        return catalog(module, definition, values);
    }

    private ObjectNode catalog(String module, JsonNode definition, Values settings) {
        ObjectNode result = definition.deepCopy();
        result.put("customizationName", settings.getCustomizationName());
        result.set("directories", mapper.valueToTree(DeliveryLayout.checkedDirectories(settings.getDelivery() == null ? null : settings.getDelivery().getDirectories())));
        for (String level : Arrays.asList("file", "application")) for (JsonNode spec : result.path(level + "Files")) {
            String key = module + "|" + slot(level, spec);
            List<String> names = settings.getUploadNames().getOrDefault(key, defaultNames(spec));
            ObjectNode row = (ObjectNode) spec;
            row.put("uploadName", names.get(0));
            if ("file".equals(level)) {
                row.put("publicationConfigName", settings.getPublicationConfigNames().getOrDefault(key, spec.path("configName").asText()));
            } else row.set("uploadAliases", mapper.valueToTree(names.subList(1, names.size())));
        }
        return result;
    }

    private Values validate(Values proposed) {
        Values next = new Values();
        next.setRevision(proposed.getRevision());
        Map<String,String> modules = proposed.getModuleNames(), types = proposed.getVersionTypeNames();
        Set<String> moduleCodes = Arrays.stream(ModuleType.values()).map(ModuleType::getCode).collect(Collectors.toSet());
        Set<String> versionTypes = Arrays.stream(VersionType.values()).map(VersionType::name).collect(Collectors.toSet());
        if (modules == null || types == null || proposed.getUploadNames() == null || proposed.getPublicationConfigNames()==null || !moduleCodes.containsAll(modules.keySet()) || !versionTypes.containsAll(types.keySet())) {
            throw new IllegalArgumentException("存在无效的模块编码、版本类型或配置项");
        }
        modules.forEach((key,name) -> next.getModuleNames().put(key, label(name)));
        types.forEach((key,name) -> next.getVersionTypeNames().put(key, label(name)));
        if (proposed.getCustomizationName() != null && !proposed.getCustomizationName().trim().isEmpty()) {
            next.setCustomizationName(fileName(proposed.getCustomizationName(), ".xlsx"));
        }
        Set<String> known = new HashSet<>(), fileSlots = new HashSet<>();
        defaults.fields().forEachRemaining(module -> {
            for (String level : Arrays.asList("file", "application")) {
                Set<String> used = new HashSet<>();
                for (JsonNode spec : module.getValue().path(level + "Files")) {
                    String key = module.getKey() + "|" + slot(level, spec);
                    known.add(key);
                    List<String> names = proposed.getUploadNames().getOrDefault(key, defaultNames(spec));
                    if (names == null || names.isEmpty()) throw new IllegalArgumentException("请填写 " + key + " 的上传文件名");
                    if ("file".equals(level)) {
                        fileSlots.add(key);
                        if (names.size()!=1 || !isLogConfiguration(names.get(0)))
                            throw new IllegalArgumentException(key+" 的上传文件名须为一个“前缀+log4j2.xml”文件名");
                        if (proposed.getPublicationConfigNames().containsKey(key))
                            next.getPublicationConfigNames().put(key,shortConfigName(proposed.getPublicationConfigNames().get(key)));
                    }
                    List<String> normalized = new ArrayList<>();
                    for (String value : names) {
                        String name = fileName(value, "file".equals(level) ? ".xml" : ".yml");
                        if (!used.add(normalizeFileName(name))) throw new IllegalArgumentException(module.getKey() + " 存在重复的配置文件名：" + name);
                        normalized.add(name);
                    }
                    if (proposed.getUploadNames().containsKey(key)) next.getUploadNames().put(key, normalized);
                }
            }
        });
        if (!known.containsAll(proposed.getUploadNames().keySet()) || !fileSlots.containsAll(proposed.getPublicationConfigNames().keySet()))
            throw new IllegalArgumentException("存在未知的配置组件或节点");
        next.setProducts(validateProducts(proposed.getProducts()));
        DeliveryLayout delivery = delivery(proposed);
        Map<String,ProductProfile.ArtifactRule> fixed = new LinkedHashMap<>();
        Map<String,Set<String>> paths = new HashMap<>();
        for (TsfModuleType type : TsfModuleType.values()) {
            ProductProfile.ArtifactRule entry = delivery.artifact(type);
            if (delivery.getArtifacts().containsKey(type.getCode())) {
                if (!type.getArtifactName().endsWith(".jar")) throw new IllegalArgumentException("批处理制品沿用模块预设：" + type.getCode());
                entry = checkedArtifact(entry, type.getCode());
                fixed.put(type.getCode(), entry);
            }
            String path = (entry.getDirectory() + "/" + entry.getFileName()).toLowerCase(Locale.ROOT);
            if (!paths.computeIfAbsent(type.getRootDirSuffix(), key -> new HashSet<>()).add(path)) throw new IllegalArgumentException("JAR 交付路径重复：" + path);
        }
        if (!fixed.keySet().equals(delivery.getArtifacts().keySet())) throw new IllegalArgumentException("存在未知的 JAR 组件");
        delivery.setArtifacts(fixed);next.setDelivery(delivery);
        return next;
    }

    private List<ProductProfile> validateProducts(List<ProductProfile> proposed) {
        List<ProductProfile> result = new ArrayList<>();
        Set<String> productCodes = new HashSet<>(Collections.singleton("T-BPS"));
        if (proposed == null) return result;
        for (ProductProfile source : proposed) {
            if (source == null || source.getModules() == null) throw new IllegalArgumentException("产品模块列表无效");
            ProductProfile product = new ProductProfile();
            product.setCode(identifier(source.getCode(), "产品编码").toUpperCase(Locale.ROOT));
            product.setName(label(source.getName()));
            product.setDirectories(DeliveryLayout.checkedDirectories(source.getDirectories()));
            if (!productCodes.add(product.getCode())) throw new IllegalArgumentException("产品编码重复或为内置产品：" + product.getCode());
            Set<String> moduleCodes = new HashSet<>(), englishNames = new HashSet<>();
            for (ProductProfile.Module sourceModule : source.getModules()) {
                if (sourceModule == null || sourceModule.getFileRules() == null) throw new IllegalArgumentException("产品模块配置无效：" + product.getCode());
                ProductProfile.Module module = new ProductProfile.Module();
                module.setCode(identifier(sourceModule.getCode(), "版本标识").toUpperCase(Locale.ROOT));
                module.setEnglishName(identifier(sourceModule.getEnglishName(), "模块英文名").toUpperCase(Locale.ROOT));
                module.setName(label(sourceModule.getName()));
                if (!moduleCodes.add(module.getCode()) || !englishNames.add(module.getEnglishName())) throw new IllegalArgumentException(product.getCode() + " 的模块版本标识或英文名重复：" + module.getCode());
                validateProductRules(product.getCode(), module, sourceModule.getFileRules());
                Set<String> artifactCodes = new HashSet<>(), artifactPaths = new HashSet<>();
                if (sourceModule.getArtifacts() == null) throw new IllegalArgumentException("JAR 配置无效：" + module.getCode());
                for (ProductProfile.ArtifactRule artifact : sourceModule.getArtifacts()) {
                    ProductProfile.ArtifactRule checked = checkedArtifact(artifact, identifier(artifact == null ? null : artifact.getComponent(), "JAR 组件"));
                    if (!artifactCodes.add(checked.getComponent().toLowerCase(Locale.ROOT))
                            || !artifactPaths.add((checked.getDirectory() + "/" + checked.getFileName()).toLowerCase(Locale.ROOT))) {
                        throw new IllegalArgumentException("JAR 组件或交付路径重复：" + module.getCode());
                    }
                    module.getArtifacts().add(checked);
                }
                product.getModules().add(module);
            }
            result.add(product);
        }
        return result;
    }

    private ProductProfile.ArtifactRule checkedArtifact(ProductProfile.ArtifactRule source, String component) {
        if (source == null) throw new IllegalArgumentException("缺少 JAR 配置：" + component);
        ProductProfile.ArtifactRule result = new ProductProfile.ArtifactRule();
        result.setComponent(component);
        result.setFileName(DeliveryLayout.checkedPath(fileName(source.getFileName(), ".jar"), false));
        result.setDirectory(DeliveryLayout.checkedPath(source.getDirectory(), false));
        return result;
    }

    private void validateProductRules(String product, ProductProfile.Module module, List<ProductProfile.FileRule> rules) {
        Set<String> keys = new HashSet<>(), filenames = new HashSet<>();
        String location = product + " / " + module.getCode();
        for (ProductProfile.FileRule source : rules) {
            if (source == null || !("file".equals(source.getLevel()) || "application".equals(source.getLevel()))) {
                throw new IllegalArgumentException(location + " 的配置级别无效");
            }
            ProductProfile.FileRule rule = new ProductProfile.FileRule();
            rule.setLevel(source.getLevel());
            rule.setComponent(identifier(source.getComponent(), "组件"));
            rule.setNode(identifier(source.getNode(), "节点").toUpperCase(Locale.ROOT));
            if (!keys.add(rule.getLevel() + "|" + rule.getComponent().toLowerCase(Locale.ROOT) + "|" + rule.getNode())) {
                throw new IllegalArgumentException(location + " 的组件和节点规则重复：" + rule.getComponent() + " / " + rule.getNode());
            }
            if (source.getNames() == null || source.getNames().isEmpty()) throw new IllegalArgumentException(location + " 缺少上传文件名");
            for (String value : source.getNames()) {
                String name = fileName(value, "file".equals(rule.getLevel()) ? ".xml" : ".yml");
                if (!filenames.add(rule.getLevel() + "|" + normalizeFileName(name))) throw new IllegalArgumentException(location + " 的文件名重复：" + name);
                rule.getNames().add(name);
            }
            module.getFileRules().add(rule);
        }
    }

    static String identifier(String value, String title) {
        String key = value == null ? "" : value.trim();
        if (!key.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) throw new IllegalArgumentException(title + "应以字母或数字开头，可包含 . _ -，最多 64 个字符");
        return key;
    }

    public static String slot(String level, JsonNode spec) {
        return level + "Config_" + spec.path("componentCode").asText() + "_" + spec.path("node").asText();
    }

    public static String normalizeFileName(String name) {
        return name.toLowerCase(Locale.ROOT).replaceFirst("\\.yaml$", ".yml");
    }

    private static List<String> defaultNames(JsonNode spec) {
        return Collections.singletonList(spec.path("uploadName").asText());
    }

    private static boolean isLogConfiguration(String name) {
        String suffix="+log4j2.xml";
        return name!=null && name.trim().length()>suffix.length() && name.trim().toLowerCase(Locale.ROOT).endsWith(suffix);
    }

    private static String shortConfigName(String value) {
        String name=value==null?"":value.trim();
        if (name.isEmpty() || name.length()>255 || name.equals(".") || name.equals("..")
                || name.toLowerCase(Locale.ROOT).endsWith(".xml") || name.matches(".*[\\\\/:*?\"<>|].*")
                || name.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("文件级配置名称须为不带 .xml 后缀的短名称："+name);
        return name;
    }

    /** Before publication names had a separate field, a slot held the primary upload name followed by alternatives. */
    static void importLegacyFileRule(Values draft,String key,List<String> old) {
        if (old==null || old.isEmpty()) throw new IllegalArgumentException(key+" 缺少上传文件名");
        List<String> names=old.stream().map(value->fileName(value,".xml")).collect(Collectors.toList());
        String primary=names.stream().filter(SystemSettings::isLogConfiguration).findFirst().orElse(null);
        if (primary==null) {
            String first=names.get(0);
            primary=first.substring(0,first.length()-4)+"+log4j2.xml";
        }
        draft.getUploadNames().put(key,Collections.singletonList(primary));
        // The first old short name was the name intended for the publication workbook.
        String previousShort=names.stream().skip(1).filter(name->!isLogConfiguration(name)).findFirst()
                .orElse(isLogConfiguration(names.get(0))?null:names.get(0));
        if(previousShort!=null)
            draft.getPublicationConfigNames().put(key,shortConfigName(previousShort.substring(0,previousShort.length()-4)));
    }

    private static void migrateStoredFileNames(Values stored) {
        if (stored.getUploadNames()==null || stored.getPublicationConfigNames()==null) return;
        for (Map.Entry<String,List<String>> slot:new ArrayList<>(stored.getUploadNames().entrySet())) {
            if (!slot.getKey().contains("|fileConfig_")) continue;
            List<String> names=slot.getValue();
            if (names!=null && names.size()==1 && isLogConfiguration(names.get(0))) continue;
            String explicit=stored.getPublicationConfigNames().get(slot.getKey());
            importLegacyFileRule(stored,slot.getKey(),names);
            if (explicit!=null) stored.getPublicationConfigNames().put(slot.getKey(),explicit);
        }
    }

    private static String label(String value) {
        String name = value == null ? "" : value.trim();
        if (name.isEmpty() || name.length() > 100 || name.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("名称须填写 1 至 100 个字符");
        return name;
    }

    private static String fileName(String value, String extension) {
        String name = value == null ? "" : value.trim();
        if (name.length() <= extension.length() || name.length() > 255 || name.matches(".*[\\\\/:*?\"<>|].*")
                || name.chars().anyMatch(Character::isISOControl) || !normalizeFileName(name).endsWith(extension)) {
            throw new IllegalArgumentException("请填写有效的 " + extension + " 文件名：" + name);
        }
        return name;
    }
}
