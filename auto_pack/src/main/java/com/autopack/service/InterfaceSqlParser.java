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
    private static final Pattern MENU_TABLES=Pattern.compile("(?i)\\b(?:bptoption|wttoptionfuncrelation|wttrolefuncrelation)\\b");
    private static final Pattern DOLLAR_TAG=Pattern.compile("\\$(?:[A-Za-z_][A-Za-z0-9_]*)?\\$");
    private static final Pattern IDENTIFIER=Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*"),INTEGER=Pattern.compile("[+-]?[0-9]+");
    private static final Map<String,List<String>> COLUMNS=new LinkedHashMap<>();
    private static final Map<String,Set<String>> RETAINED=new LinkedHashMap<>();
    static {
        COLUMNS.put("wttfileregexp",Arrays.asList("apsysid","fileregexp","ftpsrvcde","ftpmode","script","retsrvcde","srcsuffix","destsuffix","checkbranch","branchpst","namerule","isforauto","reserved1","reserved2","reserved3","reserved4","needmonitor","needbeat","reserved5","reserved6","reserved7"));
        COLUMNS.put("bpsftpconf",Arrays.asList("srvcde","opflag","ipaddr","port","ftpuser","ftppasswd","optimeout","retrynum","retrysleeptime","localpath","remotepath","tmpsuffix","localbakpath","remotebakpath","remark","dataconnectmode","sendway"));
        COLUMNS.put("wttfunction",Arrays.asList("funcid","funcgrpid","functype","entry","target","querystring","description"));
        COLUMNS.put("bptoption",Arrays.asList("optionid","optionsn","label","value","description"));
        COLUMNS.put("wttoptionfuncrelation",Arrays.asList("functionid","optionid","parentfid","optionsn"));
        COLUMNS.put("wttrolefuncrelation",Arrays.asList("roleid","funcid","adminflag"));
        RETAINED.put("wttfileregexp",new LinkedHashSet<>(Arrays.asList("apsysid","fileregexp","reserved2","ftpsrvcde","retsrvcde")));
        RETAINED.put("bpsftpconf",new LinkedHashSet<>(Arrays.asList("srvcde","opflag","remark")));
        RETAINED.put("wttfunction",new LinkedHashSet<>(Arrays.asList("funcid","funcgrpid","entry")));
        for(String table:Arrays.asList("bptoption","wttoptionfuncrelation","wttrolefuncrelation"))
            RETAINED.put(table,new LinkedHashSet<>(COLUMNS.get(table)));
    }
    private static final Set<String> DFILE_RULE_FIELDS=new LinkedHashSet<>(Arrays.asList("apsysid","fileregexp","reserved2","ftpsrvcde","retsrvcde","isforauto","script","namerule"));
    @Data public static class Operation {
        private String table,action,file;private int line;
        private Map<String,String> values=new LinkedHashMap<>();private List<String> keys=new ArrayList<>();
        private String sourceService;private List<String> copiedFields=new ArrayList<>();
    }
    @Data public static class Issue {private String file,message;private int line;}
    @Data public static class Result {private List<Operation> operations=new ArrayList<>(),menuRows=new ArrayList<>();private List<Issue> issues=new ArrayList<>(),menuIssues=new ArrayList<>();}
    private static class Token {final String text;final boolean literal;Token(String text,boolean literal){this.text=text;this.literal=literal;}}
    private static class Fragment {final String text;final int line;Fragment(String text,int line){this.text=text;this.line=line;}}
    public static String key(String table){switch(table){case "wttfileregexp": return "apsysid"; case "wttfunction":case "wttrolefuncrelation": return "funcid"; case "bptoption": return "optionid"; case "wttoptionfuncrelation": return "functionid"; default: return "srvcde";}}
    private static List<String> menuKeys(String table){
        if("bptoption".equals(table))return Arrays.asList("optionid","optionsn");
        if("wttrolefuncrelation".equals(table))return Arrays.asList("funcid","roleid");
        return Collections.singletonList("functionid");
    }

    public Result parse(String sql,String file) {
        return parse(sql,file,true);
    }
    public Result parse(String sql,String file,boolean dfile) {
        Result result=new Result();
        boolean hasLedgerTables=INTERFACE_TABLES.matcher(sql).find();
        if(!hasLedgerTables&&!(dfile&&MENU_TABLES.matcher(sql).find()))return result;
        try {
            for(Fragment fragment:split(sql)) {
                boolean tracked=INTERFACE_TABLES.matcher(fragment.text).find();
                if(!tracked&&!(dfile&&MENU_TABLES.matcher(fragment.text).find()))continue;
                try {
                    List<Token> tokens=lex(fragment.text);
                    Reader reader=new Reader(tokens,dfile);
                    String target=reader.target();
                    if(dfile&&MENU_TABLES.matcher(target).matches()){
                        try{
                            for(Operation menu:reader.read()){menu.file=file;menu.line=fragment.line;result.menuRows.add(menu);}
                        }catch(IllegalArgumentException ex){issue(result.menuIssues,file,fragment.line,ex.getMessage());}
                        if(result.menuRows.size()>MAX_OPERATIONS){issue(result.issues,file,fragment.line,"菜单关联行超过 5000 条，请拆分版本");break;}
                        continue;
                    }
                    boolean relevant=tokens.stream().anyMatch(token->!token.literal&&INTERFACE_TABLES.matcher(token.text).matches());
                    if(!relevant) {
                        if(!tokens.isEmpty()&&(tokens.get(0).text.equalsIgnoreCase("do")||tokens.get(0).text.equalsIgnoreCase("create"))
                                &&tokens.stream().anyMatch(token->token.literal&&INTERFACE_TABLES.matcher(token.text).find()))
                            throw new IllegalArgumentException("过程体或动态 SQL 涉及接口表，需改为可核对的直接 INSERT/UPDATE/DELETE");
                        continue;
                    }
                    List<Operation> operations=reader.read();
                    for(Operation operation:operations){operation.file=file;operation.line=fragment.line;result.operations.add(operation);}
                    if(result.operations.size()>MAX_OPERATIONS)throw new IllegalArgumentException("接口 SQL 变更超过 5000 条，请拆分版本");
                } catch(IllegalArgumentException ex) {issue(tracked?result.issues:result.menuIssues,file,fragment.line,ex.getMessage());}
                if(result.issues.size()>=100||result.operations.size()>MAX_OPERATIONS)break;
            }
        } catch(IllegalArgumentException ex){issue(hasLedgerTables?result.issues:result.menuIssues,file,1,ex.getMessage());}
        return result;
    }
    private void issue(List<Issue> issues,String file,int line,String message){if(issues.size()>=100)return;Issue issue=new Issue();issue.file=file;issue.line=line;issue.message=message;issues.add(issue);}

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
        final List<Token> tokens;final boolean dfile;int at;Reader(List<Token> tokens,boolean dfile){this.tokens=tokens;this.dfile=dfile;}
        Set<String> retained(String table){return dfile&&"wttfileregexp".equals(table)?DFILE_RULE_FIELDS:RETAINED.get(table);}
        String target(){
            try {
                if(take("insert"))expect("into");
                else if(take("delete"))expect("from");
                else if(!take("update"))return "";
                return identifier();
            }finally{at=0;}
        }
        boolean is(String text){return at<tokens.size()&&!tokens.get(at).literal&&tokens.get(at).text.equalsIgnoreCase(text);}
        boolean take(String text){if(!is(text))return false;at++;return true;}
        void expect(String text){if(!take(text))throw new IllegalArgumentException("接口 SQL 结构无法识别，需要直接 DML、文字值及明确主键条件");}
        String identifierPart(){if(at>=tokens.size()||tokens.get(at).literal||!IDENTIFIER.matcher(tokens.get(at).text).matches())throw new IllegalArgumentException("接口 SQL 表名或列名无效");return tokens.get(at++).text.toLowerCase(Locale.ROOT);}
        String qualifiedIdentifier(){StringBuilder path=new StringBuilder(identifierPart());while(take("."))path.append('.').append(identifierPart());return path.toString();}
        String identifier(){String path=qualifiedIdentifier();return path.substring(path.lastIndexOf('.')+1);}
        String literal(){if(at>=tokens.size())throw new IllegalArgumentException("接口 SQL 缺少值");Token token=tokens.get(at++);if(token.literal)return token.text;if(token.text.equalsIgnoreCase("null"))return null;if(INTEGER.matcher(token.text).matches())return token.text;throw new IllegalArgumentException("接口 SQL 包含表达式、子查询、默认值或未替换变量，无法静态确定结果");}
        String normalizedLiteral(String table,String column){
            String value=literal();
            if(value==null||!dfile)return value;
            // Domestic function / option / role keys are CHAR. optionsn is NUMERIC, unlike optionid and funcid.
            if("funcid".equals(column)||"roleid".equals(column)||"optionid".equals(column)||"functionid".equals(column))
                return value.replaceFirst(" +$","");
            if("optionsn".equals(column)&&MENU_TABLES.matcher(table).matches()&&value.matches("[+]?[0-9]+"))
                return value.replaceFirst("^\\+?0*(?=[0-9])","");
            return value;
        }
        String value(String table,String column) {
            if(retained(table).contains(column))return normalizedLiteral(table,column);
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
                expect("into");String target=qualifiedIdentifier();table=target.substring(target.lastIndexOf('.')+1);checkTable(table);List<String> columns=new ArrayList<>();
                boolean explicit=take("(");
                if(explicit){do{columns.add(identifier());}while(take(","));expect(")");}else columns.addAll(COLUMNS.get(table));
                if(new HashSet<>(columns).size()!=columns.size()||!COLUMNS.get(table).containsAll(columns))throw new IllegalArgumentException("接口 INSERT 的列名重复或不在已知表结构中");
                if(dfile&&explicit&&"bpsftpconf".equals(table)&&take("select")){
                    result.add(ftpClone(columns,target));
                }else{expect("values");do{
                    expect("(");Map<String,String> values=new LinkedHashMap<>();for(int i=0;i<columns.size();i++){if(i>0)expect(",");values.put(columns.get(i),value(table,columns.get(i)));}expect(")");
                    Operation op=operation(table,"INSERT");retain(op,values);
                    if(MENU_TABLES.matcher(table).matches())setMenuKeys(op,values);
                    else{String key=values.get(key(table));checkKey(key);op.keys.add(key);}
                    result.add(op);
                    if(result.size()>MAX_OPERATIONS)throw new IllegalArgumentException("单条 INSERT 的行数过多");
                }while(take(","));}
            }else if(action.equals("update")){
                table=identifier();checkTable(table);if(take("as"))identifier();else if(!is("set"))identifier();expect("set");Map<String,String> values=new LinkedHashMap<>();
                do{String column=identifier();if(!COLUMNS.get(table).contains(column)||values.containsKey(column))throw new IllegalArgumentException("接口 UPDATE 列名无效或重复");expect("=");values.put(column,value(table,column));}while(take(","));
                Operation op=operation(table,"UPDATE");retain(op,values);
                if(MENU_TABLES.matcher(table).matches()){
                    for(String key:menuKeys(table))if(values.containsKey(key))throw new IllegalArgumentException("菜单主键修改须拆为 DELETE 和 INSERT");
                    menuWhere(op);
                }else{
                    op.keys=where(table);if(values.containsKey(key(table)))throw new IllegalArgumentException("暂不支持直接修改接口主键，请拆成明确的 DELETE 和 INSERT");
                }
                if(!op.values.isEmpty())result.add(op);
            }else if(action.equals("delete")){
                expect("from");table=identifier();checkTable(table);if(take("as"))identifier();else if(!is("where"))identifier();Operation op=operation(table,"DELETE");
                if(MENU_TABLES.matcher(table).matches())menuWhere(op);else op.keys=where(table);
                result.add(op);
            }else throw new IllegalArgumentException("接口表仅支持直接 INSERT、UPDATE、DELETE；其他写法需核对");
            if(at!=tokens.size())throw new IllegalArgumentException("接口 SQL 包含额外条件、类型转换或特殊子句，无法可靠确定影响范围");return result;
        }
        void menuWhere(Operation op){
            expect("where");boolean bracket=take("(");Map<String,String> keys=new LinkedHashMap<>();
            do{
                String key=identifier();expect("=");
                if(!menuKeys(op.table).contains(key)||keys.containsKey(key))throw new IllegalArgumentException("菜单关系须按完整主键等值定位");
                keys.put(key,normalizedLiteral(op.table,key));
            }while(take("and"));
            if(bracket)expect(")");
            setMenuKeys(op,keys);op.values.putAll(keys);
        }
        void setMenuKeys(Operation op,Map<String,String> values){
            for(String key:menuKeys(op.table)){
                String value=values.get(key);checkKey(value);op.keys.add(value);
            }
        }
        Operation ftpClone(List<String> columns,String target){
            Operation op=operation("bpsftpconf","INSERT");
            for(int i=0;i<columns.size();i++){
                if(i>0)expect(",");
                String column=columns.get(i);
                if(is(column)&&!"srvcde".equals(column)){
                    identifier();
                    if(retained("bpsftpconf").contains(column))op.copiedFields.add(column);
                }else{
                    String value=literal();
                    if(retained("bpsftpconf").contains(column))op.values.put(column,value);
                }
                if(take("as")&&!column.equals(identifier()))throw new IllegalArgumentException("FTP 复制的 SELECT 别名与目标列不一致");
            }
            String key=op.values.get("srvcde");checkKey(key);op.keys.add(key);
            expect("from");if(!target.equals(qualifiedIdentifier()))throw new IllegalArgumentException("FTP 配置只能从相同 schema 下 bpsftpconf 的单条原配置复制");
            expect("where");if(!"srvcde".equals(identifier()))throw new IllegalArgumentException("FTP 复制须按源 srvcde 等值定位");
            expect("=");op.sourceService=literal();checkKey(op.sourceService);
            return op;
        }
        List<String> where(String table){expect("where");boolean bracket=take("(");String field=identifier();if(!field.equals(key(table)))throw new IllegalArgumentException("接口 SQL 必须使用 "+key(table)+" 的等值或 IN 条件");List<String> keys=new ArrayList<>();
            if(take("="))keys.add(normalizedLiteral(table,field));else{expect("in");expect("(");do{keys.add(normalizedLiteral(table,field));}while(take(","));expect(")");}if(bracket)expect(")");for(String key:keys)checkKey(key);return new ArrayList<>(new LinkedHashSet<>(keys));}
        void checkTable(String table){if(!COLUMNS.containsKey(table)||!dfile&&MENU_TABLES.matcher(table).matches())throw new IllegalArgumentException("接口 SQL 表名无法确认");}
        void checkKey(String value){if(value==null||value.isEmpty()||value.length()>150||value.contains("${")||value.contains(":"))throw new IllegalArgumentException("接口主键为空、过长或包含未替换变量");}
        Operation operation(String table,String action){Operation op=new Operation();op.table=table;op.action=action;return op;}
        void retain(Operation op,Map<String,String> values){for(Map.Entry<String,String> entry:values.entrySet())if(retained(op.table).contains(entry.getKey()))op.values.put(entry.getKey(),entry.getValue());}
    }
}
