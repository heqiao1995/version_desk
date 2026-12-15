package com.autopack.service;

import com.autopack.util.XlsxWorkbook;
import com.fasterxml.jackson.databind.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import java.io.*;
import java.util.*;
import java.util.regex.Pattern;
import static com.autopack.service.WorkstationModel.*;

/** Imports the initial inventory and applies reviewed, static configuration SQL to an isolated copy. */
@Service
public class InterfaceCatalogService {
    private final ObjectMapper mapper;private final JsonNode definitions;
    private static final Set<String> METADATA=new LinkedHashSet<>(Arrays.asList("文件名称","申请渠道","文本格式","系统名称"));
    /** Compiled file-type matchers; bounded because file types come from uploaded workbooks. */
    private final Map<String,Pattern> typePatterns=new java.util.concurrent.ConcurrentHashMap<>();
    public InterfaceCatalogService(ObjectMapper mapper) throws IOException {
        this.mapper=mapper;try(InputStream input=new ClassPathResource("templates/interface-systems.json").getInputStream()){definitions=mapper.readTree(input);}
    }
    public Catalog copy(Catalog catalog){return mapper.convertValue(catalog,Catalog.class);}
    public Baseline read(String module,String name,byte[] bytes) {
        XlsxWorkbook workbook=new XlsxWorkbook(bytes,100);Baseline baseline=new Baseline();baseline.setModule(module);baseline.setName(name);Catalog catalog=baseline.getCatalog();
        Map<String,List<XlsxWorkbook.Row>> rows=new LinkedHashMap<>();Map<String,Map<String,Integer>> headers=new LinkedHashMap<>();
        for(String sheet:workbook.sheetNames()) {
            List<XlsxWorkbook.Row> values=workbook.mergedRows(sheet,128);rows.put(sheet,values);
            for(XlsxWorkbook.Row row:values) {
                if(row.number>10)break;
                if(row.values.contains("系统标识")&&row.values.contains("文件类型")) {
                    Map<String,Integer> header=header(row);headers.put(sheet,header);Set<String> struck=workbook.struckCells(sheet);
                    for(XlsxWorkbook.Row detail:values) {
                        if(detail.number<=row.number)continue;
                        String system=get(detail,header,"系统标识"),type=get(detail,header,"文件类型");if(system.isEmpty()||type.isEmpty())continue;
                        String id=get(detail,header,"apsysid");if(id.isEmpty())id=systemId(system)+type;
                        if(module.equals("DFILE"))id=definitions.path("apsysidAliases").path(id).asText(id);
                        validateId(id);Entry entry=catalog.getEntries().get(id);boolean deleted=struck.contains(column(header.get("文件类型")+1)+detail.number);
                        Map<String,String> fields=fields(detail,header);fields.put("_sheet",sheet);fields.put("_group",group(module,sheet));fields.put("_row",String.valueOf(detail.number));fields.put("_deleted",String.valueOf(deleted));
                        if(entry==null){entry=new Entry();entry.setApsysid(id);entry.setSystemCode(system);entry.setSystemName(sheet);entry.setSystemGroup(group(module,sheet));entry.setFileType(type);entry.setDeleted(deleted);entry.setFields(new LinkedHashMap<>(fields));catalog.getEntries().put(id,entry);}
                        else {if(entry.isDeleted()&&!deleted)entry.setFields(new LinkedHashMap<>(fields));entry.setDeleted(entry.isDeleted()&&deleted);}
                        entry.getVariants().add(fields);
                        if(!entry.getSystemNames().contains(sheet))entry.getSystemNames().add(sheet);
                        if(!deleted||!entry.getSql().containsKey("fileregexp")){entry.getSql().put("apsysid",id);if(header.containsKey("文本正则"))entry.getSql().put("fileregexp",get(detail,header,"文本正则"));if(header.containsKey("营业时间"))entry.getSql().put("reserved2",get(detail,header,"营业时间"));}
                        if(catalog.getEntries().size()>10000)throw new IllegalArgumentException("接口汇总最多包含 10000 个系统/文件类型");
                    }break;
                }
            }
        }
        if(catalog.getEntries().isEmpty())throw new IllegalArgumentException("初版中没有找到同时包含“系统标识”和“文件类型”的明细表头（须在前 10 行）");
        for(Map.Entry<String,List<XlsxWorkbook.Row>> sheet:rows.entrySet()) {
            for(XlsxWorkbook.Row row:sheet.getValue()) {
                if(row.number>10)break;
                if(!row.values.contains("权限ID")||!row.values.contains("系统")||!row.values.contains("文件类型"))continue;
                baseline.setPermissionsIncluded(true);
                Map<String,Integer> h=header(row);
                for(XlsxWorkbook.Row detail:sheet.getValue()) {
                    if(detail.number<=row.number)continue;
                    String id=get(detail,h,"权限ID"),type=get(detail,h,"文件类型"),system=get(detail,h,"系统");if(id.isEmpty()||type.isEmpty())continue;
                    String permissionGroup=get(detail,h,"权限分组ID"),description=get(detail,h,"权限名称");Permission permission=catalog.getFunctions().get(id);
                    if(permission==null){permission=new Permission();permission.setFuncid(id);permission.setFuncgrpid(permissionGroup);permission.setEntry(description);catalog.getFunctions().put(id,permission);}
                    else if(!text(permission.getFuncgrpid()).equals(permissionGroup)||!text(permission.getEntry()).equals(description))throw new IllegalArgumentException("初版的同一权限 ID 存在不同定义，请核对："+id);
                    for(Entry entry:catalog.getEntries().values())if(entry.getFileType().equals(type)&&logicalGroups(entry).keySet().stream().anyMatch(label->normalized(label).equals(normalized(system)))) {permission.getTargets().add(entry.getApsysid());permission.getTargetGroups().computeIfAbsent(entry.getApsysid(),key->new LinkedHashSet<>()).add(system);}
                }break;
            }
        }
        linkPermissions(catalog,module,baseline.getWarnings());return baseline;
    }

    public Catalog apply(Catalog original,Version version,List<String> warnings) {
        Catalog catalog=copy(original);Set<String> affected=new LinkedHashSet<>();
        DfilePublication dfile=usesDfileRules(version)?new DfilePublication(original,version):null;
        for(InterfaceSqlParser.Operation operation:version.getOperations()) {
            for(String id:operation.getKeys()) {
                Map<String,String> values=operation.getValues();
                if(operation.getTable().equals("wttfileregexp")) {
                    validateId(id);Entry entry=catalog.getEntries().get(id);
                    if(operation.getAction().equals("DELETE")) {
                        if(entry==null){warning(warnings,"未在初版或已发布版本中找到待删除的接口 "+id+"，本条不改变汇总");continue;}
                        entry.setDeleted(true);
                    }else if(operation.getAction().equals("INSERT")) {
                        if(entry!=null&&!entry.isDeleted())throw new IllegalArgumentException("接口 "+id+" 已存在，无法按 INSERT 新增；请核对版本顺序和初版");
                        if(entry==null){entry=newEntry(id,catalog,version);catalog.getEntries().put(id,entry);}entry.setDeleted(false);entry.getFields().put("_deleted","false");for(Map<String,String> row:entry.getVariants())row.put("_deleted","false");entry.setSql(new LinkedHashMap<>(values));entry.getSql().putIfAbsent("fileregexp",null);entry.getSql().putIfAbsent("reserved2",null);
                    }else {
                        if(entry==null||entry.isDeleted())throw new IllegalArgumentException("接口 "+id+" 不存在或已删除，无法按 UPDATE 修改");entry.getSql().putAll(values);
                    }
                    entry.setLastVersion(version.getVersion());entry.setLastVersionId(version.getId());entry.setLastImportId(null);entry.setLastImportName(null);entry.setLastEditedAt(null);entry.getSql().put("apsysid",id);
                    if(!operation.getAction().equals("DELETE")){
                        if(values.containsKey("fileregexp")||operation.getAction().equals("INSERT"))fieldFromSql(entry,"fileregexp","文本正则");
                        if(values.containsKey("reserved2")||operation.getAction().equals("INSERT"))fieldFromSql(entry,"reserved2","营业时间");
                        if(dfile!=null&&values.containsKey("script"))fieldFromSql(entry,"script","文件名称");
                        if(dfile!=null&&values.containsKey("namerule"))fieldFromSql(entry,"namerule","文本格式");
                    }
                    affected.add(id);
                }else if(operation.getTable().equals("wttfunction")) {
                    if(operation.getAction().equals("DELETE")){catalog.getFunctions().remove(id);continue;}
                    Permission permission=catalog.getFunctions().get(id);
                    // Mirror the production effect: UPDATE of a missing row changes nothing; INSERT of an existing row is a likely key conflict.
                    if(operation.getAction().equals("UPDATE")&&permission==null){warning(warnings,"权限 wttfunction "+id+" 不在当前汇总中，UPDATE 在生产库预计影响 0 行，本条不改变汇总，请核对");continue;}
                    if(operation.getAction().equals("INSERT")&&permission!=null)warning(warnings,"权限 wttfunction "+id+" 已存在，INSERT 在生产库可能主键冲突，汇总按新值覆盖，请核对");
                    if(permission==null){permission=new Permission();permission.setFuncid(id);catalog.getFunctions().put(id,permission);}
                    permission.getExcludedTargets().clear();
                    if(operation.getAction().equals("INSERT")){permission.setFuncgrpid(null);permission.setEntry(null);}
                    if(values.containsKey("funcgrpid"))permission.setFuncgrpid(values.get("funcgrpid"));
                    if(values.containsKey("entry"))permission.setEntry(values.get("entry"));
                }else if(operation.getTable().equals("bpsftpconf")){
                    if(operation.getAction().equals("DELETE"))catalog.getFtp().remove(id);
                    else {
                        Map<String,String> row=catalog.getFtp().get(id);
                        if(operation.getAction().equals("UPDATE")&&row==null){warning(warnings,"FTP 配置 bpsftpconf "+id+" 不在当前汇总中，UPDATE 在生产库预计影响 0 行，本条不改变汇总，请核对");continue;}
                        if(operation.getAction().equals("INSERT")&&row!=null)warning(warnings,"FTP 配置 bpsftpconf "+id+" 已存在，INSERT 在生产库可能主键冲突，汇总按新值覆盖，请核对");
                        Map<String,String> changes=new LinkedHashMap<>(values);
                        if(operation.getSourceService()!=null){
                            Map<String,String> source=catalog.getFtp().get(operation.getSourceService());
                            if(source==null)warning(warnings,"FTP "+id+" 从 "+operation.getSourceService()+" 复制，源服务未收录于台账，请在发布环境核对");
                            else for(String column:operation.getCopiedFields())if(source.containsKey(column))changes.put(column,source.get(column));
                        }
                        if(row==null){row=new LinkedHashMap<>();catalog.getFtp().put(id,row);}
                        if(operation.getAction().equals("INSERT"))row.clear();row.putAll(changes);row.put("srvcde",id);
                    }
                }
            }
        }
        if(catalog.getEntries().size()>10000)throw new IllegalArgumentException("接口汇总超过 10000 个文件类型");
        if(version.getOverrides().size()>5000)throw new IllegalArgumentException("核对信息数量过多");
        for(Map.Entry<String,Map<String,String>> override:version.getOverrides().entrySet()) {
            if(override.getValue()==null)throw new IllegalArgumentException("接口核对信息不能为空："+override.getKey());
            if(!affected.contains(override.getKey()))throw new IllegalArgumentException("只能补充本次版本涉及的接口信息："+override.getKey());
            Entry entry=catalog.getEntries().get(override.getKey());
            for(Map.Entry<String,String> value:override.getValue().entrySet()) {
                if(!METADATA.contains(value.getKey())||value.getValue()==null||value.getValue().length()>5000)throw new IllegalArgumentException("接口核对字段无效或过长");
                if(value.getKey().equals("系统名称")){entry.setSystemName(value.getValue().trim());entry.setSystemGroup(group(version.getModule(),entry.getSystemName()));entry.setSystemNames(new ArrayList<>(Collections.singletonList(entry.getSystemName())));}
                else {entry.getFields().put(value.getKey(),value.getValue().trim());for(Map<String,String> variant:entry.getVariants())variant.put(value.getKey(),value.getValue().trim());}
            }
        }
        if(dfile!=null)dfile.apply(catalog,version,warnings);
        linkPermissions(catalog,version.getModule(),warnings);
        for(Entry entry:catalog.getEntries().values()) {
            Entry before=original.getEntries().get(entry.getApsysid());
            if(permissionsChanged(before,entry)) {entry.setLastVersion(version.getVersion());entry.setLastVersionId(version.getId());entry.setLastImportId(null);entry.setLastImportName(null);entry.setLastEditedAt(null);}
        }return catalog;
    }
    public Catalog applyImport(Catalog original,InterfaceImport event,List<String> warnings) {
        Catalog catalog=copy(original),incoming=event.getSource().getCatalog();Set<String> covered=incoming.getEntries().keySet();
        for(Entry source:incoming.getEntries().values()) {
            Entry entry=mapper.convertValue(source,Entry.class),previous=catalog.getEntries().get(entry.getApsysid());
            if(previous!=null) {
                Map<String,String> fields=new LinkedHashMap<>(previous.getFields());fields.putAll(entry.getFields());entry.setFields(fields);
                Map<String,String> sql=new LinkedHashMap<>(previous.getSql());sql.putAll(entry.getSql());entry.setSql(sql);
                for(Map<String,String> row:entry.getVariants()) {
                    Map<String,String> prior=previous.getVariants().stream().filter(candidate->Objects.equals(candidate.get("_sheet"),row.get("_sheet"))).findFirst().orElse(previous.getVariants().isEmpty()?previous.getFields():Collections.emptyMap());
                    for(Map.Entry<String,String> value:prior.entrySet())if(!value.getKey().startsWith("_"))row.putIfAbsent(value.getKey(),value.getValue());
                }
            }
            entry.setLastVersion(null);entry.setLastVersionId(null);entry.setLastImportId(event.getId());entry.setLastImportName(event.getName());entry.setLastEditedAt(null);catalog.getEntries().put(entry.getApsysid(),entry);
        }
        if(catalog.getEntries().size()>10000)throw new IllegalArgumentException("接口汇总超过 10000 个文件类型");
        if(event.getSource().isPermissionsIncluded()) {
            Map<Entry,Map<String,String>> groups=new IdentityHashMap<>();
            for(Permission permission:catalog.getFunctions().values()) {
                if(!permission.getTargets().isEmpty()){for(String id:permission.getTargets())if(covered.contains(id))permission.getExcludedTargets().add(id);}
                else for(Entry entry:incoming.getEntries().values())if(permissionMatches(entry,permission,event.getModule(),groups))permission.getExcludedTargets().add(entry.getApsysid());
            }
            for(Entry entry:incoming.getEntries().values())for(String id:entry.getPermissionIds()) {
                Permission source=incoming.getFunctions().get(id),permission=catalog.getFunctions().get(id);
                if(permission==null){permission=new Permission();permission.setFuncid(id);catalog.getFunctions().put(id,permission);}
                permission.setFuncgrpid(source.getFuncgrpid());permission.setEntry(source.getEntry());permission.getTargets().add(entry.getApsysid());permission.getExcludedTargets().remove(entry.getApsysid());
                permission.getTargetGroups().put(entry.getApsysid(),new LinkedHashSet<>(entry.getPermissionSystems().getOrDefault(id,Collections.singletonList(entry.getSystemGroup()))));
            }
        }
        linkPermissions(catalog,event.getModule(),warnings);
        for(Entry entry:catalog.getEntries().values())if(!covered.contains(entry.getApsysid())) {
            Entry previous=original.getEntries().get(entry.getApsysid());
            if(previous!=null&&!Objects.equals(content(previous),content(entry))){entry.setLastVersion(null);entry.setLastVersionId(null);entry.setLastImportId(event.getId());entry.setLastImportName(event.getName());entry.setLastEditedAt(null);}
        }
        return catalog;
    }
    /** Fields edited on the page that a document or SQL also holds: the SQL value follows the field. */
    private static final Map<String,String> SQL_FIELDS=new LinkedHashMap<>();
    static {SQL_FIELDS.put("文本正则","fileregexp");SQL_FIELDS.put("营业时间","reserved2");}
    static boolean matchesActiveSourceRow(Map<String,String> row,String sheet,String sourceRow) {
        return Objects.equals(sheet,row.get("_sheet"))&&Objects.equals(sourceRow,row.get("_row"))&&!"true".equals(row.get("_deleted"));
    }
    /** Applies field edits made on the page. An interface that no longer exists (a version was revoked) is skipped with a warning. */
    public Catalog applyEdit(Catalog original,InterfaceEdit edit,List<String> warnings) {
        Catalog catalog=copy(original);
        for(FieldEdit change:edit.getEdits()) {
            if (change.getFuncid() != null) {
                Permission permission = catalog.getFunctions().get(change.getFuncid());
                if (permission == null) {
                    warning(warnings, "权限 " + change.getFuncid() + " 已不存在，本条修改不再生效");
                    continue;
                }
                Map<String,String> fields = change.getFields();
                if (fields.containsKey("权限分组ID")) permission.setFuncgrpid(fields.get("权限分组ID"));
                if (fields.containsKey("权限名称")) permission.setEntry(fields.get("权限名称"));
                continue;
            }
            if(Boolean.TRUE.equals(change.getCreate())){create(catalog,edit,change,warnings);continue;}
            Entry entry=catalog.getEntries().get(change.getApsysid());
            if(change.getDeleted()!=null&&entry!=null&&change.getFields().isEmpty()){entry.setDeleted(change.getDeleted());entry.setLastEditedAt(edit.getEditedAt());continue;}
            if(entry==null||entry.isDeleted()){warning(warnings,"页面修改的接口 "+change.getApsysid()+" 已不存在或已删除，本条修改不再生效");continue;}
            String sheet=change.getSheet(),sourceRow=change.getSourceRow();
            List<Map<String,String>> rows=new ArrayList<>();
            for(Map<String,String> row:entry.getVariants()) {
                if(sourceRow!=null?matchesActiveSourceRow(row,sheet,sourceRow):(sheet==null||sheet.equals(row.get("_sheet"))))rows.add(row);
            }
            if(sourceRow!=null&&rows.size()!=1){warning(warnings,"页面修改的接口 "+change.getApsysid()+" 来源行已变化，本条修改不再生效");continue;}
            boolean main=sourceRow!=null?matchesActiveSourceRow(entry.getFields(),sheet,sourceRow):
                    sheet==null||entry.getVariants().isEmpty()||sheet.equals(entry.getFields().get("_sheet"))||sheet.equals(entry.getSystemName());
            for(Map.Entry<String,String> value:change.getFields().entrySet()) {
                for(Map<String,String> row:rows)row.put(value.getKey(),value.getValue());
                if(main)entry.getFields().put(value.getKey(),value.getValue());
                if(SQL_FIELDS.containsKey(value.getKey())&&main)entry.getSql().put(SQL_FIELDS.get(value.getKey()),value.getValue());
            }
            markEdited(entry, edit.getEditedAt());
        }
        linkPermissions(catalog,edit.getModule(),warnings);
        for (Entry entry : catalog.getEntries().values()) {
            if (permissionsChanged(original.getEntries().get(entry.getApsysid()), entry)) markEdited(entry, edit.getEditedAt());
        }
        return catalog;
    }
    private static boolean permissionsChanged(Entry before, Entry after) {
        return before != null && (!before.getPermissionIds().equals(after.getPermissionIds())
                || !before.getPermissionNames().equals(after.getPermissionNames())
                || !before.getPermissionGroups().equals(after.getPermissionGroups())
                || !before.getPermissionSystems().equals(after.getPermissionSystems()));
    }

    private static void markEdited(Entry entry, String time) {
        entry.setLastVersion(null);
        entry.setLastVersionId(null);
        entry.setLastImportId(null);
        entry.setLastImportName(null);
        entry.setLastEditedAt(time);
    }
    /** The key of an interface added on the page: 系统标识 (two characters for known systems) followed by 文件类型. */
    public static String newId(Map<String,String> fields) {
        String code=text(fields.get("系统标识")).trim(),type=text(fields.get("文件类型")).trim();
        if(code.isEmpty()||type.isEmpty())throw new IllegalArgumentException("新增接口须填写系统标识和文件类型");
        String id=systemId(code)+type;if(id.length()>150||id.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("接口系统标识/文件类型无效");return id;
    }
    /** Adds an interface (or restores a deleted one with the same key); the system is the source sheet name, as in the imported summary. */
    private void create(Catalog catalog,InterfaceEdit edit,FieldEdit change,List<String> warnings) {
        String id=newId(change.getFields()),system=text(change.getFields().get("系统")).trim();Entry entry=catalog.getEntries().get(id);
        if(entry!=null&&!entry.isDeleted()){warning(warnings,"页面新增的接口 "+id+" 已存在，本条新增不再生效");return;}
        if(entry==null){entry=new Entry();entry.setApsysid(id);catalog.getEntries().put(id,entry);}
        entry.setDeleted(false);entry.setSystemCode(systemId(text(change.getFields().get("系统标识")).trim()));entry.setFileType(text(change.getFields().get("文件类型")).trim());
        entry.setSystemName(system);entry.setSystemGroup(system.isEmpty()?"":group(edit.getModule(),system));entry.setSystemNames(system.isEmpty()?new ArrayList<>():new ArrayList<>(Collections.singletonList(system)));
        entry.setFields(new LinkedHashMap<>());entry.setVariants(new ArrayList<>());entry.setSql(new LinkedHashMap<>());
        for(Map.Entry<String,String> value:change.getFields().entrySet()) {
            entry.getFields().put(value.getKey(),value.getValue());
            if(SQL_FIELDS.containsKey(value.getKey()))entry.getSql().put(SQL_FIELDS.get(value.getKey()),value.getValue());
        }
        entry.getFields().put("系统标识",entry.getSystemCode());entry.setLastVersion(null);entry.setLastVersionId(null);entry.setLastImportId(null);entry.setLastImportName(null);entry.setLastEditedAt(edit.getEditedAt());
    }
    public List<Change> importChanges(Catalog before,Catalog after) {
        List<Change> result=new ArrayList<>();for(Change change:changes(before,after))if(!Objects.equals(content(change.getBefore()),content(change.getAfter()))){if(change.getBefore()!=null&&change.getBefore().isDeleted()&&change.getAfter()!=null&&change.getAfter().isDeleted())change.setAction("修改");result.add(change);}return result;
    }
    private Entry content(Entry entry) {
        if(entry==null)return null;Entry value=mapper.convertValue(entry,Entry.class);value.setLastVersion(null);value.setLastVersionId(null);value.setLastImportId(null);value.setLastImportName(null);value.setLastEditedAt(null);
        value.getFields().remove("_row");for(Map<String,String> row:value.getVariants())row.remove("_row");
        Collections.sort(value.getPermissionIds());Collections.sort(value.getSystemNames());return value;
    }
    public List<Change> changes(Catalog before,Catalog after) {
        Set<String> ids=new LinkedHashSet<>(before.getEntries().keySet());ids.addAll(after.getEntries().keySet());List<Change> changes=new ArrayList<>();
        for(String id:ids) {
            Entry a=before.getEntries().get(id),b=after.getEntries().get(id);
            if(Objects.equals(a,b))continue;Change change=new Change();change.setApsysid(id);change.setBefore(a);change.setAfter(b);
            change.setAction(b==null||b.isDeleted()?"删除":a==null||a.isDeleted()?"新增":"修改");changes.add(change);
        }return changes;
    }
    public List<String> missingMetadata(List<Change> changes) {
        List<String> missing=new ArrayList<>();
        for(Change change:changes)if(change.getAction().equals("新增")) {
            Entry entry=change.getAfter();List<String> fields=new ArrayList<>();
            if(text(entry.getSystemName()).isEmpty())fields.add("系统名称");if(text(entry.getFields().get("文件名称")).isEmpty())fields.add("文件名称");
            String channel=text(entry.getFields().get("申请渠道"));if(!channel.startsWith("A.")&&!channel.startsWith("B.")&&!channel.startsWith("C."))fields.add("申请渠道");
            if(!fields.isEmpty())missing.add(entry.getApsysid()+" 需补充："+String.join("、",fields));
        }return missing;
    }
    public boolean autoForward(Entry entry){return !entry.isDeleted()&&channels(entry).stream().anyMatch(value->value.startsWith("B.")||value.startsWith("C."));}
    public boolean onlyAuto(Entry entry){Set<String> channels=channels(entry);return !channels.isEmpty()&&channels.stream().allMatch(value->value.startsWith("B."));}
    public List<Entry> forwardEntries(Entry entry) {
        if(entry.isDeleted())return Collections.emptyList();if(entry.getVariants().isEmpty())return autoForward(entry)?Collections.singletonList(entry):Collections.emptyList();
        Map<String,Entry> rows=new LinkedHashMap<>();
        for(Map<String,String> variant:entry.getVariants()) {
            String channel=text(variant.get("申请渠道"));if("true".equals(variant.get("_deleted"))||(!channel.startsWith("B.")&&!channel.startsWith("C.")))continue;
            String label=variant.getOrDefault("_group",entry.getSystemGroup());if(rows.containsKey(label))continue;
            Entry row=mapper.convertValue(entry,Entry.class);row.setSystemName(variant.getOrDefault("_sheet",entry.getSystemName()));row.setSystemGroup(label);row.setSystemNames(new ArrayList<>(Collections.singletonList(row.getSystemName())));row.setFields(new LinkedHashMap<>(variant));rows.put(label,row);
        }return new ArrayList<>(rows.values());
    }
    public String systemName(Entry entry,String label){return logicalGroups(entry).getOrDefault(label,entry.getSystemName());}
    private Map<String,String> logicalGroups(Entry entry){Map<String,String> groups=new LinkedHashMap<>();for(Map<String,String> row:entry.getVariants())groups.put(row.getOrDefault("_group",entry.getSystemGroup()),row.getOrDefault("_sheet",entry.getSystemName()));if(groups.isEmpty())groups.put(entry.getSystemGroup(),entry.getSystemName());return groups;}
    private boolean onlyAuto(Entry entry,String group){List<Map<String,String>> rows=entry.getVariants().stream().filter(row->row.getOrDefault("_group",entry.getSystemGroup()).equals(group)&&!"true".equals(row.get("_deleted"))).collect(java.util.stream.Collectors.toList());return !rows.isEmpty()&&rows.stream().allMatch(row->text(row.get("申请渠道")).startsWith("B."));}
    private Set<String> channels(Entry entry){Set<String> result=new LinkedHashSet<>();for(Map<String,String> row:entry.getVariants())if(!"true".equals(row.get("_deleted"))&&!text(row.get("申请渠道")).isEmpty())result.add(row.get("申请渠道"));if(result.isEmpty()&&!text(entry.getFields().get("申请渠道")).isEmpty())result.add(entry.getFields().get("申请渠道"));return result;}

    private void linkPermissions(Catalog catalog,String module,List<String> warnings) {
        for(Entry entry:catalog.getEntries().values()){entry.getPermissionIds().clear();entry.getPermissionNames().clear();entry.getPermissionGroups().clear();entry.getPermissionSystems().clear();}
        // Logical groups depend only on variants and system names, which linking never changes: build them once per entry.
        Map<Entry,Map<String,String>> logical=new IdentityHashMap<>();
        for(Permission permission:catalog.getFunctions().values()) {
            List<Entry> candidates=new ArrayList<>();
            for(String target:permission.getTargets()) {Entry entry=catalog.getEntries().get(target);if(entry!=null&&!permission.getExcludedTargets().contains(target)&&!entry.isDeleted()&&!onlyAuto(entry))candidates.add(entry);}
            if(permission.getTargets().isEmpty()&&!text(permission.getEntry()).isEmpty()) {
                for(Entry entry:catalog.getEntries().values()) {
                    if(entry.isDeleted()||onlyAuto(entry)||permission.getExcludedTargets().contains(entry.getApsysid()))continue;
                    if(permissionMatches(entry,permission,module,logical))candidates.add(entry);
                }
                if(candidates.size()>1){warning(warnings,"权限 "+permission.getFuncid()+" 命中多个系统/文件类型，未自动归属，请核对");candidates.clear();}
            }
            for(Entry entry:candidates)if(!entry.getPermissionIds().contains(permission.getFuncid())){
                Set<String> groups=permission.getTargetGroups().get(entry.getApsysid());
                if(groups==null||groups.isEmpty()){groups=new LinkedHashSet<>();for(Map.Entry<String,String> group:logicalGroups(entry,logical).entrySet())if(allowedGroup(module,entry,group.getValue(),permission.getFuncgrpid()))groups.add(group.getKey());}
                List<String> eligible=groups.stream().filter(group->!onlyAuto(entry,group)).collect(java.util.stream.Collectors.toList());if(eligible.isEmpty())continue;
                entry.getPermissionIds().add(permission.getFuncid());entry.getPermissionNames().put(permission.getFuncid(),permission.getEntry());entry.getPermissionGroups().put(permission.getFuncid(),permission.getFuncgrpid());entry.getPermissionSystems().put(permission.getFuncid(),eligible);
            }
        }
    }
    private Map<String,String> logicalGroups(Entry entry,Map<Entry,Map<String,String>> cache){return cache.computeIfAbsent(entry,this::logicalGroups);}
    private boolean permissionMatches(Entry entry,Permission permission,String module,Map<Entry,Map<String,String>> groups) {
        if(text(permission.getEntry()).isEmpty())return false;String type=entry.getFileType();
        if(module.equals("DFILE")&&definitions.path("permissionAliases").has(type))type=definitions.path("permissionAliases").path(type).asText();
        return typePattern(type).matcher(permission.getEntry()).find()&&logicalGroups(entry,groups).values().stream().anyMatch(system->allowedGroup(module,entry,system,permission.getFuncgrpid()));
    }
    private Pattern typePattern(String type) {
        Pattern pattern=typePatterns.get(type);if(pattern!=null)return pattern;
        if(typePatterns.size()>=50000)typePatterns.clear();
        pattern=Pattern.compile("(?i)(?<![A-Z0-9_])"+Pattern.quote(type)+"(?![A-Z0-9_])");typePatterns.put(type,pattern);return pattern;
    }
    private boolean allowedGroup(String module,Entry entry,String system,String group) {
        if(!module.equals("DFILE"))return true;
        JsonNode selected=definitions.path("selectedPermissionGroups").path(entry.getFileType());
        if(selected.isArray()){boolean found=false;for(JsonNode value:selected)if(value.asText().equals(group))found=true;if(!found)return false;}
        JsonNode expected=definitions.path("DFILE").path(system).path("permissionGroup");
        return expected.isMissingNode()||expected.isNull()||expected.asText().equals(group);
    }
    private Entry newEntry(String id,Catalog catalog,Version version) {
        Set<String> prefixes=new LinkedHashSet<>();
        if(usesDfileRules(version))for(Entry existing:catalog.getEntries().values()){
            String code=systemId(text(existing.getSystemCode()));
            if(!code.isEmpty()&&id.startsWith(code)&&id.length()>code.length())prefixes.add(code);
        }
        String prefix=prefixes.size()==1?prefixes.iterator().next():null;
        if(prefixes.isEmpty()&&id.matches("[0-9]{2}[A-Za-z0-9_.-]+"))prefix=id.substring(0,2);
        if(prefix==null||!id.substring(prefix.length()).matches("[A-Za-z0-9_.-]+"))
            throw new IllegalArgumentException("新增接口 "+id+" 无法唯一识别系统标识和文件类型，请核对初版系统映射");
        Entry entry=new Entry();entry.setApsysid(id);entry.setSystemCode(prefix);entry.setFileType(id.substring(prefix.length()));entry.setSystemGroup("");entry.setSystemName("");
        Map<String,Entry> systems=new LinkedHashMap<>();for(Entry existing:catalog.getEntries().values())if(systemId(existing.getSystemCode()).equals(prefix))systems.put(existing.getSystemName(),existing);
        if(systems.size()==1){Entry system=systems.values().iterator().next();entry.setSystemCode(system.getSystemCode());entry.setSystemName(system.getSystemName());entry.setSystemGroup(system.getSystemGroup());}
        if(!entry.getSystemName().isEmpty())entry.getSystemNames().add(entry.getSystemName());
        entry.getFields().put("系统标识",entry.getSystemCode());entry.getFields().put("文件类型",entry.getFileType());entry.getFields().put("投产批次",version.getBatchNo());return entry;
    }
    private static boolean usesDfileRules(Version version){
        // A legacy publication replays the fields and rules that were actually confirmed at its publication.
        return "DFILE".equals(version.getModule())&&(!version.isPublished()||version.getDfileAnalysisVersion()>0);
    }
    private void fieldFromSql(Entry entry,String sql,String header){if(entry.getSql().containsKey(sql)){String value=text(entry.getSql().get(sql));entry.getFields().put(header,value);for(Map<String,String> row:entry.getVariants())row.put(header,value);}}
    private String group(String module,String sheet){return definitions.path(module).path(sheet).path("group").asText(sheet);}
    public static String systemId(String system){if(system.equalsIgnoreCase("PE"))return "01";if(system.matches("[0-9]+\\.0"))system=system.substring(0,system.length()-2);if(system.matches("[0-9]"))return "0"+system;return system;}
    private void validateId(String id){if(id.isEmpty()||id.length()>150||id.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("接口系统标识/文件类型无效");}
    private static String text(String value){return value==null?"":value;}
    private static String normalized(String value){return text(value).replaceAll("[\\s（）()_-]","").toUpperCase(Locale.ROOT);}
    private static Map<String,Integer> header(XlsxWorkbook.Row row){Map<String,Integer> header=new LinkedHashMap<>();for(int i=0;i<row.values.size();i++)if(!row.get(i).isEmpty()&&!header.containsKey(row.get(i)))header.put(row.get(i),i);return header;}
    private static String get(XlsxWorkbook.Row row,Map<String,Integer> header,String name){return header.containsKey(name)?row.get(header.get(name)):"";}
    private static Map<String,String> fields(XlsxWorkbook.Row row,Map<String,Integer> header){Map<String,String> result=new LinkedHashMap<>();for(Map.Entry<String,Integer> entry:header.entrySet())result.put(entry.getKey(),row.get(entry.getValue()));return result;}
    private static String column(int number){StringBuilder result=new StringBuilder();for(int n=number;n>0;n=(n-1)/26)result.insert(0,(char)('A'+(n-1)%26));return result.toString();}
    private static void warning(List<String> warnings,String message){if(warnings.size()<100&&!warnings.contains(message))warnings.add(message);}
}
