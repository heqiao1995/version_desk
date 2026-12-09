package com.autopack;

import com.autopack.service.*;
import com.autopack.util.XlsxWorkbook;
import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.*;
import static com.autopack.service.WorkstationModel.ProductionTask;
import static org.junit.jupiter.api.Assertions.*;

/** Tasks edited on the page and written back into the product management workbook: a server file or a 金山文档 file. */
class TaskWriteBackTest {
    @TempDir Path temp;
    private final ObjectMapper mapper=new ObjectMapper();
    private final ProductionTaskParser parser=new ProductionTaskParser();
    private WorkstationStore store;private DocumentSettings settings;private DocumentSyncService sync;

    @BeforeEach void setup() throws Exception {
        Path data=temp.resolve("data");
        store=new WorkstationStore(data.toString(),mapper,new InterfaceCatalogService(mapper),new WorkstationPackageReader(mapper,new InterfaceSqlParser()));
        settings=new DocumentSettings(data.toString(),mapper,"","T-BPS产品管理.xlsx",true);
        sync=new DocumentSyncService(settings,new DocumentFetcher(),parser,store);
    }
    @AfterEach void close() throws Exception {store.close();}

    @SuppressWarnings("unchecked") private List<ProductionTask> tasks(){return (List<ProductionTask>)store.productionTasks().get("tasks");}
    private ProductionTask find(String no){return tasks().stream().filter(task->no.equals(task.getTaskNo())).findFirst().orElseThrow(AssertionError::new);}
    private static ProductionTask task(String batch,String no,String name,String b){ProductionTask task=new ProductionTask();task.setBatchNo(batch);task.setTaskNo(no);task.setName(name);task.setFeatureDate(b);return task;}
    private int pending(){return (Integer)((Map<?,?>)store.productionTasks().get("pending")).get("total");}
    private void load() throws IOException {Map<String,Object> compared=sync.compare(DocumentSettings.TASKS);sync.apply(DocumentSettings.TASKS,(String)compared.get("token"));}
    private static Map<String,byte[]> parts(byte[] xlsx) throws IOException {
        Map<String,byte[]> parts=new LinkedHashMap<>();
        try(ZipInputStream zip=new ZipInputStream(new ByteArrayInputStream(xlsx))){ZipEntry entry;while((entry=zip.getNextEntry())!=null){ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[4096];int n;while((n=zip.read(b))!=-1)out.write(b,0,n);parts.put(entry.getName(),out.toByteArray());}}
        return parts;
    }
    /** Edits used by both sources: change a date, rename a task, delete the first row (top of a merged region), add one. */
    private void edit() throws IOException {
        ProductionTask second=find("M-202610-14408");ProductionTask changed=task(second.getBatchNo(),second.getTaskNo(),"个人客户号优化（二期）","2026-12-04");changed.setSpDate(second.getSpDate());changed.setContent(second.getContent());
        store.updateProductionTask(second.getId(),changed);
        store.removeProductionTask(find("M-WB-1").getId());
        ProductionTask added=task("2702","M-202612-00001","新增的任务","2027-01-15");added.setContent("第一行\n第二行");store.addProductionTask(added);
        assertEquals(3,pending());
    }
    private void checkWritten(byte[] original,byte[] written) throws IOException {
        ProductionTaskParser.Result result=parser.parse(written);
        assertEquals(Arrays.asList("M-202610-14408","待确认任务","M-202612-00001"),Arrays.asList(result.tasks.get(0).getTaskNo(),result.tasks.get(1).getTaskNo(),result.tasks.get(2).getTaskNo()));
        ProductionTask second=result.tasks.get(0),added=result.tasks.get(2);
        assertEquals("个人客户号优化（二期）",second.getName());assertEquals("2026-12-04",second.getFeatureDate());assertEquals("2027-01-01",second.getSpDate());assertEquals("新增订阅",second.getContent());
        assertEquals("2702",added.getBatchNo());assertEquals("2027-01-15",added.getFeatureDate());assertEquals("第一行\n第二行",added.getContent());
        assertEquals(Arrays.asList(2,3,4),Arrays.asList(second.getRow(),result.tasks.get(1).getRow(),added.getRow()));
        Map<String,byte[]> before=parts(original),after=parts(written);
        assertArrayEquals(before.get("xl/worksheets/sheet1.xml"),after.get("xl/worksheets/sheet1.xml"),"other sheets stay byte for byte");
        String sheet=new String(after.get("xl/worksheets/sheet2.xml"),StandardCharsets.UTF_8);
        assertTrue(sheet.contains("<v>46360</v>"),"dates are written as Excel day numbers");
        assertFalse(sheet.contains("mergeCell "),"the merged region lost its top row and shrank to one cell");
        // The summary row moved up and stays below the new task.
        List<XlsxWorkbook.Row> rows=new XlsxWorkbook(written).rows("己排期",20);
        assertEquals("合计",rows.get(rows.size()-1).get(7));assertEquals(5,rows.get(rows.size()-1).number);
    }

    @Test void editsAreWrittenIntoTheServerFileAndRefusedWhenTheFileChangedMeanwhile() throws Exception {
        Path file=temp.resolve("T-BPS产品管理.xlsx");byte[] original=ProductionTaskTest.workbook("M-WB-1");Files.write(file,original);
        DocumentSettings.Update update=new DocumentSettings.Update();update.setType("file");update.setFile(file.toString());settings.update(DocumentSettings.TASKS,update);
        load();assertEquals(0,pending());assertEquals(true,store.productionTasks().get("writable"));
        edit();
        Map<String,Object> compared=sync.compare(DocumentSettings.TASKS);assertEquals(3,compared.get("localEdits"));assertEquals(false,compared.get("documentChanged"));
        sync.writeBack(DocumentSettings.TASKS);
        byte[] written=Files.readAllBytes(file);checkWritten(original,written);
        assertEquals(0,pending());assertEquals(true,sync.compare(DocumentSettings.TASKS).get("same"));
        // Someone edits the file; a later write-back is refused and the page's edit is kept.
        store.updateProductionTask(find("待确认任务").getId(),task("待明确批次","待确认任务","web前端组件收敛","2027-02-01"));
        Files.write(file,ProductionTaskTest.workbook("M-OTHER"));
        ResponseStatusException refused=assertThrows(ResponseStatusException.class,()->sync.writeBack(DocumentSettings.TASKS));
        assertEquals(409,refused.getRawStatusCode());assertTrue(refused.getReason().contains("已被修改"));
        assertEquals(1,pending());assertEquals("2027-02-01",find("待确认任务").getFeatureDate());
        Map<String,Object> again=sync.compare(DocumentSettings.TASKS);assertEquals(true,again.get("documentChanged"));assertEquals(1,again.get("localEdits"));
        // The scheduled sync does not overwrite edits that are not written back.
        update.setAutoSync(true);settings.update(DocumentSettings.TASKS,update);sync.scheduled();assertEquals("2027-02-01",find("待确认任务").getFeatureDate());
        store.discardProductionTaskEdits();assertEquals(0,pending());
    }

    @Test void aManualUploadAndAReadOnlySourceCannotBeWrittenBack() throws Exception {
        store.replaceProductionTasks("manual.xlsx","己排期",parser.parse(ProductionTaskTest.workbook("M-WB-1")).tasks);
        store.updateProductionTask(find("M-WB-1").getId(),task("2609","M-WB-1","改名","2026-07-16"));
        DocumentSettings.Update link=new DocumentSettings.Update();link.setType("url");link.setUrl("https://docs.example.com/x.xlsx");settings.update(DocumentSettings.TASKS,link);
        assertTrue(assertThrows(IllegalArgumentException.class,()->sync.writeBack(DocumentSettings.TASKS)).getMessage().contains("不能写回"));
        Path file=temp.resolve("a.xlsx");Files.write(file,ProductionTaskTest.workbook("M-WB-1"));
        DocumentSettings.Update local=new DocumentSettings.Update();local.setType("file");local.setFile(file.toString());settings.update(DocumentSettings.TASKS,local);
        assertEquals(409,assertThrows(ResponseStatusException.class,()->sync.writeBack(DocumentSettings.TASKS)).getRawStatusCode());
        // Duplicate numbers and invalid dates are refused on the page.
        assertThrows(IllegalArgumentException.class,()->store.addProductionTask(task("2609","M-202610-14408","重复","2026-07-01")));
        assertThrows(IllegalArgumentException.class,()->store.addProductionTask(task("2609","M-NEW-1","日期","2026-02-30")));
        assertThrows(IllegalArgumentException.class,()->store.addProductionTask(task("2609"," ","没有编号",null)));
    }

    /** A small stand-in for the 金山文档 open platform: token, file meta, download, three-step upload, KSO-1 checked. */
    private static final class FakeWps implements AutoCloseable {
        final HttpServer server;volatile byte[] content;final AtomicInteger version=new AtomicInteger(1);final List<String> calls=Collections.synchronizedList(new ArrayList<>());
        volatile String badSignature;final String base;
        FakeWps(byte[] content) throws IOException {
            this.content=content;server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);base="http://127.0.0.1:"+server.getAddress().getPort();
            server.createContext("/",this::handle);server.start();
        }
        private void handle(HttpExchange exchange) throws IOException {
            String path=exchange.getRequestURI().getPath(),method=exchange.getRequestMethod();calls.add(method+" "+path);
            byte[] body;try(InputStream in=exchange.getRequestBody()){ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)out.write(b,0,n);body=out.toByteArray();}
            if(path.equals("/oauth2/token")){String form=new String(body,StandardCharsets.UTF_8);if(!form.contains("client_id=AK1")||!form.contains("client_secret=SK1")){send(exchange,400,"{\"code\":40001,\"msg\":\"bad app\"}");return;}send(exchange,200,"{\"access_token\":\"T1\",\"expires_in\":7200,\"token_type\":\"bearer\"}");return;}
            if(path.equals("/storage/put")){content=body;send(exchange,200,"");return;}
            if(path.equals("/storage/file")){exchange.sendResponseHeaders(200,content.length);exchange.getResponseBody().write(content);exchange.close();return;}
            if(!"Bearer T1".equals(exchange.getRequestHeaders().getFirst("Authorization"))){send(exchange,401,"{\"code\":40100,\"msg\":\"token\"}");return;}
            String date=exchange.getRequestHeaders().getFirst("X-Kso-Date"),auth=exchange.getRequestHeaders().getFirst("X-Kso-Authorization");
            String expected="KSO-1 AK1:"+WpsSignature.sign("SK1",method,exchange.getRequestURI().toString(),"application/json",date,body);
            if(date==null||!expected.equals(auth)){badSignature=auth;send(exchange,403,"{\"code\":40300,\"msg\":\"signature\"}");return;}
            if(path.equals("/v7/drives/D1/files/F1/meta")){send(exchange,200,"{\"code\":0,\"data\":{\"id\":\"F1\",\"name\":\"T-BPS产品管理.xlsx\",\"parent_id\":\"P1\",\"version\":"+version.get()+",\"mtime\":1765000000,\"size\":"+content.length+"}}");return;}
            if(path.equals("/v7/drives/D1/files/F1/download")){send(exchange,200,"{\"code\":0,\"data\":{\"url\":\""+base+"/storage/file\"}}");return;}
            if(path.equals("/v7/drives/D1/files/P1/request_upload")){
                String json=new String(body,StandardCharsets.UTF_8);if(!json.contains("\"file_id\":\"F1\"")||!json.contains("sha256")){send(exchange,400,"{\"code\":1,\"msg\":\"request\"}");return;}
                send(exchange,200,"{\"code\":0,\"data\":{\"upload_id\":\"U1\",\"store_request\":{\"url\":\""+base+"/storage/put\",\"method\":\"PUT\",\"headers\":[{\"name\":\"X-Store\",\"value\":\"1\"}]}}}");return;
            }
            if(path.equals("/v7/drives/D1/files/P1/commit_upload")){if(!new String(body,StandardCharsets.UTF_8).contains("U1")){send(exchange,400,"{\"code\":1,\"msg\":\"commit\"}");return;}send(exchange,200,"{\"code\":0,\"data\":{\"id\":\"F1\",\"name\":\"T-BPS产品管理.xlsx\",\"parent_id\":\"P1\",\"version\":"+version.incrementAndGet()+"}}");return;}
            send(exchange,404,"{\"code\":404,\"msg\":\"no route\"}");
        }
        private static void send(HttpExchange exchange,int status,String text) throws IOException {byte[] bytes=text.getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(status,bytes.length==0?-1:bytes.length);if(bytes.length>0)exchange.getResponseBody().write(bytes);exchange.close();}
        @Override public void close(){server.stop(0);}
    }

    @Test void editsAreUploadedAsANewVersionOfTheWpsFileWithKso1SignaturesAndAppSecretsAreNeverShown() throws Exception {
        byte[] original=ProductionTaskTest.workbook("M-WB-1");
        try(FakeWps wps=new FakeWps(original)) {
            DocumentSettings.Update update=new DocumentSettings.Update();update.setType("wps");update.setApiBase(wps.base);update.setAppId("AK1");update.setAppSecret("SK1");update.setDriveId("D1");update.setFileId("F1");update.setSigned(true);
            Map<String,Object> view=settings.update(DocumentSettings.TASKS,update);
            assertEquals(true,view.get("appSecretSet"));assertEquals(true,view.get("writable"));assertFalse(mapper.writeValueAsString(sync.overview()).contains("SK1"),"the app secret is never returned");
            Map<String,Object> compared=sync.compare(DocumentSettings.TASKS);
            assertEquals(3,compared.get("addedCount"));assertTrue(String.valueOf(compared.get("revision")).contains("第 1 版"));assertNull(wps.badSignature);
            sync.apply(DocumentSettings.TASKS,(String)compared.get("token"));
            edit();
            sync.writeBack(DocumentSettings.TASKS);
            assertEquals(2,wps.version.get());checkWritten(original,wps.content);assertEquals(0,pending());
            assertTrue(wps.calls.contains("POST /v7/drives/D1/files/P1/commit_upload"));
            // Saving without a secret keeps it; someone else uploads a version: the next write-back is refused.
            DocumentSettings.Update again=new DocumentSettings.Update();again.setType("wps");again.setApiBase(wps.base);again.setAppId("AK1");again.setDriveId("D1");again.setFileId("F1");again.setSigned(true);settings.update(DocumentSettings.TASKS,again);
            store.updateProductionTask(find("待确认任务").getId(),task("待明确批次","待确认任务","web前端组件收敛","2027-03-01"));
            wps.content=ProductionTaskTest.workbook("M-OTHER");wps.version.incrementAndGet();
            assertEquals(409,assertThrows(ResponseStatusException.class,()->sync.writeBack(DocumentSettings.TASKS)).getRawStatusCode());
            assertEquals(3,wps.version.get());
        }
    }

    /** Runs on a copy of the real workbook when it is present on this machine. */
    @Test void theRealWorkbookKeepsItsOtherSheetsMergedRegionsAndSummaryRow() throws Exception {
        Path real=Paths.get(System.getProperty("user.home"),"Desktop","优化","T-BPS产品管理.xlsx");
        Assumptions.assumeTrue(Files.isRegularFile(real),"real workbook not present");
        Path copy=temp.resolve("T-BPS产品管理.xlsx");Files.copy(real,copy);byte[] original=Files.readAllBytes(copy);
        DocumentSettings.Update update=new DocumentSettings.Update();update.setType("file");update.setFile(copy.toString());settings.update(DocumentSettings.TASKS,update);
        load();int count=tasks().size();
        ProductionTask top=tasks().stream().filter(task->task.getRow()==27).findFirst().orElseThrow(AssertionError::new);
        ProductionTask first=tasks().get(0);ProductionTask changed=task(first.getBatchNo(),first.getTaskNo(),first.getName(),"2026-08-08");changed.setSpDate(first.getSpDate());changed.setContent(first.getContent());
        store.updateProductionTask(first.getId(),changed);store.removeProductionTask(top.getId());store.addProductionTask(task("2702","M-202612-09999","写回测试","2027-01-15"));
        sync.writeBack(DocumentSettings.TASKS);
        byte[] written=Files.readAllBytes(copy);ProductionTaskParser.Result result=parser.parse(written);
        assertEquals(count,result.tasks.size());assertEquals("2026-08-08",result.tasks.get(0).getFeatureDate());assertEquals("M-202612-09999",result.tasks.get(result.tasks.size()-1).getTaskNo());
        Map<String,byte[]> before=parts(original),after=parts(written);
        for(String name:before.keySet())if(!name.endsWith("/")&&!name.equals("xl/worksheets/sheet2.xml"))assertArrayEquals(before.get(name),after.get(name),name+" unchanged");
        String sheet=new String(after.get("xl/worksheets/sheet2.xml"),StandardCharsets.UTF_8);
        assertTrue(sheet.contains("<mergeCells count=\"3\">"),"K27:K28 lost its top row");assertTrue(sheet.contains("ref=\"K12:K16\""));
        assertTrue(sheet.contains("<c r=\"K27\" s=\"79\"><v>120</v></c>"),"the merged value moved to the remaining row");
        List<XlsxWorkbook.Row> rows=new XlsxWorkbook(written).rows("己排期",20);assertEquals("432",rows.get(rows.size()-1).get(8));assertEquals(29,rows.get(rows.size()-1).number);
        assertEquals(0,pending());assertEquals(true,sync.compare(DocumentSettings.TASKS).get("same"));
        Files.write(Paths.get("target","writeback-real.xlsx"),written);
    }

    @Test void kso1SignatureMatchesThePublishedExamples() {
        assertEquals("ce8df66877175e5198c8ea1362ffddf82e4941c6f25a4ca205a1ad09d0faaf03",WpsSignature.sign("sk098765","GET","/v7/test?key=value","application/json","Mon, 02 Jan 2006 15:04:05 GMT",new byte[0]));
        assertEquals("c46e6c988130818ecba2484d51ac685948fbbef6814602c7874d6bfc41dc17b3",WpsSignature.sign("sk098765","POST","/v7/test/body","application/json","Mon, 02 Jan 2006 15:04:05 GMT","{\"key\": \"value\"}".getBytes(StandardCharsets.UTF_8)));
    }
}
