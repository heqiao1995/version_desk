package com.autopack;

import com.autopack.service.ReleaseSourceReader;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReleaseSourceReaderTest {
    @TempDir Path workspace;

    @ParameterizedTest
    @ValueSource(strings = {"exe/20261205220000_T-BPS_DFILE_tsf.zip", "exe/tsf/20261205220000_T-BPS_DFILE_tsf.zip",
            "T-BPS_V02.0D_B30/exe/tsf/tsf_T-BPS_V02.0D_B30.zip"})
    void restoresTsfFilesFromCurrentAndPreviouslyRegisteredLayouts(String tsfPath) throws Exception {
        Path release = workspace.resolve("release.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(release))) {
            zip.putNextEntry(new ZipEntry(tsfPath));
            zip.write(ExecutionArchiveReaderTest.zip("tbpsd-application-web/t20382-csptcn-bootstrap.jar", "artifact bytes"));
            zip.closeEntry();
        }
        Files.write(workspace.resolve("release-info.json"), "{\"sourceFiles\":[\"t20382-csptcn-bootstrap.jar\"]}".getBytes(StandardCharsets.UTF_8));
        ReleaseSourceReader reader = new ReleaseSourceReader(new ObjectMapper());
        Path artifact = reader.read(release, "TSF test release", workspace).get("t20382-csptcn-bootstrap.jar");
        assertEquals("artifact bytes", new String(Files.readAllBytes(artifact), StandardCharsets.UTF_8));
    }
}
