package com.autopack.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import static com.autopack.service.WorkstationModel.*;

/**
 * Compares each configured document with what the workstation holds, and applies it on request.
 * Comparing only reads: the differences are kept for 10 minutes under a token, and applying that token writes them.
 * The product management workbook may also sync on a schedule (10:00 and 16:00 by default); interface summaries
 * always go through the review, since they change the production ledger. Tasks edited on the page are written back
 * to the workbook on request, only when the workbook has not changed since the tasks were read from it.
 */
@Slf4j
@Service
public class DocumentSyncService {
    private static final long PENDING_NANOS=10L*60*1000000000;
    private final DocumentSettings settings;
    private final DocumentFetcher fetcher;
    private final ProductionTaskParser taskParser;
    private final WorkstationStore store;
    private final GatewayListService gateway;
    private final ReentrantLock running=new ReentrantLock();
    private final Map<String,Map<String,Object>> lastCheck=new ConcurrentHashMap<>();
    private final Map<String,Pending> pending=new ConcurrentHashMap<>();

    private static final class Pending {
        final String document,baseline;final DocumentFetcher.Fetched fetched;final ProductionTaskParser.Result tasks;final long created=System.nanoTime();
        Pending(String document,String baseline,DocumentFetcher.Fetched fetched,ProductionTaskParser.Result tasks){this.document=document;this.baseline=baseline;this.fetched=fetched;this.tasks=tasks;}
    }

    @Autowired
    public DocumentSyncService(DocumentSettings settings,DocumentFetcher fetcher,ProductionTaskParser taskParser,WorkstationStore store,GatewayListService gateway) {
        this.settings=settings;this.fetcher=fetcher;this.taskParser=taskParser;this.store=store;this.gateway=gateway;
    }
    public DocumentSyncService(DocumentSettings settings,DocumentFetcher fetcher,ProductionTaskParser taskParser,WorkstationStore store) {this(settings,fetcher,taskParser,store,null);}

    public List<Map<String,Object>> overview() {
        List<Map<String,Object>> result=new ArrayList<>();
        for(DocumentSettings.Document document:settings.documents())result.add(status(document.id));
        return result;
    }
    public Map<String,Object> status(String id) {
        Map<String,Object> view=new LinkedHashMap<>(settings.view(id));view.put("lastCheck",lastCheck.get(id));
        DocumentSettings.Document document=settings.document(id);
        if("tasks".equals(document.kind)) {
            Map<String,Object> ledger=store.productionTasks();
            view.put("taskBatchWarnings",ledger.get("taskBatchWarnings"));
            view.put("current",ledger.get("importedAt")==null?null:describe((String)ledger.get("fileName"),(String)ledger.get("importedAt"),(String)ledger.get("source"),(String)ledger.get("commit"),((List<?>)ledger.get("tasks")).size()+" 条任务"));
        } else if(isGateway(document)) {
            GatewayModel.Source source=gateway.list(document.module).getSource();
            view.put("current",source==null?null:describe(source.getName(),source.getImportedAt(),null,null,null));
        } else {
            InterfaceImport latest=store.latestImport(document.module);
            view.put("current",latest==null?null:describe(latest.getName(),latest.getImportedAt(),null,null,null));
        }
        return view;
    }
    private static Map<String,Object> describe(String name,String at,String source,String revision,String size){Map<String,Object> result=new LinkedHashMap<>();result.put("name",name);result.put("at",at);result.put("source",source);result.put("revision",revision);result.put("size",size);return result;}

    private boolean isGateway(DocumentSettings.Document document){return gateway!=null&&document.module!=null&&GatewayListService.isGateway(document.module);}

    /** Fetches the document and returns the differences without writing anything. */
    public Map<String,Object> compare(String id) throws IOException {
        DocumentSettings.Document document=settings.document(id);DocumentSettings.Source source=settings.source(id);
        expire();
        DocumentFetcher.Fetched fetched;
        try{fetched=withLock(()->fetcher.fetch(source));}
        catch(IOException|IllegalArgumentException|IllegalStateException ex){record(id,false,ex.getMessage(),null,null);throw new IllegalArgumentException(ex.getMessage(),ex);}
        Map<String,Object> result=new LinkedHashMap<>();result.put("document",id);result.put("kind",document.kind);
        result.put("fileName",fetched.fileName);result.put("revision",fetched.revision);result.put("fetchedAt",Instant.now().toString());
        if("tasks".equals(document.kind)) {
            ProductionTaskParser.Result parsed=taskParser.parse(fetched.bytes);
            Map<String,Object> diff=taskDiff(currentTasks(),parsed.tasks);result.putAll(diff);result.put("warnings",parsed.warnings);
            TaskLedger ledger=store.taskLedger();
            result.put("localEdits",ledger==null?0:TaskEdits.diff(ledger.getBase(),ledger.getTasks()).get("total"));
            result.put("documentChanged",ledger!=null&&ledger.getBaseHash()!=null&&!ledger.getBaseHash().equals(fetched.hash));
            String token=UUID.randomUUID().toString();pending.put(token,new Pending(id,taskBaseline(),fetched,parsed));result.put("token",token);
            int total=(int)diff.get("addedCount")+(int)diff.get("removedCount")+(int)diff.get("changedCount");
            result.put("same",total==0);
            record(id,true,total==0?"与页面记录一致":"有 "+total+" 处差异",fetched.revision,total);
        } else if(isGateway(document)) {
            // File gateway lists have their own import: the preview is confirmed through the gateway endpoint of the module.
            GatewayModel.Preview plan=gateway.preview(document.module,fetched.fileName,fetched.bytes);
            result.put("plan",plan);int total=plan.getChangeCount();result.put("same",total==0&&!plan.isInitial());result.put("gateway",true);
            record(id,true,plan.isInitial()?"页面尚无清单，可按文档建立":total==0?"与页面记录一致":"有 "+total+" 处差异",fetched.revision,total);
        } else {
            ImportPlan plan=store.prepareImport(document.module,fetched.fileName,fetched.bytes);
            result.put("plan",plan);int total=plan.getAdded()+plan.getUpdated()+plan.getDeleted();result.put("same",total==0&&!plan.isInitial());
            record(id,true,plan.isInitial()?"页面尚无初版，可按文档建立":total==0?"与页面记录一致":"有 "+total+" 处差异",fetched.revision,total);
        }
        return result;
    }

    /** Writes a compared task workbook; interface summaries are confirmed through the interface import endpoint. */
    public Map<String,Object> apply(String id,String token) throws IOException {
        DocumentSettings.Document document=settings.document(id);
        if(!"tasks".equals(document.kind))throw new IllegalArgumentException("接口汇总请在对比结果中确认导入");
        expire();Pending item=token==null?null:pending.get(token);
        if(item==null||!item.document.equals(id))throw new ResponseStatusException(HttpStatus.GONE,"对比结果已过期，请重新对比");
        // The list changed after the comparison (scheduled sync or an upload): applying it would overwrite newer data.
        if(!Objects.equals(item.baseline,taskBaseline())){pending.remove(token);throw new ResponseStatusException(HttpStatus.CONFLICT,"对比之后生产任务已更新，请重新对比");}
        store.replaceProductionTasks(item.fetched.fileName,item.tasks.sheet,item.tasks.tasks,settings.source(id).getType(),item.fetched.revision,item.fetched.hash,item.fetched.hash);
        pending.remove(token);record(id,true,"已按文档更新",item.fetched.revision,0);
        return status(id);
    }

    /** Fetch and apply in one step, for the task page's sync button. */
    public Map<String,Object> syncTasks() throws IOException {
        Map<String,Object> compared=compare(DocumentSettings.TASKS);
        return apply(DocumentSettings.TASKS,(String)compared.get("token"));
    }

    @Scheduled(cron="${autopack.task-sync.cron:0 0 10,16 * * *}")
    public void scheduled() {
        for(DocumentSettings.Document document:settings.documents()) {
            DocumentSettings.Source source=settings.source(document.id);
            if(!source.isAutoSync()||!"tasks".equals(document.kind))continue;
            try {
                DocumentFetcher.Fetched fetched=withLock(()->fetcher.fetch(source));
                if(fetched.hash.equals(store.taskSyncHash())){record(document.id,true,"定时同步：文档没有变化",fetched.revision,0);continue;}
                // Edits not yet written back would be lost: leave the list alone until they are written back or discarded.
                if(store.hasTaskEdits()){record(document.id,true,"定时同步：文档有更新，但页面有未写回的修改，已跳过",fetched.revision,null);continue;}
                ProductionTaskParser.Result parsed=taskParser.parse(fetched.bytes);
                store.replaceProductionTasks(fetched.fileName,parsed.sheet,parsed.tasks,source.getType(),fetched.revision,fetched.hash,fetched.hash);
                record(document.id,true,"定时同步：已更新 "+parsed.tasks.size()+" 条任务",fetched.revision,null);
            } catch(IOException|RuntimeException ex){record(document.id,false,"定时同步失败："+ex.getMessage(),null,null);log.warn("文档 {} 定时同步失败：{}",document.id,ex.getMessage());}
        }
    }

    /**
     * Writes the page's task edits into the product management workbook. Refused when the workbook changed after the
     * tasks were read from it: comparing and applying it first shows those changes.
     */
    public Map<String,Object> writeBack(String id) throws IOException {
        DocumentSettings.Document document=settings.document(id);DocumentSettings.Source source=settings.source(id);
        if(!"tasks".equals(document.kind))throw new IllegalArgumentException("只有产品管理表支持写回");
        if(!DocumentSettings.writable(source.getType()))throw new IllegalArgumentException("当前获取方式不能写回，请在“系统配置 › 文档路径”中改为金山文档或服务器文件");
        TaskLedger ledger=store.taskLedger();
        if(ledger==null||((Integer)TaskEdits.diff(ledger.getBase(),ledger.getTasks()).get("total"))==0)throw new IllegalArgumentException("没有需要写回的修改");
        if(ledger.getBaseHash()==null)throw new ResponseStatusException(HttpStatus.CONFLICT,"当前生产任务来自手动上传，与文档没有对应关系：请先对比文档并按文档更新，再修改和写回");
        String result;
        if(!running.tryLock())throw new IllegalStateException("正在获取其他文档，请稍后再试");
        try {
            DocumentFetcher.Fetched fetched;
            try{fetched=fetcher.fetch(source);}catch(IOException|IllegalArgumentException|IllegalStateException ex){record(id,false,"写回失败："+ex.getMessage(),null,null);throw new IllegalArgumentException(ex.getMessage(),ex);}
            if(!fetched.hash.equals(ledger.getBaseHash())){
                record(id,false,"写回被拒绝：文档在上次获取后已被修改",fetched.revision,null);
                throw new ResponseStatusException(HttpStatus.CONFLICT,"文档在上次获取之后已被修改（"+(fetched.revision==null?"内容不同":fetched.revision)+"），为避免覆盖他人的修改，已拒绝写回。请先对比，确认文档中的变化后再处理。");
            }
            TaskWorkbookWriter.Written written=TaskWorkbookWriter.write(fetched.bytes,ledger,taskParser);
            String revision;
            try{revision=fetcher.replace(source,fetched,written.bytes);}
            catch(DocumentFetcher.ConcurrentChange ex){record(id,false,"写回被拒绝："+ex.getMessage(),null,null);throw new ResponseStatusException(HttpStatus.CONFLICT,ex.getMessage());}
            catch(IOException|IllegalStateException ex){record(id,false,"写回失败："+ex.getMessage(),null,null);throw new IllegalArgumentException("写回失败："+ex.getMessage(),ex);}
            int total=(Integer)TaskEdits.diff(ledger.getBase(),ledger.getTasks()).get("total");
            store.wroteProductionTasks(fetched.fileName,written.parsed.sheet,written.parsed.tasks,source.getType(),revision,DocumentFetcher.sha256(written.bytes));
            result="已写回 "+total+" 处修改";record(id,true,result,revision,0);
            log.info("Production task edits written back to document {} ({} changes, {})",id,total,revision);
        } finally {running.unlock();}
        Map<String,Object> status=status(id);status.put("message",result);return status;
    }

    private String taskBaseline(){Map<String,Object> ledger=store.productionTasks();return ledger.get("importedAt")+"|"+ledger.get("editedAt");}
    private List<ProductionTask> currentTasks(){@SuppressWarnings("unchecked") List<ProductionTask> tasks=(List<ProductionTask>)store.productionTasks().get("tasks");return tasks;}

    /** Matches tasks by number; rows without a real number (such as 待确认任务) are matched by number and name together. */
    static Map<String,Object> taskDiff(List<ProductionTask> before,List<ProductionTask> after) {
        Map<String,ProductionTask> old=index(before),now=index(after);
        List<Map<String,Object>> added=new ArrayList<>(),removed=new ArrayList<>(),changed=new ArrayList<>();
        for(Map.Entry<String,ProductionTask> item:now.entrySet()) {
            ProductionTask previous=old.get(item.getKey());
            if(previous==null){added.add(row(item.getValue()));continue;}
            List<Map<String,String>> fields=new ArrayList<>();
            compare(fields,"批次",previous.getBatchNo(),item.getValue().getBatchNo());compare(fields,"任务名称",previous.getName(),item.getValue().getName());
            compare(fields,"B包时间",previous.getFeatureDate(),item.getValue().getFeatureDate());compare(fields,"SP包时间",previous.getSpDate(),item.getValue().getSpDate());
            compare(fields,"改造内容",previous.getContent(),item.getValue().getContent());
            if(!fields.isEmpty()){Map<String,Object> change=row(item.getValue());change.put("fields",fields);changed.add(change);}
        }
        for(Map.Entry<String,ProductionTask> item:old.entrySet())if(!now.containsKey(item.getKey()))removed.add(row(item.getValue()));
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("currentCount",before.size());result.put("documentCount",after.size());
        result.put("added",added);result.put("removed",removed);result.put("changed",changed);
        result.put("addedCount",added.size());result.put("removedCount",removed.size());result.put("changedCount",changed.size());
        return result;
    }
    private static Map<String,ProductionTask> index(List<ProductionTask> tasks) {
        Map<String,ProductionTask> result=new LinkedHashMap<>();
        for(ProductionTask task:tasks){String key=nz(task.getTaskNo()).matches("[A-Za-z]+-[0-9].*")?task.getTaskNo():nz(task.getTaskNo())+"|"+nz(task.getName());String unique=key;for(int i=2;result.containsKey(unique);i++)unique=key+"#"+i;result.put(unique,task);}
        return result;
    }
    private static void compare(List<Map<String,String>> fields,String label,String before,String after) {
        if(nz(before).equals(nz(after)))return;Map<String,String> field=new LinkedHashMap<>();field.put("field",label);field.put("before",before);field.put("after",after);fields.add(field);
    }
    private static Map<String,Object> row(ProductionTask task){Map<String,Object> row=new LinkedHashMap<>();row.put("batchNo",task.getBatchNo());row.put("taskNo",task.getTaskNo());row.put("name",task.getName());return row;}
    private static String nz(String value){return value==null?"":value.trim();}

    private void record(String id,boolean ok,String message,String revision,Integer differences) {
        Map<String,Object> check=new LinkedHashMap<>();check.put("at",Instant.now().toString());check.put("ok",ok);check.put("message",message);check.put("revision",revision);check.put("differences",differences);
        lastCheck.put(id,check);
    }
    private void expire(){pending.values().removeIf(item->System.nanoTime()-item.created>PENDING_NANOS);while(pending.size()>10)pending.remove(pending.keySet().iterator().next());}

    private interface Fetch {DocumentFetcher.Fetched run() throws IOException;}
    /** One fetch at a time: two pulls of the same clone would collide. */
    private DocumentFetcher.Fetched withLock(Fetch fetch) throws IOException {
        if(!running.tryLock())throw new IllegalStateException("正在获取其他文档，请稍后再试");
        try{return fetch.run();}finally{running.unlock();}
    }
}
