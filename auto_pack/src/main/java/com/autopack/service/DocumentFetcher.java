package com.autopack.service;

import org.springframework.stereotype.Component;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * Reads the current copy of a configured document: from a git clone (after an optional pull), a download link, a server
 * file or a 金山文档 drive. Server files and 金山文档 files can also be replaced with an edited copy.
 */
@Component
public class DocumentFetcher {
    private final WpsDriveClient wps;
    public DocumentFetcher(){this(new WpsDriveClient());}
    @org.springframework.beans.factory.annotation.Autowired public DocumentFetcher(WpsDriveClient wps){this.wps=wps;}
    static final long MAX_BYTES=10L*1024*1024;
    private static final long GIT_TIMEOUT_SECONDS=120;
    private static final int HTTP_TIMEOUT_MS=60000,MAX_REDIRECTS=5;

    public static final class Fetched {
        public final byte[] bytes;public final String fileName,revision,hash;final WpsDriveClient.FileInfo wpsFile;
        Fetched(byte[] bytes,String fileName,String revision){this(bytes,fileName,revision,null);}
        Fetched(byte[] bytes,String fileName,String revision,WpsDriveClient.FileInfo wpsFile){this.bytes=bytes;this.fileName=fileName;this.revision=revision;this.hash=sha256(bytes);this.wpsFile=wpsFile;}
    }

    public Fetched fetch(DocumentSettings.Source source) throws IOException {
        switch(source.getType()==null?"none":source.getType()) {
            case "git":return git(source);
            case "url":return url(source);
            case "file":return file(source);
            case "wps":return wps(source);
            default:throw new IllegalStateException("尚未配置获取方式");
        }
    }

    private Fetched wps(DocumentSettings.Source source) throws IOException {
        WpsDriveClient.FileInfo info=wps.meta(source);
        if(info.size>MAX_BYTES)throw new IOException("文档超过 10 MB");
        byte[] bytes=wps.download(source);
        if(bytes.length<4||bytes[0]!='P'||bytes[1]!='K')throw new IOException("金山文档返回的内容不是 xlsx 文件，请确认 file_id 指向的是上传的 xlsx 文件");
        return new Fetched(bytes,clean(info.name),"金山文档第 "+info.version+" 版"+(info.mtime>0?"，修改于 "+java.time.Instant.ofEpochSecond(info.mtime):""),info);
    }

    /**
     * Replaces the document read as {@code read} with {@code bytes}, provided it has not changed since. Returns the
     * description of the new revision.
     */
    public String replace(DocumentSettings.Source source,Fetched read,byte[] bytes) throws IOException {
        switch(source.getType()==null?"none":source.getType()) {
            case "file": {
                Path document=Paths.get(source.getFile()).toAbsolutePath().normalize();
                if(!sha256(read(document)).equals(read.hash))throw new ConcurrentChange();
                Path temp=document.resolveSibling("."+document.getFileName()+".versiondesk.tmp");
                Files.write(temp,bytes);
                try{Files.move(temp,document,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}
                catch(AtomicMoveNotSupportedException ex){Files.move(temp,document,StandardCopyOption.REPLACE_EXISTING);}
                finally{Files.deleteIfExists(temp);}
                return "修改时间 "+Files.getLastModifiedTime(document).toInstant();
            }
            case "wps": {
                WpsDriveClient.FileInfo now=wps.meta(source);
                if(read.wpsFile!=null&&now.version!=read.wpsFile.version)throw new ConcurrentChange();
                WpsDriveClient.FileInfo written=wps.upload(source,now,bytes);
                return "金山文档第 "+written.version+" 版";
            }
            default:throw new IllegalStateException("当前获取方式不支持写回，请改用金山文档或服务器文件");
        }
    }
    /** The document changed between reading it and writing it back. */
    public static final class ConcurrentChange extends IOException {ConcurrentChange(){super("文档刚刚被其他人修改，请重新对比后再写回");}}

    private Fetched git(DocumentSettings.Source source) throws IOException {
        Path repository=Paths.get(source.getRepository()).toAbsolutePath().normalize();
        if(!Files.isDirectory(repository.resolve(".git"))&&!Files.isRegularFile(repository.resolve(".git")))throw new IllegalStateException(repository+" 不是 git 仓库");
        Path document=repository.resolve(source.getPath()).normalize();
        if(!document.startsWith(repository))throw new IllegalStateException("文档路径必须在仓库目录内");
        if(source.isPull())runGit(repository,"pull","--ff-only");
        if(!Files.isRegularFile(document))throw new IllegalArgumentException("仓库中找不到 "+source.getPath());
        String commit=runGit(repository,"log","-1","--format=%h %cI","--",repository.relativize(document).toString().replace('\\','/'));
        return new Fetched(read(document),document.getFileName().toString(),commit.isEmpty()?null:"提交 "+commit);
    }

    private Fetched file(DocumentSettings.Source source) throws IOException {
        Path document=Paths.get(source.getFile()).toAbsolutePath().normalize();
        if(!Files.isRegularFile(document))throw new IllegalArgumentException("找不到文件 "+document);
        return new Fetched(read(document),document.getFileName().toString(),"修改时间 "+Files.getLastModifiedTime(document).toInstant());
    }

    /** Follows up to 5 redirects, only to http(s). The token is sent only while the host stays the configured one. */
    private Fetched url(DocumentSettings.Source source) throws IOException {
        URL target=new URL(source.getUrl());String host=target.getHost().toLowerCase(Locale.ROOT);
        for(int hop=0;hop<=MAX_REDIRECTS;hop++) {
            String protocol=target.getProtocol().toLowerCase(Locale.ROOT);
            if(!protocol.equals("http")&&!protocol.equals("https"))throw new IOException("下载地址跳转到了不支持的协议："+protocol);
            HttpURLConnection connection=(HttpURLConnection)target.openConnection();
            connection.setInstanceFollowRedirects(false);connection.setConnectTimeout(HTTP_TIMEOUT_MS);connection.setReadTimeout(HTTP_TIMEOUT_MS);
            connection.setRequestProperty("Accept","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet,application/octet-stream,*/*");
            if(source.getToken()!=null&&!source.getToken().isEmpty()&&target.getHost().toLowerCase(Locale.ROOT).equals(host))connection.setRequestProperty(source.getHeaderName()==null?"Authorization":source.getHeaderName(),source.getToken());
            try {
                int status;
                try{status=connection.getResponseCode();}catch(IOException ex){throw new IOException("无法连接下载地址："+ex.getMessage());}
                if(status>=300&&status<400&&connection.getHeaderField("Location")!=null){target=new URL(target,connection.getHeaderField("Location"));continue;}
                if(status==401||status==403)throw new IOException("下载地址拒绝访问（HTTP "+status+"），请检查令牌");
                if(status!=200)throw new IOException("下载失败：HTTP "+status);
                long length=connection.getContentLengthLong();if(length>MAX_BYTES)throw new IOException("文档超过 10 MB");
                byte[] bytes;try(InputStream input=connection.getInputStream()){bytes=limited(input);}
                if(bytes.length<4||bytes[0]!='P'||bytes[1]!='K')throw new IOException("下载内容不是 xlsx 文件"+(looksLikeHtml(bytes)?"（返回的是网页，可能需要登录或令牌已失效）":""));
                String etag=connection.getHeaderField("ETag"),modified=connection.getHeaderField("Last-Modified");
                return new Fetched(bytes,fileName(connection,target),modified!=null?"服务器修改时间 "+modified:etag!=null?"ETag "+etag:null);
            } finally {connection.disconnect();}
        }
        throw new IOException("下载地址跳转次数过多");
    }

    private static String fileName(HttpURLConnection connection,URL target) {
        String disposition=connection.getHeaderField("Content-Disposition");
        if(disposition!=null) {
            java.util.regex.Matcher star=java.util.regex.Pattern.compile("filename\\*=(?:UTF-8'')?([^;]+)",java.util.regex.Pattern.CASE_INSENSITIVE).matcher(disposition);
            if(star.find())try{return clean(URLDecoder.decode(star.group(1).replace("\"",""),"UTF-8"));}catch(IllegalArgumentException|UnsupportedEncodingException ignored){}
            java.util.regex.Matcher plain=java.util.regex.Pattern.compile("filename=\"?([^\";]+)\"?",java.util.regex.Pattern.CASE_INSENSITIVE).matcher(disposition);
            if(plain.find())return clean(plain.group(1));
        }
        String path=target.getPath();String last=path.substring(path.lastIndexOf('/')+1);
        try{last=URLDecoder.decode(last,"UTF-8");}catch(IllegalArgumentException|UnsupportedEncodingException ignored){}
        return last.toLowerCase(Locale.ROOT).endsWith(".xlsx")?clean(last):"download.xlsx";
    }
    private static String clean(String name){String base=name.replaceAll("^.*[\\\\/]","").replaceAll("[\\p{Cntrl}]","").trim();return base.isEmpty()?"download.xlsx":base;}
    private static boolean looksLikeHtml(byte[] bytes){String head=new String(bytes,0,Math.min(bytes.length,200),StandardCharsets.UTF_8).trim().toLowerCase(Locale.ROOT);return head.startsWith("<!doctype")||head.startsWith("<html")||head.startsWith("{");}

    private static byte[] read(Path file) throws IOException {
        if(Files.size(file)>MAX_BYTES)throw new IOException("文档超过 10 MB");
        return Files.readAllBytes(file);
    }
    static byte[] limited(InputStream input) throws IOException {
        ByteArrayOutputStream output=new ByteArrayOutputStream();byte[] buffer=new byte[65536];int n;
        while((n=input.read(buffer))!=-1){if(output.size()+n>MAX_BYTES)throw new IOException("文档超过 10 MB");output.write(buffer,0,n);}
        return output.toByteArray();
    }

    /** Runs git without a shell and without prompting for credentials; output beyond 4 KB is cut. */
    static String runGit(Path repository,String... arguments) throws IOException {
        List<String> command=new ArrayList<>();command.add("git");command.add("-C");command.add(repository.toString());command.addAll(Arrays.asList(arguments));
        ProcessBuilder builder=new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().put("GIT_TERMINAL_PROMPT","0");builder.environment().put("GCM_INTERACTIVE","never");
        Process process;
        try{process=builder.start();}catch(IOException ex){throw new IOException("无法运行 git，请确认服务器已安装 git 并在 PATH 中："+ex.getMessage());}
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        Thread reader=new Thread(()->{try(InputStream input=process.getInputStream()){byte[] buffer=new byte[4096];int n;while((n=input.read(buffer))!=-1)if(output.size()<4096)output.write(buffer,0,Math.min(n,4096-output.size()));}catch(IOException ignored){}},"document-git");
        reader.setDaemon(true);reader.start();
        try {
            if(!process.waitFor(GIT_TIMEOUT_SECONDS,TimeUnit.SECONDS)){process.destroyForcibly();throw new IOException("git "+arguments[0]+" 超过 "+GIT_TIMEOUT_SECONDS+" 秒未完成，已中止");}
            reader.join(2000);
        } catch(InterruptedException ex){Thread.currentThread().interrupt();process.destroyForcibly();throw new IOException("git 被中断");}
        String text=new String(output.toByteArray(),StandardCharsets.UTF_8).trim();
        if(process.exitValue()!=0)throw new IOException("git "+arguments[0]+" 失败："+(text.isEmpty()?"退出码 "+process.exitValue():text));
        return text;
    }

    static String sha256(byte[] bytes) {
        try{StringBuilder hex=new StringBuilder();for(byte value:MessageDigest.getInstance("SHA-256").digest(bytes))hex.append(String.format("%02x",value));return hex.toString();}
        catch(java.security.NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
    }
}
