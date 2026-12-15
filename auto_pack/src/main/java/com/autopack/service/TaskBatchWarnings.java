package com.autopack.service;

import com.autopack.service.WorkstationModel.*;
import java.util.*;

/** Workstation reminders prompted by a change to a linked task's batch, cleared when resolved. */
final class TaskBatchWarnings {
    private TaskBatchWarnings() {}

    static List<TaskBatchWarning> reconcile(State previous, State next) {
        TaskLedger ledger = next.getProductionTasks();
        boolean tasksChanged = ledger != previous.getProductionTasks();
        List<TaskBatchWarning> pending = next.getTaskBatchWarnings();
        if (ledger == null || (!tasksChanged && pending.isEmpty())) return Collections.emptyList();

        Map<String,ProductionTask> current = new HashMap<>();
        for (ProductionTask task : ledger.getTasks()) current.put(task.getId(), task);
        Map<String,List<ProductionTask>> changedByNumber = new HashMap<>();
        Map<String,String> oldBatches = new HashMap<>();
        if (tasksChanged && previous.getProductionTasks() != null) {
            List<ProductionTask> oldTasks = previous.getProductionTasks().getTasks();
            Map<String,ProductionTask> byId = new HashMap<>();
            for (ProductionTask old : oldTasks) byId.put(old.getId(), old);
            // A whole-workbook replacement gives rows fresh ids. Match only unambiguous workbook identities.
            Map<String,ProductionTask> oldKeys = uniqueKeys(oldTasks), newKeys = uniqueKeys(ledger.getTasks());
            for (ProductionTask task : ledger.getTasks()) {
                ProductionTask old = byId.get(task.getId());
                String key = TaskEdits.key(task);
                if (old == null && newKeys.get(key) == task) old = oldKeys.get(key);
                if (old == null) continue;
                current.put(old.getId(), task);
                if (!TaskEdits.nz(old.getBatchNo()).equals(TaskEdits.nz(task.getBatchNo()))) {
                    changedByNumber.computeIfAbsent(task.getTaskNo(), ignored -> new ArrayList<>()).add(task);
                    oldBatches.put(task.getId(), old.getBatchNo());
                }
            }
        }

        Map<List<String>,TaskBatchWarning> result = new LinkedHashMap<>();
        for (TaskBatchWarning warning : pending) {
            ProductionTask task = current.get(warning.getTaskId());
            Version version = next.getVersions().get(warning.getVersionId());
            if (task != null && version != null && version.isPublished() && version.getTaskNos().contains(task.getTaskNo())) {
                keep(result, task, version, warning.getPreviousBatchNo());
            }
        }
        if (!changedByNumber.isEmpty()) {
            for (Version version : next.getVersions().values()) {
                if (!version.isPublished()) continue;
                for (String no : version.getTaskNos()) {
                    for (ProductionTask task : changedByNumber.getOrDefault(no, Collections.emptyList())) {
                        keep(result, task, version, oldBatches.get(task.getId()));
                    }
                }
            }
        }
        return new ArrayList<>(result.values());
    }

    private static Map<String,ProductionTask> uniqueKeys(List<ProductionTask> tasks) {
        Map<String,ProductionTask> keys = new HashMap<>();
        for (ProductionTask task : tasks) {
            String key = TaskEdits.key(task);
            keys.put(key, keys.containsKey(key) ? null : task);
        }
        return keys;
    }

    private static void keep(Map<List<String>,TaskBatchWarning> result, ProductionTask task, Version version, String previousBatch) {
        if (TaskEdits.nz(task.getBatchNo()).equals(TaskEdits.nz(version.getBatchNo()))) return;
        TaskBatchWarning warning = new TaskBatchWarning(task.getId(), task.getTaskNo(), previousBatch,
                task.getBatchNo(), version.getId(), version.getVersion(), version.getBatchNo());
        result.put(Arrays.asList(task.getId(), version.getId()), warning);
    }
}
