package com.autopack.service;

import com.autopack.dto.*;
import com.autopack.util.XlsxWorkbook;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.zip.*;

/** Generates release metadata while preserving every uploaded configuration byte. */
@Service
@RequiredArgsConstructor
public class ConfigurationPackService {
    public static final String ROOT="exe/param/参数配置/";
    public static final long MAX_FILE=10L*1024*1024,MAX_TOTAL=50L*1024*1024;
    private final ConfigurationCatalogService catalog;

    public Result generate(VersionInfo version,String batch,ConfigurationUploads uploads) throws IOException {
        return generate(version,batch,uploads,false);
    }

    Result generate(VersionInfo version,String batch,ConfigurationUploads uploads,boolean fromSnapshot) throws IOException {
        if(uploads==null) uploads=ConfigurationUploads.empty();
        Map<String,MultipartFile> files=uploads.getFiles();
        boolean hasCustomer=uploads.getCustomization()!=null;
        if(files.isEmpty()) {
            if(hasCustomer) throw new IllegalArgumentException("上传参数客户化信息时，还需上传应用级 YML 的 FJ/FK 文件");
            return new Result(Collections.emptyMap(),Collections.emptySet(),Collections.emptyMap());
        }
        String configurationVersion=uploads.getVersion()==null?"":uploads.getVersion().trim();
        if(configurationVersion.isEmpty()||configurationVersion.length()>80||configurationVersion.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("请填写配置版本号，最多 80 个字符，不能包含控制字符");
        String module=version.getModuleEnglishName();
        JsonNode definition=catalog.forModule(module);
        Map<String,JsonNode> slots=new LinkedHashMap<>();
        for(String level:Arrays.asList("file","application")) for(JsonNode entry:definition.get(level.equals("file")?"fileFiles":"applicationFiles"))
            slots.put(SystemSettings.slot(level,entry),entry);
        long total=0;
        for(Map.Entry<String,MultipartFile> upload:files.entrySet()) {
            JsonNode spec=slots.get(upload.getKey());
            if(spec==null) throw new IllegalArgumentException("配置文件不属于当前模块，或该模块不支持文件级发布："+upload.getKey());
            MultipartFile file=upload.getValue();
            checkSize(file,"配置文件");total+=file.getSize();
            if(total>MAX_TOTAL) throw new IllegalArgumentException("参数配置文件和客户化信息合计不能超过 50 MB");
            String name=file.getOriginalFilename()==null?"":file.getOriginalFilename().toLowerCase(Locale.ROOT);
            boolean xml=upload.getKey().startsWith("fileConfig_");
            if(xml?!name.endsWith(".xml"):!(name.endsWith(".yml")||name.endsWith(".yaml"))) throw new IllegalArgumentException(xml?"文件级配置只能上传 XML":"应用级配置只能上传 YML/YAML");
            if(xml&&!fromSnapshot) {
                String expected=spec.get("uploadName").asText();
                if(!name.endsWith("+log4j2.xml") || !expected.equalsIgnoreCase(name))
                    throw new IllegalArgumentException("文件级配置文件名不符合当前系统配置："+name+"。该组件和节点需上传 "+expected);
            } else if(!xml&&uploads.isValidateNames()&&!acceptsName(spec,name)) {
                throw new IllegalArgumentException("配置文件名不符合当前系统配置："+name+"。请刷新后查看可识别文件名");
            }
            String sibling=upload.getKey().substring(0,upload.getKey().lastIndexOf('_')+1)+(spec.get("node").asText().equals("fj")?"fk":"fj");
            if(!files.containsKey(sibling)) throw new IllegalArgumentException("配置组件 "+spec.get("componentCode").asText()+" 必须同时上传 FJ 和 FK 两节点文件");
            if(xml) validateXml(file.getBytes());
        }
        boolean hasApplication=files.keySet().stream().anyMatch(name->name.startsWith("applicationConfig_"));
        if(hasApplication&&!hasCustomer) throw new IllegalArgumentException("应用级参数发布还需上传参数客户化信息.xlsx");
        byte[] customer=null;
        if(hasCustomer) {
            if(!hasApplication) throw new IllegalArgumentException("参数客户化信息只能与应用级 YML 一起上传");
            checkSize(uploads.getCustomization(),"参数客户化信息");total+=uploads.getCustomization().getSize();
            String name=uploads.getCustomization().getOriginalFilename();
            if(name==null||!name.toLowerCase(Locale.ROOT).endsWith(".xlsx")) throw new IllegalArgumentException("参数客户化信息须为 XLSX 文件");
            String requiredName=definition.path("customizationName").asText("");
            if(uploads.isValidateNames()&&!requiredName.isEmpty()&&!requiredName.equalsIgnoreCase(name)) throw new IllegalArgumentException("参数客户化信息文件名须为 "+requiredName);
            customer=uploads.getCustomization().getBytes();
            XlsxWorkbook workbook=new XlsxWorkbook(customer);
            if(workbook.sheetNames().isEmpty()) throw new IllegalArgumentException("参数客户化信息缺少工作表");
            List<XlsxWorkbook.Row> rows=workbook.rows(workbook.sheetNames().get(0),4);
            if(rows.isEmpty()||!rows.get(0).get(1).equalsIgnoreCase("g02-fj")||!rows.get(0).get(2).equalsIgnoreCase("g02-fk"))
                throw new IllegalArgumentException("参数客户化信息首行 B/C 列须分别为 g02-fj、g02-fk");
        }
        if(total>MAX_TOTAL) throw new IllegalArgumentException("参数配置文件和客户化信息合计不能超过 50 MB");
        ZonedDateTime now=ZonedDateTime.now(ZoneId.of("Asia/Shanghai"));
        String stamp=now.format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
        String zipStamp=now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss"));
        String softwareVersion=version.getVersion();
        Map<String,byte[]> output=new LinkedHashMap<>();
        Set<String> deploymentGroups=new LinkedHashSet<>();
        List<String> selected=new ArrayList<>();
        Map<String,byte[]> applicationZip=new LinkedHashMap<>();
        List<List<String>> applicationInfo=new ArrayList<>();
        for(String node:Arrays.asList("fj","fk")) {
            Map<String,byte[]> fileZip=new LinkedHashMap<>();
            List<List<String>> fileInfo=new ArrayList<>(),fileRelease=new ArrayList<>(),applicationRelease=new ArrayList<>();
            for(Map.Entry<String,JsonNode> specEntry:slots.entrySet()) {
                JsonNode spec=specEntry.getValue();String key=specEntry.getKey();
                if(!spec.get("node").asText().equals(node)||!files.containsKey(key)) continue;
                String app=spec.get("applicationName").asText(),group=spec.get("deployGroup").asText();
                deploymentGroups.add(group);selected.add(key);
                if(key.startsWith("fileConfig_")) {
                    String config=spec.get("publicationConfigName").asText();
                    fileZip.put(spec.get("archivePath").asText(),files.get(key).getBytes());
                    fileInfo.add(Arrays.asList(config,configurationVersion,spec.get("targetFileName").asText(),spec.get("targetDirectory").asText(),app,"T-BPS",batch,softwareVersion,node,"生产环境"));
                    fileRelease.add(Arrays.asList(config,configurationVersion,app,"T-BPS",node,"生产环境",group));
                } else {
                    String config=spec.get("configName").asText();
                    applicationZip.put(spec.get("archivePath").asText(),files.get(key).getBytes());
                    applicationInfo.add(Arrays.asList(config,configurationVersion,spec.get("archivePath").asText(),app,"T-BPS",batch,softwareVersion,node,"生产环境"));
                    applicationRelease.add(Arrays.asList(config,configurationVersion,app,group,"应用级","T-BPS",node,"生产环境"));
                }
            }
            if(!fileInfo.isEmpty()) {
                fileZip.put("文件级配置参数信息_"+stamp+"_"+node+".xlsx",workbook(module,"file-info",node,fileInfo,null));
                output.put("文件级配置/T-BPS+nm+"+node+"_"+zipStamp+".zip",zip(fileZip));
                output.put("文件级配置/T-BPS+"+node+"+文件级配置参数批量发布信息_"+stamp+".xlsx",workbook(module,"file-release",node,fileRelease,"T-BPS+"+node+"+文件级配置参数批量发布信息"));
            }
            if(!applicationRelease.isEmpty()) output.put("应用级配置/T-BPS+"+node+"+生产环境+"+stamp+".xlsx",workbook(module,"application-release",node,applicationRelease,"T-BPS+"+node+"+生产环境+"));
        }
        if(hasApplication) {
            applicationZip.put("参数客户化信息.xlsx",customer);
            applicationZip.put("应用级配置参数信息.xlsx",workbook(module,"application-info",null,applicationInfo,null));
            output.put("应用级配置/参数客户化模板-应用级.zip",zip(applicationZip));
        }
        Map<String,Object> metadata=new LinkedHashMap<>();
        metadata.put("configurationVersion",configurationVersion);metadata.put("environment","生产环境");
        metadata.put("softwareVersion",softwareVersion);metadata.put("selectedSlots",selected);
        metadata.put("files",new ArrayList<>(output.keySet()));metadata.put("root",ROOT);
        return new Result(output,deploymentGroups,metadata);
    }

    private boolean acceptsName(JsonNode spec,String name) {
        String normalized=SystemSettings.normalizeFileName(name);
        if(normalized.equals(SystemSettings.normalizeFileName(spec.path("uploadName").asText()))) return true;
        for(JsonNode alias:spec.path("uploadAliases")) if(normalized.equals(SystemSettings.normalizeFileName(alias.asText()))) return true;
        return false;
    }
    private byte[] workbook(String module,String type,String node,List<List<String>> values,String title) throws IOException {
        XlsxWorkbook workbook=new XlsxWorkbook(catalog.template(module,type,node));
        String sheet=workbook.sheetNames().get(0);workbook.replaceRows(sheet,values);workbook.fitTextColumns(sheet,values.get(0).size());
        if(title!=null) workbook.renameSheet(sheet,title);
        return workbook.bytes();
    }
    private void checkSize(MultipartFile file,String label) {
        if(file==null||file.isEmpty()||file.getSize()>MAX_FILE) throw new IllegalArgumentException(label+"须为非空文件且不能超过 10 MB");
    }
    private void validateXml(byte[] bytes) {
        try {
            DocumentBuilderFactory factory=DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
            factory.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
        } catch(Exception ex) { throw new IllegalArgumentException("XML 配置无法解析，请检查文件格式，且不要包含外部实体或 DOCTYPE"); }
    }
    private byte[] zip(Map<String,byte[]> entries) throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(ZipOutputStream zip=new ZipOutputStream(bytes)) {
            Set<String> directories=new LinkedHashSet<>();
            for(Map.Entry<String,byte[]> entry:entries.entrySet()) {
                int slash=entry.getKey().lastIndexOf('/');
                if(slash>=0) {
                    String directory=entry.getKey().substring(0,slash+1);
                    if(directories.add(directory)) { zip.putNextEntry(new ZipEntry(directory));zip.closeEntry(); }
                }
                zip.putNextEntry(new ZipEntry(entry.getKey()));zip.write(entry.getValue());zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
    @Value public static class Result { Map<String,byte[]> files; Set<String> deploymentGroups; Map<String,Object> metadata; }
}
