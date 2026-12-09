package com.autopack.service;

import com.autopack.util.XlsxWorkbook;
import org.springframework.stereotype.Component;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * Reads the scheduled production tasks from the product management workbook. The sheet is "已排期" (the workbook in use
 * spells it "己排期"); a workbook with a single sheet is read directly. Columns are found by their header text, so
 * extra or reordered columns do not matter: 批次, 任务编号, 任务名称, B包时间, SP包时间, 改造内容.
 */
@Component
public class ProductionTaskParser {
    static final List<String> SHEETS=Arrays.asList("已排期","己排期");
    private static final int WIDTH=100;
    static final String BATCH="批次",NO="任务编号",NAME="任务名称",B_DATE="B包时间",SP_DATE="SP包时间",CONTENT="改造内容";
    static final List<String> HEADERS=Arrays.asList(BATCH,NO,NAME,B_DATE,SP_DATE,CONTENT);
    private static final List<DateTimeFormatter> TEXT_DATES=Arrays.asList(DateTimeFormatter.ofPattern("yyyy-M-d"),DateTimeFormatter.ofPattern("yyyy/M/d"),
            DateTimeFormatter.ofPattern("yyyy.M.d"),DateTimeFormatter.ofPattern("yyyy年M月d日"),DateTimeFormatter.ofPattern("yyyyMMdd"));

    public static final class Result {
        public String sheet;public final List<WorkstationModel.ProductionTask> tasks=new ArrayList<>();public final List<String> warnings=new ArrayList<>();
        /** 1-based column of each known header in the sheet, and the header's row; used when writing changes back. */
        public final Map<String,Integer> columns=new LinkedHashMap<>();public int headerRow;
    }

    public Result parse(byte[] bytes) {
        XlsxWorkbook book;
        try{book=new XlsxWorkbook(bytes);}catch(IllegalArgumentException ex){throw new IllegalArgumentException("无法读取 Excel 文件："+ex.getMessage());}
        List<String> names=book.sheetNames();String sheet=null;
        for(String name:names)if(SHEETS.contains(name.trim()))sheet=name;
        if(sheet==null&&names.size()==1)sheet=names.get(0);
        if(sheet==null)throw new IllegalArgumentException("Excel 中没有“已排期”工作表，现有工作表："+String.join("、",names));
        List<XlsxWorkbook.Row> rows=book.rows(sheet,WIDTH);
        Map<String,Integer> columns=null;int start=0;
        for(int i=0;i<rows.size()&&i<10;i++) {
            Map<String,Integer> found=new HashMap<>();List<String> cells=rows.get(i).values;
            for(int c=0;c<cells.size();c++){String key=cells.get(c).replaceAll("\\s","");if(!key.isEmpty()&&!found.containsKey(key))found.put(key,c);}
            if(found.containsKey(NO)&&found.containsKey(NAME)){columns=found;start=i+1;break;}
        }
        if(columns==null)throw new IllegalArgumentException("“"+sheet+"”工作表前 10 行中找不到“任务编号”和“任务名称”表头");
        Result result=new Result();result.sheet=sheet;result.headerRow=rows.get(start-1).number;
        for(String header:HEADERS)if(columns.containsKey(header))result.columns.put(header,columns.get(header)+1);
        List<String> missing=new ArrayList<>();for(String header:Arrays.asList(BATCH,B_DATE,SP_DATE,CONTENT))if(!columns.containsKey(header))missing.add(header);
        if(!missing.isEmpty())result.warnings.add("缺少列："+String.join("、",missing)+"，这些字段导入为空");
        for(int i=start;i<rows.size();i++) {
            XlsxWorkbook.Row row=rows.get(i);
            String no=cell(row,columns,NO),name=cell(row,columns,NAME);
            if(no.isEmpty()&&name.isEmpty())continue; // summary rows such as 合计 carry no task
            WorkstationModel.ProductionTask task=new WorkstationModel.ProductionTask();task.setRow(row.number);
            task.setBatchNo(number(cell(row,columns,BATCH)));task.setTaskNo(no);task.setName(name);task.setContent(cell(row,columns,CONTENT));
            task.setFeatureDate(date(cell(row,columns,B_DATE),row.number,B_DATE,result.warnings));
            task.setSpDate(date(cell(row,columns,SP_DATE),row.number,SP_DATE,result.warnings));
            result.tasks.add(task);
        }
        if(result.tasks.isEmpty())throw new IllegalArgumentException("“"+sheet+"”工作表中没有任务数据");
        return result;
    }

    private static String cell(XlsxWorkbook.Row row,Map<String,Integer> columns,String header){Integer index=columns.get(header);return index==null?"":row.get(index).trim();}

    /** Batch numbers stored as numbers come back as "2609" or "2609.0". */
    private static String number(String value){return value.matches("[0-9]+\\.0+")?value.substring(0,value.indexOf('.')):value;}

    /** Excel stores dates as day serials; typed text dates are accepted too. Anything else is kept as text with a warning. */
    static String date(String value,int line,String header,List<String> warnings) {
        if(value.isEmpty())return null;
        if(value.matches("[0-9]+(\\.[0-9]+)?")) {
            double serial=Double.parseDouble(value);
            if(serial>=20000&&serial<=80000)return LocalDate.of(1899,12,30).plusDays((long)Math.floor(serial)).toString();
        }
        String text=value.replaceAll("\\s.*$","");
        for(DateTimeFormatter format:TEXT_DATES)try{return LocalDate.parse(text,format).toString();}catch(DateTimeParseException ignored){}
        warnings.add("第 "+line+" 行的"+header+"“"+value+"”不是日期，已原样保留，按时间筛选时不会命中");
        return value;
    }
}
