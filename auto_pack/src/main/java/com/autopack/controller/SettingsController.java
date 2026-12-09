package com.autopack.controller;

import com.autopack.service.DocumentSettings;
import com.autopack.service.DocumentSyncService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.util.*;

/** System settings. "documents" holds where each original document is fetched from, and compares it with the page records. */
@RestController @RequestMapping("/api/settings") @RequiredArgsConstructor
public class SettingsController {
    private final DocumentSettings settings;
    private final DocumentSyncService documents;

    @GetMapping("/documents") public ResponseEntity<List<Map<String,Object>>> list(){return ok(documents.overview());}
    @PutMapping("/documents/{id}") public ResponseEntity<Map<String,Object>> update(@PathVariable String id,@RequestBody DocumentSettings.Update update) throws IOException {settings.update(id,update);return ok(documents.status(id));}
    /** Reads the document and returns its differences from the page records; nothing is written. */
    @PostMapping("/documents/{id}/compare") public ResponseEntity<Map<String,Object>> compare(@PathVariable String id) throws IOException {return ok(documents.compare(id));}
    /** Applies a comparison of the product management workbook. Interface summaries are confirmed through their import endpoint. */
    @PostMapping("/documents/{id}/apply") public ResponseEntity<Map<String,Object>> apply(@PathVariable String id,@RequestBody Map<String,String> body) throws IOException {return ok(documents.apply(id,body.get("token")));}
    private <T> ResponseEntity<T> ok(T body){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);}
}
