package com.autopack;

import com.autopack.service.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.*;
import static com.autopack.service.WorkstationModel.ProductionTask;
import static org.junit.jupiter.api.Assertions.*;

/** Production tasks pushed into the product management workbook on 金山文档 through the shared AirScript's webhook. */
class CloudPushTest {
    @TempDir Path temp;
    private final ObjectMapper mapper=new ObjectMapper();
    private WorkstationStore store;private CloudPushSettings settings;private CloudPushService push;
    private HttpServer server;private String webhook;
    private final AtomicReference<JsonNode> request=new AtomicReference<>();private final AtomicReference<String> token=new AtomicReference<>();
    private volatile int status=200;private volatile String reply;

    @BeforeEach void setup() throws Exception {
        Path data=temp.resolve("data");
        store=new WorkstationStore(data.toString(),mapper,new InterfaceCatalogService(mapper),new WorkstationPackageReader(mapper,new InterfaceSqlParser()));
        settings=new CloudPushSettings(data.toString(),mapper,"kdocs.cn,127.0.0.1");
        push=new CloudPushService(settings,new AirScriptClient(mapper),store,mapper);
        ProductionTaskParser.Result parsed=new ProductionTaskParser().parse(ProductionTaskTest.workbook("M-WB-1"));
        store.replaceProductionTasks("T-BPS产品管理.xlsx",parsed.sheet,parsed.tasks);
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            token.set(exchange.getRequestHeaders().getFirst("AirScript-Token"));
            try(InputStream in=exchange.getRequestBody()){request.set(mapper.readTree(in));}
            byte[] body=reply.getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(status,body.length);try(OutputStream out=exchange.getResponseBody()){out.write(body);}
        });
        server.start();
        webhook="http://127.0.0.1:"+server.getAddress().getPort()+"/api/v3/ide/file/caEkI6K5RDG2/script/V2-5rSiBiN7y5xdOd5x5ZYI2r/sync_task";
    }
    @AfterEach void close() throws Exception {server.stop(0);store.close();}

    @SuppressWarnings("unchecked") private List<ProductionTask> tasks(){return (List<ProductionTask>)store.productionTasks().get("tasks");}
    private List<String> ids(){List<String> ids=new ArrayList<>();for(ProductionTask task:tasks())ids.add(task.getId());return ids;}
    private void configure() throws IOException {
        CloudPushSettings.Update update=new CloudPushSettings.Update();update.setWebhook(webhook);update.setToken("as-token-123456");
        update.setLink("https://www.kdocs.cn/l/ccHMXiTALY3Z?kmonFrom=k_Mine_FileList&from=kdocs_pc_web&traceparent=00-dffa");
        settings.update(DocumentSettings.TASKS,update);
    }
    private static String result(String json){return "{\"data\":{\"result\":"+json+",\"logs\":[]},\"error\":\"\",\"status\":\"finished\"}";}
    private static final String WRITTEN="{\"protocol\":\"versiondesk-push/2\",\"sheet\":\"己排期\",\"headerRow\":1,\"missing\":[],\"updated\":[{\"key\":\"M-WB-1\",\"row\":2,\"changes\":[{\"column\":\"任务名称\",\"before\":\"旧\",\"after\":\"信创改造\"}]}],"
            +"\"updatedRows\":1,\"updatedCells\":1,\"appendedRows\":2,\"appended\":[{\"key\":\"M-202610-14408\",\"row\":4},{\"key\":\"待确认任务\",\"row\":5}],\"unchanged\":0,\"skipped\":[],\"duplicates\":[]}";

    @Test void settingsAcceptOnlyAKdocsWebhookKeepTheTokenAndCleanTheLink() throws Exception {
        CloudPushSettings real=new CloudPushSettings(temp.resolve("other").toString(),mapper,"kdocs.cn");
        CloudPushSettings.Update update=new CloudPushSettings.Update();
        update.setWebhook("https://www.kdocs.cn/api/v3/ide/file/f1/script/V2-s1/sync_task");
        assertEquals("请填写脚本令牌",assertThrows(IllegalArgumentException.class,()->real.update("tasks",update)).getMessage());
        update.setToken("as-token-123456");update.setLink("https://www.kdocs.cn/l/ccHMXiTALY3Z?kmonFrom=k_Mine_FileList#x");
        Map<String,Object> view=real.update("tasks",update);
        assertEquals("https://www.kdocs.cn/l/ccHMXiTALY3Z",view.get("link"));assertEquals(true,view.get("configured"));assertEquals(true,view.get("tokenSet"));
        assertFalse(mapper.writeValueAsString(real.views()).contains("as-token-123456"),"the token is never sent back");
        // Saving again without a token keeps it.
        update.setToken(null);assertEquals(true,real.update("tasks",update).get("configured"));
        assertEquals("as-token-123456",new CloudPushSettings(temp.resolve("other").toString(),mapper,"kdocs.cn").target("tasks").getToken());
        for(String bad:Arrays.asList("https://evil.example.com/api/v3/ide/file/f1/script/s1/sync_task","http://www.kdocs.cn/api/v3/ide/file/f1/script/s1/sync_task",
                "https://www.kdocs.cn/api/v3/ide/file/f1/script/s1/sync_task?x=1","https://www.kdocs.cn/l/ccHMXiTALY3Z","https://kdocs.cn.evil.com/api/v3/ide/file/f1/script/s1/sync_task")) {
            CloudPushSettings.Update wrong=new CloudPushSettings.Update();wrong.setWebhook(bad);wrong.setToken("as-token-123456");
            assertThrows(IllegalArgumentException.class,()->real.update("tasks",wrong),bad);
        }
        CloudPushSettings.Update badToken=new CloudPushSettings.Update();badToken.setWebhook("https://www.kdocs.cn/api/v3/ide/file/f1/script/s1/sync_task");badToken.setToken("has space inside");
        assertThrows(IllegalArgumentException.class,()->real.update("tasks",badToken));
        assertThrows(IllegalArgumentException.class,()->real.update("interfaces-DFILE",update),"other lists cannot push yet");
        // A blank webhook turns pushing off.
        assertEquals(false,real.update("tasks",new CloudPushSettings.Update()).get("configured"));
    }

    @Test void aPushSendsTheTasksByHeaderWithTypedValuesAndRecordsTheResult() throws Exception {
        assertTrue(assertThrows(IllegalArgumentException.class,()->push.pushTasks(ids(),true)).getMessage().contains("还没有配置云文档推送"));
        configure();
        reply=result(mapper.writeValueAsString(WRITTEN.replace("\"updatedRows\":1","\"updatedRows\":1,\"dryRun\":true")));
        Map<String,Object> plan=push.pushTasks(ids(),true);
        assertEquals("as-token-123456",token.get());
        JsonNode argv=request.get().path("Context").path("argv");
        assertEquals("versiondesk-push/2",argv.path("protocol").asText());assertEquals("push",argv.path("action").asText());assertTrue(argv.path("dryRun").asBoolean());
        assertEquals("[\"己排期\",\"已排期\"]",argv.path("sheets").toString());assertEquals("任务编号",argv.path("key").asText());
        assertEquals("[\"任务编号\",\"任务名称\"]",argv.path("required").toString());
        assertEquals("[\"批次\",\"任务编号\",\"任务名称\",\"B包时间\",\"SP包时间\",\"改造内容\",\"版本号\"]",argv.path("columns").toString());
        assertEquals("{\"版本号\":[\"版本号，改造内容\",\"版本号,改造内容\"]}",argv.path("aliases").toString());assertTrue(argv.path("renameHeaders").asBoolean());
        assertEquals(3,plan.get("withoutVersions"),"no versions are linked yet, so the 版本号 cells stay as they are");
        JsonNode rows=argv.path("rows");assertEquals(3,rows.size());
        // Batches and dates go as numbers (the sheet's date format shows them); empty fields are left out so they do not clear cells.
        assertEquals("{\"批次\":2609,\"任务编号\":\"M-WB-1\",\"任务名称\":\"信创改造\",\"B包时间\":46219,\"改造内容\":\"修改FTP参数\"}",rows.get(0).toString());
        assertEquals(46353,rows.get(1).path("B包时间").asLong());assertEquals(46388,rows.get(1).path("SP包时间").asLong());
        assertEquals("待明确批次",rows.get(2).path("批次").asText());assertEquals("待定",rows.get(2).path("B包时间").asText());
        assertEquals(1,plan.get("updatedRows"));assertEquals(2,plan.get("appendedRows"));assertEquals("己排期",plan.get("sheet"));
        assertNull(settings.view("tasks").get("lastPush"),"a dry run is not recorded");
        // The result may also come back as an object rather than a JSON string.
        reply=result(WRITTEN);
        push.pushTasks(Collections.singletonList(ids().get(0)),false);
        assertFalse(request.get().path("Context").path("argv").path("dryRun").asBoolean());assertEquals(1,request.get().path("Context").path("argv").path("rows").size());
        @SuppressWarnings("unchecked") Map<String,Object> last=(Map<String,Object>)settings.view("tasks").get("lastPush");
        assertEquals(true,last.get("ok"));assertEquals("已推送到“己排期”：更新 1 行（1 个单元格），追加 2 行，0 行无变化",last.get("message"));
        assertEquals("https://www.kdocs.cn/l/ccHMXiTALY3Z",settings.view("tasks").get("link"));
        assertThrows(IllegalArgumentException.class,()->push.pushTasks(Collections.singletonList("gone"),true));
    }

    private Map<String,Object> register(String version,String... taskNos) throws Exception {
        Path directory=Files.createDirectory(temp.resolve("input-"+version));Path file=directory.resolve("release.zip");
        Map<String,Object> info=new LinkedHashMap<>();info.put("version",Collections.singletonMap("version",version));info.put("batchNo","2609");info.put("environment","T1");info.put("sqlFiles",Collections.singletonList("a.sql"));
        ByteArrayOutputStream sql=new ByteArrayOutputStream();
        try(ZipOutputStream zip=new ZipOutputStream(sql)){zip.putNextEntry(new ZipEntry("sqls/dml/a.sql"));zip.write("UPDATE wttfileregexp SET reserved2='x' WHERE apsysid='01OLD';".getBytes(StandardCharsets.UTF_8));zip.closeEntry();}
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        try(ZipOutputStream zip=new ZipOutputStream(output)){
            zip.putNextEntry(new ZipEntry(version+"/exe/release-info.json"));zip.write(mapper.writeValueAsBytes(info));zip.closeEntry();
            zip.putNextEntry(new ZipEntry(version+"/exe/script/version_sql_2609_1.zip"));zip.write(sql.toByteArray());zip.closeEntry();
        }
        Files.write(file,output.toByteArray());
        try(ReleasePackService.ReleaseFile release=new ReleasePackService.ReleaseFile(file,version+".zip",null)){return store.register(UUID.randomUUID().toString(),release,Arrays.asList(taskNos));}
    }

    @Test void theVersionColumnListsEachTasksVersionsByModuleAndLeavesVoidedOnesOut() throws Exception {
        configure();
        register("T-BPS_V02.0D_B44.2","M-WB-1");register("T-BPS_V02.0H_B23","M-WB-1");register("T-BPS_V02.1D_B17","M-WB-1","M-202610-14408");
        register("T-BPS_V02.0D_B44","M-WB-1");register("T-BPS_V02.0D_SP16","M-WB-1");
        Map<String,Object> voided=register("T-BPS_V02.0D_B45","M-WB-1");
        long revision=((Number)store.versions().get(0).get("revision")).longValue();store.setVoided((String)voided.get("id"),revision,true);
        reply=result(WRITTEN);
        Map<String,Object> plan=push.pushTasks(ids(),true);
        JsonNode rows=request.get().path("Context").path("argv").path("rows");
        assertEquals("国内FILE：\nT-BPS_V02.0D_B44\nT-BPS_V02.0D_B44.2\nT-BPS_V02.0D_SP16\n海外FILE：\nT-BPS_V02.0H_B23\n国内文件网关：\nT-BPS_V02.1D_B17",rows.get(0).path("版本号").asText());
        assertEquals("国内文件网关：\nT-BPS_V02.1D_B17",rows.get(1).path("版本号").asText());
        assertFalse(rows.get(2).has("版本号"),"a task without versions leaves the cell alone");
        assertEquals(1,plan.get("withoutVersions"));
    }

    @Test void failuresExplainWhatToFix() throws Exception {
        configure();
        status=401;reply="{\"error\":\"invalid token\"}";
        String message=assertThrows(IllegalArgumentException.class,()->push.pushTasks(ids(),false)).getMessage();
        assertTrue(message.contains("脚本令牌无效"),message);
        @SuppressWarnings("unchecked") Map<String,Object> last=(Map<String,Object>)settings.view("tasks").get("lastPush");
        assertEquals(false,last.get("ok"));assertTrue(String.valueOf(last.get("message")).startsWith("推送失败："));
        status=200;reply="{\"data\":{\"result\":\"\"},\"error\":\"ReferenceError: Worksheets is not defined\",\"error_details\":{\"msg\":\"line 3\"}}";
        assertEquals("云文档脚本执行出错：ReferenceError: Worksheets is not defined（line 3）",assertThrows(IllegalArgumentException.class,()->push.test("tasks")).getMessage());
        reply=result("{\"name\":\"金小朦\"}");
        assertTrue(assertThrows(IllegalArgumentException.class,()->push.test("tasks")).getMessage().contains("不是 VersionDesk 推送脚本"));
        reply=result(mapper.writeValueAsString("{\"protocol\":\"versiondesk-push/2\",\"error\":\"文档中没有“己排期”或“已排期”工作表\"}"));
        assertEquals("文档中没有“己排期”或“已排期”工作表",assertThrows(IllegalArgumentException.class,()->push.test("tasks")).getMessage());
        reply=result("{\"protocol\":\"versiondesk-push/2\",\"sheet\":\"己排期\",\"headerRow\":1,\"records\":3,\"missing\":[\"SP包时间\"]}");
        Map<String,Object> tested=push.test("tasks");
        assertEquals("ping",request.get().path("Context").path("argv").path("action").asText());
        assertEquals(3,tested.get("records"));assertEquals(Collections.singletonList("SP包时间"),tested.get("missing"));
        assertTrue(push.script().contains("const PROTOCOL = 'versiondesk-push/2';"),"the script served to the page speaks the same protocol");
    }
}
