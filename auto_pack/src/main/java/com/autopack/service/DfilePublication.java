package com.autopack.service;

import java.util.*;
import static com.autopack.service.WorkstationModel.*;
import static com.autopack.service.InterfaceSqlParser.Operation;

/** Cross-file evidence in a DFILE release for menu permissions, FTP services and channel changes. */
final class DfilePublication {
    private static final String WEB="A.WEB渠道", AUTO="B.自动转发", BOTH="C.WEB渠道+自动转发渠道";
    private final Set<String> newTypes=new LinkedHashSet<>(), flagChanges=new LinkedHashSet<>();
    private final Set<String> menuTypes=new HashSet<>();
    private boolean unresolvedMenu;
    private final Map<String,Set<String>> menuPermissions=new LinkedHashMap<>(), ftpServices=new LinkedHashMap<>();
    private final Map<String,List<Operation>> functions=new LinkedHashMap<>(), ftp=new LinkedHashMap<>();

    DfilePublication(Catalog original, Version version) {
        for(Operation op:version.getOperations()) {
            String table=op.getTable();
            for(String id:op.getKeys()) {
                if("wttfileregexp".equals(table)&&op.getValues().containsKey("isforauto"))flagChanges.add(id);
                if(!"UPDATE".equals(op.getAction())){
                    if("wttfunction".equals(table))functions.computeIfAbsent(id,k->new ArrayList<>()).add(op);
                    if("bpsftpconf".equals(table))ftp.computeIfAbsent(id,k->new ArrayList<>()).add(op);
                }
                if(!"INSERT".equals(op.getAction()))continue;
                if("wttfileregexp".equals(table)){
                    newTypes.add(id);
                    Set<String> services=ftpServices.computeIfAbsent(id,k->new LinkedHashSet<>());
                    for(String column:Arrays.asList("ftpsrvcde","retsrvcde")){
                        String service=op.getValues().get(column);
                        if(service!=null&&!service.isEmpty())services.add(service);
                    }
                    services.add("00000_A_B_SEND_"+id);services.add("00000_B_A_GET_"+id);
                }
            }
        }
        // optionid is shared by many texts. Only the composite menu key (optionid, optionsn)
        // links a function to the bptoption.description that contains the full apsysid.
        Map<List<String>,Map<String,String>> menus=new LinkedHashMap<>(),relations=new LinkedHashMap<>(),roles=new LinkedHashMap<>();
        for(Operation op:version.getMenuRows()){
            Map<List<String>,Map<String,String>> rows;
            if("bptoption".equals(op.getTable()))rows=menus;
            else if("wttoptionfuncrelation".equals(op.getTable()))rows=relations;
            else if("wttrolefuncrelation".equals(op.getTable()))rows=roles;
            else continue;
            List<String> key=rows==menus?menuKey(op.getValues()):op.getKeys();
            if(key==null)continue;
            if("DELETE".equals(op.getAction()))rows.remove(key);
            else if("INSERT".equals(op.getAction()))rows.put(key,new LinkedHashMap<>(op.getValues()));
            else rows.computeIfAbsent(key,k->new LinkedHashMap<>()).putAll(op.getValues());
        }
        for(Map<String,String> option:menus.values()){
            String id=option.get("description");
            if(id==null||id.isEmpty())unresolvedMenu=true;else menuTypes.add(id);
        }
        Set<String> relatedFunctions=new HashSet<>();
        for(Map<String,String> values:relations.values()){
            Map<String,String> option=menus.get(menuKey(values));
            if(option==null){unresolvedMenu=true;continue;}
            String id=option.get("description"),type=option.get("value"),func=values.get("functionid");
            if(id==null||type==null||type.isEmpty()||!id.endsWith(type)){unresolvedMenu=true;continue;}
            relatedFunctions.add(func);
            if(newTypes.contains(id)&&func!=null&&!func.isEmpty())menuPermissions.computeIfAbsent(id,k->new LinkedHashSet<>()).add(func);
        }
        for(Map<String,String> role:roles.values())if(!relatedFunctions.contains(role.get("funcid")))unresolvedMenu=true;
        Set<String> claimedPermissions=new HashSet<>();
        for(Map.Entry<String,Set<String>> target:menuPermissions.entrySet())for(String func:target.getValue()){
            if(!claimedPermissions.add(func))throw new IllegalArgumentException("同一版本的权限 ID "+func+" 被多个新增文件类型引用，请核对菜单关联");
            checkInsert("权限 ID",func,functions.get(func),original.getFunctions().containsKey(func));
        }
        for(Set<String> services:ftpServices.values())for(String service:services)
            checkInsert("FTP 服务码",service,ftp.get(service),original.getFtp().containsKey(service));
        functions.values().removeIf(ops->"DELETE".equals(ops.get(ops.size()-1).getAction()));
        ftp.values().removeIf(ops->"DELETE".equals(ops.get(ops.size()-1).getAction()));
    }

    private static List<String> menuKey(Map<String,String> values){
        String option=values.get("optionid"),sn=values.get("optionsn");
        return option==null||option.isEmpty()||sn==null||sn.isEmpty()?null:Arrays.asList(option,sn.replaceFirst("^0+(?=[0-9]+$)",""));
    }
    private static void checkInsert(String label,String id,List<Operation> operations,boolean existing){
        if(operations==null)return;
        boolean occupied=existing,inLedger=existing;
        for(Operation op:operations){
            if("DELETE".equals(op.getAction())){occupied=false;inLedger=false;continue;}
            if(occupied)throw new IllegalArgumentException(op.getFile()+" 第 "+op.getLine()+" 行：新增文件类型的"+label+" "+id
                    +(inLedger?" 已存在于当前台账":" 在本版本中重复新增")+"，请重新核对编号");
            occupied=true;
        }
    }
    void apply(Catalog catalog,Version version,List<String> warnings){
        for(InterfaceSqlParser.Issue issue:version.getMenuIssues())
            warn(warnings,issue.getFile()+" 第 "+issue.getLine()+" 行：菜单或角色关联未能完整核对，"+issue.getMessage());
        Set<String> unboundNewFunctions=new HashSet<>(functions.keySet());
        for(Map.Entry<String,Set<String>> target:menuPermissions.entrySet()){
            Entry entry=catalog.getEntries().get(target.getKey());
            if(entry==null||entry.isDeleted())continue;
            for(String func:target.getValue()){
                Permission permission=catalog.getFunctions().get(func);
                if(permission==null)continue;
                permission.getTargets().add(entry.getApsysid());
                permission.getExcludedTargets().remove(entry.getApsysid());
                if(!entry.getSystemGroup().isEmpty())permission.getTargetGroups().computeIfAbsent(entry.getApsysid(),k->new LinkedHashSet<>()).add(entry.getSystemGroup());
                unboundNewFunctions.remove(func);
            }
        }
        for(String id:flagChanges){
            Entry entry=catalog.getEntries().get(id);
            if(entry==null||entry.isDeleted())continue;
            String flag=entry.getSql().get("isforauto");
            if(flag==null||flag.isEmpty())continue;
            if(!"0".equals(flag)&&!"1".equals(flag))throw new IllegalArgumentException(id+" 的 isforauto 须为 0 或 1");
            String override=version.getOverrides().getOrDefault(id,Collections.emptyMap()).get("申请渠道");
            if(override!=null&&!override.trim().isEmpty()){
                String channel=override.trim();
                if("0".equals(flag)?!channel.startsWith("A."):!channel.startsWith("B.")&&!channel.startsWith("C."))
                    throw new IllegalArgumentException(id+" 的申请渠道与 SQL 的 isforauto="+flag+" 不一致");
                if(channel.startsWith("B.")&&!menuPermissions.getOrDefault(id,Collections.emptySet()).isEmpty())
                    throw new IllegalArgumentException(id+" 在本版本中关联了菜单权限，无法登记为仅自动转发");
                continue;
            }
            boolean manual=menuPermissions.getOrDefault(id,Collections.emptySet()).stream().anyMatch(catalog.getFunctions()::containsKey);
            boolean onlyFtp=newTypes.contains(id)&&!manual&&!menuTypes.contains(id)&&!unresolvedMenu
                    &&unboundNewFunctions.isEmpty()&&version.getMenuIssues().isEmpty()
                    &&ftpServices.get(id).stream().anyMatch(ftp::containsKey);
            setChannel(entry.getFields(),flag,manual,onlyFtp);
            for(Map<String,String> row:entry.getVariants())setChannel(row,flag,manual,onlyFtp);
        }
        for(String id:newTypes){
            Entry entry=catalog.getEntries().get(id);
            if(entry!=null&&!entry.isDeleted())checkDirections(entry,catalog,warnings);
        }
    }
    private void checkDirections(Entry entry,Catalog catalog,List<String> warnings){
        String id=entry.getApsysid();
        Set<String> bound=menuPermissions.getOrDefault(id,Collections.emptySet());
        String channel=entry.getFields().getOrDefault("申请渠道","");
        boolean send=ftp.containsKey("00000_A_B_SEND_"+id),get=ftp.containsKey("00000_B_A_GET_"+id);
        if(channel.startsWith("B.")){
            if(!send&&!get)warn(warnings,id+" 仅自动转发，本版本未找到该文本的 SEND 或 GET 服务");
            return;
        }
        if(bound.isEmpty()){
            if((send||get)&&(channel.startsWith("A.")||channel.startsWith("C.")))
                warn(warnings,id+" 有"+(send?(get?" SEND、GET":" SEND"):" GET")+" 服务，本版本未找到明确关联的菜单权限，请核对"
                        +(send?(get?"上传、复核、查询、下载":"上传、复核、查询"):"下载")+"权限");
            return;
        }
        Set<String> actions=new LinkedHashSet<>(),expected=new LinkedHashSet<>();
        if(send)expected.addAll(Arrays.asList("上传","复核","查询"));
        if(get)expected.add("下载");
        boolean unknown=false;
        for(String func:bound){
            Permission permission=catalog.getFunctions().get(func);
            String name=permission==null||permission.getEntry()==null?"":permission.getEntry().trim();
            String action=null;
            for(String label:Arrays.asList("上传","复核","查询","下载"))if(name.endsWith(label))action=label;
            if(action==null||!actions.add(action)){
                warn(warnings,id+" 的权限 ID "+func+(action==null?" 无法从权限名称确认上传、复核、查询或下载动作":" 与其他权限重复对应"+action));
                unknown=true;
            }
        }
        if(!send&&!get){warn(warnings,id+" 已关联菜单权限，但本版本未找到该文本的 SEND 或 GET 服务");return;}
        Set<String> missing=new LinkedHashSet<>(expected),extra=new LinkedHashSet<>(actions);
        missing.removeAll(actions);extra.removeAll(expected);
        if(!missing.isEmpty()||!extra.isEmpty()){
            warn(warnings,id+" 的权限与本版本 "+(send?(get?"SEND、GET":"SEND"):"GET")+" 不一致"
                    +(missing.isEmpty()?"":"，缺少"+String.join("、",missing))+(extra.isEmpty()?"":"，多出"+String.join("、",extra)));
        }else if(!unknown){
            String mode=send?(get?"模式1：上传+复核+下载":"模式2：上传+复核"):"模式3：下载";
            entry.getFields().put("WEB渠道模式",mode);
            for(Map<String,String> row:entry.getVariants())row.put("WEB渠道模式",mode);
        }
    }
    private static void warn(List<String> warnings,String message){if(warnings.size()<100)warnings.add(message);}
    private static void setChannel(Map<String,String> row,String flag,boolean manual,boolean onlyFtp){
        String previous=row.getOrDefault("申请渠道","");
        if("0".equals(flag))row.put("申请渠道",WEB);
        else if(manual)row.put("申请渠道",BOTH);
        else if(onlyFtp)row.put("申请渠道",AUTO);
        else if(previous.startsWith("A."))row.put("申请渠道",BOTH);
        // isforauto=1 alone cannot distinguish WEB + auto from auto only.
    }
}
