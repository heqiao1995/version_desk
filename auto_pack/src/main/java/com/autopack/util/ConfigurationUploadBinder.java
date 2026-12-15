package com.autopack.util;

import com.autopack.dto.ConfigurationUploads;
import org.springframework.web.multipart.*;
import java.util.*;

public final class ConfigurationUploadBinder {
    private ConfigurationUploadBinder() { }
    public static ConfigurationUploads read(MultipartHttpServletRequest request,String version) {
        Map<String,MultipartFile> files=new LinkedHashMap<>();MultipartFile customer=null;
        for(Map.Entry<String,List<MultipartFile>> entry:request.getMultiFileMap().entrySet()) {
            String name=entry.getKey();
            if(!name.startsWith("fileConfig_")&&!name.startsWith("applicationConfig_")&&!name.equals("parameterCustomization")) continue;
            if(entry.getValue().size()!=1) throw new IllegalArgumentException("同一个参数配置上传位置不能重复提交文件："+name);
            if(name.equals("parameterCustomization")) customer=entry.getValue().get(0);
            else files.put(name,entry.getValue().get(0));
        }
        return new ConfigurationUploads(version,files,customer,"true".equals(request.getParameter("validateConfigurationNames")));
    }
}
