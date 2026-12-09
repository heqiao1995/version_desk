package com.autopack;

import com.autopack.dto.TsfPackRequest;
import com.autopack.enums.ModuleType;
import com.autopack.enums.TsfModuleType;
import com.autopack.service.TsfPackService;
import com.autopack.util.TsfArchiveNames;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class TsfArchiveNamesTest {
    @TempDir Path temp;
    @Test void timestampFilenameUsesShanghaiGenerationTimeAndModuleEnglishName() {
        Clock clock=Clock.fixed(Instant.parse("2026-12-05T14:00:00Z"),ZoneOffset.UTC);
        for(ModuleType module:ModuleType.values()) {
            assertEquals("20261205220000_T-BPS_"+module.getEnglishName()+"_tsf.zip",
                    TsfArchiveNames.fileName("T-BPS_V"+module.getCode()+"_B99.1",clock));
        }
        assertThrows(IllegalArgumentException.class,()->TsfArchiveNames.fileName("not-a-version",clock));
    }
    @Test void diskAndLegacyBytePackagesPutComponentsAndChecksumListDirectlyAtRoot() throws Exception {
        TsfPackService service=new TsfPackService();byte[] bytes="same-artifact-bytes".getBytes(StandardCharsets.UTF_8);
        for(ModuleType module:ModuleType.values()) {
            TsfModuleType component=Arrays.stream(TsfModuleType.values()).filter(c->c.getRootDirSuffix().equals(module.getEnglishName())).findFirst().get();
            String version="T-BPS_V"+module.getCode()+"_SP1";
            Path artifact=temp.resolve(module.getEnglishName()+"-artifact"),zip=temp.resolve(module.getEnglishName()+".zip");Files.write(artifact,bytes);
            service.writeTsfFiles(version,Collections.singletonList(component),Collections.singletonMap(component.getArtifactName(),artifact),zip);
            Map<String,byte[]> disk=ZipTestUtils.entries(Files.readAllBytes(zip));
            Map<String,byte[]> legacy=ZipTestUtils.entries(service.executeTsfPack(TsfPackRequest.builder().version(version)
                    .modules(Collections.singletonList(component.getCode())).moduleFiles(Collections.singletonMap(component.getArtifactName(),Base64.getEncoder().encodeToString(bytes))).build()));
            String path=component.getFolderName()+"/"+component.getArtifactName();
            assertEquals(new HashSet<>(Arrays.asList(path,"tsf-package-list.txt")),disk.keySet());assertEquals(disk.keySet(),legacy.keySet());
            for(String entry:disk.keySet())assertArrayEquals(disk.get(entry),legacy.get(entry));
            assertTrue(new String(disk.get("tsf-package-list.txt"),StandardCharsets.UTF_8).startsWith(path+":"));
        }
    }
}
