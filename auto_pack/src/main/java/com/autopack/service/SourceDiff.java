package com.autopack.service;

import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/**
 * Compares two copies of the same-named source file. SQL is compared statement by statement (comments and white space
 * ignored), Shell line by line, anything else (JAR, artifacts) by size and digest.
 */
final class SourceDiff {
    private static final int LIMIT=30,WIDTH=400;
    private SourceDiff() {}

    /** Returns null when the two files are the same apart from formatting; otherwise a description of what differs. */
    static Map<String,Object> diff(String name,Path older,Path newer) throws IOException {
        if(sameBytes(older,newer))return null;
        String lower=name.toLowerCase(Locale.ROOT);
        Map<String,Object> result=new LinkedHashMap<>();result.put("name",name);
        if(lower.endsWith(".sql"))return textDiff(result,"sql",statements(text(older)),statements(text(newer)),"语句");
        if(lower.endsWith(".sh"))return textDiff(result,"text",lines(text(older)),lines(text(newer)),"行");
        result.put("kind","binary");result.put("removed",Collections.emptyList());result.put("added",Collections.emptyList());
        result.put("removedCount",0);result.put("addedCount",0);result.put("truncated",false);
        result.put("summary","文件内容不同（"+Files.size(older)+" 字节 → "+Files.size(newer)+" 字节，摘要 "+digest(older)+" → "+digest(newer)+"）");
        return result;
    }

    private static Map<String,Object> textDiff(Map<String,Object> result,String kind,List<String> older,List<String> newer,String unit) {
        if(older.equals(newer))return null;
        List<String> removed=minus(older,newer),added=minus(newer,older);
        result.put("kind",kind);result.put("removedCount",removed.size());result.put("addedCount",added.size());
        result.put("truncated",removed.size()>LIMIT||added.size()>LIMIT);
        result.put("removed",shorten(removed));result.put("added",shorten(added));
        result.put("summary",removed.isEmpty()&&added.isEmpty()?unit+"内容相同，仅顺序不同":"删除 "+removed.size()+" 条"+unit+"，新增 "+added.size()+" 条"+unit);
        return result;
    }

    private static List<String> shorten(List<String> items) {
        List<String> shown=new ArrayList<>();
        for(String item:items.subList(0,Math.min(items.size(),LIMIT)))shown.add(item.length()>WIDTH?item.substring(0,WIDTH)+"…":item);
        return shown;
    }

    /** Multiset difference: items of {@code from} not matched by an item of {@code other}. */
    private static List<String> minus(List<String> from,List<String> other) {
        Map<String,Integer> left=new HashMap<>();for(String item:other)left.merge(item,1,Integer::sum);
        List<String> rest=new ArrayList<>();
        for(String item:from){Integer count=left.get(item);if(count!=null&&count>0)left.put(item,count-1);else rest.add(item);}
        return rest;
    }

    private static List<String> lines(String text) {
        List<String> result=new ArrayList<>();
        for(String line:text.split("\r?\n")){String trimmed=line.trim();if(!trimmed.isEmpty()&&!trimmed.startsWith("#"))result.add(trimmed);}
        return result;
    }

    /** Splits on semicolons outside quotes, dropping comments and collapsing white space. */
    static List<String> statements(String text) {
        List<String> result=new ArrayList<>();StringBuilder current=new StringBuilder();boolean quote=false;
        for(int i=0;i<text.length();i++) {
            char c=text.charAt(i);
            if(quote){current.append(c);if(c=='\''){if(i+1<text.length()&&text.charAt(i+1)=='\''){current.append('\'');i++;}else quote=false;}continue;}
            if(c=='\''){quote=true;current.append(c);}
            else if(c=='-'&&i+1<text.length()&&text.charAt(i+1)=='-'){while(i<text.length()&&text.charAt(i)!='\n')i++;current.append(' ');}
            else if(c=='/'&&i+1<text.length()&&text.charAt(i+1)=='*'){int end=text.indexOf("*/",i+2);i=end<0?text.length():end+1;current.append(' ');}
            else if(c==';'){add(result,current);current.setLength(0);}
            else if(Character.isWhitespace(c)){if(current.length()>0&&current.charAt(current.length()-1)!=' ')current.append(' ');}
            else current.append(c);
        }
        add(result,current);return result;
    }
    private static void add(List<String> result,StringBuilder current){String statement=current.toString().trim();if(!statement.isEmpty())result.add(statement);}

    private static String text(Path file) throws IOException {
        byte[] bytes=Files.readAllBytes(file);int skip=bytes.length>=3&&bytes[0]==(byte)0xEF&&bytes[1]==(byte)0xBB&&bytes[2]==(byte)0xBF?3:0;
        try{return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes,skip,bytes.length-skip)).toString();}
        catch(CharacterCodingException ex){return new String(bytes,skip,bytes.length-skip,Charset.forName("GB18030"));}
    }

    private static boolean sameBytes(Path a,Path b) throws IOException {
        if(Files.size(a)!=Files.size(b))return false;
        try(InputStream x=new BufferedInputStream(Files.newInputStream(a));InputStream y=new BufferedInputStream(Files.newInputStream(b))) {
            int c;while((c=x.read())!=-1)if(c!=y.read())return false;return y.read()==-1;
        }
    }

    private static String digest(Path file) throws IOException {
        try(InputStream input=Files.newInputStream(file)) {
            MessageDigest sha=MessageDigest.getInstance("SHA-256");byte[] buffer=new byte[65536];int n;while((n=input.read(buffer))!=-1)sha.update(buffer,0,n);
            StringBuilder hex=new StringBuilder();for(byte value:sha.digest())hex.append(String.format("%02x",value));return hex.substring(0,12);
        } catch(java.security.NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
    }
}
