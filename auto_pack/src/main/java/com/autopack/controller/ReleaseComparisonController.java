package com.autopack.controller;

import com.autopack.service.ComparisonVersions;
import com.autopack.service.ReleaseComparisonService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;

@RestController
@RequestMapping("/api/workstation/comparisons")
@RequiredArgsConstructor
public class ReleaseComparisonController {
    private final ComparisonVersions versions;
    private final ReleaseComparisonService service;

    @GetMapping("/options")
    public ResponseEntity<Map<String,Object>> options() { return ok(versions.options()); }

    @PostMapping(value="/manual",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Map<String,Object>> manual(@RequestParam String versionId, @RequestPart("file") MultipartFile file) throws IOException {
        return ok(service.manual(versionId,file));
    }

    @Data public static class Pair { private String versionId, previousId; }
    @PostMapping("/supplement")
    public ResponseEntity<Map<String,Object>> supplement(@RequestBody Pair pair) throws IOException {
        return ok(service.supplement(pair.getVersionId(),pair.getPreviousId()));
    }

    @Data public static class Choices { private Map<String,String> choices; }
    @PostMapping("/{token}/build")
    public ResponseEntity<Map<String,Object>> build(@PathVariable String token,@RequestBody Choices request) throws IOException {
        return ok(service.build(token,request.getChoices()));
    }

    @GetMapping("/{token}/outputs/{outputId}/download")
    public void download(@PathVariable String token,@PathVariable String outputId,HttpServletResponse response) throws IOException {
        service.download(token,outputId,response);
    }

    @DeleteMapping("/{token}")
    public ResponseEntity<Void> discard(@PathVariable String token) {
        service.discard(token); return ResponseEntity.noContent().build();
    }

    private ResponseEntity<Map<String,Object>> ok(Map<String,Object> body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
