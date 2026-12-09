package com.autopack;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

final class ZipTestUtils {
    private static class Delivery extends LinkedHashMap<String,byte[]> {
        final JsonNode packaging;
        Delivery(Map<String,byte[]> files,JsonNode packaging) {super(files);this.packaging=packaging;}
    }
    static Map<String,byte[]> prepare(MockMvc mvc,ObjectMapper mapper,RequestBuilder request) throws Exception {
        JsonNode prepared=mapper.readTree(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        try {return prepared(mvc,prepared);} finally {mvc.perform(delete("/api/release/prepared/"+prepared.get("token").asText())).andExpect(status().isNoContent());}
    }
    static Map<String,byte[]> prepared(MockMvc mvc,JsonNode prepared) throws Exception {
        byte[] bytes=mvc.perform(get(prepared.get("downloadUrl").asText())).andExpect(status().isOk())
                .andExpect(content().contentType("application/zip")).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(header().string("Content-Disposition","attachment; filename=\""+prepared.get("fileName").asText()+"\""))
                .andReturn().getResponse().getContentAsByteArray();
        return new Delivery(entries(bytes),prepared.get("packaging"));
    }
    static JsonNode metadata(Map<String,byte[]> zip) {return ((Delivery)zip).packaging;}
    static Set<String> roots(Map<String,byte[]> entries) {
        return entries.keySet().stream().map(name->name.split("/")[0]).collect(Collectors.toSet());
    }
    static byte[] tsfArchive(Map<String,byte[]> release,String version) {
        return release.entrySet().stream().filter(entry->entry.getKey().startsWith("exe/tsf/")&&entry.getKey().endsWith("_tsf.zip"))
                .findFirst().orElseThrow(()->new AssertionError("Missing timestamp-named TSF ZIP")).getValue();
    }
    static Map<String, byte[]> entries(byte[] zip) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipArchiveInputStream in = new ZipArchiveInputStream(new ByteArrayInputStream(zip))) {
            ZipArchiveEntry entry;
            while ((entry = in.getNextZipEntry()) != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[1024];
                int count;
                while ((count = in.read(buffer)) != -1) { out.write(buffer, 0, count); }
                if (entries.put(entry.getName(), out.toByteArray()) != null) {
                    throw new AssertionError("Duplicate ZIP entry: " + entry.getName());
                }
            }
        }
        return entries;
    }
}
