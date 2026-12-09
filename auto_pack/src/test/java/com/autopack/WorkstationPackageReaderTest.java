package com.autopack;

import com.autopack.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkstationPackageReaderTest {
    @TempDir Path temp;
    private final String version="T-BPS_V02.0D_B30";
    private final ObjectMapper mapper=new ObjectMapper();
    private final WorkstationPackageReader reader=new WorkstationPackageReader(mapper,new InterfaceSqlParser());
    private byte[] info() throws Exception {
        Map<String,Object> info=new LinkedHashMap<>();info.put("version",Collections.singletonMap("version",version));
        info.put("batchNo","2612");info.put("environment","T3");info.put("sqlFiles",Collections.singletonList("a.sql"));return mapper.writeValueAsBytes(info);
    }
    private Path archive(String manifestPrefix,String sqlPrefix,boolean duplicateManifest) throws Exception {
        Map<String,byte[]> entries=new LinkedHashMap<>();entries.put(manifestPrefix+"exe/release-info.json",info());
        entries.put(sqlPrefix+"exe/script/version_sql_2612.zip",ExecutionArchiveReaderTest.zip("sqls/a.sql","UPDATE wttfileregexp SET reserved2='new' WHERE apsysid='01OLD';"));
        if(duplicateManifest)entries.put(version+"/exe/release-info.json",info());
        Path file=Files.createTempFile(temp,"release-",".zip");
        try(org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream zip=new org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream(file.toFile())) {
            for(Map.Entry<String,byte[]> entry:entries.entrySet()){zip.putArchiveEntry(new org.apache.commons.compress.archivers.zip.ZipArchiveEntry(entry.getKey()));zip.write(entry.getValue());zip.closeArchiveEntry();}
        }return file;
    }
    @Test void readsNewRootAndHistoricalVersionDirectoryWithTheSameSqlChanges() throws Exception {
        for(String prefix:Arrays.asList("",version+"/")) {
            WorkstationModel.Version result=reader.read(archive(prefix,prefix,false),version+".zip",temp);
            assertEquals(version,result.getVersion());assertEquals("DFILE",result.getModule());assertEquals("2612",result.getBatchNo());
            assertEquals(1,result.getSqlFiles());assertEquals(1,result.getOperations().size());assertTrue(result.getIssues().isEmpty());
        }
    }
    @Test void ambiguousManifestsAndUnrecognizedWrapperAreRejected() throws Exception {
        assertThrows(IllegalArgumentException.class,()->reader.read(archive("","",true),version+".zip",temp));
        assertThrows(IllegalArgumentException.class,()->reader.read(archive("unrelated/","unrelated/",false),version+".zip",temp));
    }
    @Test void sqlMustUseTheSameLayoutAsItsManifest() throws Exception {
        assertThrows(IllegalArgumentException.class,()->reader.read(archive("",version+"/",false),version+".zip",temp));
        assertThrows(IllegalArgumentException.class,()->reader.read(archive(version+"/","",false),version+".zip",temp));
    }
    @Test void jsonFreePackageUsesPrivateMetadataAndRejectsMissingOrAmbiguousMetadata() throws Exception {
        Path file=Files.createTempFile(temp,"delivery-",".zip");
        try(org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream zip=new org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream(file.toFile())) {
            zip.putArchiveEntry(new org.apache.commons.compress.archivers.zip.ZipArchiveEntry("exe/script/version_sql_2612.zip"));
            zip.write(ExecutionArchiveReaderTest.zip("sqls/a.sql","UPDATE wttfileregexp SET reserved2='new' WHERE apsysid='01OLD';"));zip.closeArchiveEntry();
        }
        Path metadata=temp.resolve("metadata.json");Files.write(metadata,info());
        WorkstationModel.Version result=reader.read(file,version+".zip",temp,metadata);assertEquals(1,result.getOperations().size());assertEquals("2612",result.getBatchNo());
        assertThrows(IllegalArgumentException.class,()->reader.read(file,version+".zip",temp));
        assertThrows(IllegalArgumentException.class,()->reader.read(archive("","",false),version+".zip",temp,metadata));
        Files.write(metadata,"null".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class,()->reader.read(file,version+".zip",temp,metadata));
    }
}
