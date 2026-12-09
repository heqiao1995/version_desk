package com.autopack;

import com.autopack.dto.PackRequest;
import com.autopack.dto.TsfPackRequest;
import com.autopack.dto.VersionInfo;
import com.autopack.enums.ModuleType;
import com.autopack.enums.TsfModuleType;
import com.autopack.enums.VersionType;
import com.autopack.service.*;
import com.autopack.util.ReleaseVersion;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ReleaseVersionTest {
    @Test
    void parsesEveryModuleCategoryAndIntegerOrDecimalWithoutLosingDigits() {
        String[] names = {"国内文本上下传", "海外文本上下传", "国内文件网关", "海外文件网关"};
        String[] english = {"DFILE", "OFILE", "FILEGD", "FILEGO"};
        String[] categories = {"功能测试版本", "正式版本", "BUG修复版本/补丁版本"};
        for (ModuleType module : ModuleType.values()) {
            for (VersionType type : VersionType.values()) {
                for (String number : Arrays.asList("30", "30.1", "01", "30.10")) {
                    String version = "T-BPS_V" + module.getCode() + "_" + type.name() + number;
                    VersionInfo info = ReleaseVersion.parse(version);
                    assertEquals(version, info.getVersion());
                    assertEquals("T-BPS", info.getProductName());
                    assertEquals(module.getCode(), info.getModuleCode());
                    assertEquals(names[module.ordinal()], info.getModuleName());
                    assertEquals(english[module.ordinal()], info.getModuleEnglishName());
                    assertEquals(type.name(), info.getVersionType());
                    assertEquals(categories[type.ordinal()], info.getVersionTypeName());
                    assertEquals(number, info.getVersionNumber());
                    assertEquals("T-BPS_V" + module.getCode() + "_" + type.name() + number.split("\\.")[0],
                            info.getBaseVersion());
                    assertEquals(number.contains(".") ? number.split("\\.")[1] : null, info.getSupplementNumber());
                }
            }
        }
    }

    @Test
    void rejectsUnsupportedProductModuleCategoryAndMalformedNumbers() {
        for (String version : Arrays.asList(null, "", "V02.0D_SP01", "T-BPS_V02.0D_B30.1/../x",
                "OTHER_V02.0D_B30", "T-BPS_V02.2D_B30", "T-BPS_V02.0D_RC30", "t-bps_V02.0D_B30",
                "T-BPS_V02.0D_b30", "T-BPS_V02.0D_B", "T-BPS_V02.0D_B-1", "T-BPS_V02.0D_B+1",
                "T-BPS_V02.0D_B.1", "T-BPS_V02.0D_B30.", "T-BPS_V02.0D_B30.1.2",
                " T-BPS_V02.0D_B30", "T-BPS_V02.0D_B30\n", "T-BPS_V02.0D_B３０")) {
            assertThrows(IllegalArgumentException.class, () -> ReleaseVersion.parse(version), String.valueOf(version));
        }
    }

    @Test
    void sqlRejectsConflictingModuleRatherThanGeneratingWrongInstallScript() {
        PackService service = new PackService(new SqlTypeClassifier(), new InstallScriptGenerator());
        PackRequest request = PackRequest.builder().version("T-BPS_V02.0D_B30.1")
                .batchNo("B1").moduleType("02.1D").build();
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.executePack(request))
                .getMessage().contains("moduleType 与版本号中的模块不一致"));
    }

    @Test
    void eachTsfComponentAcceptsOnlyItsVersionModule() {
        TsfPackService service = new TsfPackService();
        for (TsfModuleType component : TsfModuleType.values()) {
            for (ModuleType module : ModuleType.values()) {
                TsfPackRequest request = TsfPackRequest.builder().version("T-BPS_V" + module.getCode() + "_PTF30.1")
                        .modules(Collections.singletonList(component.getCode()))
                        .moduleFiles(Collections.singletonMap(component.getArtifactName(), "YWJj")).build();
                if (module.getEnglishName().equals(component.getRootDirSuffix())) {
                    assertTrue(service.executeTsfPack(request).length > 0);
                } else {
                    assertTrue(assertThrows(IllegalArgumentException.class, () -> service.executeTsfPack(request))
                            .getMessage().contains("TSF 组件与版本号中的模块不一致"));
                }
            }
        }
    }
}
