package com.autopack.controller;

import com.autopack.service.CloudPushService;
import com.autopack.service.CloudPushSettings;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.util.*;

/** Pushing lists into their original 金山文档: the settings per document, the script to paste, and the push itself. */
@RestController @RequiredArgsConstructor
public class CloudPushController {
    private final CloudPushSettings settings;
    private final CloudPushService push;

    @GetMapping("/api/settings/cloud-push") public ResponseEntity<List<Map<String,Object>>> list(){return ok(settings.views());}
    @PutMapping("/api/settings/cloud-push/{id}") public ResponseEntity<Map<String,Object>> update(@PathVariable String id,@RequestBody CloudPushSettings.Update update) throws IOException {return ok(settings.update(id,update));}
    /** Runs the script without writing: checks the link, token, script version, sheet and header. */
    @PostMapping("/api/settings/cloud-push/{id}/test") public ResponseEntity<Map<String,Object>> test(@PathVariable String id) throws IOException {return ok(push.test(id));}
    @GetMapping(value="/api/settings/cloud-push-script",produces="text/plain;charset=UTF-8") public ResponseEntity<String> script() throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("text/plain;charset=UTF-8")).body(push.script());
    }
    /** {@code dryRun} returns what would be written without changing the document. */
    @PostMapping("/api/workstation/tasks/push") public ResponseEntity<Map<String,Object>> pushTasks(@RequestBody PushRequest request) throws IOException {return ok(push.pushTasks(request.getIds(),request.isDryRun()));}

    @Data public static class PushRequest {private List<String> ids;private boolean dryRun;}
    private <T> ResponseEntity<T> ok(T body){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);}
}
