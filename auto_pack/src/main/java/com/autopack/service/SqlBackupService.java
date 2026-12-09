package com.autopack.service;

import com.autopack.dto.*;
import com.autopack.enums.ModuleType;
import com.autopack.util.SqlVariableUtils;
import lombok.RequiredArgsConstructor;
import lombok.Value;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.stream.Collectors;
import static com.autopack.service.SqlBackupParser.identifier;

/** Builds a read-only export script from the final merged SQL inputs. */
@Service
@RequiredArgsConstructor
public class SqlBackupService {
    private final BackupSchemaCatalog catalog;
    private final InstallScriptGenerator installGenerator;

    @Value public static class Result { String script; SqlBackupReport report; String uninstallScript; }

    public Result generate(ModuleType module,String version,String batch,List<PackRequest.SqlFile> files,List<PackRequest.CustomScript> shells) {
        BackupSchemaCatalog.Schema schema=catalog.forModule(module);
        SqlBackupReport report=new SqlBackupReport();report.setSchema(schema.getSchema());report.setSchemaSha256(schema.getSourceSha256());
        boolean manualRollback=shells.stream().anyMatch(s->s.getName().equalsIgnoreCase("uninstall.sh"));
        if(manualRollback) {
            report.setRollbackSource("manual");
            report.setRollbackScriptName(shells.stream().filter(s->s.getName().equalsIgnoreCase("uninstall.sh")).findFirst().get().getName());
        }
        Optional<PackRequest.CustomScript> manual=shells.stream().filter(s->s.getName().equalsIgnoreCase("pre_install.sh")).findFirst();
        if(manual.isPresent()) {
            report.setSource("manual");report.setScriptName(manual.get().getName());
            if(!manualRollback) report.warn("ROLLBACK_MANUAL_BACKUP","pre_install.sh",1,"使用人工备份脚本，无法确认恢复文件和目录，请补充对应 uninstall.sh");
            return new Result(null,report,null);
        }
        List<SqlBackupParser.Operation> operations=new ArrayList<>();
        SqlBackupParser parser=new SqlBackupParser(schema);
        long analyzedCharacters=0;
        boolean limitExceeded=false;
        for(PackRequest.SqlFile file:files) {
            analyzedCharacters+=file.getContent().length();
            if(limitExceeded || analyzedCharacters>8*1024*1024) {
                limitExceeded=true;
                report.warn("BACKUP_TOTAL_LIMIT",file.getName(),1,"全包超过自动备份分析上限，请人工补充本包备份");
                continue;
            }
            operations.addAll(parser.parse(file.getName(),file.getContent(),report));
            if(operations.size()>500) {
                limitExceeded=true;
                report.warn("BACKUP_TOTAL_LIMIT",file.getName(),1,"全包可备份写入超过 500 条，请人工补充本包备份");
            }
        }
        // Do not retain a partial automatic plan after abandoning the remaining files.
        if(limitExceeded) return new Result(null,report,null);
        Map<String,List<SqlBackupParser.Operation>> tables=operations.stream().collect(Collectors.groupingBy(SqlBackupParser.Operation::getTable,LinkedHashMap::new,Collectors.toList()));
        Set<String> blocked=new HashSet<>();
        for(Map.Entry<String,List<SqlBackupParser.Operation>> entry:tables.entrySet()) {
            List<SqlBackupParser.Operation> writes=entry.getValue();
            Set<String> changed=writes.stream().flatMap(o->o.getColumns().stream()).collect(Collectors.toSet());
            boolean dependent=writes.size()>1&&writes.stream().anyMatch(o->o.getPredicateColumns().stream().anyMatch(changed::contains));
            // Bound the combined exclusion predicates as well as the original SQL analysis.
            long predicateBytes=writes.stream().mapToLong(o->o.getPredicate().length()).sum();
            if(dependent||predicateBytes>16000) {
                blocked.add(entry.getKey());
                for(SqlBackupParser.Operation o:writes) report.warn("BACKUP_DEPENDENT_SQL",o.getFile(),o.getLine(),
                        dependent?"同表多条写入的 WHERE 引用了被修改字段，安装前无法可靠确定完整范围，该表请人工补充备份"
                                :"该表的备份条件超过自动分析上限，请人工补充备份");
            }
        }
        operations.removeIf(o->blocked.contains(o.getTable()));
        if(operations.isEmpty()) return new Result(null,report,null);
        Map<String,List<SqlBackupParser.Operation>> byFile=operations.stream().collect(Collectors.groupingBy(SqlBackupParser.Operation::getFile,LinkedHashMap::new,Collectors.toList()));
        Map<String,List<String>> allDeletes=new LinkedHashMap<>(),seenDeletes=new HashMap<>();
        for(SqlBackupParser.Operation o:operations) if(o.getKind().equals("DELETE")) allDeletes.computeIfAbsent(o.getTable(),k->new ArrayList<>()).add(o.getPredicate());
        StringBuilder script=new StringBuilder("#!/bin/bash\n# Auto-generated: export old database values only; never applies release SQL.\n");
        appendConnection(script,module);
        // An empty business variable makes WHERE match nothing; fail before creating a backup that would look COMPLETE.
        String predicates=operations.stream().map(SqlBackupParser.Operation::getPredicate).collect(Collectors.joining("\n"));
        for(String key:SqlVariableUtils.extractVariables(predicates))
            script.append(": \"${").append(key).append(":?Missing parameter ").append(key).append("}\"\n");
        script.append("BACKUP_PARENT=").append(shell("/appuser/install_backup/"+safeSegment(batch)+"_backup")).append("\n")
                .append("mkdir -p -- \"${BACKUP_PARENT}\"\n")
                // Same "<version>_<time>_<random>" name that uninstall.sh matches with "${RELEASE_VERSION}_*"; the version is shell-quoted.
                .append("BACKUP_DIR=$(mktemp -d \"${BACKUP_PARENT}/\"").append(shell(version)).append("\"_$(date +%Y%m%d_%H%M%S)_XXXXXX\")\n")
                .append("trap 'echo BACKUP_FAILED >&2; if [ -n \"${BACKUP_DIR}\" ]; then echo FAILED > \"${BACKUP_DIR}/FAILED\"; fi' ERR\n")
                .append("echo \"Backup directory: ${BACKUP_DIR}\"\n");
        if(!report.getIssues().isEmpty()) script.append("echo 'Some SQL requires manual backup. Review the backup suggestions on the packaging page before installation.' >&2\n");
        int index=0;
        for(Map.Entry<String,List<SqlBackupParser.Operation>> entry:byFile.entrySet()) {
            // Input names are already flat, but may contain quotes or shell syntax. Never interpolate them as code.
            String restore="restore_"+entry.getKey().replaceFirst("(?i)\\.sql$","")+".sql";
            report.getRestoreFiles().add(restore);
            String target="\"${BACKUP_DIR}/\""+shell(restore);
            String temporary=target+".tmp";
            script.append("echo 'BEGIN;' > ").append(temporary).append("\n");
            StringBuilder queries=new StringBuilder("BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;\nSET LOCAL standard_conforming_strings = on;\nSET LOCAL DateStyle = ISO;\n");
            for(SqlBackupParser.Operation o:entry.getValue()) {
                String condition="("+o.getPredicate()+")";
                if(o.getKind().equals("DELETE")) {
                    List<String> previous=seenDeletes.computeIfAbsent(o.getTable(),k->new ArrayList<>());
                    if(!previous.isEmpty()) condition+=" AND NOT COALESCE(("+or(previous)+"), FALSE)";
                    previous.add(o.getPredicate());
                } else if(allDeletes.containsKey(o.getTable())) condition+=" AND NOT COALESCE(("+or(allDeletes.get(o.getTable()))+"), FALSE)";
                queries.append(exportQuery(schema,o,condition)).append("\n");
            }
            queries.append("COMMIT;\n");
            Set<String> parameters=SqlVariableUtils.extractVariables(queries.toString());
            String delimiter="AUTOPACK_BACKUP_QUERY_"+(++index);
            while (queries.toString().contains("\n"+delimiter+"\n")) delimiter+="_";
            script.append("gsql -X -q -t -A -v ON_ERROR_STOP=1 -h \"${DB_HOST}\" -p \"${DB_PORT}\" -d \"${DB_NAME}\" -U \"${DB_USER}\" -W \"${DB_PASSWORD}\"");
            for(String key:parameters) {
                script.append(" -v ").append(key).append("=");
                if(SqlVariableUtils.isSensitiveVariable(key)) script.append("`echo ${").append(key).append("} | openssl enc -a -d`");
                else script.append("${").append(key).append("}");
            }
            // -f makes ON_ERROR_STOP return a nonzero status for batch errors.
            script.append(" -f /dev/stdin >> ").append(temporary).append(" <<'").append(delimiter).append("'\n")
                    .append(queries).append(delimiter).append("\n")
                    .append("echo 'COMMIT;' >> ").append(temporary).append("\n")
                    .append("mv -- ").append(temporary).append(" ").append(target).append("\n");
        }
        // Bind restoration to this exact generated backup plan, including predicates and file names.
        String plan=sha256(script.toString());
        script.append("echo '").append(plan).append("' > \"${BACKUP_DIR}/BACKUP_PLAN\"\n")
                .append("echo COMPLETE > \"${BACKUP_DIR}/COMPLETE\"\ntrap - ERR\necho \"Backup complete: ${BACKUP_DIR}\"\n");
        report.setSource("auto");report.setScriptName("pre_install.sh");report.setBackedUpStatements(operations.size());
        String uninstall=null;
        if(!manualRollback) {
            uninstall=uninstall(module,version,batch,report,plan);
            report.setRollbackSource("auto");report.setRollbackScriptName("uninstall.sh");
        }
        return new Result(script.toString(),report,uninstall);
    }

    private void appendConnection(StringBuilder script,ModuleType module) {
        // Login profiles may contain benign failing tests. Enable strict mode after sourcing them.
        script.append("source /etc/profile\n");
        if(module.getConfigPath()!=null) script.append("source ").append(shell(module.getConfigPath())).append(" || exit 1\n");
        script.append("set -eo pipefail\numask 077\n");
        for(String suffix:Arrays.asList("HOST","PORT","SID","USER","PASS")) {
            String key=installGenerator.getDbVarName(module,suffix);
            script.append(": \"${").append(key).append(":?Missing database parameter}\"\n");
        }
        script.append("DB_HOST=\"${").append(installGenerator.getDbVarName(module,"HOST")).append("}\"\n")
                .append("DB_PORT=\"${").append(installGenerator.getDbVarName(module,"PORT")).append("}\"\n")
                .append("DB_NAME=\"${").append(installGenerator.getDbVarName(module,"SID")).append("}\"\n")
                .append("DB_USER=").append(connectionValue(module,"USER",module.isEncryptUser())).append("\n")
                .append("DB_PASSWORD=").append(connectionValue(module,"PASS",module.isEncryptPass())).append("\n")
                .append(": \"${DB_USER:?Decoded database user is empty}\"\n: \"${DB_PASSWORD:?Decoded database password is empty}\"\n");
    }

    private String uninstall(ModuleType module,String version,String batch,SqlBackupReport report,String plan) {
        StringBuilder script=new StringBuilder("#!/bin/bash\n# Auto-generated: restore only the supported UPDATE/DELETE backup data.\n");
        appendConnection(script,module);
        script.append("fail() { echo \"$*\" >&2; exit 1; }\n")
                .append("[ \"$#\" -le 1 ] || fail 'Usage: bash uninstall.sh [backup_directory]'\n")
                .append("BACKUP_PARENT=").append(shell("/appuser/install_backup/"+safeSegment(batch)+"_backup")).append("\n")
                .append("RELEASE_VERSION=").append(shell(version)).append("\n")
                .append("BACKUP_DIR=\n")
                .append("[ -d \"${BACKUP_PARENT}\" ] || fail 'Backup parent directory does not exist'\n")
                .append("BACKUP_PARENT=$(cd -- \"${BACKUP_PARENT}\" && pwd -P)\n")
                .append("if [ \"$#\" -eq 1 ]; then\n")
                .append("  [ -n \"$1\" ] && [ -d \"$1\" ] || fail 'Backup directory does not exist'\n")
                .append("  BACKUP_DIR=$(cd -- \"$1\" && pwd -P)\n")
                .append("else\n  COUNT=0\n")
                .append("  for CANDIDATE in \"${BACKUP_PARENT}/${RELEASE_VERSION}_\"*; do\n")
                .append("    [ -d \"${CANDIDATE}\" ] && [ ! -L \"${CANDIDATE}\" ] || continue\n")
                .append("    [ -f \"${CANDIDATE}/COMPLETE\" ] && [ ! -e \"${CANDIDATE}/FAILED\" ] || continue\n")
                .append("    BACKUP_DIR=\"${CANDIDATE}\"\n    COUNT=$((COUNT + 1))\n  done\n")
                .append("  [ \"${COUNT}\" -ne 0 ] || fail 'No complete backup for this batch and version'\n")
                .append("  [ \"${COUNT}\" -eq 1 ] || fail 'Multiple complete backups: run bash uninstall.sh /absolute/backup_directory'\n")
                .append("fi\n")
                .append("[ \"$(dirname -- \"${BACKUP_DIR}\")\" = \"${BACKUP_PARENT}\" ] || fail 'Backup belongs to another batch'\n")
                .append("case \"$(basename -- \"${BACKUP_DIR}\")\" in\n")
                .append("  \"${RELEASE_VERSION}_\"*) ;;\n  *) fail 'Backup belongs to another version' ;;\nesac\n")
                .append("[ -f \"${BACKUP_DIR}/COMPLETE\" ] && [ ! -e \"${BACKUP_DIR}/FAILED\" ] || fail 'Backup is incomplete or failed'\n")
                .append("[ -f \"${BACKUP_DIR}/BACKUP_PLAN\" ] || fail 'Backup plan marker missing: verify this older or manual backup manually'\n")
                .append("[ \"$(cat -- \"${BACKUP_DIR}/BACKUP_PLAN\")\" = '").append(plan).append("' ] || fail 'Backup plan does not match this package'\n")
                .append("RESTORE_FILES=(");
        for(String file:report.getRestoreFiles()) script.append(shell(file)).append(" ");
        script.append(")\n# Validate every file before executing any restore SQL.\n")
                .append("for RESTORE_FILE in \"${RESTORE_FILES[@]}\"; do\n")
                .append("  [ -f \"${BACKUP_DIR}/${RESTORE_FILE}\" ] && [ -r \"${BACKUP_DIR}/${RESTORE_FILE}\" ] && [ -s \"${BACKUP_DIR}/${RESTORE_FILE}\" ] || fail \"Missing or unreadable restore file: ${RESTORE_FILE}\"\n")
                .append("done\n")
                .append("echo 'Only supported UPDATE/DELETE data is restored. Review the backup suggestions on the packaging page and manually handle INSERT, DDL and other uncovered changes.' >&2\n")
                .append("echo \"Restore directory: ${BACKUP_DIR}\"\n")
                .append("trap 'echo RESTORE_FAILED >&2' ERR\n")
                .append("for RESTORE_FILE in \"${RESTORE_FILES[@]}\"; do\n")
                .append("  echo \"Restoring: ${RESTORE_FILE}\"\n")
                .append("  gsql -X -v ON_ERROR_STOP=1 -h \"${DB_HOST}\" -p \"${DB_PORT}\" -d \"${DB_NAME}\" -U \"${DB_USER}\" -W \"${DB_PASSWORD}\" -f \"${BACKUP_DIR}/${RESTORE_FILE}\"\n")
                .append("done\ntrap - ERR\necho 'Restore complete'\n");
        return script.toString();
    }

    private static String sha256(String text) {
        try {
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex=new StringBuilder();for(byte b:digest) hex.append(String.format(Locale.ROOT,"%02x",b & 0xff));return hex.toString();
        } catch(NoSuchAlgorithmException e) {throw new IllegalStateException(e);}
    }

    private String exportQuery(BackupSchemaCatalog.Schema schema,SqlBackupParser.Operation o,String condition) {
        String table=identifier(schema.getSchema())+"."+identifier(o.getTable());
        BackupSchemaCatalog.Table metadata=schema.getTables().get(o.getTable());
        List<String> parts=new ArrayList<>();
        if(o.getKind().equals("DELETE")) {
            List<String> columns=metadata.getColumns().stream().map(BackupSchemaCatalog.Column::getName).collect(Collectors.toList());
            parts.add(literal("INSERT INTO "+table+" ("+columns.stream().map(SqlBackupParser::identifier).collect(Collectors.joining(", "))+") VALUES ("));
            for(int i=0;i<columns.size();i++) { if(i>0)parts.add(literal(", "));parts.add(value(columns.get(i))); }
            parts.add(literal(");"));
        } else {
            parts.add(literal("UPDATE "+table+" SET "));
            for(int i=0;i<o.getColumns().size();i++) {
                String column=o.getColumns().get(i);parts.add(literal((i>0?", ":"")+identifier(column)+" = "));parts.add(value(column));
            }
            parts.add(literal(" WHERE "));
            for(int i=0;i<metadata.getPrimaryKey().size();i++) {
                String key=metadata.getPrimaryKey().get(i);parts.add(literal((i>0?" AND ":"")+identifier(key)+" = "));parts.add(value(key));
            }
            parts.add(literal(";"));
        }
        return "SELECT "+String.join(" || ",parts)+" FROM "+table+" WHERE "+condition+";";
    }
    private static String value(String column){return "quote_nullable("+identifier(column)+"::text)";}
    private static String literal(String text){return "'"+text.replace("'","''")+"'";}
    private static String shell(String text){return "'"+text.replace("'","'\\''")+"'";}
    private static String safeSegment(String text){String result=text.trim().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]","_").replaceAll("[. ]+$","_");return result.isEmpty()?"batch":result;}
    private static String or(List<String> predicates){return predicates.stream().map(p->"("+p+")").collect(Collectors.joining(" OR "));}
    private String connectionValue(ModuleType module,String suffix,boolean decode) {
        String key=installGenerator.getDbVarName(module,suffix);
        return decode?"$(echo \"${"+key+"}\" | openssl enc -a -d)":"\"${"+key+"}\"";
    }
}
