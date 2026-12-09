package com.autopack.service;

import com.autopack.dto.SqlBackupReport;
import lombok.Value;
import java.util.*;

/** Bounded, conservative DML inspection. No SQL or uploaded shell is executed. */
final class SqlBackupParser {
    private static final int MAX_TOKENS = 300000;
    private static final Set<String> TRANSACTION_WORDS = new HashSet<>(Arrays.asList(
            "WORK","TRANSACTION","ISOLATION","LEVEL","READ","WRITE","ONLY","COMMITTED","UNCOMMITTED","REPEATABLE","SERIALIZABLE","DEFERRABLE","NOT"));
    /** Session settings that cannot redirect a statement to another schema or table. */
    private static final Set<String> HARMLESS_SETTINGS = new HashSet<>(Arrays.asList(
            "client_encoding","statement_timeout","lock_timeout","idle_in_transaction_session_timeout","datestyle","intervalstyle",
            "timezone","client_min_messages","standard_conforming_strings","escape_string_warning","extra_float_digits","application_name"));
    private static final class LexicalError extends IllegalArgumentException {
        final int line;
        LexicalError(int line) { super("SQL 第 "+line+" 行附近无法解析"); this.line=line; }
    }
    private final BackupSchemaCatalog.Schema schema;
    SqlBackupParser(BackupSchemaCatalog.Schema schema) { this.schema = schema; }

    @Value static class Operation {
        String file; int line; String kind; String table;
        List<String> columns; String predicate; Set<String> predicateColumns;
    }
    @Value private static class Token {
        String text; String kind; int line;
        boolean is(String value) { return text.equalsIgnoreCase(value) && !kind.equals("string") && !kind.equals("quoted"); }
        boolean identifier() { return kind.equals("word") || kind.equals("quoted"); }
        String name() { return kind.equals("quoted") ? text.substring(1,text.length()-1).replace("\"\"","\"") : text.toLowerCase(Locale.ROOT); }
    }

    List<Operation> parse(String file, String sql, SqlBackupReport report) {
        List<Operation> result = new ArrayList<>();
        if (sql.length() > 2 * 1024 * 1024) {
            report.warn("BACKUP_SQL_TOO_LARGE",file,1,"SQL 超过自动分析的 2 MB 上限，请人工补充备份"); return result;
        }
        List<Token> tokens;
        try { tokens = lex(sql); }
        catch (LexicalError ex) {
            report.warn("BACKUP_LEXICAL",file,ex.line,"引号、注释或客户端命令无法可靠解析，请人工补充该文件的备份"); return result;
        }
        List<Token> statement = new ArrayList<>();
        boolean schemaValid = true;
        int count = 0, skippedBefore = report.getSkippedInserts();
        for (int i=0;i<=tokens.size();i++) {
            if (i<tokens.size() && !tokens.get(i).is(";")) { statement.add(tokens.get(i)); continue; }
            // A lone "/" ends a gsql block; it must not hide the statement that follows it.
            while (!statement.isEmpty() && statement.get(0).kind.equals("symbol") && statement.get(0).text.equals("/")) statement.remove(0);
            if (statement.isEmpty()) continue;
            int line = statement.get(0).line;
            if (++count > 500) {
                // Nothing of this file is analysed, so its INSERTs must not be reported as reviewed either.
                report.setSkippedInserts(skippedBefore);
                report.warn("BACKUP_STATEMENT_LIMIT",file,line,"单文件超过 500 条语句，请人工补充该文件的备份"); return Collections.emptyList();
            }
            try {
                Cursor c = new Cursor(statement);
                String verb = c.take().text.toUpperCase(Locale.ROOT);
                if (verb.equals("SET")) {
                    if (harmlessSetting(statement)) { statement.clear(); continue; }
                    boolean matches = matchingSchema(c);
                    if (!matches) {
                        schemaValid=false;
                        throw new IllegalArgumentException("SET 改变或无法确认数据库上下文，此行及后续 SQL 请人工补充备份");
                    }
                } else if (Arrays.asList("BEGIN","COMMIT","START","END").contains(verb)) {
                    // Plain transaction boundaries do not change the pre-install snapshot. Anything else
                    // (anonymous blocks, END IF / END LOOP) hides writes and needs manual review.
                    while (c.has()) {
                        Token t = c.take();
                        if (t.kind.equals("word") && TRANSACTION_WORDS.contains(t.text.toUpperCase(Locale.ROOT))) continue;
                        if (t.is(",")) continue;
                        throw new IllegalArgumentException("过程块或匿名块（BEGIN…END、IF、LOOP 等）中的语句未自动备份，请人工补充备份");
                    }
                } else if (verb.equals("INSERT")) {
                    if (statement.stream().anyMatch(t -> t.is("CONFLICT") || t.is("DUPLICATE")))
                        throw new IllegalArgumentException("INSERT 含冲突更新，不能按纯新增处理，请人工补充备份");
                    report.setSkippedInserts(report.getSkippedInserts()+1);
                } else if (verb.equals("UPDATE") || verb.equals("DELETE")) {
                    if (!schemaValid) throw new IllegalArgumentException("数据库上下文已改变，无法确认目标表，请人工补充备份");
                    if (verb.equals("DELETE")) c.require("FROM");
                    String table = c.name();
                    if (c.accept(".")) {
                        if (!table.equals(schema.getSchema())) throw new IllegalArgumentException("目标 schema 与当前模块不符，请人工补充备份");
                        table=c.name();
                    }
                    BackupSchemaCatalog.Table metadata=schema.getTables().get(table);
                    if (metadata==null) throw new IllegalArgumentException("表不在当前模块的结构清单中，请人工补充备份");
                    if (metadata.getPrimaryKey().isEmpty()) throw new IllegalArgumentException("表未声明主键，请人工补充备份");
                    String alias=table;
                    if (c.accept("AS")) alias=c.name();
                    else if (c.has() && c.peek().identifier() && !c.peek().is("SET") && !c.peek().is("WHERE")) alias=c.name();
                    List<String> columns=new ArrayList<>();
                    if (verb.equals("UPDATE")) {
                        c.require("SET");
                        while (true) {
                            String column=c.name();
                            if (!metadata.hasColumn(column)) throw new IllegalArgumentException("SET 字段不在表结构中，请人工补充备份");
                            if (metadata.getPrimaryKey().contains(column)) throw new IllegalArgumentException("UPDATE 修改了主键，请人工补充备份");
                            if (columns.contains(column)) throw new IllegalArgumentException("SET 字段重复，请人工补充备份");
                            columns.add(column); c.require("=");
                            int depth=0,start=c.position;
                            while(c.has()) {
                                if(depth==0 && (c.peek().is(",") || c.peek().is("WHERE"))) break;
                                Token t=c.take();
                                if(t.is("(")) depth++;
                                if(t.is(")") && --depth<0) throw new IllegalArgumentException("SET 表达式括号不完整，请人工补充备份");
                                if(depth==0 && (t.is("FROM")||t.is("RETURNING"))) throw new IllegalArgumentException("UPDATE FROM/RETURNING 请人工补充备份");
                            }
                            if(depth!=0 || c.position==start) throw new IllegalArgumentException("SET 表达式不完整，请人工补充备份");
                            if(!c.accept(",")) break;
                        }
                    }
                    Set<String> used=new LinkedHashSet<>();
                    String predicate="TRUE";
                    if(c.accept("WHERE")) {
                        if(c.remaining()>512) throw new IllegalArgumentException("WHERE 条件过长，请人工补充备份");
                        predicate=new Predicate(c,metadata,alias,table,used).expression(0);
                    } else report.warn("BACKUP_ALL_ROWS",file,line,"语句没有 WHERE，将备份该表全部受影响记录，请核对范围");
                    if(c.has()) throw new IllegalArgumentException("存在未支持的 SQL 子句，请人工补充备份");
                    result.add(new Operation(file,line,verb,table,columns,predicate,used));
                } else {
                    throw new IllegalArgumentException("此类语句未自动备份（含 DDL、子查询写入及客户端指令等），请人工确认并补充");
                }
            } catch (IllegalArgumentException ex) { report.warn("BACKUP_MANUAL_REQUIRED",file,line,ex.getMessage()); }
            statement.clear();
        }
        return result;
    }

    /** {@code SET [SESSION|LOCAL] name TO|= value} for a setting in {@link #HARMLESS_SETTINGS}, with a plain literal value. */
    private static boolean harmlessSetting(List<Token> statement) {
        int i=1;
        if (i<statement.size() && (statement.get(i).is("SESSION") || statement.get(i).is("LOCAL"))) i++;
        if (i>=statement.size() || !statement.get(i).kind.equals("word") || !HARMLESS_SETTINGS.contains(statement.get(i).text.toLowerCase(Locale.ROOT))) return false;
        i++;
        if (i>=statement.size() || !(statement.get(i).is("TO") || statement.get(i).is("="))) return false;
        if (++i>=statement.size()) return false;
        for (; i<statement.size(); i++) {
            Token t=statement.get(i);
            if (t.kind.equals("symbol") ? !Arrays.asList(",","-","+").contains(t.text) : t.kind.equals("variable")) return false;
        }
        return true;
    }

    private boolean matchingSchema(Cursor c) {
        if(c.accept("SCHEMA")) {
            Token t=c.take();
            return !c.has() && ((t.identifier() && t.name().equals(schema.getSchema())) || t.text.equals("'"+schema.getSchema()+"'"));
        }
        if(!c.accept("search_path") || !(c.accept("TO")||c.accept("="))) return false;
        Token t=c.take();
        return !c.has() && ((t.identifier() && t.name().equals(schema.getSchema())) || t.text.equals("'"+schema.getSchema()+"'"));
    }

    private static final class Cursor {
        final List<Token> tokens; int position;
        Cursor(List<Token> tokens) { this.tokens=tokens; }
        boolean has(){return position<tokens.size();}
        int remaining(){return tokens.size()-position;}
        Token peek(){if(!has()) throw new IllegalArgumentException("SQL 不完整，请人工补充备份");return tokens.get(position);}
        Token take(){Token t=peek();position++;return t;}
        boolean accept(String word){if(has()&&peek().is(word)){position++;return true;}return false;}
        void require(String word){if(!accept(word))throw new IllegalArgumentException("SQL 结构未支持，请人工补充备份");}
        String name(){Token t=take();if(!t.identifier())throw new IllegalArgumentException("表名或字段名无法解析，请人工补充备份");return t.name();}
    }

    /** Only side-effect-free predicates: columns, literals, variables and boolean comparisons. */
    private static final class Predicate {
        final Cursor c; final BackupSchemaCatalog.Table table; final String alias,tableName; final Set<String> used;
        Predicate(Cursor c,BackupSchemaCatalog.Table table,String alias,String tableName,Set<String> used){this.c=c;this.table=table;this.alias=alias;this.tableName=tableName;this.used=used;}
        String expression(int depth){
            String value=and(depth);
            while(c.accept("OR")) value="("+value+" OR "+and(depth)+")";
            return value;
        }
        String and(int depth){String value=atom(depth);while(c.accept("AND"))value="("+value+" AND "+atom(depth)+")";return value;}
        String atom(int depth){
            if(depth>32)throw new IllegalArgumentException("WHERE 嵌套过深，请人工补充备份");
            if(c.accept("NOT"))return "NOT ("+atom(depth+1)+")";
            if(c.accept("(")){String value=expression(depth+1);c.require(")");return "("+value+")";}
            String column=c.name();
            if(c.accept(".")) {
                if(!column.equals(alias) && !column.equals(tableName))throw new IllegalArgumentException("WHERE 表引用无法匹配，请人工补充备份");
                column=c.name();
            }
            if(!table.hasColumn(column))throw new IllegalArgumentException("WHERE 字段不在表结构中，请人工补充备份");
            used.add(column);String left=identifier(column);
            if(c.accept("IS")){boolean not=c.accept("NOT");c.require("NULL");return left+" IS "+(not?"NOT ":"")+"NULL";}
            boolean not=c.accept("NOT");
            if(c.accept("IN")){
                c.require("(");List<String> values=new ArrayList<>();values.add(literal());
                while(c.accept(","))values.add(literal());c.require(")");
                return left+(not?" NOT":"")+" IN ("+String.join(", ",values)+")";
            }
            if(c.accept("BETWEEN")){String first=literal();c.require("AND");return left+(not?" NOT":"")+" BETWEEN "+first+" AND "+literal();}
            if(c.has()&&(c.peek().is("LIKE")||c.peek().is("ILIKE")))return left+(not?" NOT ":" ")+c.take().text.toUpperCase(Locale.ROOT)+" "+literal();
            if(not)throw new IllegalArgumentException("WHERE 的 NOT 写法未支持，请人工补充备份");
            String op=c.take().text;
            if(!Arrays.asList("=","<>","!=",">","<",">=","<=").contains(op))throw new IllegalArgumentException("WHERE 含子查询、函数或复杂表达式，请人工补充备份");
            return left+" "+op+" "+literal();
        }
        String literal(){
            String sign="";if(c.accept("-"))sign="-";else if(c.accept("+"))sign="+";
            Token t=c.take();
            if(t.kind.equals("number"))return sign+t.text;
            if(sign.isEmpty()&&(t.kind.equals("string")||t.kind.equals("variable")||t.is("NULL")||t.is("TRUE")||t.is("FALSE")))return t.text;
            throw new IllegalArgumentException("WHERE 含子查询、函数、列运算或复杂值，请人工补充备份");
        }
    }

    static String identifier(String value){return "\""+value.replace("\"","\"\"")+"\"";}

    private static List<Token> lex(String sql){
        List<Token> result=new ArrayList<>();int i=0,line=1;
        while(i<sql.length()){
            char ch=sql.charAt(i);int start=i,at=line;
            if(Character.isWhitespace(ch)||ch=='\uFEFF'){if(ch=='\n')line++;i++;continue;}
            if(sql.startsWith("--",i)){while(i<sql.length()&&sql.charAt(i)!='\n')i++;continue;}
            if(sql.startsWith("/*",i)){
                int depth=1;i+=2;
                while(i<sql.length()&&depth>0){
                    if(sql.startsWith("/*",i)){depth++;i+=2;}
                    else if(sql.startsWith("*/",i)){depth--;i+=2;}
                    else {if(sql.charAt(i)=='\n')line++;i++;}
                }
                if(depth!=0)throw new LexicalError(at);continue;
            }
            String kind;
            if(ch=='\''||ch=='"'||((ch=='e'||ch=='E')&&i+1<sql.length()&&sql.charAt(i+1)=='\'')){
                boolean escape=ch=='e'||ch=='E';if(escape)ch=sql.charAt(++i);
                char quote=ch;i++;boolean closed=false;
                while(i<sql.length()){
                    char next=sql.charAt(i++);if(next=='\n')line++;
                    if(escape&&next=='\\'&&i<sql.length()){if(sql.charAt(i)=='\n')line++;i++;}
                    else if(next==quote){if(i<sql.length()&&sql.charAt(i)==quote)i++;else{closed=true;break;}}
                }
                if(!closed)throw new LexicalError(at);kind=quote=='\''?"string":"quoted";
            } else if(ch==':' && !sql.startsWith("::",i)) {
                i++;
                if(i<sql.length()&&sql.charAt(i)=='\''){
                    i++;int v=i;while(i<sql.length()&&word(sql.charAt(i)))i++;
                    if(v==i||i>=sql.length()||sql.charAt(i++)!='\'')throw new LexicalError(at);
                } else {int v=i;while(i<sql.length()&&word(sql.charAt(i)))i++;if(i==v)throw new LexicalError(at);}
                if(!sql.substring(start,i).matches(":(?:[A-Za-z_][A-Za-z0-9_]*|'[A-Za-z_][A-Za-z0-9_]*')"))throw new LexicalError(at);
                kind="variable";
            } else if(Character.isDigit(ch)) {
                i++;while(i<sql.length()&&(Character.isDigit(sql.charAt(i))||sql.charAt(i)=='.'))i++;
                if(i<sql.length()&&(sql.charAt(i)=='e'||sql.charAt(i)=='E')){i++;if(i<sql.length()&&(sql.charAt(i)=='+'||sql.charAt(i)=='-'))i++;while(i<sql.length()&&Character.isDigit(sql.charAt(i)))i++;}
                if(!sql.substring(start,i).matches("[0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?"))throw new LexicalError(at);kind="number";
            } else if(Character.isLetter(ch)||ch=='_'){
                i++;while(i<sql.length()&&word(sql.charAt(i)))i++;kind="word";
            } else {
                // Dollar bodies and gsql meta-commands must never enter generated queries.
                if(ch=='$'||ch=='\\')throw new LexicalError(at);
                i++;if(i<sql.length()&&Arrays.asList("<=",">=","!=","<>","||","::").contains(sql.substring(start,i+1)))i++;
                kind="symbol";
            }
            result.add(new Token(sql.substring(start,i),kind,at));
            if(result.size()>MAX_TOKENS)throw new LexicalError(at);
        }
        return result;
    }
    private static boolean word(char ch){return Character.isLetterOrDigit(ch)||ch=='_';}
}
