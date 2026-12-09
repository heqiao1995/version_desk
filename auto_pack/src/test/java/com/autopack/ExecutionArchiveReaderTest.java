package com.autopack;

import com.autopack.service.ExecutionArchiveReader;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.CRC32;
import static org.junit.jupiter.api.Assertions.*;

class ExecutionArchiveReaderTest {
    private final ExecutionArchiveReader reader = new ExecutionArchiveReader();
    @TempDir Path workspace;

    static byte[] zip(String... namesAndContents) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(bytes)) {
            for (int i = 0; i < namesAndContents.length; i += 2) {
                byte[] content = namesAndContents[i + 1].getBytes(StandardCharsets.UTF_8);
                ZipArchiveEntry entry = new ZipArchiveEntry(namesAndContents[i]);
                entry.setMethod(0);
                entry.setSize(content.length);
                CRC32 crc = new CRC32();
                crc.update(content);
                entry.setCrc(crc.getValue());
                zip.putArchiveEntry(entry);
                zip.write(content);
                zip.closeArchiveEntry();
            }
        }
        return bytes.toByteArray();
    }

    /** Like Chinese Windows archivers: GBK names, no UTF-8 flag (bit 11) and no Unicode extra fields. */
    static byte[] gbkZip(String... namesAndContents) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(bytes)) {
            zip.setEncoding("GBK");
            zip.setUseLanguageEncodingFlag(false);
            zip.setCreateUnicodeExtraFields(ZipArchiveOutputStream.UnicodeExtraFieldPolicy.NEVER);
            for (int i = 0; i < namesAndContents.length; i += 2) {
                zip.putArchiveEntry(new ZipArchiveEntry(namesAndContents[i]));
                zip.write(namesAndContents[i + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeArchiveEntry();
            }
        }
        return bytes.toByteArray();
    }

    static MockMultipartFile upload(byte[] bytes) {
        return new MockMultipartFile("executionArchive", "执行码.zip", "application/zip", bytes);
    }

    private List<ExecutionArchiveReader.DiskFile> read(MockMultipartFile upload) throws Exception {
        return reader.readToDisk(upload, workspace);
    }

    @Test
    void readsMixedFilesInsideWrapperFoldersWithoutExtractingThem() throws Exception {
        List<ExecutionArchiveReader.DiskFile> files = read(upload(zip(
                "交付/sql/建表.sql", "CREATE TABLE demo(id int);", "交付/lib/app.jar", "jar bytes")));
        assertEquals(2, files.size());
        assertEquals("交付/sql/建表.sql", files.get(0).getPath());
        assertEquals("建表.sql", files.get(0).getName());
        assertArrayEquals("jar bytes".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(files.get(1).getFile()));
        assertEquals(9, files.get(1).getSize());
        assertTrue(files.get(1).getFile().getFileName().toString().startsWith("source-"));
        assertFalse(Files.exists(workspace.resolve("upload.zip")));
    }

    @Test
    void decodesGbkNamesWithoutTheUtf8Flag() throws Exception {
        byte[] bytes = gbkZip("交付/建表.sql", "CREATE TABLE demo(id int);", "说明/回退.sh", "echo ok");
        assertFalse(new String(bytes, StandardCharsets.ISO_8859_1).contains(new String("建表".getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1)));
        assertTrue(new String(bytes, StandardCharsets.ISO_8859_1).contains(new String("建表".getBytes(Charset.forName("GBK")), StandardCharsets.ISO_8859_1)));
        List<ExecutionArchiveReader.DiskFile> files = read(upload(bytes));
        assertEquals("交付/建表.sql", files.get(0).getPath());
        assertEquals("建表.sql", files.get(0).getName());
        assertEquals("回退.sh", files.get(1).getName());
        // UTF-8 flagged names are unaffected.
        assertEquals("建表.sql", read(upload(zip("交付/建表.sql", "SELECT 1"))).get(0).getName());
    }

    @Test
    void rejectsTraversalAbsolutePathsAndDuplicateDestinations() throws Exception {
        for (String path : Arrays.asList("../x.sql", "a/../x.sql", "/x.sql", "C:/x.sql", "a/./x.sql")) {
            byte[] bytes = zip(path, "SELECT 1");
            assertThrows(IllegalArgumentException.class, () -> read(upload(bytes)), path);
        }
        for (byte[] bytes : Arrays.asList(zip("a.sql", "a", "a.sql", "b"),
                zip("a/one.sql", "a", "b/ONE.sql", "b"))) {
            assertThrows(IllegalArgumentException.class, () -> read(upload(bytes)));
        }
    }

    @Test
    void rejectsRenamedOrCorruptedZipAndEmptySelection() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> read(null));
        assertThrows(IllegalArgumentException.class, () -> read(upload(new byte[0])));
        IllegalArgumentException notZip = assertThrows(IllegalArgumentException.class, () -> read(upload("not zip".getBytes(StandardCharsets.UTF_8))));
        assertTrue(notZip.getMessage().contains("无法读取执行码 ZIP"));
        assertThrows(IllegalArgumentException.class, () -> read(upload(zip())));
        assertThrows(IllegalArgumentException.class, () -> read(new MockMultipartFile(
                "executionArchive", "app.jar", "application/octet-stream", zip("a.sql", "SELECT 1"))));
        byte[] corrupt = zip("a.sql", "UNIQUE-SQL-CONTENT");
        byte[] needle = "UNIQUE-SQL-CONTENT".getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i <= corrupt.length - needle.length; i++) {
            if (Arrays.equals(Arrays.copyOfRange(corrupt, i, i + needle.length), needle)) {
                corrupt[i] = 'X';
                break;
            }
        }
        assertTrue(assertThrows(IllegalArgumentException.class, () -> read(upload(corrupt))).getMessage().contains("校验失败"));
    }

    @Test
    void rejectsLinksAndExcessiveEntryCounts() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(bytes)) {
            ZipArchiveEntry entry = new ZipArchiveEntry("link.sql");
            entry.setUnixMode(0120777);
            zip.putArchiveEntry(entry);
            zip.write("/etc/passwd".getBytes(StandardCharsets.UTF_8));
            zip.closeArchiveEntry();
        }
        assertThrows(IllegalArgumentException.class, () -> read(upload(bytes.toByteArray())));
        ByteArrayOutputStream many = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(many)) {
            for (int i = 0; i <= ExecutionArchiveReader.MAX_ENTRIES; i++) {
                zip.putArchiveEntry(new ZipArchiveEntry("folder" + i + "/"));
                zip.closeArchiveEntry();
            }
        }
        assertThrows(IllegalArgumentException.class, () -> read(upload(many.toByteArray())));
    }

    @Test
    void supplementBudgetCountsMergedFilesAndCreditsOverwrites() throws Exception {
        List<ExecutionArchiveReader.DiskFile> main = read(upload(zip("a.sql", "SELECT 1", "b.sh", "echo")));
        // A merged set already at the file limit: a new name is rejected while extracting, an overwrite is not.
        List<ExecutionArchiveReader.DiskFile> full = new ArrayList<>(main);
        for (int i = full.size(); i < ExecutionArchiveReader.MAX_ENTRIES; i++)
            full.add(new ExecutionArchiveReader.DiskFile("f" + i + ".jar", "f" + i + ".jar", main.get(0).getFile(), 1));
        ExecutionArchiveReader.ReadBudget budget = new ExecutionArchiveReader.ReadBudget();
        budget.seedMerged(full);
        assertEquals(1, reader.readToDisk(upload(zip("x/A.SQL", "SELECT 2")), workspace, budget).size());
        budget.seedMerged(full);
        IllegalArgumentException tooMany = assertThrows(IllegalArgumentException.class,
                () -> reader.readToDisk(upload(zip("new.sql", "SELECT 2")), workspace, budget));
        assertTrue(tooMany.getMessage().contains("合并后的执行码最多包含 2000 个文件"));
        // Size: the main ZIP's bytes count towards the 1 GB limit before any supplement byte is written.
        List<ExecutionArchiveReader.DiskFile> large = Collections.singletonList(new ExecutionArchiveReader.DiskFile(
                "big.jar", "big.jar", main.get(0).getFile(), ExecutionArchiveReader.MAX_EXPANDED_BYTES - 3));
        ExecutionArchiveReader.ReadBudget sized = new ExecutionArchiveReader.ReadBudget();
        sized.seedMerged(large);
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> reader.readToDisk(upload(zip("c.jar", "1234")), workspace, sized)).getMessage().contains("合并后的执行码不能超过 1 GB"));
        sized.seedMerged(large);
        assertEquals(1, reader.readToDisk(upload(zip("BIG.jar", "1234")), workspace, sized).size());
        sized.seedMerged(large);
        assertThrows(IllegalArgumentException.class, () -> reader.stageLoose(new MockMultipartFile("supplements", "d.jar", "application/java-archive", "1234".getBytes(StandardCharsets.UTF_8)), workspace, sized));
    }
}
