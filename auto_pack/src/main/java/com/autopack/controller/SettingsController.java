package com.autopack.controller;

import com.autopack.service.DocumentSettings;
import com.autopack.service.DocumentSyncService;
import com.autopack.service.SystemSettings;
import com.autopack.service.SystemSettingsWorkbook;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** System settings. "documents" holds where each original document is fetched from, and compares it with the page records. */
@RestController @RequestMapping("/api/settings") @RequiredArgsConstructor
public class SettingsController {
    private final DocumentSettings settings;
    private final DocumentSyncService documents;
    private final SystemSettings system;
    private final SystemSettingsWorkbook workbook;

    @GetMapping("/system") public ResponseEntity<Map<String,Object>> system(){return ok(system.view());}
    @PutMapping("/system") public ResponseEntity<Map<String,Object>> updateSystem(@RequestBody SystemSettings.Values update) throws IOException {return ok(system.save(update));}
    @GetMapping("/system/template")
    public ResponseEntity<byte[]> systemTemplate(@RequestParam(value = "scope", required = false) String scope) {
        SystemSettingsWorkbook.Scope table = SystemSettingsWorkbook.Scope.fromParameter(scope);
        return spreadsheet(table.title() + "导入模板.xlsx", workbook.template());
    }
    @GetMapping("/system/export")
    public ResponseEntity<byte[]> exportSystem(@RequestParam(value = "scope", required = false) String scope) {
        SystemSettingsWorkbook.Scope table = SystemSettingsWorkbook.Scope.fromParameter(scope);
        return spreadsheet(table.title() + ".xlsx", workbook.export(table));
    }
    @PostMapping(value="/system/import/preview",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Map<String,Object>> previewSystemImport(@RequestPart("file") MultipartFile file,
            @RequestParam(value = "scope", required = false) String scope) throws IOException {
        return ok(workbook.preview(file, SystemSettingsWorkbook.Scope.fromParameter(scope)));
    }

    private ResponseEntity<byte[]> spreadsheet(String name,byte[] content) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(name,StandardCharsets.UTF_8).build().toString()).body(content);
    }

    @GetMapping("/documents") public ResponseEntity<List<Map<String,Object>>> list(){return ok(documents.overview());}
    @PutMapping("/documents/{id}") public ResponseEntity<Map<String,Object>> update(@PathVariable String id,@RequestBody DocumentSettings.Update update) throws IOException {settings.update(id,update);return ok(documents.status(id));}
    /** Reads the document and returns its differences from the page records; nothing is written. */
    @PostMapping("/documents/{id}/compare") public ResponseEntity<Map<String,Object>> compare(@PathVariable String id) throws IOException {return ok(documents.compare(id));}
    /** Applies a comparison of the product management workbook. Interface summaries are confirmed through their import endpoint. */
    @PostMapping("/documents/{id}/apply") public ResponseEntity<Map<String,Object>> apply(@PathVariable String id,@RequestBody Map<String,String> body) throws IOException {return ok(documents.apply(id,body.get("token")));}
    private <T> ResponseEntity<T> ok(T body){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);}
}
