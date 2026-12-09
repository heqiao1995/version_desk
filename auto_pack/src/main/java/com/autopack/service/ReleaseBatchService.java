package com.autopack.service;

import com.autopack.dto.VersionInfo;
import com.autopack.util.ReleaseFiles;
import com.autopack.util.ReleaseVersion;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static com.autopack.service.WorkstationModel.*;

/**
 * Builds the per-batch view used by the merge page: the chain of feature-test (B) versions, how each supplement relates
 * to the version before it, and which versions a merge skips.
 *
 * <p>A supplement is an increment when it shares no changed file with the previous version, or the user said so. When
 * a same-named file differs, the differences are shown and the user decides: "increment" keeps both versions, while
 * "override" means the supplement carries the full content and the previous version is not deployed (and not merged).
 */
@Service
@RequiredArgsConstructor
public class ReleaseBatchService {
    private final WorkstationStore store;
    private final ReleaseSourceReader reader;

    private static final class Link {
        Version version;Path release;int major,supplement;
    }

    public List<Map<String,Object>> view() throws IOException {
        List<Version> all=store.versionList();Map<String,Batch> meta=store.batchMeta();
        TaskLedger ledger=store.taskLedger();List<ProductionTask> tasks=ledger==null?new ArrayList<>():ledger.getTasks();
        Map<String,List<Version>> groups=new LinkedHashMap<>();
        for(Version version:all)groups.computeIfAbsent(version.getModule()+"|"+version.getBatchNo(),key->new ArrayList<>()).add(version);
        List<Map<String,Object>> result=new ArrayList<>();
        for(Map.Entry<String,List<Version>> group:groups.entrySet())result.add(batch(group.getValue(),meta.get(group.getKey()),tasks));
        result.sort(Comparator.comparing((Map<String,Object> item)->item.get("merged")!=null)
                .thenComparing(item->item.get("plannedDate")==null?"9999-99-99":(String)item.get("plannedDate"))
                .thenComparing(item->(String)item.get("batchNo"),Comparator.reverseOrder()));
        return result;
    }

    /** Pending or skipped state of the given versions, for the merge to refuse what the page would also refuse. */
    public Map<String,Map<String,Object>> nodes(String module,String batchNo) throws IOException {
        Map<String,Map<String,Object>> byId=new HashMap<>();
        for(Map<String,Object> batch:view())if(module.equals(batch.get("module"))&&batchNo.equals(batch.get("batchNo"))) {
            @SuppressWarnings("unchecked") List<Map<String,Object>> versions=(List<Map<String,Object>>)batch.get("versions");
            for(Map<String,Object> node:versions)byId.put((String)node.get("id"),node);
        }
        return byId;
    }

    /**
     * The batch's production tasks: tasks of the ledger with this batch number, then tasks of other batches that
     * versions of this batch are linked to, then linked numbers no longer in the ledger.
     */
    private static List<Map<String,Object>> batchTasks(String batchNo,List<Version> versions,List<ProductionTask> ledger) {
        Map<String,Map<String,Object>> result=new LinkedHashMap<>();
        for(ProductionTask task:ledger)if(batchNo.equals(task.getBatchNo())&&task.getTaskNo()!=null&&!result.containsKey(task.getTaskNo()))result.put(task.getTaskNo(),task(task,true));
        Set<String> linked=new LinkedHashSet<>();for(Version version:versions)linked.addAll(version.getTaskNos());
        for(String no:linked)if(!result.containsKey(no)) {
            ProductionTask found=null;for(ProductionTask task:ledger)if(no.equals(task.getTaskNo())){found=task;break;}
            if(found!=null)result.put(no,task(found,false));
            else{Map<String,Object> missing=new LinkedHashMap<>();missing.put("no",no);missing.put("name",null);missing.put("batchNo",null);missing.put("inBatch",false);missing.put("deleted",true);result.put(no,missing);}
        }
        return new ArrayList<>(result.values());
    }
    private static Map<String,Object> task(ProductionTask task,boolean inBatch){Map<String,Object> item=new LinkedHashMap<>();item.put("no",task.getTaskNo());item.put("name",task.getName());item.put("batchNo",task.getBatchNo());item.put("inBatch",inBatch);item.put("deleted",false);return item;}

    private Map<String,Object> batch(List<Version> versions,Batch meta,List<ProductionTask> ledger) throws IOException {
        Version first=versions.get(0);List<Link> chain=new ArrayList<>();List<String> merged=new ArrayList<>();
        for(Version version:versions) {
            if(version.getVoidedAt()!=null)continue;
            VersionInfo info;try{info=ReleaseVersion.parse(version.getVersion());}catch(RuntimeException ex){continue;}
            if("SP".equals(info.getVersionType())){merged.add(version.getVersion());continue;}
            if(!"B".equals(info.getVersionType()))continue;
            Link link=new Link();link.version=version;String[] parts=info.getVersionNumber().split("\\.");
            link.major=Integer.parseInt(parts[0]);link.supplement=parts.length>1?Integer.parseInt(parts[1]):0;chain.add(link);
        }
        chain.sort(Comparator.<Link>comparingInt(link->link.major).thenComparingInt(link->link.supplement)
                .thenComparing(link->link.version.getCreatedAt()==null?"":link.version.getCreatedAt()));
        List<String> ids=new ArrayList<>();for(Link link:chain)ids.add(link.version.getId());
        List<Map<String,Object>> nodes=ids.isEmpty()?new ArrayList<>():store.withVersions(ids,sources->{
            for(int i=0;i<chain.size();i++)chain.get(i).release=sources.get(i).getRelease();
            return analyze(chain);
        });
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("module",first.getModule());result.put("batchNo",first.getBatchNo());
        result.put("plannedDate",meta==null?null:meta.getPlannedDate());result.put("tasks",batchTasks(first.getBatchNo(),versions,ledger));
        result.put("versions",nodes);
        int pending=0,skipped=0;for(Map<String,Object> node:nodes){if("pending".equals(node.get("relation")))pending++;if(Boolean.TRUE.equals(node.get("skipped")))skipped++;}
        result.put("pendingCount",pending);result.put("skippedCount",skipped);
        result.put("mergedVersions",merged);result.put("merged",merged.isEmpty()?null:String.join("、",merged));
        return result;
    }

    private List<Map<String,Object>> analyze(List<Link> chain) throws IOException {
        List<Map<String,Object>> nodes=new ArrayList<>();Path workspace=Files.createTempDirectory("auto-pack-release-batch-");
        try {
            Map<String,Path> previousFiles=null;String previousError=null;
            for(int i=0;i<chain.size();i++) {
                Version version=chain.get(i).version;Map<String,Object> node=new LinkedHashMap<>();
                node.put("id",version.getId());node.put("version",version.getVersion());node.put("createdAt",version.getCreatedAt());
                node.put("published",version.isPublished());node.put("taskNos",version.getTaskNos());node.put("skipped",false);
                Map<String,Path> files=null;String error=null;
                try{files=reader.read(chain.get(i).release,version.getVersion(),workspace);}catch(IllegalArgumentException ex){error=ex.getMessage();}
                List<Map<String,Object>> conflicts=new ArrayList<>();
                if(i>0) {
                    node.put("predecessor",chain.get(i-1).version.getVersion());
                    if(error==null&&previousError==null&&files!=null&&previousFiles!=null)conflicts=compare(previousFiles,files);
                    else error=error!=null?error:previousError;
                }
                node.put("conflicts",conflicts);node.put("error",error);
                String stored=version.getRelation(),relation;
                if(i==0)relation="first";
                else if("increment".equals(stored)||"override".equals(stored))relation=stored;
                else relation=conflicts.isEmpty()&&error==null?"increment":"pending";
                node.put("relation",relation);node.put("relationSource",i==0?null:stored!=null?"manual":"pending".equals(relation)?null:"auto");
                if("override".equals(relation)){Map<String,Object> overridden=nodes.get(i-1);overridden.put("skipped",true);overridden.put("skippedBy",version.getVersion());node.put("overrides",overridden.get("version"));}
                nodes.add(node);previousFiles=files;previousError=error;
            }
            return nodes;
        } finally {ReleaseFiles.deleteTree(workspace);}
    }

    /** Same-named files (ignoring case) whose content differs. */
    private List<Map<String,Object>> compare(Map<String,Path> older,Map<String,Path> newer) throws IOException {
        Map<String,String> olderNames=new HashMap<>();for(String name:older.keySet())olderNames.put(name.toLowerCase(Locale.ROOT),name);
        List<Map<String,Object>> conflicts=new ArrayList<>();
        for(Map.Entry<String,Path> entry:newer.entrySet()) {
            String oldName=olderNames.get(entry.getKey().toLowerCase(Locale.ROOT));if(oldName==null)continue;
            Map<String,Object> diff=SourceDiff.diff(entry.getKey(),older.get(oldName),entry.getValue());
            if(diff!=null)conflicts.add(diff);
        }
        return conflicts;
    }
}
