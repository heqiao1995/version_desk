package com.autopack;

import com.autopack.service.ProductionTaskParser;
import com.autopack.service.WorkstationModel;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Scheduled production tasks read from the product management workbook. */
@SpringBootTest @AutoConfigureMockMvc
class ProductionTaskTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired ProductionTaskParser parser;
    private static final String NS="http://schemas.openxmlformats.org/spreadsheetml/2006/main";

    private static String text(String ref,String value){return "<c r=\""+ref+"\" t=\"inlineStr\"><is><t>"+value+"</t></is></c>";}
    private static String num(String ref,String value){return "<c r=\""+ref+"\"><v>"+value+"</v></c>";}
    /** Two sheets like the real workbook: a guide sheet first, then the scheduled sheet spelled 己排期. */
    static byte[] workbook() throws Exception {return workbook("M-202604-01351");}
    static byte[] workbook(String firstNo) throws Exception {
        String rows="<row r=\"1\">"+text("A1","批次")+text("B1","FILE/文件网关")+text("C1","任务编号")+text("D1","版本号，改造内容")+text("E1","任务名称")+text("F1","B包时间")+text("G1","SP包时间")+text("H1","工作量")+text("L1","改造内容")+"</row>"
                +"<row r=\"2\">"+num("A2","2609")+text("C2",firstNo)+text("D2","国内FILE")+text("E2","信创改造")+num("F2","46219")+num("H2","1")+text("L2","修改FTP参数")+"</row>"
                +"<row r=\"3\">"+num("A3","2701")+text("C3","M-202610-14408")+text("E3","个人客户号优化")+text("F3","2026/11/27")+num("G3","46388")+text("L3","新增订阅")+"</row>"
                +"<row r=\"4\">"+text("A4","待明确批次")+text("C4","待确认任务")+text("E4","web前端组件收敛")+text("F4","待定")+"</row>"
                +"<row r=\"5\">"+text("H5","合计")+num("I5","432")+"</row>";
        Map<String,String> files=new LinkedHashMap<>();
        files.put("xl/workbook.xml","<workbook xmlns=\""+NS+"\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets><sheet name=\"导栏\" sheetId=\"1\" r:id=\"r1\"/><sheet name=\"己排期\" sheetId=\"2\" r:id=\"r2\"/></sheets></workbook>");
        files.put("xl/_rels/workbook.xml.rels","<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"r1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/><Relationship Id=\"r2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet2.xml\"/></Relationships>");
        files.put("xl/worksheets/sheet1.xml","<worksheet xmlns=\""+NS+"\"><sheetData><row r=\"1\">"+text("A1","说明")+"</row></sheetData></worksheet>");
        files.put("xl/worksheets/sheet2.xml","<worksheet xmlns=\""+NS+"\"><sheetData>"+rows+"</sheetData><mergeCells count=\"1\"><mergeCell ref=\"K2:K3\"/></mergeCells></worksheet>");
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(ZipOutputStream zip=new ZipOutputStream(out)){for(Map.Entry<String,String> file:files.entrySet()){zip.putNextEntry(new ZipEntry(file.getKey()));zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));zip.closeEntry();}}
        return out.toByteArray();
    }

    @Test void scheduledSheetIsReadByHeaderWithExcelAndTextDatesAndSummaryRowsSkipped() throws Exception {
        ProductionTaskParser.Result result=parser.parse(workbook());
        assertEquals("己排期",result.sheet);assertEquals(3,result.tasks.size());
        WorkstationModel.ProductionTask first=result.tasks.get(0),second=result.tasks.get(1),third=result.tasks.get(2);
        assertEquals("2609",first.getBatchNo());assertEquals("M-202604-01351",first.getTaskNo());assertEquals("信创改造",first.getName());
        assertEquals("2026-07-16",first.getFeatureDate());assertNull(first.getSpDate());assertEquals("修改FTP参数",first.getContent());
        assertEquals("2026-11-27",second.getFeatureDate());assertEquals("2027-01-01",second.getSpDate());
        assertEquals("待明确批次",third.getBatchNo());assertEquals("待定",third.getFeatureDate());
        assertTrue(result.warnings.stream().anyMatch(warning->warning.contains("待定")));
    }

    @Test void importReplacesTheListAndRejectsOtherFiles() throws Exception {
        JsonNode imported=mapper.readTree(mvc.perform(multipart("/api/workstation/tasks/import").file(new MockMultipartFile("file","T-BPS产品管理.xlsx","application/octet-stream",workbook())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertEquals(3,imported.get("tasks").size());assertEquals("T-BPS产品管理.xlsx",imported.get("fileName").asText());
        assertEquals("2026-07-16",imported.get("tasks").get(0).get("featureDate").asText());
        JsonNode listed=mapper.readTree(mvc.perform(get("/api/workstation/tasks")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertEquals(3,listed.get("tasks").size());assertEquals("己排期",listed.get("sheet").asText());
        mvc.perform(multipart("/api/workstation/tasks/import").file(new MockMultipartFile("file","tasks.csv","text/csv","a,b".getBytes(StandardCharsets.UTF_8)))).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/workstation/tasks/import").file(new MockMultipartFile("file","broken.xlsx","application/octet-stream",new byte[]{1,2,3}))).andExpect(status().isBadRequest());
    }

    /** Runs against the user's real workbook when it is present on this machine. */
    @Test void realProductManagementWorkbookParsesWhenAvailable() throws Exception {
        Path real=Paths.get(System.getProperty("user.home"),"Desktop","优化","T-BPS产品管理.xlsx");
        if(!Files.isRegularFile(real))return;
        ProductionTaskParser.Result result=parser.parse(Files.readAllBytes(real));
        assertEquals(27,result.tasks.size());
        assertTrue(result.tasks.stream().anyMatch(task->"M-202604-01351".equals(task.getTaskNo())&&"2609".equals(task.getBatchNo())&&"2026-07-16".equals(task.getFeatureDate())));
        assertTrue(result.tasks.stream().anyMatch(task->task.getSpDate()!=null&&task.getSpDate().matches("\\d{4}-\\d{2}-\\d{2}")));
    }
}
