package com.autopack;

import com.autopack.service.DeliveryPackageComparison;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.commons.compress.archivers.zip.UnixStat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

import static org.junit.jupiter.api.Assertions.*;

class DeliveryPackageComparisonTest {
    @TempDir Path dir;
    final DeliveryPackageComparison comparison=new DeliveryPackageComparison();
    private static final String OLD="exe/20261205220000_T-BPS_OFILE_tsf.zip", NEW="exe/20261206120000_T-BPS_OFILE_tsf.zip";

    private static byte[] zip(Object... pairs) throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(ZipOutputStream out=new ZipOutputStream(bytes)) {
            for(int i=0;i<pairs.length;i+=2) {
                out.putNextEntry(new ZipEntry((String)pairs[i]));
                Object value=pairs[i+1];
                out.write(value instanceof byte[]?(byte[])value:value.toString().getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
    private Path save(String name,byte[] content) throws IOException { return Files.write(dir.resolve(name),content); }

    @SuppressWarnings("unchecked")
    private static Map<String,Map<String,Object>> differences(Map<String,Object> report) {
        Map<String,Map<String,Object>> rows=new LinkedHashMap<>();
        for(Map<String,Object> row:(List<Map<String,Object>>)report.get("rows"))
            assertNull(rows.put((String)row.get("path"),row));
        return rows;
    }
    private static Map<String,String> choose(Map<String,Map<String,Object>> rows,String side) {
        Map<String,String> choices=new HashMap<>();
        for(String path:rows.keySet())choices.put(path,side);
        return choices;
    }
    private void assertSameDelivery(Path reference,Path actual) throws IOException {
        Map<String,Object> report=comparison.compare(reference,actual);
        assertTrue(differences(report).isEmpty(),report.toString());
    }

    @Test void comparesAndRebuildsMixedFilesWithDistinctComponentsAndSelectedContainerName() throws Exception {
        String sql="exe/script/version_sql_2701.zip", wrapper="T-BPS_V02.0H_SP30/";
        Path left=save("left.zip",zip(wrapper+OLD,zip("cd/shared.jar","CD1","ol/shared.jar","OL1"),
                wrapper+sql,zip("install.sh","#!/bin/sh\n: left\n","dml/add.sql","SELECT 1;\n","retired.sh",": old"),
                wrapper+"reldoc/",""));
        Path right=save("right.zip",zip(NEW,zip("cd/shared.jar","CD2","ol/shared.jar","OL1"),
                sql,zip("install.sh","#!/bin/sh\n: right\n","dml/add.sql","SELECT 2;\n","fresh.sh",": new"),
                "reldoc/",""));
        Map<String,Object> report=comparison.compare(left,right);
        Map<String,Map<String,Object>> rows=differences(report);
        assertEquals(4,report.get("changed"));assertEquals(1,report.get("added"));assertEquals(1,report.get("removed"));
        assertEquals(OLD,rows.get(NEW).get("leftPath"));
        assertTrue(rows.containsKey(NEW+"!/cd/shared.jar"));assertFalse(rows.containsKey(NEW+"!/ol/shared.jar"));
        assertEquals(Collections.singletonList("SELECT 2;"),rows.get(sql+"!/dml/add.sql").get("added"));
        assertEquals("removed",rows.get(sql+"!/retired.sh").get("status"));
        assertEquals(Collections.singletonList(": old"),rows.get(sql+"!/retired.sh").get("removed"));
        assertEquals(Collections.singletonList(": new"),rows.get(sql+"!/fresh.sh").get("added"));
        Map<String,String> choices=choose(rows,"right");
        choices.put(NEW,"left"); // keep the left-hand TSF name, while taking the right-hand CD JAR
        choices.put(sql+"!/install.sh","left");
        choices.put(sql+"!/fresh.sh","left"); // absent on chosen side
        choices.put(sql+"!/retired.sh","right");
        Path output=dir.resolve("mixed.zip");
        comparison.build(left,right,choices,output);
        Path expected=save("expected.zip",zip(OLD,zip("cd/shared.jar","CD2","ol/shared.jar","OL1"),
                sql,zip("install.sh","#!/bin/sh\n: left\n","dml/add.sql","SELECT 2;\n"),"reldoc/",""));
        assertSameDelivery(expected,output);
        try(ZipFile zip=new ZipFile(output.toFile())) {
            assertNotNull(zip.getEntry(OLD));assertNull(zip.getEntry(wrapper+OLD));
        }
        comparison.build(left,right,choose(rows,"left"),output);assertSameDelivery(left,output);
        comparison.build(left,right,choose(rows,"right"),output);assertSameDelivery(right,output);
    }

    @Test void checksEveryChoiceAndPreservesExistingResultWhenChoicesConflict() throws Exception {
        Path left=save("left.zip",zip("exe/data","original"));
        Path right=save("right.zip",zip("exe/data/sample.sql","SELECT 1"));
        Path output=save("result.zip","previous result".getBytes(StandardCharsets.UTF_8));
        Map<String,Map<String,Object>> rows=differences(comparison.compare(left,right));
        Map<String,String> choices=choose(rows,"left");
        choices.remove("exe/data");assertThrows(IllegalArgumentException.class,()->comparison.build(left,right,choices,output));
        choices.put("exe/data","unknown");assertThrows(IllegalArgumentException.class,()->comparison.build(left,right,choices,output));
        choices.put("exe/data","left");choices.put("extra","right");
        assertThrows(IllegalArgumentException.class,()->comparison.build(left,right,choices,output));
        choices.remove("extra");choices.put("exe/data/sample.sql","right");
        assertThrows(IllegalArgumentException.class,()->comparison.build(left,right,choices,output));
        assertArrayEquals("previous result".getBytes(StandardCharsets.UTF_8),Files.readAllBytes(output));
    }

    @Test void supportsManualArchivesWithoutManifestGbkNamesAndSingleSidedContainers() throws Exception {
        Path left=save("left.zip",zip("exe/",""));
        Path right=save("right.zip",zip("exe/sql.zip",ExecutionArchiveReaderTest.gbkZip("中文/检查.sql","SELECT 1;"),
                "exe/批处理/T-BPS-DBSE.zip",zip("main.sh",": ok"),"exe/empty.zip",zip()));
        Map<String,Map<String,Object>> rows=differences(comparison.compare(left,right));
        assertTrue(rows.containsKey("exe/sql.zip!/中文/检查.sql"));
        assertTrue(rows.containsKey("exe/批处理/T-BPS-DBSE.zip!/main.sh"));assertTrue(rows.containsKey("exe/empty.zip"));
        Path out=dir.resolve("rebuilt.zip");
        comparison.build(left,right,choose(rows,"left"),out);assertSameDelivery(left,out);
        comparison.build(left,right,choose(rows,"right"),out);assertSameDelivery(right,out);
        try(ZipFile z=new ZipFile(out.toFile())) {
            assertNotNull(z.getEntry("exe/"));assertNotNull(z.getEntry("reldoc/"));
        }
    }

    @Test void choosesScriptsIndependentlyInsideTheTsfBatchZip() throws Exception {
        String batch="tbpsd-batch/T-BPS-DBSE.zip", prefix=OLD+"!/"+batch+"!/";
        Path left=save("left.zip",zip(OLD,zip(batch,zip("jobs/first.sh",": old","jobs/second.sh",": old"))));
        Path right=save("right.zip",zip(OLD,zip(batch,zip("jobs/first.sh",": new","jobs/second.sh",": new"))));
        Map<String,Map<String,Object>> rows=differences(comparison.compare(left,right));
        assertEquals(new HashSet<>(Arrays.asList(prefix+"jobs/first.sh",prefix+"jobs/second.sh")),rows.keySet());
        Map<String,String> choices=choose(rows,"left");
        choices.put(prefix+"jobs/second.sh","right");
        Path result=dir.resolve("mixed.zip");
        comparison.build(left,right,choices,result);
        assertSameDelivery(save("expected.zip",zip(OLD,zip(batch,zip("jobs/first.sh",": old","jobs/second.sh",": new")))),result);
    }

    @Test void reportsUnixExecutableBitAndRetainsSelectedPermissionsAndTimestamp() throws Exception {
        long modified=1700000000000L;
        Path left=script("left.zip",0644,modified), right=script("right.zip",0755,modified+12000);
        Map<String,Map<String,Object>> rows=differences(comparison.compare(left,right));
        assertEquals(1,rows.size());assertEquals("755",rows.get("exe/run.sh").get("rightMode"));
        Path output=dir.resolve("out.zip");
        comparison.build(left,right,choose(rows,"right"),output);
        try(org.apache.commons.compress.archivers.zip.ZipFile archive=new org.apache.commons.compress.archivers.zip.ZipFile(output.toFile())) {
            ZipArchiveEntry entry=archive.getEntry("exe/run.sh");
            assertEquals(0755,entry.getUnixMode()&0777);
            assertEquals(modified+12000,entry.getTime());
        }
        Path windows=save("windows.zip",zip("exe/run.sh",": noop"));
        assertSameDelivery(windows,right);
    }
    private Path script(String name,int permissions,long modified) throws IOException {
        Path path=dir.resolve(name);
        try(ZipArchiveOutputStream zip=new ZipArchiveOutputStream(path.toFile())) {
            ZipArchiveEntry sh=new ZipArchiveEntry("exe/run.sh");
            sh.setUnixMode(UnixStat.FILE_FLAG|permissions);sh.setTime(modified);zip.putArchiveEntry(sh);
            zip.write(": noop".getBytes(StandardCharsets.UTF_8));zip.closeArchiveEntry();
        }
        return path;
    }

    @Test void rejectsUnusableOrAmbiguousPackagesAndTruncatesChangedText() throws Exception {
        Path left=save("left.zip",zip("exe/a.sh",": base"));
        for(byte[] invalid : Arrays.asList(zip("wrong.txt","no exe"),zip("exe/bad.zip","not a zip"),zip("exe/../bad","x"),
                zip("exe/a","x","exe/a/b.sql","x"),zip(OLD,zip("main.jar","1"),NEW,zip("main.jar","2"))))
            assertThrows(IllegalArgumentException.class,()->comparison.compare(left,save("invalid.zip",invalid)));
        StringBuilder text=new StringBuilder();
        for(int i=0;i<500;i++)text.append(": different ").append(i).append('\n');
        Map<String,Object> row=differences(comparison.compare(left,save("right.zip",zip("exe/a.sh",text.toString())))).get("exe/a.sh");
        assertEquals(true,row.get("truncated"));assertEquals(30,((List<?>)row.get("added")).size());
        Path onlyComment=save("comment.zip",zip("exe/a.sh",": base\n# operator note"));
        assertEquals(1,comparison.compare(left,onlyComment).get("changed"));
    }
}
