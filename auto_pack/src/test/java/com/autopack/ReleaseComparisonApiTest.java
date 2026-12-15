package com.autopack;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest @AutoConfigureMockMvc
class ReleaseComparisonApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    private static final String API = "/api/workstation/comparisons", VERSIONS = "/api/workstation/versions";

    private JsonNode ok(RequestBuilder request) throws Exception {
        return mapper.readTree(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }
    private JsonNode register(JsonNode prepared) throws Exception {
        return ok(post(VERSIONS).contentType("application/json").content(mapper.writeValueAsBytes(
                Collections.singletonMap("token",prepared.path("token").asText()))));
    }
    private JsonNode release(String suffix,String batch,String filename) throws Exception {
        return register(ok(multipart("/api/release/prepare").file(ExecutionArchiveReaderTest.upload(
                ExecutionArchiveReaderTest.zip(filename,"SELECT 1;")))
                .param("version","T-BPS_V02.0D_"+suffix).param("batchNo",batch)));
    }
    private String id(JsonNode v) {return v.get("id").asText();}
    private JsonNode option(JsonNode list,String id) {
        for(JsonNode node:list) if(id(node).equals(id)) return node;
        return null;
    }
    private byte[] download(String url) throws Exception {
        return mvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
    }
    private Map<String,byte[]> entries(byte[] zip) throws Exception {
        Map<String,byte[]> files = new LinkedHashMap<>();
        try(ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))){
            ZipEntry e;
            while((e=in.getNextEntry())!=null) {
                ByteArrayOutputStream content = new ByteArrayOutputStream();
                byte[] buf=new byte[8192]; int n;
                while((n=in.read(buf))!=-1)content.write(buf,0,n);
                files.put(e.getName(),content.toByteArray());
            }
        }
        return files;
    }
    private byte[] pack(Map<String,byte[]> files) throws Exception {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(ZipOutputStream zip=new ZipOutputStream(bytes)) {
            for(Map.Entry<String,byte[]> item:files.entrySet()) {
                zip.putNextEntry(new ZipEntry(item.getKey())); zip.write(item.getValue()); zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    @Test void mixedFileChoiceProducesIndependentDownloadAndPreservesRegisteredSp() throws Exception {
        JsonNode b=release("B91020","比对接口主流程","only.sql");
        Map<String,Object> merge = new LinkedHashMap<>();
        merge.put("version","T-BPS_V02.0D_SP91020"); merge.put("versionIds",Collections.singletonList(id(b)));
        JsonNode sp = register(ok(post("/api/release/merge").contentType("application/json").content(mapper.writeValueAsBytes(merge))));
        JsonNode options=ok(get(API+"/options"));
        assertNotNull(option(options.get("merged"),id(sp)));
        assertNotNull(option(options.get("baselines"),id(sp)));
        assertIndependentBuild(sp);
    }

    @Test void registeredFeaturePackageCanBeComparedAndRebuiltAfterPublication() throws Exception {
        JsonNode base=release("B91021","比对已登记B包","feature.sql");
        JsonNode published=ok(post(VERSIONS+"/"+id(base)+"/publish").contentType("application/json")
                .content(mapper.writeValueAsBytes(Collections.singletonMap("revision",base.get("revision").asLong()))));
        try {
            assertTrue(published.get("published").asBoolean());
            JsonNode options=ok(get(API+"/options"));
            assertNotNull(option(options.get("baselines"),id(base)));
            assertNull(option(options.get("merged"),id(base)));
            assertIndependentBuild(base);
        } finally {
            ok(post(VERSIONS+"/"+id(base)+"/revoke").contentType("application/json")
                    .content(mapper.writeValueAsBytes(Collections.singletonMap("revision",published.get("revision").asLong()))));
        }
    }

    private void assertIndependentBuild(JsonNode baseline) throws Exception {
        String sourceUrl=baseline.get("downloadUrl").asText();
        byte[] original=download(sourceUrl);
        Map<String,byte[]> files=entries(original);
        files.put("reldoc/keep.txt","manual".getBytes(StandardCharsets.UTF_8));
        files.put("reldoc/omit.txt","manual".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile file=new MockMultipartFile("file","手工核对.zip","application/zip",pack(files));
        JsonNode result=ok(multipart(API+"/manual").file(file).param("versionId",id(baseline)));
        assertEquals(baseline.get("version"),result.get("leftLabel"));
        assertEquals(2,result.get("added").asInt()); assertEquals(0,result.get("changed").asInt());
        String session=API+"/"+result.get("token").asText();
        try {
            mvc.perform(post(session+"/build").contentType("application/json").content("{\"choices\":{}}")).andExpect(status().isBadRequest());
            Map<String,String> choices=new LinkedHashMap<>();
            for(JsonNode row:result.get("rows")) {
                String path=row.get("path").asText();
                choices.put(path,path.endsWith("keep.txt")?"right":"left");
            }
            byte[] body=mapper.writeValueAsBytes(Collections.singletonMap("choices",choices));
            JsonNode built=ok(post(session+"/build").contentType("application/json").content(body));
            assertEquals(baseline.get("version").asText()+".zip",built.get("fileName").asText());
            String firstUrl=built.get("downloadUrl").asText();
            Map<String,byte[]> selected=entries(download(firstUrl));
            assertArrayEquals(files.get("reldoc/keep.txt"),selected.get("reldoc/keep.txt"));
            assertFalse(selected.containsKey("reldoc/omit.txt"));
            assertArrayEquals(original,download(sourceUrl));
            String newUrl=ok(post(session+"/build").contentType("application/json").content(body)).get("downloadUrl").asText();
            mvc.perform(get(firstUrl)).andExpect(status().isNotFound());
            mvc.perform(delete(session)).andExpect(status().isNoContent());
            mvc.perform(get(newUrl)).andExpect(status().isGone());
        } finally {mvc.perform(delete(session)).andExpect(status().isNoContent());}
    }

    @Test void earlierEffectiveVersionIsScopedByModuleBatchAndNumericSeries() throws Exception {
        String batch="比对前版候选";
        JsonNode other=release("B91030",batch,"cross.sql"), base=release("B91031",batch,"base.sql");
        JsonNode old=release("B91031.2",batch,"two.sql"), gone=release("B91031.9",batch,"nine.sql");
        JsonNode latest=release("B91031.10",batch,"ten.sql"), wrong=release("B91031.1","其他比对批次","other.sql");
        JsonNode direct=release("SP91032",batch,"sp.sql"), patch=release("PTF91032",batch,"patch.sql");
        JsonNode live=option(ok(get(VERSIONS)),id(gone));
        ok(post(VERSIONS+"/"+id(gone)+"/void").contentType("application/json")
                .content(mapper.writeValueAsBytes(Collections.singletonMap("revision",live.get("revision").asLong()))));
        JsonNode opts=ok(get(API+"/options")), choice=option(opts.get("supplements"),id(latest));
        assertEquals(id(old),choice.get("predecessorId").asText());
        assertNull(option(opts.get("merged"),id(direct)));
        assertNotNull(option(opts.get("baselines"),id(base)));
        assertNotNull(option(opts.get("baselines"),id(latest)));
        MockMultipartFile file=new MockMultipartFile("file","manual.zip","application/zip",download(base.get("downloadUrl").asText()));
        for (JsonNode excluded:Arrays.asList(gone,direct,patch)) {
            assertNull(option(opts.get("baselines"),id(excluded)));
            mvc.perform(multipart(API+"/manual").file(file).param("versionId",id(excluded))).andExpect(status().isBadRequest());
        }
        List<String> allowed=new ArrayList<>();choice.get("candidateIds").forEach(n->allowed.add(n.asText()));
        assertEquals(Arrays.asList(id(old),id(base),id(other)),allowed);
        Map<String,String> pair=new HashMap<>();pair.put("versionId",id(latest));pair.put("previousId",id(other));
        JsonNode report=ok(post(API+"/supplement").contentType("application/json").content(mapper.writeValueAsBytes(pair)));
        assertEquals(other.get("version"),report.get("leftLabel"));assertFalse(report.has("token"));
        for (JsonNode invalid:Arrays.asList(wrong,gone,latest)) {
            pair.put("previousId",id(invalid));
            mvc.perform(post(API+"/supplement").contentType("application/json").content(mapper.writeValueAsBytes(pair)))
                    .andExpect(status().isBadRequest());
        }
    }
}
