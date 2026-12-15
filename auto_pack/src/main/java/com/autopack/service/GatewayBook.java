package com.autopack.service;

import com.autopack.util.XlsxWorkbook;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import static com.autopack.service.GatewayModel.*;

/**
 * The interface list of one file gateway module (FILEGD 国内 / FILEGO 海外): the sheets of the BPS file gateway workbook
 * (FILEGD: 批转联订阅清单, 申请明细, 涉及系统; FILEGO: 申请明细, 涉及系统). Rows are kept as they are in the workbook, one record per row; a row
 * struck through in the workbook, or whose 状态 says 删除, is marked deleted. An import replaces the list after a preview (rows matched by system,
 * interface and batch keep their ids); page edits change single fields or the deleted mark and are overwritten by the next import.
 */
@Slf4j
public class GatewayBook {
    /** Per module: key, sheet name in the workbook, title on the page, region, kind. */
    static final Map<String,String[][]> MODULES;
    static {
        Map<String,String[][]> modules=new LinkedHashMap<>();
        modules.put("FILEGD",new String[][]{{"subscription","批转联订阅清单-国内","批转联订阅清单","国内","批转联订阅"},{"apply","申请明细-国内","申请明细","国内","申请明细"},{"systems","涉及系统-国内","涉及系统","国内","涉及系统"}});
        modules.put("FILEGO",new String[][]{{"apply","申请明细-海外-系统订阅","申请明细","海外","申请明细"},{"systems","涉及系统-海外","涉及系统","海外","涉及系统"}});
        MODULES=Collections.unmodifiableMap(modules);
    }
    private final String[][] SHEETS;
    private static final int WIDTH=128,MAX_VALUE=4000;
    private static final Set<String> ERRORS=new HashSet<>(Arrays.asList("#N/A","#REF!","#NAME?","#VALUE!","#DIV/0!","#NULL!","#NUM!","#SPILL!","#CALC!"));
    private static final long PENDING_NANOS=Duration.ofMinutes(10).toNanos();

    private final Path root,sources,index,backup;private final ObjectMapper mapper;
    private GatewayState state;
    private final Map<String,Pending> pending=new LinkedHashMap<>();
    private static final class Pending {Preview preview;List<Sheet> sheets;byte[] bytes;long created=System.nanoTime();}

    /** {@code directory}: the module's own directory, holding state.json and the imported workbooks. */
    GatewayBook(Path directory,String module,ObjectMapper mapper) throws IOException {
        this.SHEETS=MODULES.get(module);if(SHEETS==null)throw new IllegalArgumentException("产品模块无效");
        this.mapper=mapper;this.root=directory.toAbsolutePath().normalize();
        Files.createDirectories(root);this.sources=root.resolve("sources");Files.createDirectories(sources);
        if(Files.isSymbolicLink(root)||Files.isSymbolicLink(sources))throw new IOException("文件网关清单目录无效");
        index=root.resolve("state.json");backup=root.resolve("state.json.bak");state=load();for(Sheet sheet:state.getSheets())ensure(sheet);
    }
    private GatewayState load() throws IOException {
        for(Path file:new Path[]{index,backup}) {
            if(!Files.isRegularFile(file))continue;
            try{return mapper.readValue(file.toFile(),GatewayState.class);}
            catch(IOException ex){log.warn("文件网关清单 {} 无法读取，尝试备份",file.getFileName(),ex);}
        }
        if(Files.exists(index))throw new IOException("文件网关清单数据无法读取，请检查 "+index);
        return new GatewayState();
    }
    private void save(GatewayState next) throws IOException {
        byte[] content=mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(next);
        Path temporary=root.resolve("state-"+UUID.randomUUID()+".tmp");
        try {
            write(temporary,content);
            if(Files.isRegularFile(index))Files.copy(index,backup,StandardCopyOption.REPLACE_EXISTING);
            try{Files.move(temporary,index,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
            catch(AtomicMoveNotSupportedException ex){Files.move(temporary,index,StandardCopyOption.REPLACE_EXISTING);}
        } finally {Files.deleteIfExists(temporary);}
        state=next;
    }
    private static void write(Path file,byte[] content) throws IOException {
        try(FileChannel channel=FileChannel.open(file,StandardOpenOption.CREATE,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING)) {
            java.nio.ByteBuffer buffer=java.nio.ByteBuffer.wrap(content);while(buffer.hasRemaining())channel.write(buffer);channel.force(true);
        }
    }
    private GatewayState copy(GatewayState value){return mapper.convertValue(value,GatewayState.class);}

    public synchronized GatewayState list(){return copy(state);}

    // ---- import
    /** Reads the workbook and compares it with the list; nothing is saved until {@link #confirm}. */
    public Preview preview(String name,byte[] bytes) {
        if(bytes==null||bytes.length==0)throw new IllegalArgumentException("请选择文件网关清单 XLSX");
        String fileName=name==null||name.trim().isEmpty()?"文件网关清单.xlsx":Paths.get(name).getFileName().toString();
        if(!fileName.toLowerCase(Locale.ROOT).endsWith(".xlsx"))throw new IllegalArgumentException("文件网关清单须为 XLSX");
        List<Sheet> sheets=parse(bytes);
        synchronized(this) {
            expire();
            Preview preview=compare(sheets);preview.setToken(UUID.randomUUID().toString());preview.setName(fileName);preview.setRevision(state.getRevision());preview.setInitial(state.getSource()==null);
            Pending item=new Pending();item.preview=preview;item.sheets=sheets;item.bytes=bytes;
            while(pending.size()>=2)pending.remove(pending.keySet().iterator().next());
            pending.put(preview.getToken(),item);return preview;
        }
    }
    public synchronized GatewayState confirm(String token,long revision) throws IOException {
        expire();Pending item=pending.get(token);
        if(item==null)throw new ResponseStatusException(HttpStatus.GONE,"导入预览已过期，请重新上传并核对");
        checkRevision(revision);
        if(item.preview.getRevision()!=state.getRevision())throw new ResponseStatusException(HttpStatus.CONFLICT,"清单在预览后已被修改，请重新预览");
        GatewayState next=copy(state);
        Source source=new Source();source.setId(UUID.randomUUID().toString());source.setName(item.preview.getName());source.setImportedAt(Instant.now().toString());
        Path file=sources.resolve(source.getId()+".xlsx");write(file,item.bytes);
        next.setSource(source);next.setSheets(keepIds(state.getSheets(),item.sheets));next.setRevision(state.getRevision()+1);
        Preview preview=item.preview;ImportRecord record=new ImportRecord();record.setId(source.getId());record.setName(source.getName());record.setImportedAt(source.getImportedAt());
        record.setAdded(preview.getAdded());record.setChanged(preview.getChanged());record.setRemoved(preview.getRemoved());record.setUnchanged(preview.getUnchanged());
        for(SheetCounts counts:preview.getSheets()){record.setTotal(record.getTotal()+counts.getTotal());record.setDeleted(record.getDeleted()+counts.getDeleted());}
        next.getImports().add(0,record);while(next.getImports().size()>50)next.getImports().remove(next.getImports().size()-1);
        try{save(next);}catch(IOException|RuntimeException ex){Files.deleteIfExists(file);throw ex;}
        pending.remove(token);return copy(state);
    }
    public synchronized byte[] source(String id) throws IOException {
        String wanted=id==null&&state.getSource()!=null?state.getSource().getId():id;
        if(wanted==null||!wanted.matches("[0-9a-f-]{36}"))throw new ResponseStatusException(HttpStatus.NOT_FOUND,"还没有导入文件网关清单");
        Path file=sources.resolve(wanted+".xlsx");if(!Files.isRegularFile(file))throw new ResponseStatusException(HttpStatus.NOT_FOUND,"原文件不存在");
        return Files.readAllBytes(file);
    }
    public synchronized String sourceName(String id) {
        if(id==null)return state.getSource()==null?"文件网关清单.xlsx":state.getSource().getName();
        return state.getImports().stream().filter(item->id.equals(item.getId())).map(ImportRecord::getName).findFirst().orElse("文件网关清单.xlsx");
    }
    private void expire(){long now=System.nanoTime();pending.values().removeIf(item->now-item.created>PENDING_NANOS);}
    private void checkRevision(long revision){if(revision!=state.getRevision())throw new ResponseStatusException(HttpStatus.CONFLICT,"文件网关清单已被其他操作修改，请刷新后重试");}

    // ---- page edits
    public synchronized GatewayState edit(long revision,List<Edit> edits) throws IOException {
        checkRevision(revision);
        if(state.getSource()==null)throw new IllegalArgumentException("请先导入文件网关清单");
        if(edits==null||edits.isEmpty())throw new IllegalArgumentException("没有需要修改的记录");
        if(edits.size()>5000)throw new IllegalArgumentException("一次最多修改 5000 条记录");
        GatewayState next=copy(state);String now=Instant.now().toString();Set<String> seen=new HashSet<>();int changed=0;
        for(Edit edit:edits) {
            if(edit==null)throw new IllegalArgumentException("修改记录为空");
            Sheet sheet=next.getSheets().stream().filter(item->item.getKey().equals(edit.getSheet())).findFirst().orElseThrow(()->new IllegalArgumentException("没有工作表 "+edit.getSheet()));
            if(Boolean.TRUE.equals(edit.getCreate())){add(sheet,edit,now);changed++;continue;}
            Record record=sheet.getRows().stream().filter(item->item.getId().equals(edit.getId())).findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"记录不存在，可能已被重新导入"));
            if(!seen.add(sheet.getKey()+"|"+record.getId()))throw new IllegalArgumentException("记录重复："+label(sheet,record));
            Map<String,Column> columns=new HashMap<>();for(Column column:sheet.getColumns())columns.put(column.getName(),column);
            boolean touched=false;
            for(Map.Entry<String,String> field:(edit.getFields()==null?Collections.<String,String>emptyMap():edit.getFields()).entrySet()) {
                Column column=columns.get(field.getKey());
                if(column==null)throw new IllegalArgumentException(sheet.getTitle()+" 没有列“"+field.getKey()+"”");
                if(column.isFormula())throw new IllegalArgumentException("“"+column.getName()+"”是公式计算列，请在原表修改后重新导入");
                String value=field.getValue()==null?"":field.getValue().replace("\r\n","\n").trim();
                if(value.length()>MAX_VALUE||value.matches("(?s).*[\\p{Cntrl}&&[^\\n\\t]].*"))throw new IllegalArgumentException(label(sheet,record)+" 的“"+column.getName()+"”过长或包含控制字符");
                if(!value.equals(record.getValues().getOrDefault(column.getName(),""))){record.getValues().put(column.getName(),value);touched=true;}
            }
            if(edit.getDeleted()!=null&&edit.getDeleted()!=record.isDeleted()){record.setDeleted(edit.getDeleted());touched=true;}
            if(touched){record.setEditedAt(now);changed++;}
        }
        if(changed==0)return copy(state);
        next.setRevision(state.getRevision()+1);save(next);return copy(state);
    }
    /** A record added on the page: it follows the last row of the sheet and is overwritten, like any page edit, by the next import. */
    private static void add(Sheet sheet,Edit edit,String now) {
        Map<String,Column> columns=new HashMap<>();for(Column column:sheet.getColumns())columns.put(column.getName(),column);
        Record record=new Record();record.setId(newId());record.setRow(sheet.getRows().stream().mapToInt(Record::getRow).max().orElse(sheet.getHeaderRow())+1);
        for(Column column:sheet.getColumns())record.getValues().put(column.getName(),"");
        boolean any=false;
        for(Map.Entry<String,String> field:(edit.getFields()==null?Collections.<String,String>emptyMap():edit.getFields()).entrySet()) {
            Column column=columns.get(field.getKey());
            if(column==null)throw new IllegalArgumentException(sheet.getTitle()+" 没有列“"+field.getKey()+"”");
            if(column.isFormula())throw new IllegalArgumentException("“"+column.getName()+"”是公式计算列，不能填写");
            String value=field.getValue()==null?"":field.getValue().replace("\r\n","\n").trim();
            if(value.length()>MAX_VALUE||value.matches("(?s).*[\\p{Cntrl}&&[^\\n\\t]].*"))throw new IllegalArgumentException("“"+column.getName()+"”过长或包含控制字符");
            if(!value.isEmpty())any=true;record.getValues().put(column.getName(),value);
        }
        if(!any)throw new IllegalArgumentException("新增记录至少填写一个字段");
        record.setDeleted(Boolean.TRUE.equals(edit.getDeleted()));record.setEditedAt(now);sheet.getRows().add(record);
    }
    private static String label(Sheet sheet,Record record){return sheet.getTitle()+" 第 "+record.getRow()+" 行";}

    // ---- reading the workbook
    List<Sheet> parse(byte[] bytes) {
        XlsxWorkbook workbook=new XlsxWorkbook(bytes,100);List<String> names=workbook.sheetNames(),missing=new ArrayList<>();
        for(String[] config:SHEETS)if(!names.contains(config[1]))missing.add(config[1]);
        if(!missing.isEmpty()){List<String> wanted=new ArrayList<>();for(String[] config:SHEETS)wanted.add(config[1]);throw new IllegalArgumentException("文件网关清单缺少工作表："+String.join("、",missing)+"（需要 "+String.join("、",wanted)+"）");}
        List<Sheet> result=new ArrayList<>();for(String[] config:SHEETS)result.add(sheet(workbook,config));return result;
    }
    private static final class RawCell {String raw,value;boolean formula,struck;}
    /** Excel error results (#N/A and the like) are blank, and non-breaking spaces around a value are dropped. */
    private static String clean(String value){String text=value.replace('\u00a0',' ').trim();return ERRORS.contains(text)?"":text;}
    private Sheet sheet(XlsxWorkbook workbook,String[] config) {
        String name=config[1];List<XlsxWorkbook.Row> rows=workbook.mergedRows(name,WIDTH);
        Set<String> struck=workbook.struckCells(name),dates=workbook.dateCells(name);
        XlsxWorkbook.Row header=null;
        for(XlsxWorkbook.Row row:rows){if(row.number>10)break;if(row.values.stream().anyMatch(value->value.contains("订阅系统"))){header=row;break;}}
        if(header==null)throw new IllegalArgumentException(name+" 前 10 行中没有找到表头（应包含“订阅系统”列）");
        // Cells of the data rows; rows holding nothing but formula results (template rows) are left out.
        List<Integer> numbers=new ArrayList<>();List<RawCell[]> cells=new ArrayList<>();
        for(XlsxWorkbook.Row row:rows) {
            if(row.number<=header.number)continue;
            Set<String> formulas=new HashSet<>(row.formulas);RawCell[] line=new RawCell[WIDTH];boolean data=false;
            for(int c=0;c<WIDTH;c++) {
                String ref=letter(c+1)+row.number;RawCell cell=new RawCell();cell.formula=formulas.contains(ref);cell.struck=struck.contains(ref);
                cell.raw=dates.contains(ref)?excelDate(row.get(c)):row.get(c);cell.value=clean(cell.raw);line[c]=cell;
                if(!cell.value.isEmpty()&&!cell.formula)data=true;
            }
            if(data){numbers.add(row.number);cells.add(line);}
        }
        Sheet sheet=new Sheet();sheet.setKey(config[0]);sheet.setSheetName(name);sheet.setTitle(config[2]);sheet.setRegion(config[3]);sheet.setKind(config[4]);sheet.setHeaderRow(header.number);
        // Columns: those with a heading or data; columns holding only Excel errors (#REF! and the like) are left out.
        List<Integer> kept=new ArrayList<>();Map<String,Integer> seenNames=new HashMap<>();
        for(int c=0;c<WIDTH;c++) {
            String heading=header.get(c).replaceAll("\\s+"," ").trim();boolean any=false,allFormula=true,allErrors=true;
            for(RawCell[] line:cells){RawCell cell=line[c];if(cell.raw.replace('\u00a0',' ').trim().isEmpty())continue;any=true;if(!cell.formula)allFormula=false;if(!ERRORS.contains(cell.raw.replace('\u00a0',' ').trim()))allErrors=false;}
            if(heading.isEmpty()&&!any)continue;
            if(any&&allErrors)continue;
            Column column=new Column();column.setLetter(letter(c+1));column.setFormula(any&&allFormula);
            String base=heading.isEmpty()?"列"+column.getLetter():heading,unique=base;
            if(seenNames.containsKey(base))unique=base+"（"+column.getLetter()+"列）";
            seenNames.put(base,c);column.setName(unique);sheet.getColumns().add(column);kept.add(c);
        }
        int statusAt=-1;for(int k=0;k<kept.size();k++)if("状态".equals(sheet.getColumns().get(k).getName()))statusAt=k;
        for(int i=0;i<cells.size();i++) {
            RawCell[] line=cells.get(i);Record record=new Record();record.setId(newId());record.setRow(numbers.get(i));
            int counted=0,crossed=0;
            for(int k=0;k<kept.size();k++) {
                Column column=sheet.getColumns().get(k);RawCell cell=line[kept.get(k)];String value=cell.value;
                if(!column.isFormula()&&value.matches("[0-9]{5}(\\.[0-9]+)?")&&(column.getName().contains("日期")||column.getName().contains("时间"))){double serial=Double.parseDouble(value);if(serial>20000&&serial<80000)value=excelDate(value);}
                record.getValues().put(column.getName(),value);
                // Deleted: most of the row's own (non-formula) values are struck through; helper formula columns do not count.
                if(!value.isEmpty()&&!column.isFormula()){counted++;if(cell.struck)crossed++;}
            }
            // Deleted: struck through, or the 状态 column says so (己删除 / 已删除 / 删除).
            record.setDeleted((counted>0&&crossed*2>counted)||(statusAt>=0&&line[kept.get(statusAt)].value.contains("删除")));sheet.getRows().add(record);
        }
        boolean apply="申请明细".equals(config[4]),subscription="批转联订阅".equals(config[4]);
        // The system column is the subscriber 批转联接口订阅系统 when the sheet has one; 涉及系统 sheets use their own 订阅系统 column.
        String system=find(sheet,"订阅系统"),code=find(sheet,"系统标识"),english=find(sheet,"英文名称"),batch=find(sheet,subscription?"订阅批次":"批次"),id=find(sheet,"接口id");
        if((apply||subscription)&&sheet.getColumns().stream().anyMatch(column->column.getName().equals("批转联接口订阅系统")))system="批转联接口订阅系统";
        sheet.setSystemColumn(system);sheet.setBatchColumn(batch);sheet.setStatusColumn(sheet.getColumns().stream().anyMatch(column->column.getName().equals("状态"))?"状态":null);
        String[] keys=subscription&&id!=null?new String[]{id}:apply||subscription?new String[]{code,english,batch}:new String[]{system,code};
        for(String key:keys)if(key!=null)sheet.getKeyColumns().add(key);
        if(subscription){
            addFilter(sheet,"订阅系统",system);addFilter(sheet,"发布系统",find(sheet,"发布系统"));addFilter(sheet,"订阅批次",batch);addFilter(sheet,"发布批次",find(sheet,"发布批次"));addFilter(sheet,"是否当天回盘",find(sheet,"是否当天回盘"));
        }
        ensure(sheet);
        return sheet;
    }
    private static void addFilter(Sheet sheet,String label,String column){if(column==null)return;Filter filter=new Filter();filter.setLabel(label);filter.setColumn(column);sheet.getFilters().add(filter);}
    /** Fills what a sheet needs but does not have: the default filters (system, batch, status) and the column an import-update matches by. */
    private static void ensure(Sheet sheet) {
        if(sheet.getFilters().isEmpty()){addFilter(sheet,"订阅系统",sheet.getSystemColumn());addFilter(sheet,"批次",sheet.getBatchColumn());addFilter(sheet,"状态",sheet.getStatusColumn());}
        if(sheet.getMatchColumn()==null){
            for(String key:sheet.getKeyColumns())if(key.contains("英文名称"))sheet.setMatchColumn(key);
            if(sheet.getMatchColumn()==null&&!sheet.getKeyColumns().isEmpty())sheet.setMatchColumn(sheet.getKeyColumns().get(0));
        }
    }
    private static String find(Sheet sheet,String part){for(Column column:sheet.getColumns())if(column.getName().contains(part))return column.getName();return null;}
    private static String newId(){return UUID.randomUUID().toString().replace("-","").substring(0,16);}
    static String excelDate(String value) {
        double serial;try{serial=Double.parseDouble(value.trim());}catch(NumberFormatException ex){return value;}
        if(serial<0||serial>2958465)return value;
        long seconds=Math.round(serial*86400);LocalDateTime time=LocalDateTime.of(1899,12,30,0,0).plusSeconds(seconds);
        if(serial<1)return time.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm"));
        return time.toLocalTime().equals(LocalTime.MIDNIGHT)?time.toLocalDate().toString():time.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
    }
    private static String letter(int number){StringBuilder name=new StringBuilder();for(int n=number;n>0;n=(n-1)/26)name.insert(0,(char)('A'+(n-1)%26));return name.toString();}

    // ---- comparing an import with the list
    /** Rows of one sheet with the same key are paired in order of appearance. */
    private static Map<Record,Record> pair(Sheet before,Sheet after) {
        Map<String,Deque<Record>> old=new HashMap<>();for(Record record:before.getRows())old.computeIfAbsent(key(before,record),k->new ArrayDeque<>()).add(record);
        Map<Record,Record> result=new IdentityHashMap<>();
        for(Record record:after.getRows()){Deque<Record> queue=old.get(key(after,record));if(queue!=null&&!queue.isEmpty())result.put(record,queue.poll());}
        return result;
    }
    private static String key(Sheet sheet,Record record) {
        if(sheet.getKeyColumns().isEmpty())return "#"+record.getRow();
        StringBuilder key=new StringBuilder();for(String column:sheet.getKeyColumns())key.append(record.getValues().getOrDefault(column,"").trim().toUpperCase(Locale.ROOT)).append('|');return key.toString();
    }
    private static String display(Sheet sheet,Record record) {
        List<String> parts=new ArrayList<>();for(String column:sheet.getKeyColumns()){String value=record.getValues().getOrDefault(column,"");if(!value.isEmpty())parts.add(value);}
        return parts.isEmpty()?"第 "+record.getRow()+" 行":String.join(" · ",parts);
    }
    private Preview compare(List<Sheet> incoming) {
        Preview preview=new Preview();Map<String,Sheet> current=new HashMap<>();for(Sheet sheet:state.getSheets())current.put(sheet.getKey(),sheet);
        for(Sheet after:incoming) {
            SheetCounts counts=new SheetCounts();counts.setKey(after.getKey());counts.setTitle(after.getTitle());counts.setTotal(after.getRows().size());
            counts.setDeleted((int)after.getRows().stream().filter(Record::isDeleted).count());
            Sheet before=current.get(after.getKey());
            if(before==null){counts.setAdded(after.getRows().size());preview.getSheets().add(counts);continue;}
            Map<Record,Record> pairs=pair(before,after);Set<Record> matched=Collections.newSetFromMap(new IdentityHashMap<>());
            for(Record record:after.getRows()) {
                Record old=pairs.get(record);
                if(old==null){counts.setAdded(counts.getAdded()+1);change(preview,after,record,"新增",null);continue;}
                matched.add(old);if(old.getEditedAt()!=null)preview.setEdited(preview.getEdited()+1);
                List<List<String>> fields=diff(old,record);
                if(fields.isEmpty())counts.setUnchanged(counts.getUnchanged()+1);
                else{counts.setChanged(counts.getChanged()+1);change(preview,after,record,"修改",fields);}
            }
            for(Record old:before.getRows())if(!matched.contains(old)){counts.setRemoved(counts.getRemoved()+1);change(preview,before,old,"移除",null);}
            preview.getSheets().add(counts);
        }
        for(SheetCounts counts:preview.getSheets()){preview.setAdded(preview.getAdded()+counts.getAdded());preview.setChanged(preview.getChanged()+counts.getChanged());preview.setRemoved(preview.getRemoved()+counts.getRemoved());preview.setUnchanged(preview.getUnchanged()+counts.getUnchanged());}
        if(preview.getEdited()>0)preview.getWarnings().add("有 "+preview.getEdited()+" 条记录在页面上修改过，导入后以新表为准，页面修改会被覆盖");
        for(Sheet sheet:incoming)if(sheet.getKeyColumns().size()<("申请明细".equals(sheet.getKind())?3:"批转联订阅".equals(sheet.getKind())?1:2))preview.getWarnings().add(sheet.getTitle()+" 缺少系统、系统标识、英文名称、批次或接口 id 列，部分记录按行号对应");
        return preview;
    }
    private static void change(Preview preview,Sheet sheet,Record record,String action,List<List<String>> fields) {
        preview.setChangeCount(preview.getChangeCount()+1);if(preview.getChanges().size()>=500)return;
        Change change=new Change();change.setSheet(sheet.getTitle());change.setAction(action);change.setKey(display(sheet,record));change.setRow(record.getRow());if(fields!=null)change.setFields(fields);
        preview.getChanges().add(change);
    }
    private static List<List<String>> diff(Record before,Record after) {
        List<List<String>> result=new ArrayList<>();Set<String> columns=new LinkedHashSet<>(after.getValues().keySet());columns.addAll(before.getValues().keySet());
        for(String column:columns){String a=before.getValues().getOrDefault(column,""),b=after.getValues().getOrDefault(column,"");if(!a.equals(b))result.add(Arrays.asList(column,a,b));}
        if(before.isDeleted()!=after.isDeleted())result.add(Arrays.asList("已删除",before.isDeleted()?"是":"否",after.isDeleted()?"是":"否"));
        return result;
    }
    /** Matched rows keep their ids, so a selection or an exported sheet still points to the same record after an import. */
    private static List<Sheet> keepIds(List<Sheet> current,List<Sheet> incoming) {
        Map<String,Sheet> byKey=new HashMap<>();for(Sheet sheet:current)byKey.put(sheet.getKey(),sheet);
        for(Sheet after:incoming){Sheet before=byKey.get(after.getKey());if(before==null)continue;for(Map.Entry<Record,Record> pair:pair(before,after).entrySet())pair.getKey().setId(pair.getValue().getId());}
        return incoming;
    }
}
