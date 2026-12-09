package com.autopack;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

final class WorkstationFixtures {
    static byte[] baseline() throws Exception {
        Map<String,String> files=new LinkedHashMap<>();String ns="http://schemas.openxmlformats.org/spreadsheetml/2006/main";
        files.put("[Content_Types].xml","<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"xml\" ContentType=\"application/xml\"/></Types>");
        files.put("xl/workbook.xml","<workbook xmlns=\""+ns+"\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets><sheet name=\"文本权限清单\" sheetId=\"1\" r:id=\"r1\"/><sheet name=\"核心银行系统(BOCS-D（trickle feed）)\" sheetId=\"2\" r:id=\"r2\"/></sheets></workbook>");
        files.put("xl/_rels/workbook.xml.rels","<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"r1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/><Relationship Id=\"r2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet2.xml\"/></Relationships>");
        files.put("xl/styles.xml","<styleSheet xmlns=\""+ns+"\"><fonts count=\"2\"><font/><font><strike/></font></fonts><cellXfs count=\"2\"><xf fontId=\"0\"/><xf fontId=\"1\"/></cellXfs></styleSheet>");
        files.put("xl/worksheets/sheet1.xml","<worksheet xmlns=\""+ns+"\"><sheetData>"+row(1,"系统","文件类型","权限分组ID","权限ID","权限名称")+row(2,"BOCS-D(Trickle Feed)","OLD","91","0738","OLD上传")+row(3,"BOCS-D(Trickle Feed)","FORWARD","91","0739","FORWARD上传")+"</sheetData></worksheet>");
        files.put("xl/worksheets/sheet2.xml","<worksheet xmlns=\""+ns+"\"><sheetData>"+row(1,"系统标识","文件类型","文件名称","文本格式","文本正则","营业时间","申请渠道","投产批次")+row(2,"PE","OLD","原文件","TXT","^old$","08-18","C.WEB渠道+自动转发渠道","2611")+row(3,"","FORWARD","自动转发文件","TXT","^forward$","全天","B.自动转发","2611")+row(4,"PE","DELETED","已删除文件","TXT","^deleted$","全天","A.WEB渠道","2511").replace("r=\"B4\"","r=\"B4\" s=\"1\"")+"</sheetData><mergeCells count=\"1\"><mergeCell ref=\"A2:A3\"/></mergeCells></worksheet>");
        ByteArrayOutputStream out=new ByteArrayOutputStream();try(ZipOutputStream zip=new ZipOutputStream(out)){for(Map.Entry<String,String> entry:files.entrySet()){zip.putNextEntry(new ZipEntry(entry.getKey()));zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));zip.closeEntry();}}return out.toByteArray();
    }
    private static String row(int number,String... values) {StringBuilder row=new StringBuilder("<row r=\""+number+"\">");for(int i=0;i<values.length;i++)row.append("<c r=\"").append((char)('A'+i)).append(number).append("\" t=\"inlineStr\"><is><t>").append(values[i].replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")).append("</t></is></c>");return row.append("</row>").toString();}
    static byte[] sharedBaseline() throws Exception {
        Map<String,byte[]> parts=ZipTestUtils.entries(baseline());
        String workbook=new String(parts.get("xl/workbook.xml"),StandardCharsets.UTF_8).replace("</sheets>","<sheet name=\"共享系统\" sheetId=\"3\" r:id=\"r3\"/></sheets>");parts.put("xl/workbook.xml",workbook.getBytes(StandardCharsets.UTF_8));
        String relationships=new String(parts.get("xl/_rels/workbook.xml.rels"),StandardCharsets.UTF_8).replace("</Relationships>","<Relationship Id=\"r3\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet3.xml\"/></Relationships>");parts.put("xl/_rels/workbook.xml.rels",relationships.getBytes(StandardCharsets.UTF_8));
        parts.put("xl/worksheets/sheet3.xml",parts.get("xl/worksheets/sheet2.xml"));
        String permissions=new String(parts.get("xl/worksheets/sheet1.xml"),StandardCharsets.UTF_8).replace("</sheetData>",row(4,"共享系统","OLD","91","0738","OLD上传")+"</sheetData>");parts.put("xl/worksheets/sheet1.xml",permissions.getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream output=new ByteArrayOutputStream();try(ZipOutputStream zip=new ZipOutputStream(output)){for(Map.Entry<String,byte[]> entry:parts.entrySet()){zip.putNextEntry(new ZipEntry(entry.getKey()));zip.write(entry.getValue());zip.closeEntry();}}return output.toByteArray();
    }
    static byte[] importUpdate(boolean permissions,boolean deleteOld) throws Exception {
        Map<String,byte[]> parts=ZipTestUtils.entries(baseline());String ns="http://schemas.openxmlformats.org/spreadsheetml/2006/main";
        String data=row(1,"系统标识","文件类型","文件名称","文本格式","文本正则","营业时间","申请渠道","投产批次")+row(2,"PE","OLD","导入后的中文名","TXT","^imported$","09-19","C.WEB渠道+自动转发渠道","2612")+row(3,"PE","NEW","新导入文件","TXT","^new$","全天","A.WEB渠道","2612");
        if(deleteOld)data=data.replace("r=\"B2\"","r=\"B2\" s=\"1\"");
        parts.put("xl/worksheets/sheet2.xml",("<worksheet xmlns=\""+ns+"\"><sheetData>"+data+"</sheetData></worksheet>").getBytes(StandardCharsets.UTF_8));
        String permissionData=permissions?row(1,"系统","文件类型","权限分组ID","权限ID","权限名称")+row(2,"BOCS-D(Trickle Feed)","OLD","91","0741","OLD新权限"):row(1,"说明");
        parts.put("xl/worksheets/sheet1.xml",("<worksheet xmlns=\""+ns+"\"><sheetData>"+permissionData+"</sheetData></worksheet>").getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream output=new ByteArrayOutputStream();try(ZipOutputStream zip=new ZipOutputStream(output)){for(Map.Entry<String,byte[]> entry:parts.entrySet()){zip.putNextEntry(new ZipEntry(entry.getKey()));zip.write(entry.getValue());zip.closeEntry();}}return output.toByteArray();
    }
    static byte[] minimalImport() throws Exception {
        Map<String,byte[]> parts=ZipTestUtils.entries(importUpdate(false,false));String ns="http://schemas.openxmlformats.org/spreadsheetml/2006/main";
        parts.put("xl/worksheets/sheet2.xml",("<worksheet xmlns=\""+ns+"\"><sheetData>"+row(1,"系统标识","文件类型","文件名称")+row(2,"PE","OLD","只更新名称")+"</sheetData></worksheet>").getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream output=new ByteArrayOutputStream();try(ZipOutputStream zip=new ZipOutputStream(output)){for(Map.Entry<String,byte[]> entry:parts.entrySet()){zip.putNextEntry(new ZipEntry(entry.getKey()));zip.write(entry.getValue());zip.closeEntry();}}return output.toByteArray();
    }
    static byte[] sharedDistinctColumns() throws Exception {
        Map<String,byte[]> parts=ZipTestUtils.entries(sharedBaseline());String sheet=new String(parts.get("xl/worksheets/sheet3.xml"),StandardCharsets.UTF_8);
        sheet=sheet.replaceAll("<c r=\"D[0-9]+\"[^>]*>.*?</c>","");parts.put("xl/worksheets/sheet3.xml",sheet.getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream output=new ByteArrayOutputStream();try(ZipOutputStream zip=new ZipOutputStream(output)){for(Map.Entry<String,byte[]> entry:parts.entrySet()){zip.putNextEntry(new ZipEntry(entry.getKey()));zip.write(entry.getValue());zip.closeEntry();}}return output.toByteArray();
    }
}
