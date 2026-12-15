package com.autopack.service;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import static com.autopack.service.WorkstationModel.ProductionTask;

/** Checks for tasks edited on the page, and the list of edits not yet written back to the document. */
final class TaskEdits {
    private TaskEdits() {}
    static final String[] FIELDS={"批次","任务编号","任务名称","B包时间","SP包时间","改造内容"};

    static ProductionTask clean(ProductionTask input) {
        if(input==null)throw new IllegalArgumentException("缺少任务内容");
        ProductionTask task=new ProductionTask();
        task.setTaskNo(text(input.getTaskNo(),"任务编号",60,true));task.setName(text(input.getName(),"任务名称",300,false));
        task.setBatchNo(text(input.getBatchNo(),"批次",40,false));task.setContent(multiline(input.getContent()));
        task.setFeatureDate(date(input.getFeatureDate(),"B包时间"));task.setSpDate(date(input.getSpDate(),"SP包时间"));
        return task;
    }
    /** One field of a batch edit, checked on its own so the fields not edited stay exactly as they are. */
    static String field(String key,String value) {
        switch(key==null?"":key) {
            case "batchNo":return text(value,"批次",40,false);
            case "name":return text(value,"任务名称",300,false);
            case "featureDate":return date(value,"B包时间");
            case "spDate":return date(value,"SP包时间");
            case "content":return multiline(value);
            default:throw new IllegalArgumentException("不能批量修改的字段："+key);
        }
    }
    private static String text(String value,String label,int max,boolean required) {
        String trimmed=value==null?"":value.trim();
        if(trimmed.isEmpty()){if(required)throw new IllegalArgumentException("请填写"+label);return null;}
        if(trimmed.length()>max)throw new IllegalArgumentException(label+"不能超过 "+max+" 个字符");
        if(trimmed.matches(".*\\p{Cntrl}.*"))throw new IllegalArgumentException(label+"不能包含换行或控制字符");
        return trimmed;
    }
    private static String multiline(String value) {
        String trimmed=value==null?"":value.replace("\r\n","\n").trim();
        if(trimmed.isEmpty())return null;
        if(trimmed.length()>4000)throw new IllegalArgumentException("改造内容不能超过 4000 个字符");
        if(trimmed.matches("(?s).*[\\p{Cntrl}&&[^\\n\\t]].*"))throw new IllegalArgumentException("改造内容不能包含控制字符");
        return trimmed;
    }
    /** yyyy-MM-dd; other text (kept from the document as it was) is allowed so an unrelated edit does not fail. */
    private static String date(String value,String label) {
        String trimmed=value==null?"":value.trim();
        if(trimmed.isEmpty())return null;
        if(trimmed.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))try{LocalDate.parse(trimmed);}catch(DateTimeParseException ex){throw new IllegalArgumentException(label+"不是有效日期："+trimmed);}
        if(trimmed.length()>40||trimmed.matches(".*\\p{Cntrl}.*"))throw new IllegalArgumentException(label+"格式无效");
        return trimmed;
    }

    /** Real task numbers (such as M-202601-1) are unique; placeholders such as 待确认任务 are unique with the name. */
    static String key(ProductionTask task) {
        String no=nz(task.getTaskNo());return real(no)?no:no+"|"+nz(task.getName());
    }
    static boolean real(String no){return no.matches("[A-Za-z]+-[0-9].*");}
    static void checkUnique(List<ProductionTask> tasks,ProductionTask task,String exceptId) {
        String key=key(task);
        for(ProductionTask other:tasks)if(!other.getId().equals(exceptId)&&key(other).equals(key))
            throw new IllegalArgumentException(real(nz(task.getTaskNo()))?"任务编号 "+task.getTaskNo()+" 已存在":"已有同编号同名称的任务");
    }

    static String[] values(ProductionTask task){return new String[]{task.getBatchNo(),task.getTaskNo(),task.getName(),task.getFeatureDate(),task.getSpDate(),task.getContent()};}

    /** Edits between the document's tasks ({@code base}) and the page's, matched by task id. */
    static Map<String,Object> diff(List<ProductionTask> base,List<ProductionTask> tasks) {
        Map<String,ProductionTask> before=new LinkedHashMap<>();for(ProductionTask task:base)before.put(task.getId(),task);
        Set<String> seen=new HashSet<>();List<Map<String,Object>> added=new ArrayList<>(),removed=new ArrayList<>(),changed=new ArrayList<>();
        for(ProductionTask task:tasks) {
            ProductionTask old=before.get(task.getId());seen.add(task.getId());
            if(old==null){added.add(row(task));continue;}
            List<Map<String,String>> fields=new ArrayList<>();String[] a=values(old),b=values(task);
            for(int i=0;i<FIELDS.length;i++)if(!nz(a[i]).equals(nz(b[i]))){Map<String,String> field=new LinkedHashMap<>();field.put("field",FIELDS[i]);field.put("before",a[i]);field.put("after",b[i]);fields.add(field);}
            if(!fields.isEmpty()){Map<String,Object> change=row(task);change.put("fields",fields);changed.add(change);}
        }
        for(ProductionTask task:base)if(!seen.contains(task.getId()))removed.add(row(task));
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("added",added);result.put("removed",removed);result.put("changed",changed);
        result.put("total",added.size()+removed.size()+changed.size());
        return result;
    }
    private static Map<String,Object> row(ProductionTask task){Map<String,Object> row=new LinkedHashMap<>();row.put("id",task.getId());row.put("batchNo",task.getBatchNo());row.put("taskNo",task.getTaskNo());row.put("name",task.getName());return row;}
    static String nz(String value){return value==null?"":value.trim();}
}
