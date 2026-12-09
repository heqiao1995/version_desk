package com.autopack.service;

import com.autopack.util.ReleaseVersion;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import java.io.*;

/** Reference filenames, component/node mappings and metadata templates, without customization values. */
@Service
public class ConfigurationCatalogService {
    private final JsonNode catalog;
    public ConfigurationCatalogService(ObjectMapper mapper) throws IOException {
        try(InputStream input=new ClassPathResource("templates/configuration/catalog.json").getInputStream()) {
            catalog=mapper.readTree(input);
        }
    }
    public JsonNode forVersion(String version) {
        return forModule(ReleaseVersion.parse(version).getModuleEnglishName());
    }
    public JsonNode forModule(String module) {
        JsonNode definition=catalog.get(module);
        if(definition==null) throw new IllegalArgumentException("不支持的参数配置模块："+module);
        return definition.deepCopy();
    }
    public byte[] template(String module,String type,String node) throws IOException {
        forModule(module);
        if(!type.matches("application-info|application-release|file-info|file-release")) throw new IllegalArgumentException("不支持的参数配置表类型");
        if(type.startsWith("file-")&&!catalog.get(module).get("fileLevelEnabled").asBoolean()) throw new IllegalArgumentException("国内和海外文件网关不支持文件级参数发布");
        String suffix="";
        if(!type.equals("application-info")) {
            if(!"fj".equals(node)&&!"fk".equals(node)) throw new IllegalArgumentException("参数配置节点必须为 fj 或 fk");
            suffix="-"+node;
        }
        try(InputStream input=new ClassPathResource("templates/configuration/"+module+"/"+type+suffix+".xlsx").getInputStream()) {
            ByteArrayOutputStream output=new ByteArrayOutputStream();byte[] buffer=new byte[8192];int read;
            while((read=input.read(buffer))!=-1) output.write(buffer,0,read);
            return output.toByteArray();
        }
    }
}
