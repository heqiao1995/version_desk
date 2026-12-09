package com.autopack;

import com.autopack.dto.TsfPackRequest;
import com.autopack.service.TsfPackService;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class TsfPackValidationTest {
    private final TsfPackService service = new TsfPackService();

    private TsfPackRequest request(List<String> modules) {
        return TsfPackRequest.builder().version("T-BPS_V02.0D_SP01").modules(modules).build();
    }

    @Test
    void rejectsMissingEmptyUnknownDuplicateAndMixedModules() {
        for (List<String> modules : Arrays.asList(null, Collections.<String>emptyList(),
                Collections.singletonList("batch"), Collections.<String>singletonList(null),
                Arrays.asList("tbpsd_batch", "tbpsd_batch"), Arrays.asList("tbpsd_batch", "filegw_o"))) {
            assertThrows(IllegalArgumentException.class, () -> service.executeTsfPack(request(modules)));
        }
    }

    @Test
    void rejectsMissingSelectedArtifactRatherThanReturningIncompleteZip() {
        TsfPackRequest request = request(Arrays.asList("tbpsd_batch", "tbpsd_ol"));
        request.setModuleFileContents(Collections.singletonMap("T-BPS-DBSE.zip", "batch"));
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> service.executeTsfPack(request));
        assertTrue(error.getMessage().contains("t20382-linecn-bootstrap.jar"));
    }

    @Test
    void rejectsInvalidNullAndEmptyBase64WithoutFallingBackToText() {
        for (String value : Arrays.asList("not-base64!", "", null)) {
            TsfPackRequest request = request(Collections.singletonList("tbpsd_batch"));
            request.setModuleFiles(Collections.singletonMap("T-BPS-DBSE.zip", value));
            request.setModuleFileContents(Collections.singletonMap("T-BPS-DBSE.zip", "fallback"));
            assertThrows(IllegalArgumentException.class, () -> service.executeTsfPack(request));
        }
    }

    @Test
    void rejectsNullAndEmptyTextArtifacts() {
        for (String value : Arrays.asList("", null)) {
            TsfPackRequest request = request(Collections.singletonList("tbpsd_batch"));
            request.setModuleFileContents(Collections.singletonMap("T-BPS-DBSE.zip", value));
            assertThrows(IllegalArgumentException.class, () -> service.executeTsfPack(request));
        }
    }

    @Test
    void preservesBinaryBytesAndChecksumsAndUsesBase64BeforeText() throws Exception {
        byte[] original = {0, 1, -1, 13, 10, 64};
        TsfPackRequest request = request(Collections.singletonList("tbpsd_batch"));
        request.setModuleFiles(Collections.singletonMap("T-BPS-DBSE.zip", Base64.getEncoder().encodeToString(original)));
        request.setModuleFileContents(Collections.singletonMap("T-BPS-DBSE.zip", "ignored"));
        Map<String, byte[]> entries = ZipTestUtils.entries(service.executeTsfPack(request));
        assertEquals(2, entries.size());
        String artifact = entries.keySet().stream().filter(name -> name.endsWith("/T-BPS-DBSE.zip")).findFirst().get();
        assertEquals("tbpsd-application-batch/T-BPS-DBSE.zip",artifact);
        assertArrayEquals(original, entries.get(artifact));
        StringBuilder md5 = new StringBuilder();
        for (byte b : MessageDigest.getInstance("MD5").digest(original)) { md5.append(String.format("%02x", b & 255)); }
        String manifest = "tsf-package-list.txt";
        assertEquals("tbpsd-application-batch/T-BPS-DBSE.zip:" + md5 + "\n",
                new String(entries.get(manifest), StandardCharsets.UTF_8));
    }
}
