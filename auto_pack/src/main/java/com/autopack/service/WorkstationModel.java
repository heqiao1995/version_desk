package com.autopack.service;

import com.autopack.util.ReleaseVersion;
import lombok.Data;
import java.util.*;

/** Small persistent business metadata; executable archives remain on disk. */
public final class WorkstationModel {
    private WorkstationModel() {}
    @Data public static class State {
        private int schemaVersion=1;private long revision=1,nextPublication=1;
        private Map<String,Baseline> baselines=new LinkedHashMap<>();private Map<String,Version> versions=new LinkedHashMap<>();
        private Map<String,InterfaceImport> imports=new LinkedHashMap<>();
        private Map<String,Batch> batches=new LinkedHashMap<>();
        private TaskLedger productionTasks;
        private List<TaskBatchWarning> taskBatchWarnings=new ArrayList<>();
        /** Field edits made on the interface summary page; they replay in order with imports and published versions. */
        private Map<String,InterfaceEdit> interfaceEdits=new LinkedHashMap<>();
    }
    /** The scheduled production tasks, replaced as a whole by each import of the product management workbook. */
    /**
     * {@code tasks} is what the page shows and edits; {@code base} is the same list as it stands in the document
     * ({@code baseHash}), so the difference between the two is what has not been written back yet. A manual upload
     * has no document behind it: its base hash is null and it cannot be written back until it is compared and applied.
     */
    @Data public static class TaskLedger {private String fileName,sheet,importedAt,source,commit,gitHash,baseHash,editedAt;private List<ProductionTask> tasks=new ArrayList<>(),base=new ArrayList<>();}
    /** {@code id} identifies a task while it is edited; {@code row} is its row in the document's sheet (null when added on the page). */
    @Data public static class ProductionTask {private String id,batchNo,taskNo,name,featureDate,spDate,content;private Integer row;}
    @Data @lombok.NoArgsConstructor @lombok.AllArgsConstructor
    public static class TaskBatchWarning {
        private String taskId,taskNo,previousBatchNo,newBatchNo,versionId,version,versionBatchNo;
    }
    /** Batch-level data, keyed by module and batch number: the planned SP date (may be empty). Tasks live in the production task ledger. */
    @Data @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown=true) public static class Batch {private String module,batchNo,plannedDate;}
    @Data public static class Baseline {
        private String id,module,name,importedAt;private boolean permissionsIncluded;private Catalog catalog=new Catalog();private List<String> warnings=new ArrayList<>();
    }
    @Data public static class Catalog {
        private Map<String,Entry> entries=new LinkedHashMap<>();private Map<String,Permission> functions=new LinkedHashMap<>();
        private Map<String,Map<String,String>> ftp=new LinkedHashMap<>();
    }
    @Data public static class Entry {
        private String apsysid,systemCode,systemName,systemGroup,fileType;
        private List<String> systemNames=new ArrayList<>();
        private boolean deleted;private Map<String,String> fields=new LinkedHashMap<>(),sql=new LinkedHashMap<>();
        private List<Map<String,String>> variants=new ArrayList<>();private List<String> permissionIds=new ArrayList<>();
        private Map<String,String> permissionNames=new LinkedHashMap<>(),permissionGroups=new LinkedHashMap<>();
        private Map<String,List<String>> permissionSystems=new LinkedHashMap<>();
        private String lastVersion,lastVersionId;
        private String lastImportId,lastImportName;
        /** Set when the latest change to this entry was a field edit on the page. */
        private String lastEditedAt;
    }
    @Data public static class Permission {
        private String funcid,funcgrpid,entry;private Set<String> targets=new LinkedHashSet<>();private Map<String,Set<String>> targetGroups=new LinkedHashMap<>();
        private Set<String> excludedTargets=new LinkedHashSet<>();
    }
    @Data public static class Version {
        private List<String> mergedFromIds=new ArrayList<>();
        private String relationPredecessorId;
        private int dfileAnalysisVersion;
        /** Old publications replayed SQL for all version types. An absent flag preserves those events. */
        private boolean statusOnlyPublication;
        private String id,sourceToken,version,module,batchNo,environment,fileName,createdAt,publishedAt,retractedAt,voidedAt,note;
        private List<String> taskNos=new ArrayList<>();private List<String> mergedFrom=new ArrayList<>();private String relation;private long size,publicationSequence;private boolean published,configurationOnly;private int sqlFiles;
        private List<InterfaceSqlParser.Operation> operations=new ArrayList<>(),menuRows=new ArrayList<>();private List<InterfaceSqlParser.Issue> issues=new ArrayList<>(),menuIssues=new ArrayList<>();
        private Map<String,Map<String,String>> overrides=new LinkedHashMap<>();
        private List<Change> publishedChanges=new ArrayList<>();private List<String> reviewWarnings=new ArrayList<>();
        boolean hasInterfacePublication() { return published && !statusOnlyPublication; }
        boolean updatesInterfaces() {
            if (published) return hasInterfacePublication();
            return "B".equals(ReleaseVersion.parse(version).getVersionType());
        }
    }
    @Data public static class Change {
        private String action,apsysid;private Entry before,after;
    }
    @Data public static class Plan {
        private long revision;private Map<String,Object> version;private boolean baselineRequired,blocked;
        private List<InterfaceSqlParser.Operation> operations=new ArrayList<>();private List<InterfaceSqlParser.Issue> issues=new ArrayList<>();
        private List<Change> changes=new ArrayList<>();private List<String> errors=new ArrayList<>(),warnings=new ArrayList<>();
    }
    @Data public static class RegisterRequest {private String token;private List<String> taskNos;}
    /** One version in a batch edit: null fields stay as they are; {@code taskNos} is the complete new list. */
    @Data public static class VersionUpdate {private String id,batchNo,environment,note;private List<String> taskNos;}
    @Data public static class VersionBatchRequest {private long revision;private List<VersionUpdate> updates=new ArrayList<>();}
    /** Checked versions of the list: downloaded together, or deleted together ({@code revision} only for deletes). */
    @Data public static class VersionIdsRequest {private long revision;private List<String> ids=new ArrayList<>();}
    /** One task in a batch edit; {@code fields} uses the task's property names (batchNo, name, featureDate, spDate, content). */
    @Data public static class TaskUpdate {private String id;private Map<String,String> fields=new LinkedHashMap<>();}
    @Data public static class TaskBatchRequest {private List<TaskUpdate> updates=new ArrayList<>();}
    @Data public static class TaskDeleteRequest {private List<String> ids=new ArrayList<>();}
    /** Field values for one interface; {@code sheet} limits the edit to that source system's row, null edits every row of the interface. */
    /** {@code create}: adds the interface (fields 系统, 系统标识 and 文件类型 name it); {@code deleted}: marks an existing interface deleted (true) or restores it (false). */
    /** When funcid is present, apsysid identifies the selected association and fields update the shared permission definition. */
    @Data public static class FieldEdit {private String apsysid,sheet,sourceRow,funcid;private Map<String,String> fields=new LinkedHashMap<>();private Boolean create,deleted;}
    @Data public static class InterfaceEdit {private String id,module,editedAt;private long sequence;private int count;private List<FieldEdit> edits=new ArrayList<>();}
    @Data public static class InterfaceEditRequest {private long revision;private List<FieldEdit> edits=new ArrayList<>();}
    @Data public static class PublishRequest {private long revision;private Map<String,Map<String,String>> overrides=new LinkedHashMap<>();}
    @Data public static class RevokeRequest {private long revision;}
    @Data public static class InterfaceImport {
        private String id,module,name,importedAt;private long sequence;private boolean initial;private Baseline source;
        private int added,updated,deleted,unchanged;
    }
    @Data public static class ImportPlan {
        private String token,module,name;private long revision;private boolean initial;private int incoming,retained,added,updated,deleted,unchanged;
        private List<Change> changes=new ArrayList<>();private List<String> warnings=new ArrayList<>();
    }
}
