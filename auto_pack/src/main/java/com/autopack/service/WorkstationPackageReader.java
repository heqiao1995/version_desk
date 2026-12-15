package com.autopack.service;

import com.autopack.util.ReleaseVersion;
import com.fasterxml.jackson.databind.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.io.*;
import java.nio.charset.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import static com.autopack.service.WorkstationModel.*;

/** Reads only bounded manifest/SQL entries; JARs and the final release are never read into memory. */
@Component @RequiredArgsConstructor
public class WorkstationPackageReader {
    static final int DFILE_ANALYSIS_VERSION = 1;
    private final ObjectMapper mapper;private final InterfaceSqlParser parser;
    public Version read(Path archive,String name,Path scratch) throws IOException {
        return read(archive,name,scratch,null);
    }
    public Version read(Path archive,String name,Path scratch,Path metadata) throws IOException {
        Version version=new Version();version.setFileName(name);version.setSize(Files.size(archive));
        try(ZipFile zip=new ZipFile(archive.toFile())) {
            List<? extends ZipEntry> entries=Collections.list(zip.entries());
            List<ZipEntry> infos=new ArrayList<>();for(ZipEntry entry:entries)if(entry.getName().equals("exe/release-info.json")||entry.getName().endsWith("/exe/release-info.json"))infos.add(entry);
            if((metadata==null&&infos.size()!=1) || (metadata!=null&&!infos.isEmpty()))throw new IllegalArgumentException("无法确认版本的打包信息");
            JsonNode info;try(InputStream input=metadata==null?zip.getInputStream(infos.get(0)):Files.newInputStream(metadata)){info=mapper.readTree(bounded(input,5*1024*1024));}
            if(info==null||!info.isObject())throw new IllegalArgumentException("无法读取版本打包信息");
            String fullVersion=info.path("version").path("version").asText();com.autopack.dto.VersionInfo parsed=ReleaseVersion.parse(fullVersion);
            version.setVersion(fullVersion);version.setModule(parsed.getModuleEnglishName());version.setBatchNo(info.path("batchNo").asText());version.setEnvironment(info.path("environment").asText());
            if ("DFILE".equals(version.getModule())) version.setDfileAnalysisVersion(DFILE_ANALYSIS_VERSION);
            if(!name.equals(fullVersion+".zip"))throw new IllegalArgumentException("版本包名称与打包信息不一致");
            // An SP release made on the merge page records the B versions it was merged from.
            for(JsonNode from:info.path("mergedFrom"))if(from.isTextual()&&version.getMergedFrom().size()<500)version.getMergedFrom().add(from.asText());
            if("SP".equals(parsed.getVersionType()) && info.has("mergedFromIds")) {
                JsonNode ids=info.get("mergedFromIds");
                if(!ids.isArray() || ids.size()==0 || ids.size()!=info.path("mergedFrom").size())throw new IllegalArgumentException("合并来源 B 记录标识不完整，请重新合并");
                for(JsonNode sourceId:ids){
                    if(!sourceId.isTextual() || sourceId.asText().isEmpty())throw new IllegalArgumentException("合并来源 B 记录标识无效，请重新合并");
                    version.getMergedFromIds().add(sourceId.asText());
                }
            }
            String manifest=metadata==null?infos.get(0).getName():"exe/release-info.json";
            // New packages have exe/ at the root; retain support for previously generated packages.
            String prefix=manifest.equals("exe/release-info.json")?"":fullVersion+"/";
            if(!manifest.equals(prefix+"exe/release-info.json"))throw new IllegalArgumentException("版本包目录与打包信息不一致");
            List<ZipEntry> scripts=new ArrayList<>();
            if(info.has("sqlArchive")) {
                String path=info.path("sqlArchive").asText("");
                ZipEntry script=path.isEmpty()?null:zip.getEntry(path);
                if(script!=null&&!script.isDirectory())scripts.add(script);
            } else {
                String root=prefix+"exe/script/";
                for(ZipEntry entry:entries)if(entry.getName().startsWith(root)&&entry.getName().endsWith(".zip"))scripts.add(entry);
            }
            String configurationRoot=prefix+info.path("configuration").path("root").asText(ConfigurationPackService.ROOT);
            if(scripts.isEmpty() && info.path("sourceFiles").isArray() && info.path("sourceFiles").size()==0
                    && info.path("sqlFiles").isArray() && info.path("sqlFiles").size()==0 && info.path("configuration").isObject()
                    && entries.stream().anyMatch(entry->!entry.isDirectory()&&entry.getName().startsWith(configurationRoot))) {
                version.setConfigurationOnly(true);
                return version;
            }
            if(scripts.size()!=1)throw new IllegalArgumentException("无法确认版本中的 SQL 包");
            Map<String,Path> sql=new LinkedHashMap<>();long total=0;int count=0;
            try(ZipInputStream inner=new ZipInputStream(zip.getInputStream(scripts.get(0)))) {
                ZipEntry entry;
                while((entry=inner.getNextEntry())!=null) {
                    if(++count>5000)throw new IllegalArgumentException("SQL 包条目过多");
                    if(entry.isDirectory()||!entry.getName().toLowerCase(Locale.ROOT).endsWith(".sql"))continue;
                    String file=entry.getName().substring(entry.getName().lastIndexOf('/')+1);if(sql.containsKey(file))throw new IllegalArgumentException("SQL 包存在同名脚本");
                    Path path=Files.createTempFile(scratch,"sql-", ".input");
                    try(OutputStream output=Files.newOutputStream(path)){byte[] buffer=new byte[65536];int n;while((n=inner.read(buffer))!=-1){total+=n;if(total>ExecutionArchiveReader.MAX_TEXT_BYTES)throw new IllegalArgumentException("SQL 内容合计超过 50 MB");output.write(buffer,0,n);}}
                    sql.put(file,path);
                }
            }
            Set<String> ordered=new LinkedHashSet<>();for(JsonNode file:info.path("sqlFiles"))ordered.add(file.asText());
            if(ordered.size()!=sql.size()||!ordered.containsAll(sql.keySet()))throw new IllegalArgumentException("SQL 包内容与打包清单不一致");
            boolean inspectInterfaces = version.updatesInterfaces();
            for(String file:ordered) {
                String content;
                try{content=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(Files.readAllBytes(sql.get(file)))).toString();}
                catch(CharacterCodingException ex){throw new IllegalArgumentException("SQL 不是有效的 UTF-8："+file);}
                if (inspectInterfaces) {
                    InterfaceSqlParser.Result result=parser.parse(content,file,"DFILE".equals(version.getModule()));
                    version.getOperations().addAll(result.getOperations());version.getMenuRows().addAll(result.getMenuRows());
                    version.getIssues().addAll(result.getIssues());version.getMenuIssues().addAll(result.getMenuIssues());
                    if(version.getOperations().size()>InterfaceSqlParser.MAX_OPERATIONS||version.getMenuRows().size()>InterfaceSqlParser.MAX_OPERATIONS||version.getIssues().size()>200||version.getMenuIssues().size()>200)throw new IllegalArgumentException("接口 SQL 变更或识别问题过多，请拆分版本");
                }
                Files.delete(sql.get(file));
            }version.setSqlFiles(ordered.size());
        }return version;
    }
    private byte[] bounded(InputStream input,int limit) throws IOException {
        ByteArrayOutputStream output=new ByteArrayOutputStream();byte[] buffer=new byte[8192];int n;
        while((n=input.read(buffer))!=-1){if(output.size()+n>limit)throw new IllegalArgumentException("版本信息过大");output.write(buffer,0,n);}return output.toByteArray();
    }
}
