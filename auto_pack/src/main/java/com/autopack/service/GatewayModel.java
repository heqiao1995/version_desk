package com.autopack.service;

import lombok.Data;
import java.util.*;

/** The file gateway list: the 申请明细 and 涉及系统 sheets (国内 / 海外) of one workbook, kept row by row. */
public final class GatewayModel {
    private GatewayModel() {}

    @Data public static class GatewayState {
        private long revision;private Source source;private List<Sheet> sheets=new ArrayList<>();private List<ImportRecord> imports=new ArrayList<>();
    }
    @Data public static class Source {private String id,name,importedAt;}
    /** One sheet: its columns in workbook order and its rows. */
    @Data public static class Sheet {
        private String key,title,sheetName,region,kind;private int headerRow;
        private List<Column> columns=new ArrayList<>();
        /** Columns that identify a row (system, interface, batch); an import matches rows by them. */
        private List<String> keyColumns=new ArrayList<>();
        private String systemColumn,batchColumn,statusColumn;
        /** The column an exported sheet is matched by on an import-update (the interface name, the system, or the subscription id); the other key columns tell duplicates apart. */
        private String matchColumn;
        /** The filters of the page, in order: a label and the column whose values it lists. */
        private List<Filter> filters=new ArrayList<>();
        private List<Record> rows=new ArrayList<>();
    }
    @Data public static class Filter {private String label,column;}
    /** {@code formula}: every value of the column is a formula result; such columns are shown but not edited. */
    @Data public static class Column {private String name,letter;private boolean formula;}
    @Data public static class Record {
        private String id;private int row;private Map<String,String> values=new LinkedHashMap<>();
        /** Struck through in the workbook, or marked on the page. */
        private boolean deleted;private String editedAt;
    }
    @Data public static class ImportRecord {private String id,name,importedAt;private int added,changed,removed,unchanged,deleted,total;}

    // ---- requests and previews
    /** {@code create}: adds a record made of {@code fields}; otherwise changes the fields or the deleted mark of record {@code id}. */
    @Data public static class Edit {private String sheet,id;private Map<String,String> fields=new LinkedHashMap<>();private Boolean deleted,create;}
    @Data public static class EditRequest {private long revision;private List<Edit> edits=new ArrayList<>();}
    @Data public static class ConfirmRequest {private long revision;}
    @Data public static class Preview {
        private String token,name;private long revision;private boolean initial;private int added,changed,removed,unchanged,edited;
        private List<SheetCounts> sheets=new ArrayList<>();private List<Change> changes=new ArrayList<>();private int changeCount;private List<String> warnings=new ArrayList<>();
    }
    @Data public static class SheetCounts {private String key,title;private int total,deleted,added,changed,removed,unchanged;}
    /** A row added, changed or removed by an import; {@code fields} lists the changed columns as [column, before, after]. */
    @Data public static class Change {private String sheet,action,key;private int row;private List<List<String>> fields=new ArrayList<>();}
}
