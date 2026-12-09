package com.autopack.service;

import com.autopack.util.XlsxWorkbook;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import static com.autopack.service.WorkstationModel.*;

/**
 * Writes the page's task edits into the product management workbook. Only the rows of the scheduled sheet change:
 * edited fields of existing rows (each cell keeps its format), new tasks appended after the last task row and styled
 * like it, deleted tasks removed with the rows below moving up. Other sheets, columns and formatting stay as they are.
 */
final class TaskWorkbookWriter {
    private TaskWorkbookWriter() {}
    private static final LocalDate EXCEL_EPOCH=LocalDate.of(1899,12,30);

    static final class Written {
        final byte[] bytes;final ProductionTaskParser.Result parsed;
        Written(byte[] bytes,ProductionTaskParser.Result parsed){this.bytes=bytes;this.parsed=parsed;}
    }

    /** {@code document} must be the workbook the ledger's base was read from. Returns the rewritten workbook, parsed again, with task ids. */
    static Written write(byte[] document,TaskLedger ledger,ProductionTaskParser parser) {
        ProductionTaskParser.Result original=parser.parse(document);
        Map<String,ProductionTask> base=new LinkedHashMap<>();for(ProductionTask task:ledger.getBase())base.put(task.getId(),task);
        Map<Integer,Map<Integer,Object>> updates=new TreeMap<>();List<Map<Integer,Object>> appended=new ArrayList<>();Set<Integer> removed=new TreeSet<>();
        List<ProductionTask> added=new ArrayList<>();Set<String> kept=new HashSet<>();
        for(ProductionTask task:ledger.getTasks()) {
            ProductionTask old=base.get(task.getId());
            if(old==null||old.getRow()==null){added.add(task);continue;}
            kept.add(task.getId());
            String[] before=TaskEdits.values(old),after=TaskEdits.values(task);Map<Integer,Object> cells=new TreeMap<>();
            for(int i=0;i<before.length;i++)if(!TaskEdits.nz(before[i]).equals(TaskEdits.nz(after[i])))cells.put(column(original,TaskEdits.FIELDS[i]),cell(TaskEdits.FIELDS[i],after[i]));
            if(!cells.isEmpty())updates.put(old.getRow(),cells);
        }
        for(ProductionTask old:ledger.getBase())if(!kept.contains(old.getId())&&old.getRow()!=null)removed.add(old.getRow());
        for(ProductionTask task:added) {
            Map<Integer,Object> cells=new TreeMap<>();String[] values=TaskEdits.values(task);
            for(int i=0;i<values.length;i++)if(!TaskEdits.nz(values[i]).isEmpty())cells.put(column(original,TaskEdits.FIELDS[i]),cell(TaskEdits.FIELDS[i],values[i]));
            appended.add(cells);
        }
        int last=original.headerRow;for(ProductionTask task:original.tasks)last=Math.max(last,task.getRow());
        XlsxWorkbook book=new XlsxWorkbook(document);
        book.editRows(original.sheet,updates,appended,last,removed);
        byte[] bytes=book.bytes();
        // Read the result back: it must hold exactly the page's tasks, which also gives every task its new row.
        ProductionTaskParser.Result parsed=parser.parse(bytes);
        Map<Integer,String> idByRow=new HashMap<>();
        for(ProductionTask task:ledger.getTasks()) {
            ProductionTask old=base.get(task.getId());
            int row;
            if(old==null||old.getRow()==null)row=last-before(removed,last)+added.indexOf(task)+1;
            else row=old.getRow()-before(removed,old.getRow())+(old.getRow()>last?added.size():0);
            idByRow.put(row,task.getId());
        }
        Map<String,ProductionTask> wanted=new HashMap<>();for(ProductionTask task:ledger.getTasks())wanted.put(task.getId(),task);
        if(parsed.tasks.size()!=ledger.getTasks().size())throw new IllegalStateException("写回结果核对失败：文档中有 "+parsed.tasks.size()+" 条任务，页面有 "+ledger.getTasks().size()+" 条");
        for(ProductionTask task:parsed.tasks) {
            String id=idByRow.get(task.getRow());ProductionTask expected=id==null?null:wanted.get(id);
            if(expected==null||!same(expected,task))throw new IllegalStateException("写回结果核对失败：第 "+task.getRow()+" 行与页面记录不一致");
            task.setId(id);
        }
        return new Written(bytes,parsed);
    }
    private static int before(Set<Integer> removed,int row){int count=0;for(int r:removed)if(r<row)count++;return count;}
    private static boolean same(ProductionTask a,ProductionTask b){String[] x=TaskEdits.values(a),y=TaskEdits.values(b);for(int i=0;i<x.length;i++)if(!TaskEdits.nz(x[i]).equals(TaskEdits.nz(y[i])))return false;return true;}

    private static int column(ProductionTaskParser.Result parsed,String field) {
        Integer column=parsed.columns.get(field);
        if(column==null)throw new IllegalArgumentException("“"+parsed.sheet+"”工作表中没有“"+field+"”列，无法写回该字段");
        return column;
    }
    /** Dates become Excel day numbers (the column's date format shows them), batch numbers become numbers, the rest text. */
    private static Object cell(String field,String value) {
        if(value==null||value.trim().isEmpty())return null;
        if((field.equals("B包时间")||field.equals("SP包时间"))&&value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))return ChronoUnit.DAYS.between(EXCEL_EPOCH,LocalDate.parse(value));
        if(field.equals("批次")&&value.matches("[1-9][0-9]{0,8}"))return Long.parseLong(value);
        return value;
    }
}
