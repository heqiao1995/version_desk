package com.autopack.service;

import com.autopack.service.InterfaceSqlParser.Operation;
import com.autopack.service.WorkstationModel.Version;
import java.util.*;

/** One check of the SQL that survives filename overrides, in the final package's execution order. */
final class DfileMergeAudit {
    private final Map<List<String>, String> inserts = new HashMap<>();
    private final Set<List<String>> deleted = new HashSet<>();
    private final Map<List<String>, Map<String,Write>> updates = new HashMap<>();
    private final List<String> conflicts = new ArrayList<>(), warnings = new ArrayList<>();
    private int count;

    void accept(String version, String file, InterfaceSqlParser.Result parsed) {
        String source = version + " / " + file;
        for (InterfaceSqlParser.Issue issue : parsed.getIssues()) {
            conflict(source + " 第 " + issue.getLine() + " 行：" + issue.getMessage());
        }
        for (InterfaceSqlParser.Issue issue : parsed.getMenuIssues()) {
            if (warnings.size() < 100) warnings.add(source + " 第 " + issue.getLine() + " 行：" + issue.getMessage());
        }
        for (Operation op : parsed.getOperations()) {
            for (String key : op.getKeys()) {
                check(version, source, op, Arrays.asList(op.getTable(), canonical(op.getTable(), key)));
            }
        }
        for (Operation op : parsed.getMenuRows()) checkMenu(version, source, op);
    }

    static List<String> packageMenuConflicts(Version version) {
        DfileMergeAudit audit = new DfileMergeAudit();
        for (Operation op : version.getMenuRows()) audit.checkMenu(version.getVersion(), op.getFile(), op);
        return audit.conflicts;
    }

    private void checkMenu(String version, String source, Operation op) {
        List<String> key = new ArrayList<>();
        key.add(op.getTable());
        // The parser supplies all parts of the database primary key in schema order.
        for (String part : op.getKeys()) key.add(part.replaceFirst(" +$", ""));
        if ("bptoption".equals(op.getTable()) && key.size() == 3) {
            key.set(2,key.get(2).replaceFirst("^0+(?!$)", ""));
        }
        check(version, source, op, key);
    }

    private void check(String version, String source, Operation op, List<String> key) {
        if (++count > InterfaceSqlParser.MAX_OPERATIONS * 2) throw new IllegalArgumentException("合并后的接口 SQL 过多，请分批生成版本");
        String location = source + " 第 " + op.getLine() + " 行";
        String label = key.get(0) + " 主键 " + String.join(" / ", key.subList(1, key.size()));
        if ("DELETE".equals(op.getAction())) {
            deleted.add(key);
            inserts.remove(key);
            updates.remove(key);
        } else if ("INSERT".equals(op.getAction())) {
            String previous = inserts.putIfAbsent(key, location);
            if (previous != null) conflict(location + "：" + label + " 与 " + previous + " 重复新增");
            deleted.remove(key);
        } else if ("UPDATE".equals(op.getAction())) {
            if (deleted.contains(key)) conflict(location + "：" + label + " 在前序脚本中已删除，无法更新");
            Map<String,Write> current = updates.computeIfAbsent(key, ignored -> new HashMap<>());
            for (Map.Entry<String,String> field : op.getValues().entrySet()) {
                String name = field.getKey();
                Write previous = current.put(name, new Write(version, location, field.getValue()));
                if (previous != null && !previous.version.equals(version) && !Objects.equals(previous.value, field.getValue())) {
                    conflict(location + "：" + label + " 的 " + name + " 与 " + previous.location + " 更新值不同");
                }
            }
        }
    }

    private static String canonical(String table, String key) {
        return "wttfunction".equals(table) ? key.replaceFirst(" +$", "") : key;
    }
    private void conflict(String message) { if (conflicts.size() < 100) conflicts.add(message); }
    List<String> finish() {
        if (!conflicts.isEmpty()) throw new IllegalArgumentException("版本合并校验未通过\n" + String.join("\n", conflicts));
        return warnings;
    }
    private static final class Write {
        final String version, location, value;
        Write(String version, String location, String value) { this.version = version; this.location = location; this.value = value; }
    }
}
