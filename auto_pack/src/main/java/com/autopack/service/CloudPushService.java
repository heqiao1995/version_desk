package com.autopack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.util.StreamUtils;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import static com.autopack.service.WorkstationModel.*;

/**
 * Pushes list records into their original 金山文档 through the VersionDesk AirScript. The script finds the sheet and
 * header row by name, matches rows by the key column and writes only the cells that differ, so the document's sheets,
 * columns and formatting stay as they are. Records it cannot find are appended below the data. Nothing in the system
 * changes; pushing a dry run first shows what would be written.
 */
@Service @RequiredArgsConstructor
public class CloudPushService {
    static final int MAX_ROWS=5000;
    private final CloudPushSettings settings;
    private final AirScriptClient client;
    private final WorkstationStore store;
    private final ObjectMapper mapper;
    private final ReentrantLock running=new ReentrantLock();

    /** The script the user pastes into the document as a shared AirScript 2.0 script. */
    public String script() throws IOException {
        try(InputStream input=new ClassPathResource("cloud-push/versiondesk-push.js").getInputStream()){return StreamUtils.copyToString(input,StandardCharsets.UTF_8);}
    }

    /** Checks the webhook, token and script, and that the document has the sheet and header the list needs; writes nothing. */
    public Map<String,Object> test(String id) throws IOException {
        ObjectNode argv=argv(id);argv.put("action","ping");argv.put("dryRun",true);
        JsonNode result=call(id,argv,true);
        Map<String,Object> view=new LinkedHashMap<>();
        view.put("sheet",result.path("sheet").asText());view.put("headerRow",result.path("headerRow").asInt());view.put("records",result.path("records").asInt());
        view.put("missing",mapper.convertValue(result.path("missing"),List.class));
        return view;
    }

    /** Pushes the given production tasks (in page order) into the product management workbook. */
    public Map<String,Object> pushTasks(List<String> ids,boolean dryRun) throws IOException {
        if(ids==null||ids.isEmpty())throw new IllegalArgumentException("没有要推送的任务");
        if(ids.size()>MAX_ROWS)throw new IllegalArgumentException("一次最多推送 "+MAX_ROWS+" 条任务");
        TaskLedger ledger=store.taskLedger();
        Map<String,ProductionTask> byId=new HashMap<>();if(ledger!=null)for(ProductionTask task:ledger.getTasks())byId.put(task.getId(),task);
        ObjectNode argv=argv(DocumentSettings.TASKS);argv.put("action","push");argv.put("dryRun",dryRun);
        ArrayNode rows=argv.putArray("rows");List<String> noKey=new ArrayList<>();Set<String> seen=new HashSet<>();
        for(String id:ids) {
            ProductionTask task=byId.get(id);
            if(task==null)throw new IllegalArgumentException("任务已不存在，请刷新页面后重试");
            if(!seen.add(id))continue;
            if(TaskEdits.nz(task.getTaskNo()).isEmpty()){noKey.add(TaskEdits.nz(task.getName()));continue;}
            ObjectNode row=rows.addObject();String[] values=TaskEdits.values(task);
            for(int i=0;i<values.length;i++) {
                Object value=TaskWorkbookWriter.cell(TaskEdits.FIELDS[i],values[i]);
                if(value instanceof Long)row.put(TaskEdits.FIELDS[i],(Long)value);else if(value!=null)row.put(TaskEdits.FIELDS[i],value.toString());
            }
        }
        if(rows.size()==0)throw new IllegalArgumentException("勾选的任务都没有任务编号，无法在文档中定位");
        JsonNode result=call(DocumentSettings.TASKS,argv,dryRun);
        Map<String,Object> view=summary(result,dryRun);view.put("withoutKey",noKey);
        if(!dryRun)settings.recordPush(DocumentSettings.TASKS,true,message(view));
        return view;
    }

    /** Tells the script which sheet, header and columns the list uses in its original document. */
    private ObjectNode argv(String id) {
        ObjectNode argv=mapper.createObjectNode();argv.put("protocol",AirScriptClient.PROTOCOL);
        if(DocumentSettings.TASKS.equals(id)) {
            TaskLedger ledger=store.taskLedger();ArrayNode sheets=argv.putArray("sheets");
            Set<String> names=new LinkedHashSet<>();if(ledger!=null&&ledger.getSheet()!=null)names.add(ledger.getSheet());names.addAll(ProductionTaskParser.SHEETS);
            names.forEach(sheets::add);
            argv.putArray("required").add(ProductionTaskParser.NO).add(ProductionTaskParser.NAME);
            argv.put("key",ProductionTaskParser.NO);
            ArrayNode columns=argv.putArray("columns");for(String field:TaskEdits.FIELDS)columns.add(field);
            return argv;
        }
        throw new IllegalArgumentException("这份文档暂不支持推送到云文档："+id);
    }

    private JsonNode call(String id,ObjectNode argv,boolean dryRun) throws IOException {
        CloudPushSettings.Target target=settings.target(id);
        if(!CloudPushSettings.configured(target))throw new IllegalArgumentException("还没有配置云文档推送：请在“系统配置 › 文档路径”的产品管理表中填写 webhook 链接和脚本令牌");
        if(!running.tryLock())throw new IllegalStateException("正在推送，请稍后再试");
        try{return client.run(target.getWebhook(),target.getToken(),argv);}
        catch(IOException ex){if(!dryRun)settings.recordPush(id,false,"推送失败："+ex.getMessage());throw new IllegalArgumentException(ex.getMessage());}
        finally{running.unlock();}
    }

    @SuppressWarnings("unchecked")
    private Map<String,Object> summary(JsonNode result,boolean dryRun) {
        Map<String,Object> view=new LinkedHashMap<>();
        view.put("dryRun",dryRun);view.put("sheet",result.path("sheet").asText());view.put("headerRow",result.path("headerRow").asInt());
        view.put("updatedRows",result.path("updatedRows").asInt());view.put("updatedCells",result.path("updatedCells").asInt());
        view.put("appendedRows",result.path("appendedRows").asInt());view.put("unchanged",result.path("unchanged").asInt());
        for(String list:Arrays.asList("missing","updated","appended","skipped","duplicates"))view.put(list,result.has(list)?mapper.convertValue(result.get(list),List.class):Collections.emptyList());
        return view;
    }
    private static String message(Map<String,Object> view) {
        return "已推送到“"+view.get("sheet")+"”：更新 "+view.get("updatedRows")+" 行（"+view.get("updatedCells")+" 个单元格），追加 "+view.get("appendedRows")+" 行，"+view.get("unchanged")+" 行无变化";
    }
}
