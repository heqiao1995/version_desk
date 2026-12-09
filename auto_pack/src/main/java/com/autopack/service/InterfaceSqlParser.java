package com.autopack.service;

import lombok.Data;
import org.springframework.stereotype.Component;
import java.util.*;
import java.util.regex.*;

/** Static, bounded SQL inspection. It never connects to or executes against a database. */
@Component
public class InterfaceSqlParser {
    public static final int MAX_OPERATIONS=5000;
    private static final Pattern INTERFACE_TABLES=Pattern.compile("(?i)\\b(?:wttfileregexp|bpsftpconf|wttfunction)\\b");
    private static final Pattern DOLLAR_TAG=Pattern.compile("\\$(?:[A-Za-z_][A-Za-z0-9_]*)?\\$");
    private static final Pattern IDENTIFIER=Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*"),INTEGER=Pattern.compile("[+-]?[0-9]+");
    private static final Map<String,List<String>> COLUMNS=new LinkedHashMap<>();
    private static final Map<String,Set<String>> RETAINED=new LinkedHashMap<>();
    static {
        COLUMNS.put("wttfileregexp",Arrays.asList("apsysid","fileregexp","ftpsrvcde","ftpmode","script","retsrvcde","srcsuffix","destsuffix","checkbranch","branchpst","namerule","isforauto","reserved1","reserved2","reserved3","reserved4","needmonitor","needbeat","reserved5","reserved6","reserved7"));
        COLUMNS.put("bpsftpconf",Arrays.asList("srvcde","opflag","ipaddr","port","ftpuser","ftppasswd","optimeout","retrynum","retrysleeptime","localpath","remotepath","tmpsuffix","localbakpath","remotebakpath","remark","dataconnectmode","sendway"));
        COLUMNS.put("wttfunction",Arrays.asList("funcid","funcgrpid","functype","entry","target","querystring","description"));
        RETAINED.put("wttfileregexp",new LinkedHashSet<>(Arrays.asList("apsysid","fileregexp","reserved2","ftpsrvcde","retsrvcde")));
        RETAINED.put("bpsftpconf",new LinkedHashSet<>(Arrays.asList("srvcde","opflag","remark")));
        RETAINED.put("wttfunction",new LinkedHashSet<>(Arrays.asList("funcid","funcgrpid","entry")));
    }
    @Data public static class Operation {
        private String table,action,file;private int line;
        private Map<String,String> values=new LinkedHashMap<>();private List<String> keys=new ArrayList<>();
    }
    @Data public static class Issue {private String file,message;private int line;}
    @Data public static class Result {private List<Operation> operations=new ArrayList<>();private List<Issue> issues=new ArrayList<>();}
    private static class Token {final String text;final boolean literal;Token(String text,boolean literal){this.text=text;this.literal=literal;}}
    private static class Fragment {final String text;final int line;Fragment(String text,int line){this.text=text;this.line=line;}}
    public static String key(String table){return table.equals("wttfileregexp")?"apsysid":table.equals("wttfunction")?"funcid":"srvcde";}

    public Result parse(String sql,String file) {
        Result result=new Result();
        if(!INTERFACE_TABLES.matcher(sql).find())return result;
        try {
            for(Fragment fragment:split(sql)) {
                if(!INTERFACE_TABLES.matcher(fragment.text).find())continue;
                try {
                    List<Token> tokens=lex(fragment.text);
                    boolean relevant=tokens.stream().anyMatch(token->!token.literal&&COLUMNS.containsKey(token.text.toLowerCase(Locale.ROOT)));
                    if(!relevant) {
                        if(!tokens.isEmpty()&&(tokens.get(0).text.equalsIgnoreCase("do")||tokens.get(0).text.equalsIgnoreCase("create"))
                                &&tokens.stream().anyMatch(token->token.literal&&INTERFACE_TABLES.matcher(token.text).find()))
                            throw new IllegalArgumentException("过程体或动态 SQL 涉及接口表，需改为可核对的直接 INSERT/UPDATE/DELETE");
                        continue;
                    }
                    List<Operation> operations=new Reader(tokens).read();
                    for(Operation operation:operations){operation.file=file;operation.line=fragment.line;result.operations.add(operation);}
                    if(result.operations.size()>MAX_OPERATIONS)throw new IllegalArgumentException("接口 SQL 变更超过 5000 条，请拆分版本");
                } catch(IllegalArgumentException ex) {issue(result,file,fragment.line,ex.getMessage());}
                if(result.issues.size()>=100||result.operations.size()>MAX_OPERATIONS)break;
            }
        } catch(IllegalArgumentException ex){issue(result,file,1,ex.getMessage());}
        return result;
    }
    private void issue(Result result,String file,int line,String message){Issue issue=new Issue();issue.file=file;issue.line=line;issue.message=message;result.issues.add(issue);}

    private static List<Fragment> split(String sql) {
        List<Fragment> result=new ArrayList<>();StringBuilder text=new StringBuilder();int line=1,start=1,depth=0;char quote=0;String dollar=null;boolean hasContent=false,quoteEscapes=false;
        for(int i=0;i<sql.length();) {
            if(text.length()>2*1024*1024)throw new IllegalArgumentException("单条 SQL 过长（超过 2 MB），无法安全识别接口变更");
            char c=sql.charAt(i);
            if(depth>0){if(sql.startsWith("/*",i)){depth++;i+=2;}else if(sql.startsWith("*/",i)){depth--;i+=2;text.append(' ');}else{if(c=='\n'){line++;text.append('\n');}i++;}continue;}
            if(dollar!=null){if(sql.startsWith(dollar,i)){text.append(dollar);i+=dollar.length();dollar=null;}else{text.append(c);if(c=='\n')line++;i++;}continue;}
            if(quote!=0){text.append(c);i++;if(c=='\n')line++;if(c=='\\'&&quoteEscapes&&i<sql.length()){char next=sql.charAt(i++);text.append(next);if(next=='\n')line++;}
                else if(c==quote){if(i<sql.length()&&sql.charAt(i)==quote){text.append(quote);i++;}else quote=0;}continue;}
            if(sql.startsWith("--",i)){int end=sql.indexOf('\n',i+2);i=end<0?sql.length():end;text.append(' ');continue;}
            if(sql.startsWith("/*",i)){depth=1;i+=2;text.append(' ');continue;}
            if(c=='\\'&&(i==0||sql.charAt(i-1)=='\n')){int end=sql.indexOf('\n',i);i=end<0?sql.length():end;continue;}
            if(c=='\''||c=='"'){if(!hasContent){start=line;hasContent=true;}quoteEscapes=c=='\''&&i>0&&(sql.charAt(i-1)=='E'||sql.charAt(i-1)=='e')&&(i<2||!Character.isLetterOrDigit(sql.charAt(i-2)));quote=c;text.append(c);i++;continue;}
            if(c=='$'){Matcher match=DOLLAR_TAG.matcher(sql);match.region(i,sql.length());if(match.lookingAt()){if(!hasContent){start=line;hasContent=true;}dollar=match.group();text.append(dollar);i=match.end();continue;}}
            if(c==';'){if(hasContent)result.add(new Fragment(text.toString(),start));text.setLength(0);i++;hasContent=false;}
            else {if(!Character.isWhitespace(c)&&c!='\uFEFF'&&!hasContent){start=line;hasContent=true;}text.append(c);if(c=='\n')line++;i++;}
            if(result.size()>10000)throw new IllegalArgumentException("SQL 语句数量过多");
        }
        if(quote!=0||dollar!=null||depth>0)throw new IllegalArgumentException("SQL 引号或注释未闭合，无法确认接口变更");
        if(hasContent)result.add(new Fragment(text.toString(),start));return result;
    }
    private static List<Token> lex(String sql) {
        List<Token> result=new ArrayList<>();
        for(int i=0;i<sql.length();) {
            char c=sql.charAt(i);if(Character.isWhitespace(c)||c=='\uFEFF'){i++;continue;}
            boolean escaped=(c=='E'||c=='e')&&i+1<sql.length()&&sql.charAt(i+1)=='\'';
            if(c=='\''||c=='"'||escaped){char quote=escaped?'\'':c;i+=escaped?2:1;StringBuilder value=new StringBuilder();boolean closed=false;
                while(i<sql.length()){char next=sql.charAt(i++);if(next==quote){if(i<sql.length()&&sql.charAt(i)==quote){value.append(quote);i++;}else{closed=true;break;}}
                    else if(escaped&&next=='\\'){if(i>=sql.length())throw new IllegalArgumentException("SQL 转义字符串未闭合");char e=sql.charAt(i++);if(e=='n')value.append('\n');else if(e=='r')value.append('\r');else if(e=='t')value.append('\t');else if(e=='\\'||e=='\'')value.append(e);else throw new IllegalArgumentException("暂不支持该 E 字符串转义，请改用明确的文字值");}
                    else value.append(next);
                }if(!closed)throw new IllegalArgumentException("SQL 引号未闭合");result.add(new Token(value.toString(),quote=='\''));
            }else if(c=='$'){
                Matcher tag=DOLLAR_TAG.matcher(sql);tag.region(i,sql.length());
                if(!tag.lookingAt())throw new IllegalArgumentException("接口 SQL 包含未替换变量");String delimiter=tag.group();int end=sql.indexOf(delimiter,tag.end());if(end<0)throw new IllegalArgumentException("SQL 美元引用未闭合");result.add(new Token(sql.substring(tag.end(),end),true));i=end+delimiter.length();
            }else if(Character.isLetterOrDigit(c)||c=='_'||((c=='-'||c=='+')&&i+1<sql.length()&&Character.isDigit(sql.charAt(i+1)))){
                int start=i++;while(i<sql.length()&&(Character.isLetterOrDigit(sql.charAt(i))||sql.charAt(i)=='_'||sql.charAt(i)=='$'))i++;
                result.add(new Token(sql.substring(start,i),false));
            }else{result.add(new Token(String.valueOf(c),false));i++;}
            if(result.size()>20000)throw new IllegalArgumentException("单条接口 SQL 过于复杂");
        }return result;
    }
    private static class Reader {
        final List<Token> tokens;int at;Reader(List<Token> tokens){this.tokens=tokens;}
        boolean is(String text){return at<tokens.size()&&!tokens.get(at).literal&&tokens.get(at).text.equalsIgnoreCase(text);}
        boolean take(String text){if(!is(text))return false;at++;return true;}
        void expect(String text){if(!take(text))throw new IllegalArgumentException("接口 SQL 结构无法识别，需要直接 DML、文字值及明确主键条件");}
        String identifier(){if(at>=tokens.size()||tokens.get(at).literal||!IDENTIFIER.matcher(tokens.get(at).text).matches())throw new IllegalArgumentException("接口 SQL 表名或列名无效");String value=tokens.get(at++).text.toLowerCase(Locale.ROOT);while(take("."))value=identifier();return value;}
        String literal(){if(at>=tokens.size())throw new IllegalArgumentException("接口 SQL 缺少值");Token token=tokens.get(at++);if(token.literal)return token.text;if(token.text.equalsIgnoreCase("null"))return null;if(INTEGER.matcher(token.text).matches())return token.text;throw new IllegalArgumentException("接口 SQL 包含表达式、子查询、默认值或未替换变量，无法静态确定结果");}
        String value(String table,String column) {
            if(RETAINED.get(table).contains(column))return literal();
            int start=at,depth=0;
            while(at<tokens.size()) {
                Token token=tokens.get(at);
                if(!token.literal&&depth==0&&(token.text.equals(",")||token.text.equals(")")||token.text.equalsIgnoreCase("where")))break;
                if(!token.literal&&token.text.equals("("))depth++;else if(!token.literal&&token.text.equals(")"))depth--;
                at++;
            }
            if(start==at||depth!=0)throw new IllegalArgumentException("接口 SQL 的值或括号不完整");return null;
        }
        List<Operation> read(){
            List<Operation> result=new ArrayList<>();String action=identifier();String table;
            if(action.equals("insert")){
                expect("into");table=identifier();checkTable(table);List<String> columns=new ArrayList<>();
                if(take("(")){do{columns.add(identifier());}while(take(","));expect(")");}else columns.addAll(COLUMNS.get(table));
                if(new HashSet<>(columns).size()!=columns.size()||!COLUMNS.get(table).containsAll(columns))throw new IllegalArgumentException("接口 INSERT 的列名重复或不在已知表结构中");
                expect("values");do{
                    expect("(");Map<String,String> values=new LinkedHashMap<>();for(int i=0;i<columns.size();i++){if(i>0)expect(",");values.put(columns.get(i),value(table,columns.get(i)));}expect(")");
                    String key=values.get(key(table));checkKey(key);Operation op=operation(table,"INSERT");op.keys.add(key);retain(op,values);result.add(op);
                    if(result.size()>MAX_OPERATIONS)throw new IllegalArgumentException("单条 INSERT 的行数过多");
                }while(take(","));
            }else if(action.equals("update")){
                table=identifier();checkTable(table);if(take("as"))identifier();else if(!is("set"))identifier();expect("set");Map<String,String> values=new LinkedHashMap<>();
                do{String column=identifier();if(!COLUMNS.get(table).contains(column)||values.containsKey(column))throw new IllegalArgumentException("接口 UPDATE 列名无效或重复");expect("=");values.put(column,value(table,column));}while(take(","));
                Operation op=operation(table,"UPDATE");op.keys=where(table);if(values.containsKey(key(table)))throw new IllegalArgumentException("暂不支持直接修改接口主键，请拆成明确的 DELETE 和 INSERT");retain(op,values);if(!op.values.isEmpty())result.add(op);
            }else if(action.equals("delete")){
                expect("from");table=identifier();checkTable(table);if(take("as"))identifier();else if(!is("where"))identifier();Operation op=operation(table,"DELETE");op.keys=where(table);result.add(op);
            }else throw new IllegalArgumentException("接口表仅支持直接 INSERT、UPDATE、DELETE；其他写法需核对");
            if(at!=tokens.size())throw new IllegalArgumentException("接口 SQL 包含额外条件、类型转换或特殊子句，无法可靠确定影响范围");return result;
        }
        List<String> where(String table){expect("where");boolean bracket=take("(");String field=identifier();if(!field.equals(key(table)))throw new IllegalArgumentException("接口 SQL 必须使用 "+key(table)+" 的等值或 IN 条件");List<String> keys=new ArrayList<>();
            if(take("="))keys.add(literal());else{expect("in");expect("(");do{keys.add(literal());}while(take(","));expect(")");}if(bracket)expect(")");for(String key:keys)checkKey(key);return new ArrayList<>(new LinkedHashSet<>(keys));}
        void checkTable(String table){if(!COLUMNS.containsKey(table))throw new IllegalArgumentException("接口 SQL 表名无法确认");}
        void checkKey(String value){if(value==null||value.isEmpty()||value.length()>150||value.contains("${")||value.contains(":"))throw new IllegalArgumentException("接口主键为空、过长或包含未替换变量");}
        Operation operation(String table,String action){Operation op=new Operation();op.table=table;op.action=action;return op;}
        void retain(Operation op,Map<String,String> values){for(Map.Entry<String,String> entry:values.entrySet())if(RETAINED.get(op.table).contains(entry.getKey()))op.values.put(entry.getKey(),entry.getValue());}
    }
}
