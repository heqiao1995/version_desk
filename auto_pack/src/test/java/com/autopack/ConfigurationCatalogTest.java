package com.autopack;

import com.autopack.service.ConfigurationCatalogService;
import com.autopack.service.SystemSettings;
import com.autopack.util.ReleaseVersion;
import com.autopack.util.XlsxWorkbook;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ConfigurationCatalogTest {
    @TempDir Path directory;
    private ConfigurationCatalogService catalog;
    @BeforeEach void loadCatalog() throws Exception { catalog=new ConfigurationCatalogService(new SystemSettings(directory.toString(), new ObjectMapper())); }

    @Test void allFourModulesHaveBothNodesAndGatewayFilePublishingIsDisabled() throws Exception {
        for(String[] module:new String[][]{{"DFILE","02.0D","6"},{"OFILE","02.0H","8"},{"FILEGD","02.1D","2"},{"FILEGO","02.1H","2"}}) {
            JsonNode definition=catalog.forVersion("T-BPS_V"+module[1]+"_B30");
            assertEquals(module[0],definition.get("module").asText());
            assertEquals(Integer.parseInt(module[2]),definition.get("applicationFiles").size());
            Set<String> nodes=new HashSet<>();for(JsonNode entry:definition.get("applicationFiles")) nodes.add(entry.get("node").asText());
            assertEquals(new HashSet<>(Arrays.asList("fj","fk")),nodes);
            boolean gateway=module[0].startsWith("FILEG");
            assertEquals(!gateway,definition.get("fileLevelEnabled").asBoolean());
            assertEquals(gateway?0:Integer.parseInt(module[2]),definition.get("fileFiles").size());
            if(gateway) assertThrows(IllegalArgumentException.class,()->catalog.template(module[0],"file-info","fj"));
            XlsxWorkbook workbook=new XlsxWorkbook(catalog.template(module[0],"application-info",null));
            assertEquals("配置名称",workbook.rows(workbook.sheetNames().get(0),9).get(0).get(0));
        }
    }

    @Test void catalogOnlyExposesStructuralMetadataAndCannotBeMutatedByCallers() {
        JsonNode definition=catalog.forModule("OFILE");
        assertFalse(definition.toString().contains("DBPASSWORD"));
        assertFalse(definition.toString().contains("v2507"));
        ((com.fasterxml.jackson.databind.node.ObjectNode)definition).put("fileLevelEnabled",false);
        assertTrue(catalog.forModule("OFILE").get("fileLevelEnabled").asBoolean());
        assertThrows(IllegalArgumentException.class,()->catalog.forModule("../DFILE"));
    }

    @Test void fileSlotsMigrateOneShortPublicationNameAndOnlyRetainOneUploadFilename() throws Exception {
        ObjectMapper mapper=new ObjectMapper();
        JsonNode defaultSlot=catalog.forModule("DFILE").path("fileFiles").get(0);
        assertEquals(defaultSlot.get("configName"),defaultSlot.get("publicationConfigName"));
        assertFalse(defaultSlot.has("uploadAliases"));
        String key="DFILE|"+SystemSettings.slot("file",defaultSlot);
        String primary="domestic-fj+log4j2.xml", legacy="发布名称_fj";
        Map<String,Object> old=new HashMap<>();
        old.put("revision",6);
        old.put("uploadNames",Collections.singletonMap(key,Arrays.asList(primary,legacy+".XML","another-legacy.xml")));
        mapper.writeValue(directory.resolve("system-settings.json").toFile(),old);
        SystemSettings migrated=new SystemSettings(directory.toString(),mapper);
        JsonNode spec=migrated.catalog("DFILE").path("fileFiles").get(0);
        assertEquals(primary,spec.path("uploadName").asText());
        assertEquals(legacy,spec.path("publicationConfigName").asText());
        assertFalse(spec.has("uploadAliases"));
        SystemSettings.Values draft=new SystemSettings.Values();draft.setRevision(6);
        draft.getUploadNames().put(key,Arrays.asList(primary,"short.xml"));
        assertThrows(IllegalArgumentException.class,()->migrated.save(draft));
        draft.getUploadNames().put(key,Collections.singletonList("short.xml"));
        assertThrows(IllegalArgumentException.class,()->migrated.save(draft));
        draft.getUploadNames().put(key,Collections.singletonList(primary));
        draft.getPublicationConfigNames().put(key,"invalid.xml");
        assertThrows(IllegalArgumentException.class,()->migrated.save(draft));
        draft.getPublicationConfigNames().clear();
        migrated.save(draft);
        JsonNode persisted=mapper.readTree(directory.resolve("system-settings.json").toFile());
        assertEquals(1,persisted.path("uploadNames").path(key).size());
        assertEquals(legacy,persisted.path("publicationConfigNames").path(key).asText());
        JsonNode reloaded=new SystemSettings(directory.toString(),mapper).catalog("DFILE").path("fileFiles").get(0);
        assertEquals(spec,reloaded);
    }

    @Test void savedNamingRulesAndDisplayLabelsAreAvailableAfterRestart() throws Exception {
        ObjectMapper mapper=new ObjectMapper();
        SystemSettings settings=new SystemSettings(directory.toString(),mapper);
        JsonNode original=settings.catalog("DFILE").path("applicationFiles").get(0);
        String slot="DFILE|"+SystemSettings.slot("application",original);
        SystemSettings.Values change=new SystemSettings.Values();
        change.getModuleNames().put("02.0D","国内文本（显示名）");
        change.getVersionTypeNames().put("B","功能验证版本");
        change.getUploadNames().put(slot,Arrays.asList("配置-FJ.yml","历史名-fj.yml"));
        settings.save(change);
        SystemSettings restarted=new SystemSettings(directory.toString(),mapper);
        JsonNode updated=restarted.catalog("DFILE").path("applicationFiles").get(0);
        assertEquals("配置-FJ.yml",updated.path("uploadName").asText());
        assertEquals("历史名-fj.yml",updated.path("uploadAliases").get(0).asText());
        assertEquals(original.path("archivePath"),updated.path("archivePath"));
        com.autopack.dto.VersionInfo version=restarted.describe(ReleaseVersion.parse("T-BPS_V02.0D_B30"));
        assertEquals("DFILE",version.getModuleEnglishName());
        assertEquals("国内文本（显示名）",version.getModuleName());
        assertEquals("功能验证版本",version.getVersionTypeName());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->restarted.save(change));
        change.setRevision(1);
        change.getUploadNames().put(slot,Arrays.asList("same.yml","SAME.yaml"));
        assertThrows(IllegalArgumentException.class,()->restarted.save(change));
        assertEquals("配置-FJ.yml",restarted.catalog("DFILE").path("applicationFiles").get(0).path("uploadName").asText());
    }
}
