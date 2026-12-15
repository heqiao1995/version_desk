package com.autopack.controller;

import com.autopack.service.*;
import com.autopack.service.WorkstationModel.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

@RestController @RequestMapping("/api/workstation") @RequiredArgsConstructor
public class WorkstationController {
    private final WorkstationStore workstation;private final PreparedReleaseStore prepared;private final ReleaseBatchService batches;private final ProductionTaskParser productionTaskParser;private final DocumentSyncService documents;
    @GetMapping("/versions") public ResponseEntity<List<Map<String,Object>>> versions(){return ok(workstation.versions());}
    @PostMapping("/versions") public ResponseEntity<Map<String,Object>> register(@RequestBody RegisterRequest request) throws IOException {
        if(request.getToken()==null||request.getToken().isEmpty())throw new IllegalArgumentException("请先生成版本包，再登记到版本发布清单");
        return ok(prepared.use(request.getToken(),file->workstation.register(request.getToken(),file,request.getTaskNos())));
    }
    /** Edits batch, test environment, note and linked tasks of several versions at once. */
    @PutMapping("/versions/batch") public ResponseEntity<List<Map<String,Object>>> updateVersions(@RequestBody VersionBatchRequest request) throws IOException {return ok(workstation.updateVersions(request.getRevision(),request.getUpdates()));}
    @GetMapping("/versions/{id}/changes") public ResponseEntity<Plan> changes(@PathVariable String id){return ok(workstation.preview(id));}
    @PostMapping("/versions/{id}/publish") public ResponseEntity<Map<String,Object>> publish(@PathVariable String id,@RequestBody PublishRequest request) throws IOException {return ok(workstation.publish(id,request));}
    @PostMapping("/versions/{id}/revoke") public ResponseEntity<Map<String,Object>> revoke(@PathVariable String id,@RequestBody RevokeRequest request) throws IOException {return ok(workstation.revoke(id,request.getRevision()));}
    @PostMapping("/versions/{id}/void") public ResponseEntity<Map<String,Object>> voidVersion(@PathVariable String id,@RequestBody RevokeRequest request) throws IOException {return ok(workstation.setVoided(id,request.getRevision(),true));}
    @PostMapping("/versions/{id}/restore") public ResponseEntity<Map<String,Object>> restoreVersion(@PathVariable String id,@RequestBody RevokeRequest request) throws IOException {return ok(workstation.setVoided(id,request.getRevision(),false));}
    @GetMapping("/tasks") public ResponseEntity<Map<String,Object>> productionTasks(){return ok(tasks(workstation.productionTasks()));}
    private Map<String,Object> tasks(Map<String,Object> ledger){Map<String,Object> result=new LinkedHashMap<>(ledger);result.put("sync",documents.status(DocumentSettings.TASKS));return result;}
    /** Task maintenance on the page; changes stay on the page until they are written back to the document. */
    @PostMapping("/tasks") public ResponseEntity<Map<String,Object>> addTask(@RequestBody ProductionTask task) throws IOException {return ok(tasks(workstation.addProductionTask(task)));}
    @PutMapping("/tasks/{id}") public ResponseEntity<Map<String,Object>> updateTask(@PathVariable String id,@RequestBody ProductionTask task) throws IOException {return ok(tasks(workstation.updateProductionTask(id,task)));}
    @PostMapping("/tasks/batch") public ResponseEntity<Map<String,Object>> updateTasks(@RequestBody TaskBatchRequest request) throws IOException {return ok(tasks(workstation.updateProductionTasks(request.getUpdates())));}
    @PostMapping("/tasks/delete") public ResponseEntity<Map<String,Object>> removeTasks(@RequestBody TaskDeleteRequest request) throws IOException {
        return ok(tasks(workstation.removeProductionTasks(request.getIds())));
    }
    @DeleteMapping("/tasks/{id}") public ResponseEntity<Map<String,Object>> removeTask(@PathVariable String id) throws IOException {return ok(tasks(workstation.removeProductionTask(id)));}
    @PostMapping("/tasks/discard") public ResponseEntity<Map<String,Object>> discardTaskEdits() throws IOException {return ok(tasks(workstation.discardProductionTaskEdits()));}
    /** Writes the edits into the configured product management workbook (金山文档 or a server file). */
    @PostMapping("/tasks/write-back") public ResponseEntity<Map<String,Object>> writeBack() throws IOException {
        Map<String,Object> status=documents.writeBack(DocumentSettings.TASKS);
        Map<String,Object> result=new LinkedHashMap<>(workstation.productionTasks());result.put("sync",status);return ok(result);
    }
    /** Fetches the configured product management workbook now and applies it. */
    @PostMapping("/tasks/sync") public ResponseEntity<Map<String,Object>> syncProductionTasks() throws IOException {
        Map<String,Object> status=documents.syncTasks();
        Map<String,Object> result=new LinkedHashMap<>(workstation.productionTasks());result.put("sync",status);result.put("warnings",Collections.emptyList());return ok(result);
    }
    /** Replaces the task list with the scheduled tasks of an uploaded product management workbook. */
    @PostMapping(value="/tasks/import",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) public ResponseEntity<Map<String,Object>> importProductionTasks(@RequestPart("file") MultipartFile file) throws IOException {
        String name=file.getOriginalFilename()==null?"":file.getOriginalFilename();
        if(!name.toLowerCase(Locale.ROOT).endsWith(".xlsx"))throw new IllegalArgumentException("请上传 .xlsx 格式的产品管理表");
        if(file.getSize()>10L*1024*1024)throw new IllegalArgumentException("文件不能超过 10 MB");
        ProductionTaskParser.Result parsed=productionTaskParser.parse(file.getBytes());
        Map<String,Object> result=new LinkedHashMap<>(workstation.replaceProductionTasks(name.replaceAll("^.*[\\\\/]",""),parsed.sheet,parsed.tasks));result.put("sync",documents.status(DocumentSettings.TASKS));result.put("warnings",parsed.warnings);return ok(result);
    }
    @GetMapping("/batches") public ResponseEntity<List<Map<String,Object>>> batches() throws IOException {return ok(batches.view());}
    @PutMapping("/batches/{module}/{batchNo}") public ResponseEntity<Map<String,Object>> saveBatch(@PathVariable String module,@PathVariable String batchNo,@RequestBody Map<String,String> body) throws IOException {return ok(workstation.saveBatch(module,batchNo,body.get("plannedDate")));}
    @PutMapping("/versions/{id}/tasks") public ResponseEntity<Map<String,Object>> versionTasks(@PathVariable String id,@RequestBody Map<String,List<String>> body) throws IOException {return ok(workstation.setVersionTasks(id,body.get("taskNos")));}
    @PutMapping("/versions/{id}/relation") public ResponseEntity<Map<String,Object>> relation(@PathVariable String id,@RequestBody Map<String,String> body) throws IOException {String value=body.get("relation");return ok(workstation.setRelation(id,value==null||value.isEmpty()||value.equals("auto")?null:value));}
    @PostMapping("/versions/delete") public ResponseEntity<Void> deleteVersions(@RequestBody VersionIdsRequest request) throws IOException {workstation.deleteVersions(request.getRevision(),request.getIds());return ResponseEntity.noContent().build();}
    @PostMapping(value="/versions/download",produces="application/zip") public void downloadVersions(@RequestBody VersionIdsRequest request,HttpServletResponse response) throws IOException {workstation.downloadVersions(request.getIds(),response);}
    @DeleteMapping("/versions/{id}") public ResponseEntity<Void> delete(@PathVariable String id,@RequestParam long revision) throws IOException {workstation.delete(id,revision);return ResponseEntity.noContent().build();}
    @GetMapping(value="/versions/{id}/download",produces="application/zip") public void download(@PathVariable String id,HttpServletResponse response) throws IOException {workstation.download(id,response);}
    @GetMapping("/interfaces/{module}") public ResponseEntity<Map<String,Object>> interfaces(@PathVariable String module,@RequestParam(defaultValue="false") boolean includeDeleted){return ok(workstation.summary(module,includeDeleted));}
    /** Field edits on the interface summary; kept in the system only. */
    @PostMapping("/interfaces/{module}/edits") public ResponseEntity<Map<String,Object>> editInterfaces(@PathVariable String module,@RequestBody InterfaceEditRequest request) throws IOException {return ok(workstation.editInterfaces(module,request.getRevision(),request.getEdits()));}
    /** The rows a list page shows after filtering, as an XLSX file. */
    @PostMapping("/export") public ResponseEntity<byte[]> export(@RequestBody ExportRequest request) {
        String name=request.getFileName()==null?"":request.getFileName().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]","").trim();
        if(name.isEmpty())name="导出";if(name.length()>80)name=name.substring(0,80);if(!name.toLowerCase(Locale.ROOT).endsWith(".xlsx"))name+=".xlsx";
        byte[] bytes=com.autopack.util.XlsxTables.build(request.getSheet(),request.getHeaders(),request.getRows());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")).header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(name,StandardCharsets.UTF_8).build().toString()).body(bytes);
    }
    @lombok.Data public static class ExportRequest {private String fileName,sheet;private List<String> headers;private List<List<String>> rows;}
    /** Reads an uploaded sheet back as a table, for import previews on the list pages; nothing is saved. */
    @PostMapping(value="/sheet",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) public ResponseEntity<com.autopack.util.XlsxTables.Table> sheet(@RequestPart("file") MultipartFile file,@RequestParam String key) throws IOException {
        String name=file.getOriginalFilename()==null?"":file.getOriginalFilename();
        if(file.isEmpty()||!name.toLowerCase(Locale.ROOT).endsWith(".xlsx"))throw new IllegalArgumentException("请上传 .xlsx 文件（可先导出再修改）");
        if(file.getSize()>10L*1024*1024)throw new IllegalArgumentException("文件不能超过 10 MB");
        return ok(com.autopack.util.XlsxTables.read(file.getBytes(),key));
    }
    @PostMapping(value="/interfaces/{module}/baseline",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) public ResponseEntity<Map<String,Object>> baseline(@PathVariable String module,@RequestPart("file") MultipartFile file) throws IOException {return ok(workstation.importBaseline(module,file));}
    @PostMapping(value="/interfaces/{module}/imports/preview",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) public ResponseEntity<ImportPlan> importPreview(@PathVariable String module,@RequestPart("file") MultipartFile file) throws IOException {return ok(workstation.prepareImport(module,file));}
    @PostMapping("/interfaces/{module}/imports/{id}/confirm") public ResponseEntity<Map<String,Object>> importConfirm(@PathVariable String module,@PathVariable String id,@RequestBody RevokeRequest request) throws IOException {return ok(workstation.confirmImport(module,id,request.getRevision()));}
    @GetMapping("/interfaces/{module}/imports/{id}/download") public ResponseEntity<byte[]> imported(@PathVariable String module,@PathVariable String id) throws IOException {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")).header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(module+"接口汇总导入.xlsx",StandardCharsets.UTF_8).build().toString()).body(workstation.importedFile(module,id));}
    @GetMapping("/interfaces/{module}/baseline") public ResponseEntity<byte[]> baseline(@PathVariable String module) throws IOException {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")).header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(module+"接口汇总初版.xlsx",StandardCharsets.UTF_8).build().toString()).body(workstation.baseline(module));}
    private <T> ResponseEntity<T> ok(T body){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);}
}
