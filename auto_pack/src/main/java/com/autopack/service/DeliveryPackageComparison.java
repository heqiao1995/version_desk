package com.autopack.service;

import com.autopack.util.ReleaseFiles;
import com.autopack.util.ReleaseVersion;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.commons.compress.archivers.zip.UnixStat;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.springframework.stereotype.Service;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

/** Compares delivery files in their own component directories. Archive metadata is not a delivered file. */
@Service
public class DeliveryPackageComparison {
    private static final int MAX_ENTRIES = 20000, MAX_DEPTH = 4, MAX_PATH = 2048;
    private static final long MAX_LEAF_BYTES = ExecutionArchiveReader.MAX_EXPANDED_BYTES;
    private static final long MAX_CONTAINER_BYTES = 2 * MAX_LEAF_BYTES;
    private static final int TEXT_LIMIT = 128 * 1024, MAX_DETAIL_ROWS = 30, MAX_LINE = 400;
    private static final Pattern WRAPPER = Pattern.compile(ReleaseVersion.REGEX);
    private static final Pattern TSF = Pattern.compile("(?i)^\\d{14}(_T-BPS_(?:DFILE|OFILE|FILEGD|FILEGO)_tsf\\.zip)$");
    private static final Pattern GROUPS = Pattern.compile("^(脚本服务器分组_+.+)_\\d{6,8}_\\d{6}(\\.xlsx)$");
    private static final Pattern FILE_CONFIG = Pattern.compile("^(T-BPS\\+nm\\+(?:fj|fk))_\\d{4}-\\d{2}-\\d{2}_\\d{6}(\\.zip)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONFIG_REPORT = Pattern.compile("^(文件级配置参数信息_|T-BPS\\+(?:fj|fk)\\+文件级配置参数批量发布信息_|T-BPS\\+(?:fj|fk)\\+生产环境\\+)\\d{14}((?:_(?:fj|fk))?\\.xlsx)$", Pattern.CASE_INSENSITIVE);

    private enum Type { FILE, ZIP, DIRECTORY }

    private static final class Member {
        final String parent, local, path, key;
        final Type type;
        final Path content;
        long size;
        byte[] digest;
        boolean empty;
        int permissions=-1;
        long modified=-1;
        Member(String parent, String local, String prefix, Type type, Path content) {
            this.parent = parent;
            this.local = local;
            this.path = prefix + local;
            this.key = parent + normalized(local);
            this.type = type;
            this.content = content;
        }
        void attributes(ZipArchiveEntry entry) {
            modified=entry.getTime();
            if(entry.getPlatform()==ZipArchiveEntry.PLATFORM_UNIX && entry.getUnixMode()!=0)
                permissions=entry.getUnixMode() & 0777;
        }
    }

    private static String normalized(String path) {
        int slash = path.lastIndexOf('/') + 1;
        String name = path.substring(slash);
        name = TSF.matcher(name).replaceFirst("{生成时间}$1");
        name = GROUPS.matcher(name).replaceFirst("$1_{生成时间}$2");
        name = FILE_CONFIG.matcher(name).replaceFirst("$1_{生成时间}$2");
        name = CONFIG_REPORT.matcher(name).replaceFirst("$1{生成时间}$2");
        return path.substring(0, slash) + name;
    }

    private static final class Snapshot {
        final Path temp;
        final Map<String,Member> members = new TreeMap<>();
        int entries;
        long leaves, containers;
        Snapshot(Path temp) { this.temp = temp; }

        void put(Member member) {
            if (members.putIfAbsent(member.key, member) != null)
                throw invalid("同一目录中存在重复或无法唯一配对的文件：" + member.path);
            if (members.size()>MAX_ENTRIES) throw invalid("交付包展开后的目录和文件过多");
        }

        void checkSize(long size, boolean container) {
            if (size > (container ? MAX_CONTAINER_BYTES - containers : MAX_LEAF_BYTES - leaves))
                throw invalid("ZIP 展开内容超过比对容量（文件合计 1 GB，内层 ZIP 合计 2 GB）");
        }

        void read(Path file, String parent, String prefix, int depth) throws IOException {
            if (depth > MAX_DEPTH) throw invalid("ZIP 嵌套层数过多：" + prefix);
            limitCentralDirectory(file);
            try (ZipFile zip = new ZipFile(file.toFile())) {
                String wrapper = depth == 0 ? wrapper(zip) : "";
                Set<String> seen = new HashSet<>(), files = new HashSet<>(), directories = new HashSet<>(), hasChildren = new HashSet<>();
                Map<String,Member> explicitDirs = new HashMap<>();
                Enumeration<ZipArchiveEntry> all = zip.getEntries();
                while (all.hasMoreElements()) {
                    ZipArchiveEntry entry = all.nextElement();
                    if (++entries > MAX_ENTRIES) throw invalid("一个交付包最多比对 " + MAX_ENTRIES + " 个文件和目录");
                    String local = safeName(entry);
                    if (!wrapper.isEmpty()) {
                        if (local.equals(wrapper)) continue;
                        local = local.substring(wrapper.length() + 1);
                    }
                    if (prefix.length() + local.length() > MAX_PATH) throw invalid("ZIP 路径过长");
                    if (!seen.add(local)) throw invalid("ZIP 存在重复路径：" + prefix + local);
                    if (entry.isUnixSymlink() || !zip.canReadEntryData(entry))
                        throw invalid("不支持链接、加密或不可读的 ZIP 项：" + prefix + local);
                    int slash = -1;
                    while ((slash = local.indexOf('/', slash + 1)) >= 0) {
                        String dir = local.substring(0,slash);
                        if (files.contains(dir)) throw invalid("文件与目录重名：" + prefix + dir);
                        directories.add(dir);
                        hasChildren.add(dir);
                        if (directories.size()>MAX_ENTRIES) throw invalid("交付包目录过多");
                    }
                    if (entry.isDirectory()) {
                        if (files.contains(local)) throw invalid("文件与目录重名：" + prefix + local);
                        Member dir=new Member(parent,local,prefix,Type.DIRECTORY,null);
                        dir.attributes(entry);
                        explicitDirs.put(local,dir);
                        directories.add(local);
                        continue;
                    }
                    if (directories.contains(local)) throw invalid("文件与目录重名：" + prefix + local);
                    files.add(local);
                    String name = local.substring(local.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
                    boolean nested = name.endsWith(".zip");
                    checkSize(entry.getSize(), nested);
                    Member m = new Member(parent, local, prefix, nested ? Type.ZIP : Type.FILE,
                            Files.createTempFile(temp, "part-", ".bin"));
                    m.attributes(entry);
                    put(m);
                    MessageDigest sha = sha256();
                    CRC32 crc = new CRC32();
                    try (InputStream in = zip.getInputStream(entry); OutputStream out = Files.newOutputStream(m.content)) {
                        byte[] buffer = new byte[65536];
                        int n;
                        while ((n = in.read(buffer)) != -1) {
                            checkSize(n, nested);
                            if (nested) containers += n; else leaves += n;
                            out.write(buffer,0,n);
                            if (!nested) sha.update(buffer,0,n);
                            crc.update(buffer,0,n);
                            m.size += n;
                        }
                    }
                    if (m.size != entry.getSize() || crc.getValue() != entry.getCrc())
                        throw invalid("ZIP 项校验失败：" + m.path);
                    m.digest = sha.digest();
                    if (nested) {
                        int before = entries;
                        read(m.content, m.key + "!/", m.path + "!/", depth + 1);
                        m.empty = entries == before;
                    }
                }
                for (String dir : directories) {
                    Member m=explicitDirs.get(dir);
                    if(m==null) m=new Member(parent,dir,prefix,Type.DIRECTORY,null);
                    m.empty=!hasChildren.contains(dir);
                    put(m);
                }
                if (depth == 0 && !directories.contains("exe")) throw invalid("交付 ZIP 须包含 exe/ 目录");
                if (depth == 0 && files.contains("reldoc")) throw invalid("reldoc 应为目录");
            } catch (IOException ex) {
                throw new IllegalArgumentException("无法读取交付 ZIP " + (prefix.isEmpty() ? "根目录" : prefix) + "，请确认文件完整且未加密", ex);
            }
        }
    }

    // Inspect only central-directory headers before Commons Compress allocates objects for entries.
    private static void limitCentralDirectory(Path file) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(file.toFile(), "r")) {
            long length = in.length();
            byte[] tail = new byte[(int)Math.min(length,65557)];
            in.seek(length - tail.length);
            in.readFully(tail);
            int end = tail.length - 22;
            while (end >= 0 && (u32(tail,end) != 0x06054b50L || end+22+u16(tail,end+20) != tail.length)) end--;
            if (end < 0) throw invalid("ZIP 缺少完整的中央目录");
            long size = u32(tail,end+12), offset = u32(tail,end+16), count = u16(tail,end+10);
            if (count == 65535 || offset == 0xffffffffL || size == 0xffffffffL) {
                long locator = length - tail.length + end - 20;
                if (locator < 0) throw invalid("ZIP64 目录无效");
                byte[] block = new byte[56];
                in.seek(locator); in.readFully(block,0,20);
                long directory = u64(block,8);
                if (u32(block,0) != 0x07064b50L || directory < 0 || directory > locator - 56)
                    throw invalid("ZIP64 目录无效");
                in.seek(directory); in.readFully(block);
                if (u32(block,0) != 0x06064b50L) throw invalid("ZIP64 目录无效");
                count = u64(block,32); size = u64(block,40); offset = u64(block,48);
            }
            if (count < 0 || count > MAX_ENTRIES || size < 0 || size > 16*1024*1024 || offset < 0 || offset > length-size)
                throw invalid("ZIP 中央目录超过比对限制或无效");
            byte[] header = new byte[46];
            long stop = offset + size;
            for (long i=0; i<count; i++) {
                if (offset > stop-header.length) throw invalid("ZIP 中央目录不完整");
                in.seek(offset); in.readFully(header);
                if (u32(header,0) != 0x02014b50L) throw invalid("ZIP 中央目录无效");
                offset += header.length + u16(header,28) + u16(header,30) + u16(header,32);
            }
            if (offset != stop) throw invalid("ZIP 中央目录条目数与实际不符");
        }
    }
    private static int u16(byte[] b,int i) { return (b[i]&255) | ((b[i+1]&255)<<8); }
    private static long u32(byte[] b,int i) { return u16(b,i) | ((long)u16(b,i+2)<<16); }
    private static long u64(byte[] b,int i) { return u32(b,i) | (u32(b,i+4)<<32); }

    private static String wrapper(ZipFile zip) {
        Enumeration<ZipArchiveEntry> all = zip.getEntries();
        String common = null;
        while (all.hasMoreElements()) {
            String name = safeName(all.nextElement());
            String first = name.split("/",2)[0];
            if (common == null) common = first;
            if (!common.equals(first)) return "";
        }
        return common != null && WRAPPER.matcher(common).matches() ? common : "";
    }

    private static String safeName(ZipArchiveEntry entry) {
        String name = ExecutionArchiveReader.entryName(entry);
        if (name.endsWith("/")) name = name.substring(0,name.length()-1);
        if (name.length() > MAX_PATH || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0
                || name.chars().anyMatch(Character::isISOControl)) throw invalid("ZIP 包含不安全的路径");
        for (String part : name.split("/",-1))
            if (part.isEmpty() || part.equals(".") || part.equals("..") || part.endsWith("!"))
                throw invalid("ZIP 包含无效的路径：" + name);
        return name;
    }

    public Map<String,Object> compare(Path left, Path right) throws IOException {
        Path temp = Files.createTempDirectory("auto-pack-package-compare-");
        try {
            Pair pair = readPair(left,right,temp);
            List<Map<String,Object>> rows = new ArrayList<>();
            int added = 0, removed = 0, changed = 0, unchanged = 0;
            int detailBudget = 512*1024;
            for (String key : pair.keys) {
                Member l = pair.left.members.get(key), r = pair.right.members.get(key);
                if (!display(l,r)) continue;
                String status = status(l,r);
                if (status == null) { unchanged++;continue; }
                if (status.equals("added")) added++; else if (status.equals("removed")) removed++; else changed++;
                Map<String,Object> row = row(l,r,status);
                if ((l==null || l.type==Type.FILE) && (r==null || r.type==Type.FILE)
                        && (l==null || r==null || !Arrays.equals(l.digest,r.digest))) {
                    if (detailBudget > 0) {
                        Map<String,Object> detail = detail(l,r);
                        row.putAll(detail);
                        detailBudget -= detail.toString().length();
                    } else row.put("truncated",true);
                }
                rows.add(row);
            }
            Map<String,Object> result = new LinkedHashMap<>();
            result.put("added",added);result.put("removed",removed);result.put("changed",changed);
            result.put("unchanged",unchanged);result.put("rows",rows);
            return result;
        } finally { ReleaseFiles.deleteTree(temp); }
    }

    private static class Pair {
        Snapshot left, right;
        Set<String> keys = new TreeSet<>();
    }

    /** Rebuilds both archive levels from explicit per-difference selections. Missing on the chosen side means omit. */
    public void build(Path left, Path right, Map<String,String> choices, Path output) throws IOException {
        Path target=output.toAbsolutePath().normalize();
        if (Files.exists(target) && (Files.isSameFile(target,left) || Files.isSameFile(target,right)))
            throw invalid("比对结果须另存为新的交付包");
        if (choices==null) throw invalid("请先为每项差异选择采用哪一侧");
        Path temp=Files.createTempDirectory("auto-pack-package-build-");
        try {
            Pair p=readPair(left,right,temp);
            Map<String,Member> candidates=new TreeMap<>();
            Set<String> keep=new LinkedHashSet<>(), used=new HashSet<>();
            for (String key:p.keys) {
                Member l=p.left.members.get(key), r=p.right.members.get(key);
                boolean ask=display(l,r) && status(l,r)!=null;
                Member selected=l!=null?l:r;
                if (ask) {
                    String path=(r==null?l:r).path;
                    String side=choices.get(path);
                    if (!"left".equals(side) && !"right".equals(side)) throw invalid("请选择采用哪一侧：" + path);
                    if (!used.add(path)) throw invalid("差异路径无法唯一定位："+path);
                    selected="left".equals(side)?l:r;
                }
                if (selected!=null) {
                    candidates.put(key,selected);
                    if (selected.type==Type.FILE || selected.empty || (l!=null && r!=null)) keep.add(key);
                }
            }
            if (!used.equals(choices.keySet())) throw invalid("选择中包含当前比对结果以外的路径，请重新核对");
            // Include the selected children's archive ancestors. A single-sided ZIP disappears when all its payloads are omitted.
            for (String key:new ArrayList<>(keep)) {
                Member m=candidates.get(key);
                while (!m.parent.isEmpty()) {
                    String archiveKey=m.parent.substring(0,m.parent.length()-2);
                    Member archive=candidates.get(archiveKey);
                    if (archive==null || archive.type!=Type.ZIP) throw invalid("所选内容的上层压缩包不存在：" + m.path);
                    m=archive;
                    if (!keep.add(archiveKey)) break;
                }
            }
            Map<String,List<Member>> contents=new HashMap<>();
            long payloadSize=0;
            for (String key:keep) {
                Member m=candidates.get(key);
                if (m.type==Type.FILE) payloadSize+=m.size;
                contents.computeIfAbsent(m.parent,k->new ArrayList<>()).add(m);
            }
            if (payloadSize>MAX_LEAF_BYTES || keep.size()>MAX_ENTRIES)
                throw invalid("选中的交付内容超过容量或条目数限制，请减少本次选用的文件");
            Path staged=Files.createTempFile(target.getParent(),"comparison-", ".zip");
            try {
                try (OutputStream out=Files.newOutputStream(staged)) { writeArchive(out,"",contents,candidates); }
                try {Files.move(staged,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
                catch(AtomicMoveNotSupportedException ex) {Files.move(staged,target,StandardCopyOption.REPLACE_EXISTING);}
            } finally {Files.deleteIfExists(staged);}
        } finally { ReleaseFiles.deleteTree(temp); }
    }

    private static void writeArchive(OutputStream stream,String parent,Map<String,List<Member>> contents,Map<String,Member> chosen) throws IOException {
        List<Member> members=contents.getOrDefault(parent,Collections.emptyList());
        Set<String> files=new HashSet<>(), dirs=new TreeSet<>();
        if (parent.isEmpty()) {dirs.add("exe");dirs.add("reldoc");}
        for (Member m:members) {
            if (m.type==Type.DIRECTORY) dirs.add(m.local);
            else if (!files.add(m.local)) throw invalid("所选文件路径重复："+m.path);
            int slash=-1;
            while ((slash=m.local.indexOf('/',slash+1))>=0) dirs.add(m.local.substring(0,slash));
        }
        for(String dir:dirs) if(files.contains(dir)) throw invalid("选择结果中同一路径同时是文件和目录："+parent+dir);
        // Closing the inner ZIP must finish and release its compressor while keeping the outer ZIP open.
        try (ZipArchiveOutputStream zip=new ZipArchiveOutputStream(new FilterOutputStream(stream) {
            @Override public void close() throws IOException {flush();}
            @Override public void write(byte[] bytes,int offset,int length) throws IOException {out.write(bytes,offset,length);}
        })) {
            zip.setLevel(java.util.zip.Deflater.BEST_SPEED);
            for(String dir:dirs) {
                zip.putArchiveEntry(outputEntry(dir+"/",chosen.get(parent+dir),true));
                zip.closeArchiveEntry();
            }
            for(Member m:members) if (m.type!=Type.DIRECTORY) {
                zip.putArchiveEntry(outputEntry(m.local,m,false));
                if (m.type==Type.FILE) Files.copy(m.content,zip);
                else writeArchive(zip,m.key+"!/",contents,chosen);
                zip.closeArchiveEntry();
            }
        }
    }
    private static ZipArchiveEntry outputEntry(String name,Member m,boolean directory) {
        ZipArchiveEntry entry=new ZipArchiveEntry(name);
        if (m!=null) {
            if (m.modified>=0) entry.setTime(m.modified);
            if (m.permissions>=0) entry.setUnixMode(m.permissions|(directory?UnixStat.DIR_FLAG:UnixStat.FILE_FLAG));
        }
        return entry;
    }
    private static Pair readPair(Path left, Path right, Path temp) throws IOException {
        Pair p = new Pair();
        p.left = new Snapshot(temp);p.right = new Snapshot(temp);
        p.left.read(left,"","",0);p.right.read(right,"","",0);
        p.keys.addAll(p.left.members.keySet());p.keys.addAll(p.right.members.keySet());
        return p;
    }

    // Nonempty ZIPs are represented by their contents. A renamed archive or an empty one needs its own choice.
    private static boolean display(Member l,Member r) {
        if (l!=null && r!=null && l.type!=r.type) return true;
        Member m = r==null?l:r;
        if(m.type==Type.DIRECTORY) {
            if(m.parent.isEmpty() && (m.local.equals("exe") || m.local.equals("reldoc"))) return false;
            return (l==null || r==null)?m.empty:l.empty && r.empty;
        }
        return m.type!=Type.ZIP || m.empty || (l!=null && r!=null && (!l.local.equals(r.local) || l.empty || executableChanged(l,r)));
    }
    private static boolean executableChanged(Member l,Member r) {
        return l.permissions>=0 && r.permissions>=0 && ((l.permissions^r.permissions)&0111)!=0;
    }
    private static String status(Member l,Member r) {
        if (l==null) return "added";
        if (r==null) return "removed";
        if (!l.local.equals(r.local) || l.type!=r.type) return "changed";
        if (executableChanged(l,r)) return "changed";
        if (l.type==Type.ZIP && l.empty!=r.empty) return "changed";
        return l.type==Type.FILE && !Arrays.equals(l.digest,r.digest) ? "changed" : null;
    }

    private static Map<String,Object> row(Member l,Member r,String status) {
        Member shown = r==null?l:r;
        Map<String,Object> row = new LinkedHashMap<>();
        row.put("path",shown.path);row.put("status",status);
        row.put("leftPath",l==null?null:l.path);row.put("rightPath",r==null?null:r.path);
        row.put("leftSize",l==null?null:l.size);row.put("rightSize",r==null?null:r.size);
        row.put("truncated",false);
        String summary;
        if (l==null) summary="仅右侧包含";
        else if (r==null) summary="仅左侧包含";
        else if (l.type!=r.type) summary="文件与目录类型不同";
        else if (executableChanged(l,r)) summary="执行权限不同";
        else if (l.type==Type.ZIP) summary=l.local.equals(r.local)?"空压缩包与非空压缩包":"压缩包名称不同，包内文件单独比对";
        else if (l.type==Type.FILE && Arrays.equals(l.digest,r.digest)) summary="文件名称不同，内容一致";
        else summary="文件内容不同";
        row.put("summary",summary);
        if (l!=null && l.type==Type.FILE) row.put("leftSha256",hex(l.digest));
        if (r!=null && r.type==Type.FILE) row.put("rightSha256",hex(r.digest));
        if (l!=null && l.permissions>=0) row.put("leftMode",Integer.toOctalString(l.permissions));
        if (r!=null && r.permissions>=0) row.put("rightMode",Integer.toOctalString(r.permissions));
        return row;
    }

    private static Map<String,Object> detail(Member l,Member r) throws IOException {
        String name=(r==null?l:r).local.toLowerCase(Locale.ROOT);
        if (l!=null && r!=null && name.endsWith(".xlsx")) return WorkbookComparison.detail(l.content,r.content);
        if (!name.matches(".*\\.(sql|sh|xml|ya?ml|properties|txt|json|conf|ini)$"))
            return Collections.emptyMap();
        Map<String,Object> out=new LinkedHashMap<>();
        if (Math.max(l==null?0:l.size,r==null?0:r.size)>TEXT_LIMIT) {
            out.put("truncated",true);out.put("summary","文本文件较大，可下载核对全文");
            return out;
        }
        List<String> before=l==null?Collections.emptyList():lines(l.content);
        List<String> after=r==null?Collections.emptyList():lines(r.content);
        if(before.size()>8192 || after.size()>8192) {
            out.put("truncated",true);out.put("summary","文本行数较多，可下载核对全文");return out;
        }
        List<String> removed=minus(before,after), added=minus(after,before);
        out.put("addedCount",added.size());out.put("removedCount",removed.size());
        out.put("added",preview(added));out.put("removed",preview(removed));
        out.put("truncated",truncated(added)||truncated(removed));
        out.put("summary",added.isEmpty() && removed.isEmpty() ?
                (before.equals(after)?"文本换行或编码不同":"行内容相同，顺序不同") :
                "删除 "+removed.size()+" 行，新增 "+added.size()+" 行");
        return out;
    }
    private static List<String> lines(Path file) throws IOException {
        byte[] raw=Files.readAllBytes(file);
        String text;
        try {text=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();}
        catch(CharacterCodingException ex) {text=new String(raw,Charset.forName("GB18030"));}
        if(text.startsWith("\uFEFF")) text=text.substring(1);
        return Arrays.asList(text.replace("\r\n","\n").replace('\r','\n').split("\n",-1));
    }
    private static List<String> minus(List<String> source,List<String> other) {
        Map<String,Integer> counts=new HashMap<>();
        for (String line:other) counts.merge(line,1,Integer::sum);
        List<String> changed=new ArrayList<>();
        for (String line:source) {
            int remaining=counts.getOrDefault(line,0);
            if (remaining==0) changed.add(line); else counts.put(line,remaining-1);
        }
        return changed;
    }
    private static boolean truncated(List<String> lines) {
        return lines.size()>MAX_DETAIL_ROWS || lines.stream().anyMatch(line->line.length()>MAX_LINE);
    }
    private static List<String> preview(List<String> lines) {
        List<String> result=new ArrayList<>();
        for(String line:lines.subList(0,Math.min(MAX_DETAIL_ROWS,lines.size())))
            result.add(line.length()>MAX_LINE?line.substring(0,MAX_LINE)+"…":line);
        return result;
    }
    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    private static String hex(byte[] bytes) {
        StringBuilder s=new StringBuilder();
        for (byte b:bytes) s.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
        return s.toString();
    }
    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
}
