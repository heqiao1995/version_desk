package com.autopack.service;

import lombok.Value;
import org.apache.commons.compress.archivers.zip.UnicodePathExtraField;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.CRC32;

/** Validates execution ZIPs; entries are staged under random owned filenames. */
@Component
public class ExecutionArchiveReader {
    public static final long MAX_UPLOAD_BYTES = 500L * 1024 * 1024;
    public static final long MAX_EXPANDED_BYTES = 1024L * 1024 * 1024;
    public static final long MAX_TEXT_BYTES = 50L * 1024 * 1024;
    public static final int MAX_ENTRIES = 2000;
    /** Front-end build, delivered as-is in the SQL archive under static/; never expanded. */
    public static final String FRONTEND_ARCHIVE = "dist.zip";
    public static final long MAX_FRONTEND_BYTES = 100L * 1024 * 1024;
    private static final Charset GBK = Charset.forName("GBK");

    @Value
    public static class DiskFile {
        String path;
        String name;
        Path file;
        long size;
    }

    /**
     * Running totals for one read. Supplements additionally track the merged result (main ZIP and earlier
     * supplements, with same-name overwrites credited) so the combined limits reject an upload while it is extracted.
     */
    public static class ReadBudget {
        long expanded, textBytes; int count;
        private Map<String,long[]> merged; private long mergedBytes, mergedText; private int mergedFiles;
        public void seedMerged(Collection<DiskFile> files) {
            merged=new HashMap<>();mergedBytes=0;mergedText=0;mergedFiles=0;
            for(DiskFile file:files) {
                boolean text=text(file.getName());
                merged.put(file.getName().toLowerCase(Locale.ROOT),new long[]{file.getSize(),text?1:0});
                mergedBytes+=file.getSize();if(text)mergedText+=file.getSize();mergedFiles++;
            }
        }
        /** A file of this name is about to be staged and will replace any merged file of the same name. */
        void file(String name) {
            if(merged==null)return;
            long[] previous=merged.remove(name.toLowerCase(Locale.ROOT));
            if(previous!=null){mergedBytes-=previous[0];if(previous[1]==1)mergedText-=previous[0];}
            else if(++mergedFiles>MAX_ENTRIES)throw new IllegalArgumentException("合并后的执行码最多包含 2000 个文件");
        }
        void check(long bytes,boolean text) {
            if(bytes<0 || bytes>MAX_EXPANDED_BYTES-expanded)throw new IllegalArgumentException("ZIP 解压后的内容不能超过 1 GB");
            if(text && bytes>MAX_TEXT_BYTES-textBytes)throw new IllegalArgumentException("SQL 和 Shell 内容合计不能超过 50 MB");
            if(merged!=null) {
                if(bytes>MAX_EXPANDED_BYTES-mergedBytes)throw new IllegalArgumentException("合并后的执行码不能超过 1 GB");
                if(text && bytes>MAX_TEXT_BYTES-mergedText)throw new IllegalArgumentException("SQL 和 Shell 内容合计不能超过 50 MB");
            }
        }
        void add(long bytes,boolean text) {
            check(bytes,text);expanded+=bytes;if(text)textBytes+=bytes;
            if(merged!=null){mergedBytes+=bytes;if(text)mergedText+=bytes;}
        }
        void entry() { if(++count>MAX_ENTRIES)throw new IllegalArgumentException("执行码 ZIP 最多包含 2000 个文件和目录"); }
    }

    public DiskFile stageLoose(MultipartFile upload,Path workspace,ReadBudget budget) throws IOException {
        String name=upload.getOriginalFilename();
        com.autopack.util.RequestChecks.fileName(name,"补充文件名");
        String lower=name.toLowerCase(Locale.ROOT);
        if(!lower.endsWith(".sql")&&!lower.endsWith(".sh")&&!lower.endsWith(".jar")&&!lower.equals("t-bps-dbse.zip")&&!lower.equals(FRONTEND_ARCHIVE))
            throw new IllegalArgumentException("补充内容仅支持 ZIP、SQL、Shell 和 JAR");
        if(upload.getSize()>MAX_UPLOAD_BYTES)throw new IllegalArgumentException("单个补充文件不能超过 500 MB");
        boolean text=text(name);budget.entry();budget.file(name);budget.check(upload.getSize(),text);
        Path file=workspace.resolve("source-"+UUID.randomUUID());long size=0;
        try(InputStream source=upload.getInputStream();OutputStream output=Files.newOutputStream(file)) {
            byte[] buffer=new byte[65536];int n;
            while((n=source.read(buffer))!=-1) {
                size+=n;if(size>MAX_UPLOAD_BYTES)throw new IllegalArgumentException("单个补充文件不能超过 500 MB");
                budget.add(n,text);output.write(buffer,0,n);
            }
        }
        return new DiskFile(name,name,file,size);
    }

    /** Production reader: bounded buffers, random staging names, CRC verification. */
    public List<DiskFile> readToDisk(MultipartFile upload, Path workspace) throws IOException {
        return readToDisk(upload,workspace,new ReadBudget());
    }
    /**
     * Only failures to open or read the uploaded ZIP become a 400 "无法读取执行码 ZIP"; failures writing the
     * staging files (disk full, permissions) are server errors and propagate unchanged.
     */
    public List<DiskFile> readToDisk(MultipartFile upload, Path workspace,ReadBudget budget) throws IOException {
        if (upload == null || upload.isEmpty()) throw new IllegalArgumentException("请上传执行码 ZIP 压缩包");
        if (upload.getSize() > MAX_UPLOAD_BYTES) throw new IllegalArgumentException("执行码 ZIP 不能超过 500 MB");
        if (upload.getOriginalFilename() == null || !upload.getOriginalFilename().toLowerCase(Locale.ROOT).endsWith(".zip"))
            throw new IllegalArgumentException("执行码文件必须为 ZIP 压缩包");
        Path input = workspace.resolve("upload.zip");
        upload.transferTo(input.toFile());
        List<DiskFile> result = new ArrayList<>();
        Set<String> paths = new HashSet<>(), names = new HashSet<>();
        try {
            ZipFile opened;
            try { opened = new ZipFile(input.toFile()); } catch (IOException ex) { throw unreadable(ex); }
            try (ZipFile archive = opened) {
                Enumeration<ZipArchiveEntry> entries = archive.getEntries();
                while (entries.hasMoreElements()) {
                    ZipArchiveEntry entry = entries.nextElement();
                    budget.entry();
                    String path = safePath(entryName(entry));
                    if (!paths.add(path)) throw new IllegalArgumentException("ZIP 内存在重复路径：" + path);
                    if (entry.isUnixSymlink()) throw new IllegalArgumentException("ZIP 中不能包含符号链接：" + path);
                    if (entry.isDirectory()) continue;
                    if (!archive.canReadEntryData(entry)) throw new IllegalArgumentException("不支持加密或特殊压缩方式：" + path);
                    String name = path.substring(path.lastIndexOf('/') + 1);
                    if (!names.add(name.toLowerCase(Locale.ROOT))) throw new IllegalArgumentException("ZIP 内文件名重复，无法确定归档目标：" + name);
                    boolean text = text(name);
                    budget.file(name);
                    // An unknown size (-1) skips the early check; the streaming total below still enforces every limit.
                    if (entry.getSize() >= 0) budget.check(entry.getSize(),text);
                    Path file = workspace.resolve("source-" + UUID.randomUUID());
                    CRC32 crc = new CRC32(); long size = 0;
                    InputStream opening;
                    try { opening = archive.getInputStream(entry); } catch (IOException ex) { throw unreadable(ex); }
                    try (InputStream source = opening; OutputStream output = Files.newOutputStream(file)) {
                        byte[] buffer = new byte[65536]; int n;
                        while (true) {
                            try { n = source.read(buffer); } catch (IOException ex) { throw unreadable(ex); }
                            if (n == -1) break;
                            size += n; budget.add(n,text);
                            output.write(buffer, 0, n); crc.update(buffer, 0, n);
                        }
                    }
                    if ((entry.getSize() >= 0 && size != entry.getSize()) || (entry.getCrc() >= 0 && crc.getValue() != entry.getCrc()))
                        throw new IllegalArgumentException("ZIP 内文件校验失败：" + path);
                    result.add(new DiskFile(path, name, file, size));
                }
            }
        } finally { Files.deleteIfExists(input); }
        if (result.isEmpty()) throw new IllegalArgumentException("执行码 ZIP 中没有文件");
        return result;
    }

    private static IllegalArgumentException unreadable(IOException cause) {
        return new IllegalArgumentException("无法读取执行码 ZIP，请确认文件完整且未加密", cause);
    }

    private static boolean text(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".sql") || lower.endsWith(".sh");
    }

    /**
     * Chinese Windows archivers usually store GBK names without the UTF-8 flag (general purpose bit 11).
     * Names that are flagged UTF-8, valid UTF-8, or resolved from a Unicode path extra field are kept as read.
     */
    static String entryName(ZipArchiveEntry entry) {
        String name = entry.getName();
        byte[] raw = entry.getRawName();
        if (raw == null || entry.getGeneralPurposeBit().usesUTF8ForNames()) return name;
        if (entry.getExtraField(UnicodePathExtraField.UPATH_ID) != null && !name.equals(new String(raw, StandardCharsets.UTF_8))) return name;
        if (decodes(raw, StandardCharsets.UTF_8) != null) return name;
        String gbk = decodes(raw, GBK);
        return gbk == null ? name : gbk;
    }

    private static String decodes(byte[] bytes, Charset charset) {
        try {
            return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException ex) { return null; }
    }

    private String safePath(String name) {
        if (name == null || name.isEmpty() || name.startsWith("/") || name.startsWith("\\")
                || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0
                || name.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("ZIP 内包含不安全路径");
        }
        for (String segment : name.split("/", -1)) {
            if (segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("ZIP 内不能包含相对跳转路径：" + name);
            }
        }
        return name;
    }
}
