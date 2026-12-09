package com.autopack.controller;

import com.autopack.dto.TsfPackRequest;
import com.autopack.service.ReleasePackService;
import com.autopack.service.TsfPackService;
import com.autopack.util.TsfArchiveNames;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.validation.Valid;

@Slf4j
@RestController
@RequestMapping("/api/tsf")
@RequiredArgsConstructor
public class TsfPackController {
    private final TsfPackService tsfPackService;
    private final ReleasePackService releasePackService;
    @PostMapping(value = "/pack", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<byte[]> pack(@Valid @RequestBody TsfPackRequest request) {
        log.info("Received TSF pack request: version={}, modules={}", request.getVersion(), request.getModules());
        byte[] zipBytes = releasePackService.exclusive(() -> tsfPackService.executeTsfPack(request));
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_OCTET_STREAM);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(TsfArchiveNames.fileName(request.getVersion())).build());
        return ResponseEntity.ok().headers(headers).body(zipBytes);
    }
}
