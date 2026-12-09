package com.autopack;

import com.autopack.service.ConfigurationCatalogService;
import com.autopack.util.XlsxWorkbook;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ConfigurationCatalogTest {
    private final ConfigurationCatalogService catalog=new ConfigurationCatalogService(new ObjectMapper());
    ConfigurationCatalogTest() throws Exception { }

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
}
