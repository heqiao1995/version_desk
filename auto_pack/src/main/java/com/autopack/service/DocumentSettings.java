package com.autopack.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Where each original document (product management workbook, interface summaries, ...) is fetched from. The list of
 * documents is defined here; how each one is fetched can be changed from the page at any time. Settings, including
 * access tokens, live in {@code document-sources.json} in the workstation directory and tokens are never sent back.
 */
@Service
public class DocumentSettings {
    public static final String TASKS="tasks";
    private static final String FILE_NAME="document-sources.json";
    private static final Pattern HEADER=Pattern.compile("[A-Za-z0-9-]{1,64}");

    /** A document the workstation reads. {@code kind} decides how it is compared and applied. */
    public static final class Document {
        public final String id,name,description,kind,module;
        Document(String id,String name,String description,String kind,String module){this.id=id;this.name=name;this.description=description;this.kind=kind;this.module=module;}
    }
    private static final List<Document> DOCUMENTS=Collections.unmodifiableList(Arrays.asList(
            new Document(TASKS,"产品管理表","生产任务：读取“已排期”工作表","tasks",null),
            new Document("interfaces-DFILE","接口汇总 · DFILE","国内文本上下传接口清单","interfaces","DFILE"),
            new Document("interfaces-OFILE","接口汇总 · OFILE","海外文本上下传接口清单","interfaces","OFILE"),
            new Document("interfaces-FILEGD","接口汇总 · FILEGD","国内网关接口清单","interfaces","FILEGD"),
            new Document("interfaces-FILEGO","接口汇总 · FILEGO","海外网关接口清单","interfaces","FILEGO")));

    /** How one document is fetched. {@code type}: none, git, url, file or wps (金山文档 / WPS 365 open platform). */
    @Data public static class Source {
        private String type="none";
        private String repository,path;private boolean pull=true;
        private String url,headerName,token;
        private String file;
        private String apiBase,appId,appSecret,driveId,fileId;private boolean signed;
        private boolean autoSync;
        private String updatedAt;
    }
    /** Fields sent by the page; a null token keeps the stored one, {@code clearToken} removes it. */
    @Data public static class Update {
        private String type,repository,path,url,headerName,token,file;private Boolean pull,autoSync;private boolean clearToken;
        private String apiBase,appId,appSecret,driveId,fileId;private Boolean signed;
    }

    private final Path file;
    private final ObjectMapper mapper;
    private final Source fallbackTasks;
    private Map<String,Source> sources;

    @Autowired
    public DocumentSettings(@Value("${autopack.workstation-directory:./data/workstation}") String directory,ObjectMapper mapper,
                            @Value("${autopack.task-sync.repository:}") String repository,
                            @Value("${autopack.task-sync.file:T-BPS产品管理.xlsx}") String taskFile,
                            @Value("${autopack.task-sync.pull:true}") boolean pull) throws IOException {
        Path root=Paths.get(directory).toAbsolutePath().normalize();Files.createDirectories(root);
        this.file=root.resolve(FILE_NAME);this.mapper=mapper;
        // Startup parameters from before this page existed still work until the page saves its own setting.
        if(repository!=null&&!repository.trim().isEmpty()){fallbackTasks=new Source();fallbackTasks.setType("git");fallbackTasks.setRepository(repository.trim());fallbackTasks.setPath(taskFile);fallbackTasks.setPull(pull);fallbackTasks.setAutoSync(true);}
        else fallbackTasks=null;
        sources=Files.isRegularFile(file)?mapper.readValue(file.toFile(),new TypeReference<LinkedHashMap<String,Source>>(){}):new LinkedHashMap<>();
    }

    public List<Document> documents(){return DOCUMENTS;}
    public Document document(String id){for(Document document:DOCUMENTS)if(document.id.equals(id))return document;throw new IllegalArgumentException("没有这个文档："+id);}

    /** The stored source, or the startup default for the task workbook; a copy, so callers cannot change the setting. */
    public synchronized Source source(String id) {
        document(id);Source stored=sources.get(id);
        if(stored==null&&TASKS.equals(id)&&fallbackTasks!=null)stored=fallbackTasks;
        return stored==null?new Source():mapper.convertValue(stored,Source.class);
    }

    /** What the page shows: everything except the token, which is reported only as set or not set. */
    public Map<String,Object> view(String id) {
        Document document=document(id);Source source=source(id);Map<String,Object> result=new LinkedHashMap<>();
        result.put("id",document.id);result.put("name",document.name);result.put("description",document.description);result.put("kind",document.kind);result.put("module",document.module);
        result.put("type",source.getType());result.put("repository",source.getRepository());result.put("path",source.getPath());result.put("pull",source.isPull());
        result.put("url",source.getUrl());result.put("headerName",source.getHeaderName());result.put("tokenSet",source.getToken()!=null&&!source.getToken().isEmpty());
        result.put("file",source.getFile());result.put("autoSync",source.isAutoSync());result.put("autoSyncAvailable","tasks".equals(document.kind));
        result.put("apiBase",source.getApiBase());result.put("appId",source.getAppId());result.put("appSecretSet",source.getAppSecret()!=null&&!source.getAppSecret().isEmpty());
        result.put("driveId",source.getDriveId());result.put("fileId",source.getFileId());result.put("signed",source.isSigned());
        result.put("writeBackAvailable","tasks".equals(document.kind));result.put("writable",writable(source.getType()));
        result.put("updatedAt",source.getUpdatedAt());result.put("fromStartup",!sources.containsKey(id)&&TASKS.equals(id)&&fallbackTasks!=null);
        return result;
    }

    public synchronized Map<String,Object> update(String id,Update update) throws IOException {
        Document document=document(id);Source previous=source(id),next=new Source();
        String type=trim(update.getType());if(type==null)type="none";
        switch(type) {
            case "none":break;
            case "git": {
                String repository=required(update.getRepository(),"仓库克隆目录"),path=required(update.getPath(),"文档在仓库内的路径").replace('\\','/');
                if(!Paths.get(repository).isAbsolute())throw new IllegalArgumentException("仓库克隆目录须为服务器上的绝对路径");
                if(path.startsWith("/")||Arrays.asList(path.split("/")).contains(".."))throw new IllegalArgumentException("文档路径须为仓库内的相对路径，不能包含 ..");
                next.setRepository(repository);next.setPath(path);next.setPull(update.getPull()==null||update.getPull());break;
            }
            case "url": {
                String url=required(update.getUrl(),"下载地址");
                try{URI uri=new URI(url);String scheme=uri.getScheme()==null?"":uri.getScheme().toLowerCase(Locale.ROOT);if(!scheme.equals("http")&&!scheme.equals("https")||uri.getHost()==null)throw new URISyntaxException(url,"scheme");}
                catch(URISyntaxException ex){throw new IllegalArgumentException("下载地址须为 http:// 或 https:// 开头的完整链接");}
                if(url.length()>2000)throw new IllegalArgumentException("下载地址过长");
                String header=trim(update.getHeaderName());if(header!=null&&!HEADER.matcher(header).matches())throw new IllegalArgumentException("请求头名称只能包含字母、数字和连字符");
                next.setUrl(url);next.setHeaderName(header);
                String token=update.getToken();
                if(update.isClearToken())next.setToken(null);
                else if(token!=null&&!token.isEmpty()){if(token.length()>4000||token.matches(".*[\\r\\n].*"))throw new IllegalArgumentException("令牌格式无效");next.setToken(token);}
                else next.setToken("url".equals(previous.getType())?previous.getToken():null);
                break;
            }
            case "file": {
                String path=required(update.getFile(),"文件路径");
                if(!Paths.get(path).isAbsolute())throw new IllegalArgumentException("文件路径须为服务器上的绝对路径");
                if(!path.toLowerCase(Locale.ROOT).endsWith(".xlsx"))throw new IllegalArgumentException("文件须为 .xlsx");
                next.setFile(path);break;
            }
            case "wps": {
                String base=trim(update.getApiBase());if(base==null)base=WPS_DEFAULT_BASE;
                try{URI uri=new URI(base);String scheme=uri.getScheme()==null?"":uri.getScheme().toLowerCase(Locale.ROOT);if(!scheme.equals("http")&&!scheme.equals("https")||uri.getHost()==null||uri.getRawQuery()!=null)throw new URISyntaxException(base,"scheme");}
                catch(URISyntaxException ex){throw new IllegalArgumentException("开放平台地址须为 http:// 或 https:// 开头的地址");}
                next.setApiBase(base.replaceAll("/+$",""));
                next.setAppId(id(update.getAppId(),"应用 APPID"));next.setDriveId(id(update.getDriveId(),"驱动盘 drive_id"));next.setFileId(id(update.getFileId(),"文件 file_id"));
                String secret=update.getAppSecret();
                if(secret!=null&&!secret.isEmpty()){if(secret.length()>400||secret.matches(".*\\s.*"))throw new IllegalArgumentException("APPKEY 格式无效");next.setAppSecret(secret);}
                else next.setAppSecret("wps".equals(previous.getType())&&Objects.equals(previous.getAppId(),next.getAppId())?previous.getAppSecret():null);
                if(next.getAppSecret()==null)throw new IllegalArgumentException("请填写应用 APPKEY");
                next.setSigned(Boolean.TRUE.equals(update.getSigned()));break;
            }
            default:throw new IllegalArgumentException("不支持的获取方式："+type);
        }
        next.setType(type);next.setAutoSync(!"none".equals(type)&&"tasks".equals(document.kind)&&Boolean.TRUE.equals(update.getAutoSync()));
        next.setUpdatedAt(Instant.now().toString());
        Map<String,Source> copy=new LinkedHashMap<>(sources);copy.put(id,next);write(copy);sources=copy;
        return view(id);
    }

    private void write(Map<String,Source> content) throws IOException {
        Path temp=file.resolveSibling(FILE_NAME+".tmp");
        Files.write(temp,mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(content));
        try{Files.move(temp,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}
        catch(AtomicMoveNotSupportedException ex){Files.move(temp,file,StandardCopyOption.REPLACE_EXISTING);}
    }
    static final String WPS_DEFAULT_BASE="https://openapi.wps.cn";
    private static final Pattern ID=Pattern.compile("[A-Za-z0-9_.:-]{1,128}");
    private static String id(String value,String label){String trimmed=required(value,label);if(!ID.matcher(trimmed).matches())throw new IllegalArgumentException(label+"只能包含字母、数字和 _ . : -");return trimmed;}
    /** Sources the edited task list can be written back to. */
    public static boolean writable(String type){return "wps".equals(type)||"file".equals(type);}
    private static String trim(String value){return value==null||value.trim().isEmpty()?null:value.trim();}
    private static String required(String value,String label){String trimmed=trim(value);if(trimmed==null)throw new IllegalArgumentException("请填写"+label);if(trimmed.length()>1000)throw new IllegalArgumentException(label+"过长");return trimmed;}
}
