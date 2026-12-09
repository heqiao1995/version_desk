package com.autopack.service;

import com.autopack.enums.ModuleType;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Data;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import java.io.*;
import java.util.*;

/** Metadata only; the application never connects to the release database. */
@Service
public class BackupSchemaCatalog {
    private final Map<String, Schema> schemas;
    public BackupSchemaCatalog(ObjectMapper mapper) throws IOException {
        try (InputStream input = new ClassPathResource("backup/schema-catalog.json").getInputStream()) {
            schemas = mapper.readValue(input, new TypeReference<Map<String, Schema>>() { });
        }
    }
    public Schema forModule(ModuleType module) { return schemas.get(module.getEnglishName()); }
    @Data public static class Schema {
        private String schema;
        private String sourceSha256;
        private Map<String, Table> tables;
    }
    @Data public static class Table {
        private List<Column> columns;
        private List<String> primaryKey;
        public boolean hasColumn(String name) { return columns.stream().anyMatch(c -> c.name.equals(name)); }
    }
    @Data public static class Column { private String name; private String type; }
}
