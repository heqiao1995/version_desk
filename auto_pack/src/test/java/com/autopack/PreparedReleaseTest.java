package com.autopack;

import com.autopack.dto.FlowValidationResult;
import com.autopack.service.*;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.nio.file.*;
import java.time.*;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.*;
import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class PreparedReleaseTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @TempDir Path root;

    @Test void onePreparationCanBeDownloadedRepeatedlyAndDiscardedWithoutAnotherUpload() throws Exception {
        byte[] input=ExecutionArchiveReaderTest.zip("a.sql","SELECT :record_id;","t20382-online-bootstrap.jar","demo-artifact");
        JsonNode prepared=mapper.readTree(mvc.perform(multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(input))
                .param("version","T-BPS_V02.0H_B30.1").param("batchNo","27年1月独立批次").param("environment","T3"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        String token=prepared.get("token").asText(),url=prepared.get("downloadUrl").asText();
        assertFalse(prepared.toString().contains("auto-pack-release-"));
        assertTrue(prepared.get("validation").get("packAllowed").asBoolean());
        mvc.perform(get("/api/release/prepared/"+token)).andExpect(status().isOk());
        byte[] first=mvc.perform(get(url)).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andReturn().getResponse().getContentAsByteArray();
        assertEquals(prepared.get("size").asLong(),first.length);
        byte[] second=mvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertArrayEquals(first,second);
        Map<String,byte[]> release=ZipTestUtils.entries(first);
        assertTrue(release.containsKey("exe/script/version_sql_27_1.zip"));
        mvc.perform(delete("/api/release/prepared/"+token)).andExpect(status().isNoContent());
        mvc.perform(get(url)).andExpect(status().isGone()).andExpect(jsonPath("$.error").exists());
    }

    @Test void cacheEvictionExpiryAndShutdownRemoveOwnedFiles() throws Exception {
        AtomicLong now=new AtomicLong(100000);
        Clock clock=new Clock() {
            public ZoneId getZone(){return ZoneOffset.UTC;}
            public Clock withZone(ZoneId zone){return this;}
            public Instant instant(){return Instant.ofEpochMilli(now.get());}
        };
        PreparedReleaseStore store=new PreparedReleaseStore(clock);
        try {
            ReleasePackService.ReleaseFile first=file("one"),second=file("two"),third=file("three");
            String token=store.put(first).get("token").toString();
            store.put(second);store.put(third);
            assertFalse(Files.exists(first.getPath().getParent()));
            assertThrows(ResponseStatusException.class,()->store.describe(token));
            now.addAndGet(PreparedReleaseStore.TTL_MILLIS+1);store.expire();
            assertFalse(Files.exists(second.getPath()));assertFalse(Files.exists(third.getPath()));
            ReleasePackService.ReleaseFile fourth=file("four");store.put(fourth);store.close();assertFalse(Files.exists(fourth.getPath()));
        } finally { store.close(); }
    }

    @Test void diskReaderRejectsOversizeAndChecksCrcWithoutKeepingBinaryBytes() throws Exception {
        ExecutionArchiveReader reader=new ExecutionArchiveReader();
        MockMultipartFile oversized=new MockMultipartFile("executionArchive","x.zip","application/zip",new byte[]{1}) {
            public long getSize(){return ExecutionArchiveReader.MAX_UPLOAD_BYTES+1;}
        };
        assertThrows(IllegalArgumentException.class,()->reader.readToDisk(oversized,root));
        byte[] data=ExecutionArchiveReaderTest.zip("a.jar","binary-content");
        assertEquals(14,reader.readToDisk(ExecutionArchiveReaderTest.upload(data),root).get(0).getSize());
        assertThrows(IllegalArgumentException.class,()->reader.readToDisk(ExecutionArchiveReaderTest.upload(new byte[]{1,2}),root));
        byte[] marker="binary-content".getBytes("UTF-8");
        for(int i=0;i<=data.length-marker.length;i++) if(java.util.Arrays.equals(java.util.Arrays.copyOfRange(data,i,i+marker.length),marker)){data[i]='X';break;}
        assertThrows(IllegalArgumentException.class,()->reader.readToDisk(ExecutionArchiveReaderTest.upload(data),root));
    }

    @Test void discardDoesNotInterruptAnActiveDownloadOrBlockMetadataOperations() throws Exception {
        PreparedReleaseStore store=new PreparedReleaseStore();
        ExecutorService worker=Executors.newSingleThreadExecutor();
        CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1);
        ReleasePackService.ReleaseFile file=file("leased");
        try {
            String token=store.put(file).get("token").toString();
            MockHttpServletResponse response=new MockHttpServletResponse() {
                public ServletOutputStream getOutputStream() {
                    return new ServletOutputStream() {
                        public boolean isReady(){return true;}
                        public void setWriteListener(WriteListener listener) { }
                        public void write(int value) throws java.io.IOException {
                            started.countDown();
                            try { if(!release.await(5,TimeUnit.SECONDS))throw new java.io.IOException("Test download timed out"); }
                            catch(InterruptedException ex){Thread.currentThread().interrupt();throw new java.io.IOException(ex);}
                        }
                    };
                }
            };
            Future<?> download=worker.submit(()->{try{store.download(token,response);}catch(java.io.IOException ex){throw new RuntimeException(ex);}});
            assertTrue(started.await(5,TimeUnit.SECONDS));
            assertEquals(token,store.describe(token).get("token"));
            store.remove(token);
            assertTrue(Files.exists(file.getPath()));
            assertThrows(ResponseStatusException.class,()->store.describe(token));
            release.countDown(); download.get(5,TimeUnit.SECONDS);
            assertFalse(Files.exists(file.getPath()));
        } finally { release.countDown();worker.shutdownNow();store.close(); }
    }

    @Test void cleanupFailureAfterALeaseDoesNotFailTheFinishedAction() throws Exception {
        PreparedReleaseStore store=new PreparedReleaseStore(mapper);
        ReleasePackService.ReleaseFile file=file("locked");
        try {
            String token=store.put(file).get("token").toString();
            // On Windows the open handle makes the deferred deletion fail; elsewhere deletion simply succeeds.
            try(java.nio.channels.FileChannel open=java.nio.channels.FileChannel.open(file.getPath(),StandardOpenOption.READ)) {
                assertEquals("done",store.use(token,leased->{store.remove(token);return "done";}));
            }
            assertThrows(ResponseStatusException.class,()->store.describe(token));
        } finally { store.close(); }
    }

    private ReleasePackService.ReleaseFile file(String name) throws Exception {
        Path dir=Files.createDirectory(root.resolve(name));Path path=Files.write(dir.resolve("release.zip"),new byte[]{1,2});
        return new ReleasePackService.ReleaseFile(path,"version.zip",new FlowValidationResult());
    }
}
