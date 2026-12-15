package com.autopack.controller;

import com.autopack.service.ReleasePackService;
import com.autopack.service.ReleaseMergeService;
import com.autopack.service.PreparedReleaseStore;
import com.autopack.service.ReleaseControllerSupport;
import com.autopack.dto.FlowValidationResult;
import lombok.Data;
import com.autopack.util.ConfigurationUploadBinder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import java.io.IOException;
import java.util.Map;
import java.util.List;
import javax.servlet.http.HttpServletResponse;

/** Same-origin multipart API for the release workspace. Existing JSON APIs remain available. */
@RestController
@RequestMapping("/api/release")
@RequiredArgsConstructor
public class ReleaseController {
    private final ReleasePackService releasePackService;
    private final PreparedReleaseStore preparedReleases;
    private final ReleaseMergeService mergeService;

    @PostMapping(value = "/pack", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = "application/zip")
    public void pack(@RequestParam("version") String version,
                                       @RequestParam("batchNo") String batchNo,
                                       @RequestParam(value="environment",required=false) String environment,
                                       @RequestPart(value="executionArchive",required=false) MultipartFile executionArchive,
                                       @RequestPart(value="deployFlow",required=false) MultipartFile deployFlow,
                                       @RequestParam(value="configurationVersion",required=false) String configurationVersion,
                                       MultipartHttpServletRequest request,HttpServletResponse response) throws IOException {
        try (ReleasePackService.ReleaseFile file=releasePackService.packToFile(version,batchNo,environment,executionArchive,deployFlow,ConfigurationUploadBinder.read(request,configurationVersion))) {
            ReleaseControllerSupport.write(file,response);
        }
    }

    @PostMapping(value="/prepare",consumes=MediaType.MULTIPART_FORM_DATA_VALUE,produces=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String,Object>> prepare(@RequestParam("version") String version,@RequestParam("batchNo") String batchNo,
            @RequestParam(value="environment",required=false) String environment,@RequestPart(value="executionArchive",required=false) MultipartFile executionArchive,
            @RequestPart(value="deployFlow",required=false) MultipartFile deployFlow,
            @RequestPart(value="supplements",required=false) List<MultipartFile> supplements,
            @RequestParam(value="sourceRemovals",required=false) String sourceRemovals,
            @RequestParam(value="configurationVersion",required=false) String configurationVersion,MultipartHttpServletRequest request) throws IOException {
        ReleasePackService.ReleaseFile file=releasePackService.prepare(version,batchNo,environment,executionArchive,deployFlow,ConfigurationUploadBinder.read(request,configurationVersion),supplements,sourceRemovals);
        try { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(preparedReleases.put(file)); }
        catch (IOException | RuntimeException ex) { file.close(); throw ex; }
    }

    /** Merges registered B versions of one batch into an SP package; the result is a prepared release like /prepare. */
    @PostMapping(value="/merge",consumes=MediaType.APPLICATION_JSON_VALUE,produces=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String,Object>> merge(@RequestBody ReleaseMergeService.Request request) throws IOException {
        ReleaseMergeService.Result result=mergeService.merge(request.getVersion(),request.getVersionIds());
        try {
            Map<String,Object> body=new java.util.LinkedHashMap<>(preparedReleases.put(result.getFile()));
            body.put("merge",result.getSummary());
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
        } catch (IOException | RuntimeException ex) { result.getFile().close(); throw ex; }
    }

    @PostMapping(value="/prepared/{token}/supplement",consumes=MediaType.MULTIPART_FORM_DATA_VALUE,produces=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String,Object>> supplement(@PathVariable String token,@RequestPart("supplements") List<MultipartFile> supplements) throws IOException {
        ReleasePackService.ReleaseFile file=preparedReleases.use(token,base->releasePackService.supplement(base,supplements));
        try { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(preparedReleases.put(file)); }
        catch(IOException|RuntimeException ex){file.close();throw ex;}
    }

    @GetMapping(value="/prepared/{token}",produces=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String,Object>> prepared(@PathVariable String token) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(preparedReleases.describe(token));
    }

    @Data public static class RemoveFilesRequest { private List<String> names; }
    @PostMapping(value="/prepared/{token}/remove-files",consumes=MediaType.APPLICATION_JSON_VALUE,produces=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String,Object>> removeFiles(@PathVariable String token,@RequestBody RemoveFilesRequest request) throws IOException {
        ReleasePackService.ReleaseFile file=preparedReleases.use(token,base->releasePackService.removeFiles(base,request.getNames()));
        try {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(preparedReleases.put(file));}
        catch(IOException|RuntimeException ex){file.close();throw ex;}
    }

    @GetMapping(value="/prepared/{token}/download",produces="application/zip")
    public void download(@PathVariable String token,HttpServletResponse response) throws IOException { preparedReleases.download(token,response); }

    @DeleteMapping("/prepared/{token}")
    public ResponseEntity<Void> discard(@PathVariable String token) throws IOException { preparedReleases.remove(token); return ResponseEntity.noContent().build(); }

    @PostMapping(value="/deployflow/validate",consumes=MediaType.MULTIPART_FORM_DATA_VALUE,produces=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<FlowValidationResult> validateFlow(@RequestParam("version") String version,
            @RequestParam("batchNo") String batchNo,@RequestParam(value="environment",required=false) String environment,
            @RequestPart(value="executionArchive",required=false) MultipartFile executionArchive,
            @RequestPart(value="deployFlow",required=false) MultipartFile deployFlow,
            @RequestParam(value="configurationVersion",required=false) String configurationVersion,MultipartHttpServletRequest request) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(releasePackService.validateFlow(version,batchNo,environment,executionArchive,deployFlow,ConfigurationUploadBinder.read(request,configurationVersion)));
    }
}
