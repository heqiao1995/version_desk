package com.autopack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads and replaces one file in a 金山文档 / WPS 365 drive through the open platform (server API v7) with an
 * enterprise self-built app: tenant access token from {@code /oauth2/token}, file information from
 * {@code /v7/drives/{drive}/files/{file}/meta}, content from {@code .../download}, and a new version through the
 * three-step upload ({@code request_upload}, PUT to the returned storage address, {@code commit_upload}).
 * When the app has request signing enabled, every v7 call carries the KSO-1 signature.
 */
@Component
public class WpsDriveClient {
    private static final int TIMEOUT_MS=60000;
    private final ObjectMapper mapper=new ObjectMapper();
    private final Map<String,CachedToken> tokens=new ConcurrentHashMap<>();
    private static final class CachedToken {final String value;final long expires;CachedToken(String value,long expires){this.value=value;this.expires=expires;}}

    /** File information that matters here: the version and modification time are used to detect concurrent edits. */
    public static final class FileInfo {
        public final String name,parentId;public final long version,mtime,size;
        FileInfo(String name,String parentId,long version,long mtime,long size){this.name=name;this.parentId=parentId;this.version=version;this.mtime=mtime;this.size=size;}
    }

    public FileInfo meta(DocumentSettings.Source source) throws IOException {
        JsonNode data=call(source,"GET","/v7/drives/"+enc(source.getDriveId())+"/files/"+enc(source.getFileId())+"/meta",null);
        return new FileInfo(data.path("name").asText("download.xlsx"),data.path("parent_id").asText(null),data.path("version").asLong(),data.path("mtime").asLong(),data.path("size").asLong());
    }

    public byte[] download(DocumentSettings.Source source) throws IOException {
        JsonNode data=call(source,"GET","/v7/drives/"+enc(source.getDriveId())+"/files/"+enc(source.getFileId())+"/download",null);
        String url=data.path("url").asText("");if(url.isEmpty())throw new IOException("金山文档没有返回下载地址");
        HttpURLConnection connection=open(url,"GET");
        try {
            int status=connection.getResponseCode();if(status!=200)throw new IOException("金山文档下载失败：HTTP "+status);
            long length=connection.getContentLengthLong();if(length>DocumentFetcher.MAX_BYTES)throw new IOException("文档超过 10 MB");
            try(InputStream input=connection.getInputStream()){return DocumentFetcher.limited(input);}
        } finally {connection.disconnect();}
    }

    /** Uploads {@code bytes} as a new version of the configured file. */
    public FileInfo upload(DocumentSettings.Source source,FileInfo current,byte[] bytes) throws IOException {
        if(current.parentId==null||current.parentId.isEmpty())throw new IOException("金山文档没有返回文件所在目录，无法上传新版本");
        String folder="/v7/drives/"+enc(source.getDriveId())+"/files/"+enc(current.parentId);
        ObjectNode request=mapper.createObjectNode();request.put("file_id",source.getFileId());request.put("name",current.name);request.put("size",bytes.length);
        ObjectNode hash=request.putArray("hashes").addObject();hash.put("type","sha256");hash.put("sum",DocumentFetcher.sha256(bytes));
        JsonNode data=call(source,"POST",folder+"/request_upload",mapper.writeValueAsBytes(request));
        JsonNode store=data.path("store_request");String uploadId=data.path("upload_id").asText("");
        String url=store.path("url").asText(""),method=store.path("method").asText("PUT").toUpperCase(Locale.ROOT);
        if(url.isEmpty()||uploadId.isEmpty())throw new IOException("金山文档没有返回上传地址");
        if(!method.equals("PUT")&&!method.equals("POST"))throw new IOException("不支持的上传方式："+method);
        HttpURLConnection connection=open(url,method);
        try {
            for(JsonNode header:store.path("headers"))connection.setRequestProperty(header.path("name").asText(),header.path("value").asText());
            connection.setDoOutput(true);connection.setFixedLengthStreamingMode(bytes.length);
            try(OutputStream output=connection.getOutputStream()){output.write(bytes);}
            int status=connection.getResponseCode();if(status<200||status>=300)throw new IOException("上传到金山文档存储失败：HTTP "+status);
        } finally {connection.disconnect();}
        ObjectNode commit=mapper.createObjectNode();commit.put("upload_id",uploadId);
        JsonNode done=call(source,"POST",folder+"/commit_upload",mapper.writeValueAsBytes(commit));
        return new FileInfo(done.path("name").asText(current.name),done.path("parent_id").asText(current.parentId),done.path("version").asLong(),done.path("mtime").asLong(),done.path("size").asLong(bytes.length));
    }

    private JsonNode call(DocumentSettings.Source source,String method,String path,byte[] body) throws IOException {
        String token=token(source,false);
        try{return send(source,method,path,body,token);}
        catch(TokenExpired ex){return send(source,method,path,body,token(source,true));}
    }
    private static final class TokenExpired extends IOException {TokenExpired(){super("令牌已失效");}}
    private JsonNode send(DocumentSettings.Source source,String method,String path,byte[] body,String token) throws IOException {
        HttpURLConnection connection=open(source.getApiBase()+path,method);
        try {
            String contentType="application/json";
            connection.setRequestProperty("Content-Type",contentType);connection.setRequestProperty("Authorization","Bearer "+token);
            if(source.isSigned()) {
                String date=DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC));
                connection.setRequestProperty("X-Kso-Date",date);
                connection.setRequestProperty("X-Kso-Authorization","KSO-1 "+source.getAppId()+":"+kso1(source.getAppSecret(),method,new URL(source.getApiBase()+path).getFile(),contentType,date,body));
            }
            if(body!=null){connection.setDoOutput(true);connection.setFixedLengthStreamingMode(body.length);try(OutputStream output=connection.getOutputStream()){output.write(body);}}
            int status=connection.getResponseCode();
            JsonNode response=json(status>=400?connection.getErrorStream():connection.getInputStream());
            if(status==401&&response!=null&&!response.path("code").isMissingNode())throw new TokenExpired();
            if(status>=300||response==null||response.path("code").asInt(0)!=0)
                throw new IOException("金山文档接口返回错误（HTTP "+status+(response==null?"":"，"+response.path("code").asText("")+" "+response.path("msg").asText(response.path("message").asText("")))+"）");
            return response.path("data");
        } finally {connection.disconnect();}
    }
    private String token(DocumentSettings.Source source,boolean renew) throws IOException {
        String key=source.getApiBase()+"|"+source.getAppId()+"|"+DocumentFetcher.sha256(source.getAppSecret().getBytes(StandardCharsets.UTF_8));
        CachedToken cached=tokens.get(key);
        if(!renew&&cached!=null&&cached.expires>System.currentTimeMillis())return cached.value;
        HttpURLConnection connection=open(source.getApiBase()+"/oauth2/token","POST");
        try {
            byte[] body=("grant_type=client_credentials&client_id="+URLEncoder.encode(source.getAppId(),"UTF-8")+"&client_secret="+URLEncoder.encode(source.getAppSecret(),"UTF-8")).getBytes(StandardCharsets.UTF_8);
            connection.setRequestProperty("Content-Type","application/x-www-form-urlencoded");connection.setDoOutput(true);connection.setFixedLengthStreamingMode(body.length);
            try(OutputStream output=connection.getOutputStream()){output.write(body);}
            int status=connection.getResponseCode();JsonNode response=json(status>=400?connection.getErrorStream():connection.getInputStream());
            String value=response==null?"":response.path("access_token").asText("");
            if(status!=200||value.isEmpty())throw new IOException("获取金山文档访问令牌失败（HTTP "+status+(response==null?"":"，"+response.path("msg").asText(""))+"），请检查 APPID 和 APPKEY");
            long seconds=Math.max(60,response.path("expires_in").asLong(7200));
            tokens.put(key,new CachedToken(value,System.currentTimeMillis()+(seconds-60)*1000));return value;
        } finally {connection.disconnect();}
    }

    /** HMAC-SHA256 over "KSO-1" + method + request URI + content type + date + sha256(body), hex encoded. */
    static String kso1(String secret,String method,String requestUri,String contentType,String date,byte[] body) {
        try {
            Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            String bodyHash=body==null||body.length==0?"":DocumentFetcher.sha256(body);
            StringBuilder hex=new StringBuilder();for(byte value:mac.doFinal(("KSO-1"+method+requestUri+contentType+date+bodyHash).getBytes(StandardCharsets.UTF_8)))hex.append(String.format("%02x",value));
            return hex.toString();
        } catch(GeneralSecurityException ex){throw new IllegalStateException(ex);}
    }

    private static HttpURLConnection open(String address,String method) throws IOException {
        URL url=new URL(address);String protocol=url.getProtocol().toLowerCase(Locale.ROOT);
        if(!protocol.equals("http")&&!protocol.equals("https"))throw new IOException("不支持的地址："+protocol);
        HttpURLConnection connection=(HttpURLConnection)url.openConnection();
        connection.setInstanceFollowRedirects(false);connection.setConnectTimeout(TIMEOUT_MS);connection.setReadTimeout(TIMEOUT_MS);connection.setRequestMethod(method);
        return connection;
    }
    private JsonNode json(InputStream input) {
        if(input==null)return null;
        try(InputStream in=input){byte[] bytes=DocumentFetcher.limited(in);return bytes.length==0?null:mapper.readTree(bytes);}catch(IOException ex){return null;}
    }
    private static String enc(String value) throws UnsupportedEncodingException {return URLEncoder.encode(value,"UTF-8").replace("+","%20");}
}
