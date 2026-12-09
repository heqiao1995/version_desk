package com.autopack.controller;

import com.autopack.dto.PackRequest;
import com.autopack.dto.PackResponse;
import com.autopack.dto.TsfPackRequest;
import com.autopack.service.PackService;
import com.autopack.service.ReleasePackService;
import com.autopack.service.TsfPackService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.validation.Valid;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** SQL packaging, optionally followed by TSF packaging. */
@Slf4j
@RestController
@RequestMapping("/api/pack")
@RequiredArgsConstructor
public class PackController {
    private final PackService packService;
    private final TsfPackService tsfPackService;
    private final ReleasePackService releasePackService;

    @PostMapping(value = "/execute", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PackResponse> executePack(@Valid @RequestBody PackRequest request) {
        // A busy lock surfaces as 429 through the global handler, outside the per-result error handling below.
        return releasePackService.exclusive(() -> pack(request));
    }

    private ResponseEntity<PackResponse> pack(PackRequest request) {
        List<PackResponse.PackResult> results = new ArrayList<>();
        String activeType = "sql";
        try {
            results.add(success("sql", request.getVersion() + "_sql_" + request.getBatchNo() + ".zip",
                    packService.executePack(request)));
            if (request.getTsfModules() != null && !request.getTsfModules().isEmpty()) {
                activeType = "tsf";
                TsfPackRequest tsf = TsfPackRequest.builder()
                        .version(request.getVersion()).modules(request.getTsfModules())
                        .moduleFiles(request.getTsfModuleFiles())
                        .moduleFileContents(request.getTsfModuleFileContents()).build();
                results.add(success("tsf", com.autopack.util.TsfArchiveNames.fileName(request.getVersion()),
                        tsfPackService.executeTsfPack(tsf)));
            }
            return ResponseEntity.ok(PackResponse.builder().results(results).build());
        } catch (Exception e) {
            HttpStatus status = e instanceof IllegalArgumentException
                    ? HttpStatus.BAD_REQUEST : HttpStatus.INTERNAL_SERVER_ERROR;
            String message = status == HttpStatus.BAD_REQUEST ? e.getMessage() : "Package generation failed";
            log.error("Failed to generate {} package", activeType, e);
            results.add(PackResponse.PackResult.builder()
                    .type(activeType).status("error").errorMessage(message).build());
            // A completed SQL package remains downloadable even if TSF packaging fails.
            return ResponseEntity.status(status).body(PackResponse.builder().results(results).build());
        }
    }

    private PackResponse.PackResult success(String type, String name, byte[] bytes) {
        return PackResponse.PackResult.builder().type(type).fileName(name).fileSize(bytes.length)
                .base64Content(Base64.getEncoder().encodeToString(bytes)).status("success").build();
    }

    @GetMapping("/health")
    public ResponseEntity<String> health() {
        return ResponseEntity.ok("Auto Pack Service is running");
    }
}
