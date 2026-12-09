package com.autopack;

import com.autopack.service.*;
import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

/** Document sources: settings, fetching from git / link / file, comparing without writing, applying on request. */
class DocumentSourcesTest {
    @TempDir Path temp;
    private final ObjectMapper mapper=new ObjectMapper();
    private WorkstationStore store;private DocumentSettings settings;private DocumentSyncService sync;

    @BeforeEach void setup() throws Exception {
        Path data=temp.resolve("data");
        store=new WorkstationStore(data.toString(),mapper,new InterfaceCatalogService(mapper),new WorkstationPackageReader(mapper,new InterfaceSqlParser()));
        settings=new DocumentSettings(data.toString(),mapper,"","T-BPS产品管理.xlsx",true);
        sync=new DocumentSyncService(settings,new DocumentFetcher(),new ProductionTaskParser(),store);
    }
    @AfterEach void close() throws Exception {store.close();}

    private static void run(Path dir,String... command) throws Exception {
        Process process=new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).start();
        ByteArrayOutputStream out=new ByteArrayOutputStream();try(InputStream in=process.getInputStream()){byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}
        assertTrue(process.waitFor(60,TimeUnit.SECONDS));assertEquals(0,process.exitValue(),String.join(" ",command)+": "+new String(out.toByteArray(),StandardCharsets.UTF_8));
    }
    private static void commit(Path repo,String message) throws Exception {run(repo,"git","add","-A");run(repo,"git","-c","user.name=t","-c","user.email=t@example.com","commit","-q","-m",message);}
    private DocumentSettings.Update update(String type){DocumentSettings.Update update=new DocumentSettings.Update();update.setType(type);return update;}
    @SuppressWarnings("unchecked") private String firstTask(){return ((List<WorkstationModel.ProductionTask>)store.productionTasks().get("tasks")).get(0).getTaskNo();}

    @Test void gitSourceComparesWithoutWritingAppliesOnRequestAndReportsChangedRows() throws Exception {
        Path origin=Files.createDirectories(temp.resolve("origin")),clone=temp.resolve("clone");
        run(origin,"git","init","-q");Files.createDirectories(origin.resolve("docs"));
        Files.write(origin.resolve("docs/T-BPS产品管理.xlsx"),ProductionTaskTest.workbook("M-1"));commit(origin,"first");
        run(temp,"git","clone","-q",origin.toString(),clone.toString());
        DocumentSettings.Update git=update("git");git.setRepository(clone.toString());git.setPath("docs/T-BPS产品管理.xlsx");git.setAutoSync(true);
        settings.update(DocumentSettings.TASKS,git);

        Map<String,Object> first=sync.compare(DocumentSettings.TASKS);
        assertEquals(3,first.get("addedCount"));assertEquals(false,first.get("same"));assertTrue(String.valueOf(first.get("revision")).startsWith("提交 "));
        assertTrue(((List<?>)store.productionTasks().get("tasks")).isEmpty(),"compare must not write");
        sync.apply(DocumentSettings.TASKS,(String)first.get("token"));assertEquals("M-1",firstTask());
        assertEquals("git",store.productionTasks().get("source"));
        assertEquals(true,sync.compare(DocumentSettings.TASKS).get("same"));

        Files.write(origin.resolve("docs/T-BPS产品管理.xlsx"),ProductionTaskTest.workbook("M-2"));commit(origin,"second");
        Map<String,Object> second=sync.compare(DocumentSettings.TASKS);
        assertEquals(1,second.get("addedCount"));assertEquals(1,second.get("removedCount"));assertEquals(0,second.get("changedCount"));
        assertEquals("M-1",firstTask());
        // The scheduled run applies changes of an auto-synced workbook directly, and skips an unchanged one.
        sync.scheduled();assertEquals("M-2",firstTask());
        store.replaceProductionTasks("manual.xlsx","己排期",new ProductionTaskParser().parse(ProductionTaskTest.workbook("M-MANUAL")).tasks);
        sync.scheduled();assertEquals("M-MANUAL",firstTask());
        // The list changed after that comparison, so applying it is refused instead of overwriting newer data.
        String stale=(String)second.get("token");
        assertEquals(409,assertThrows(org.springframework.web.server.ResponseStatusException.class,()->sync.apply(DocumentSettings.TASKS,stale)).getRawStatusCode());
        assertEquals("M-MANUAL",firstTask());
        // An applied token cannot be reused.
        String fresh=(String)sync.compare(DocumentSettings.TASKS).get("token");sync.apply(DocumentSettings.TASKS,fresh);assertEquals("M-2",firstTask());
        assertEquals(410,assertThrows(org.springframework.web.server.ResponseStatusException.class,()->sync.apply(DocumentSettings.TASKS,fresh)).getRawStatusCode());
    }

    @Test void fieldChangesAreListedPerTask() {
        WorkstationModel.ProductionTask before=new WorkstationModel.ProductionTask(),after=new WorkstationModel.ProductionTask();
        before.setTaskNo("M-202601-1");before.setName("a");before.setFeatureDate("2026-07-01");before.setBatchNo("2609");
        after.setTaskNo("M-202601-1");after.setName("a");after.setFeatureDate("2026-07-08");after.setBatchNo("2611");
        Map<String,Object> diff=DocumentSyncServiceAccess.diff(Collections.singletonList(before),Collections.singletonList(after));
        assertEquals(1,diff.get("changedCount"));
        @SuppressWarnings("unchecked") List<Map<String,String>> fields=(List<Map<String,String>>)((List<Map<String,Object>>)diff.get("changed")).get(0).get("fields");
        assertEquals(Arrays.asList("批次","B包时间"),Arrays.asList(fields.get(0).get("field"),fields.get(1).get("field")));
        assertEquals("2026-07-01",fields.get(1).get("before"));assertEquals("2026-07-08",fields.get(1).get("after"));
    }

    @Test void linkSourceSendsTheTokenAndNeverReturnsIt() throws Exception {
        byte[] workbook=ProductionTaskTest.workbook("M-LINK");AtomicReference<String> seen=new AtomicReference<>();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/export",exchange->{seen.set(exchange.getRequestHeaders().getFirst("X-Token"));
            if(!"secret-1".equals(seen.get())){exchange.sendResponseHeaders(403,-1);exchange.close();return;}
            exchange.getResponseHeaders().add("Content-Disposition","attachment; filename*=UTF-8''T-BPS%E4%BA%A7%E5%93%81%E7%AE%A1%E7%90%86.xlsx");
            exchange.sendResponseHeaders(200,workbook.length);exchange.getResponseBody().write(workbook);exchange.close();});
        server.createContext("/page",exchange->{byte[] html="<html>login</html>".getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,html.length);exchange.getResponseBody().write(html);exchange.close();});
        server.start();
        try {
            String base="http://127.0.0.1:"+server.getAddress().getPort();
            DocumentSettings.Update link=update("url");link.setUrl(base+"/export");link.setHeaderName("X-Token");link.setToken("secret-1");
            Map<String,Object> view=settings.update(DocumentSettings.TASKS,link);
            assertEquals(true,view.get("tokenSet"));assertFalse(mapper.writeValueAsString(sync.overview()).contains("secret-1"),"token must not be returned");
            Map<String,Object> compared=sync.compare(DocumentSettings.TASKS);
            assertEquals("secret-1",seen.get());assertEquals("T-BPS产品管理.xlsx",compared.get("fileName"));assertEquals(3,compared.get("addedCount"));
            // Saving again without a token keeps it; clearing removes it, and the server then refuses.
            DocumentSettings.Update again=update("url");again.setUrl(base+"/export");again.setHeaderName("X-Token");settings.update(DocumentSettings.TASKS,again);
            sync.compare(DocumentSettings.TASKS);assertEquals("secret-1",seen.get());
            again.setClearToken(true);settings.update(DocumentSettings.TASKS,again);
            IllegalArgumentException refused=assertThrows(IllegalArgumentException.class,()->sync.compare(DocumentSettings.TASKS));assertTrue(refused.getMessage().contains("403"));
            DocumentSettings.Update page=update("url");page.setUrl(base+"/page");settings.update(DocumentSettings.TASKS,page);
            IllegalArgumentException html=assertThrows(IllegalArgumentException.class,()->sync.compare(DocumentSettings.TASKS));assertTrue(html.getMessage().contains("网页"));
            @SuppressWarnings("unchecked") Map<String,Object> last=(Map<String,Object>)sync.status(DocumentSettings.TASKS).get("lastCheck");assertEquals(false,last.get("ok"));
        } finally {server.stop(0);}
    }

    @Test void interfaceSummaryFromAFileProducesAnImportPreviewWithoutTouchingTheLedger() throws Exception {
        Path file=temp.resolve("DFILE接口汇总.xlsx");Files.write(file,WorkstationFixtures.baseline());
        DocumentSettings.Update local=update("file");local.setFile(file.toString());local.setAutoSync(true);
        Map<String,Object> view=settings.update("interfaces-DFILE",local);assertEquals(false,view.get("autoSync"),"interface summaries are never auto-applied");
        Map<String,Object> compared=sync.compare("interfaces-DFILE");
        WorkstationModel.ImportPlan plan=(WorkstationModel.ImportPlan)compared.get("plan");
        assertTrue(plan.isInitial());assertTrue(plan.getIncoming()>0);
        assertNull(store.latestImport("DFILE"),"compare must not import");
        store.confirmImport("DFILE",plan.getToken(),plan.getRevision());
        WorkstationModel.ImportPlan again=(WorkstationModel.ImportPlan)sync.compare("interfaces-DFILE").get("plan");
        assertEquals(0,again.getAdded()+again.getUpdated()+again.getDeleted());
    }

    @Test void invalidSettingsAreRejectedAndSettingsSurviveARestart() throws Exception {
        DocumentSettings.Update bad=update("git");bad.setRepository("relative/dir");bad.setPath("a.xlsx");
        assertThrows(IllegalArgumentException.class,()->settings.update(DocumentSettings.TASKS,bad));
        bad.setRepository(temp.toString());bad.setPath("../outside.xlsx");assertThrows(IllegalArgumentException.class,()->settings.update(DocumentSettings.TASKS,bad));
        DocumentSettings.Update link=update("url");link.setUrl("file:///etc/passwd");assertThrows(IllegalArgumentException.class,()->settings.update(DocumentSettings.TASKS,link));
        link.setUrl("https://docs.example.com/x");link.setHeaderName("Bad Header");assertThrows(IllegalArgumentException.class,()->settings.update(DocumentSettings.TASKS,link));
        assertThrows(IllegalArgumentException.class,()->settings.update("nope",update("none")));
        DocumentSettings.Update file=update("file");file.setFile(temp.resolve("a.xlsx").toString());settings.update("interfaces-OFILE",file);
        DocumentSettings reloaded=new DocumentSettings(temp.resolve("data").toString(),mapper,"","x.xlsx",true);
        assertEquals("file",reloaded.source("interfaces-OFILE").getType());assertEquals(temp.resolve("a.xlsx").toString(),reloaded.source("interfaces-OFILE").getFile());
        // The old startup parameters still configure the workbook until the page saves a setting for it.
        DocumentSettings legacy=new DocumentSettings(temp.resolve("legacy").toString(),mapper,temp.toString(),"docs/a.xlsx",true);
        assertEquals("git",legacy.source(DocumentSettings.TASKS).getType());assertEquals(true,legacy.view(DocumentSettings.TASKS).get("fromStartup"));
    }
}
