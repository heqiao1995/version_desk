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
 * Where each list is pushed: a 金山文档 shared AirScript, called through its webhook with the user's script token
 * (AirScript-Token). The cloud document is the same workbook the list is read from, so the targets are named after the
 * documents on the 文档路径 page. Stored in {@code cloud-push.json}; the token is never sent back to the page.
 */
@Service
public class CloudPushSettings {
    private static final String FILE_NAME="cloud-push.json";
    /** Lists that can be pushed so far; the others keep their export until their templates are wired up. */
    static final List<String> TARGETS=Collections.singletonList(DocumentSettings.TASKS);
    private static final Pattern WEBHOOK_PATH=Pattern.compile("/api/v3/ide/file/[A-Za-z0-9_-]{1,128}/script/[A-Za-z0-9_-]{1,128}/sync_task");
    private static final Pattern TOKEN=Pattern.compile("[\\x21-\\x7e]{8,1000}");

    @Data public static class Target {private String link,webhook,token,updatedAt;private Map<String,Object> lastPush;}
    /** A blank webhook turns pushing off; a null token keeps the stored one. */
    @Data public static class Update {private String link,webhook,token;}

    private final Path file;
    private final ObjectMapper mapper;
    private final List<String> hosts;
    private Map<String,Target> targets;

    @Autowired
    public CloudPushSettings(@Value("${autopack.workstation-directory:./data/workstation}") String directory,ObjectMapper mapper,
                             @Value("${autopack.cloud-push.hosts:kdocs.cn}") String hosts) throws IOException {
        Path root=Paths.get(directory).toAbsolutePath().normalize();Files.createDirectories(root);
        this.file=root.resolve(FILE_NAME);this.mapper=mapper;
        List<String> allowed=new ArrayList<>();for(String host:hosts.split(","))if(!host.trim().isEmpty())allowed.add(host.trim().toLowerCase(Locale.ROOT));
        this.hosts=Collections.unmodifiableList(allowed);
        targets=Files.isRegularFile(file)?mapper.readValue(file.toFile(),new TypeReference<LinkedHashMap<String,Target>>(){}):new LinkedHashMap<>();
    }

    private static void check(String id){if(!TARGETS.contains(id))throw new IllegalArgumentException("这份文档暂不支持推送到云文档："+id);}

    /** A copy of the stored target; empty when nothing is set. */
    public synchronized Target target(String id){check(id);Target stored=targets.get(id);return stored==null?new Target():mapper.convertValue(stored,Target.class);}
    public static boolean configured(Target target){return target.getWebhook()!=null&&target.getToken()!=null;}

    public synchronized List<Map<String,Object>> views(){List<Map<String,Object>> result=new ArrayList<>();for(String id:TARGETS)result.add(view(id));return result;}
    public synchronized Map<String,Object> view(String id) {
        Target target=target(id);Map<String,Object> result=new LinkedHashMap<>();
        result.put("id",id);result.put("link",target.getLink());result.put("webhook",target.getWebhook());result.put("tokenSet",target.getToken()!=null);
        result.put("configured",configured(target));result.put("updatedAt",target.getUpdatedAt());result.put("lastPush",target.getLastPush());
        return result;
    }

    public synchronized Map<String,Object> update(String id,Update update) throws IOException {
        Target previous=target(id),next=new Target();
        String webhook=trim(update.getWebhook());
        if(webhook!=null) {
            next.setWebhook(webhook(webhook));
            String token=trim(update.getToken());
            if(token!=null){if(!TOKEN.matcher(token).matches())throw new IllegalArgumentException("脚本令牌格式无效：请从脚本编辑器的“脚本令牌”中完整复制");next.setToken(token);}
            else next.setToken(previous.getToken());
            if(next.getToken()==null)throw new IllegalArgumentException("请填写脚本令牌");
        }
        String link=trim(update.getLink());if(link!=null)next.setLink(link(link));
        next.setLastPush(previous.getLastPush());next.setUpdatedAt(Instant.now().toString());
        Map<String,Target> copy=new LinkedHashMap<>(targets);copy.put(id,next);write(copy);targets=copy;
        return view(id);
    }

    public synchronized void recordPush(String id,boolean ok,String message) throws IOException {
        Target stored=targets.get(id);if(stored==null)return;
        Map<String,Object> push=new LinkedHashMap<>();push.put("at",Instant.now().toString());push.put("ok",ok);push.put("message",message);
        Target next=mapper.convertValue(stored,Target.class);next.setLastPush(push);
        Map<String,Target> copy=new LinkedHashMap<>(targets);copy.put(id,next);write(copy);targets=copy;
    }

    /** https://www.kdocs.cn/api/v3/ide/file/{file}/script/{script}/sync_task, as copied from the script editor; http only for a local test server. */
    String webhook(String value) {
        URI uri=uri(value,"webhook 链接须为脚本编辑器里复制的完整链接，如 https://www.kdocs.cn/api/v3/ide/file/…/script/…/sync_task");
        String host=uri.getHost().toLowerCase(Locale.ROOT),scheme=uri.getScheme().toLowerCase(Locale.ROOT);
        boolean local=host.equals("127.0.0.1")||host.equals("localhost");
        if(!(scheme.equals("https")||scheme.equals("http")&&local))throw new IllegalArgumentException("webhook 链接须以 https:// 开头");
        if(!allowed(host))throw new IllegalArgumentException("webhook 链接须为金山文档（"+String.join("、",hosts)+"）的地址");
        if(uri.getRawUserInfo()!=null||uri.getRawQuery()!=null||uri.getRawFragment()!=null||uri.getRawPath()==null||!WEBHOOK_PATH.matcher(uri.getRawPath()).matches())
            throw new IllegalArgumentException("webhook 链接格式不对：应为 …/api/v3/ide/file/文件ID/script/脚本ID/sync_task，请在脚本编辑器中脚本的“更多”菜单里复制");
        return scheme+"://"+host+(uri.getPort()<0?"":":"+uri.getPort())+uri.getRawPath();
    }
    /** The document's address for opening it; tracking parameters such as kmonFrom or traceparent are dropped. */
    String link(String value) {
        URI uri=uri(value,"云文档链接须为 https:// 开头的完整链接");
        String host=uri.getHost().toLowerCase(Locale.ROOT);
        if(!uri.getScheme().equalsIgnoreCase("https"))throw new IllegalArgumentException("云文档链接须以 https:// 开头");
        if(!allowed(host))throw new IllegalArgumentException("云文档链接须为金山文档（"+String.join("、",hosts)+"）的地址");
        if(uri.getRawUserInfo()!=null)throw new IllegalArgumentException("云文档链接格式无效");
        return "https://"+host+(uri.getPort()<0?"":":"+uri.getPort())+(uri.getRawPath()==null?"":uri.getRawPath());
    }
    private boolean allowed(String host){for(String allowed:hosts)if(host.equals(allowed)||host.endsWith("."+allowed))return true;return false;}
    private static URI uri(String value,String message) {
        if(value.length()>2000)throw new IllegalArgumentException("链接过长");
        try{URI uri=new URI(value);if(uri.getScheme()==null||uri.getHost()==null)throw new URISyntaxException(value,"incomplete");return uri;}
        catch(URISyntaxException ex){throw new IllegalArgumentException(message);}
    }
    private void write(Map<String,Target> content) throws IOException {
        Path temp=file.resolveSibling(FILE_NAME+".tmp");
        Files.write(temp,mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(content));
        try{Files.move(temp,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}
        catch(AtomicMoveNotSupportedException ex){Files.move(temp,file,StandardCopyOption.REPLACE_EXISTING);}
    }
    private static String trim(String value){return value==null||value.trim().isEmpty()?null:value.trim();}
}
