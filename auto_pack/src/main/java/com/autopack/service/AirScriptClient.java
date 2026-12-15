package com.autopack.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;

/**
 * Runs the VersionDesk push script in a 金山文档 through its webhook ({@code POST …/sync_task}, header
 * {@code AirScript-Token}, body {@code {"Context":{"argv":…}}}). The script's return value comes back in
 * {@code data.result}; a script error in {@code error}. Redirects are not followed, so the token only goes to the webhook.
 */
@Component
public class AirScriptClient {
    static final String PROTOCOL="versiondesk-push/2";
    private static final int CONNECT_MS=15_000,READ_MS=180_000;
    private final ObjectMapper mapper;
    public AirScriptClient(ObjectMapper mapper){this.mapper=mapper;}

    /** The script's result object; throws with a readable message when the call or the script fails. */
    public JsonNode run(String webhook,String token,ObjectNode argv) throws IOException {
        ObjectNode body=mapper.createObjectNode();body.putObject("Context").set("argv",argv);
        byte[] bytes=mapper.writeValueAsBytes(body);
        HttpURLConnection connection=(HttpURLConnection)new URL(webhook).openConnection();
        try {
            connection.setInstanceFollowRedirects(false);connection.setConnectTimeout(CONNECT_MS);connection.setReadTimeout(READ_MS);
            connection.setRequestMethod("POST");connection.setDoOutput(true);connection.setFixedLengthStreamingMode(bytes.length);
            connection.setRequestProperty("Content-Type","application/json");connection.setRequestProperty("AirScript-Token",token);
            int status;JsonNode response;
            try {
                try(OutputStream output=connection.getOutputStream()){output.write(bytes);}
                status=connection.getResponseCode();
                response=json(status>=400?connection.getErrorStream():connection.getInputStream());
            } catch(SocketTimeoutException ex){throw new IOException("金山文档在 "+READ_MS/1000+" 秒内没有返回结果，脚本可能仍在执行，请稍后打开文档核对");}
            catch(IOException ex){throw new IOException("连接金山文档失败："+ex.getMessage());}
            String error=response==null?"":text(response.path("error"));
            if(status==401||status==403)throw new IOException("金山文档拒绝执行（HTTP "+status+"）：脚本令牌无效、已过期，或没有这个脚本的权限"+(error.isEmpty()?"":"。"+error));
            if(status!=200)throw new IOException("金山文档返回 HTTP "+status+(error.isEmpty()?"":"："+error));
            if(response==null)throw new IOException("金山文档返回的内容无法识别");
            if(!error.isEmpty()){String detail=text(response.path("error_details").path("msg"));throw new IOException("云文档脚本执行出错："+error+(detail.isEmpty()||detail.equals(error)?"":"（"+detail+"）"));}
            JsonNode result=response.path("data").path("result");
            if(result.isTextual()){try{result=mapper.readTree(result.asText());}catch(IOException ex){result=null;}}
            if(result==null||!result.isObject()||!PROTOCOL.equals(result.path("protocol").asText()))
                throw new IOException("云文档里的脚本不是 VersionDesk 推送脚本，或版本不一致：请在“系统配置 › 文档路径”复制最新脚本，重新粘贴到文档的共享脚本中");
            String scriptError=text(result.path("error"));
            if(!scriptError.isEmpty())throw new IOException(scriptError);
            return result;
        } finally {connection.disconnect();}
    }
    private static String text(JsonNode node){return node==null||node.isMissingNode()||node.isNull()?"":node.isTextual()?node.asText().trim():node.toString();}
    private JsonNode json(InputStream input) {
        if(input==null)return null;
        try(InputStream in=input){byte[] bytes=DocumentFetcher.limited(in);return bytes.length==0?null:mapper.readTree(bytes);}catch(IOException ex){return null;}
    }
}
