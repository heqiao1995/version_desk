package com.autopack.controller;

import com.autopack.service.GatewayListService;
import com.autopack.service.GatewayModel.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** The interface list of a file gateway module (FILEGD / FILEGO): read, import a workbook after a preview, edit records, download the imported workbook. */
@RestController @RequestMapping("/api/workstation/gateway/{module}") @RequiredArgsConstructor
public class GatewayController {
    private final GatewayListService gateway;
    private static final MediaType XLSX=MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    @GetMapping public ResponseEntity<GatewayState> list(@PathVariable String module){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(gateway.list(module));}
    @PostMapping("/imports/preview") public ResponseEntity<Preview> preview(@PathVariable String module,@RequestParam("file") MultipartFile file) throws IOException {
        if(file==null||file.isEmpty()||file.getSize()>10L*1024*1024)throw new IllegalArgumentException("文件网关清单须为非空 XLSX，且不能超过 10 MB");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(gateway.preview(module,file.getOriginalFilename(),file.getBytes()));
    }
    @PostMapping("/imports/{token}/confirm") public ResponseEntity<GatewayState> confirm(@PathVariable String module,@PathVariable String token,@RequestBody ConfirmRequest request) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(gateway.confirm(module,token,request.getRevision()));
    }
    @PostMapping("/edits") public ResponseEntity<GatewayState> edit(@PathVariable String module,@RequestBody EditRequest request) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(gateway.edit(module,request.getRevision(),request.getEdits()));
    }
    /** The imported workbook: the current one, or an earlier import by id. */
    @GetMapping("/source") public ResponseEntity<byte[]> source(@PathVariable String module,@RequestParam(required=false) String id) throws IOException {
        byte[] body=gateway.source(module,id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(gateway.sourceName(module,id),StandardCharsets.UTF_8).build().toString()).body(body);
    }
}
