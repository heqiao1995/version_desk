package com.autopack.service;

import com.autopack.enums.TsfModuleType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Recovers the originally uploaded files (SQL, Shell, JAR, batch artifacts) from a registered release ZIP.
 * {@code sourceFiles} in the package metadata names them; SQL / Shell sit in the SQL ZIP and JAR / artifacts in the TSF ZIP.
 */
@Service
@RequiredArgsConstructor
public class ReleaseSourceReader {
    private final ObjectMapper mapper;

    /** Returns file name (original case) to an extracted copy under {@code workspace}, in the order the package lists them. */
    public LinkedHashMap<String,Path> read(Path release,String label,Path workspace) throws IOException {
        return read(release,label,workspace,null);
    }

    public LinkedHashMap<String,Path> read(Path release,String label,Path workspace,DeliveryLayout layout) throws IOException {
        try(ZipFile zip=new ZipFile(release.toFile())) {
            ZipEntry manifest=null,sqlZip=null,tsfZip=null;
            for(ZipEntry entry:Collections.list(zip.entries())) {
                String name=entry.getName();if(entry.isDirectory())continue;
                if(name.equals("exe/release-info.json")||name.endsWith("/exe/release-info.json"))manifest=entry;
                else if(name.matches("(.*/)?exe/script/[^/]+\\.zip"))sqlZip=entry;
                else if(name.matches("(.*/)?exe/[^/]+_tsf\\.zip"))tsfZip=entry;
                else if(tsfZip==null&&name.matches("(.*/)?exe/tsf/[^/]+\\.zip"))tsfZip=entry;
            }
            // Current packages keep their metadata beside the ZIP; packages made earlier carry it inside.
            Path sidecar=release.getParent().resolve(ReleasePackService.METADATA_FILE);
            if(manifest==null&&!Files.isRegularFile(sidecar))throw new IllegalArgumentException(label+" 的版本包缺少打包信息，无法解析");
            JsonNode info;
            if(Files.isRegularFile(sidecar)){try(InputStream input=Files.newInputStream(sidecar)){info=mapper.readTree(input);}}
            else{try(InputStream input=zip.getInputStream(manifest)){info=mapper.readTree(input);}}
            if(info.has("sqlArchive"))sqlZip=info.path("sqlArchive").isTextual()?zip.getEntry(info.path("sqlArchive").asText()):null;
            if(info.has("sqlArchive")||tsfZip==null&&info.has("tsfArchive")) {
                String path=info.path("tsfArchive").asText("");
                ZipEntry recorded=path.isEmpty()?null:zip.getEntry(path);
                // Older packages could prefix manifest-relative paths with the version directory.
                if(recorded==null&&!path.isEmpty()&&manifest!=null) {
                    String prefix=manifest.getName().substring(0,manifest.getName().length()-"exe/release-info.json".length());
                    recorded=zip.getEntry(prefix+path);
                }
                tsfZip=recorded;
            }
            Set<String> wanted=new LinkedHashSet<>();
            for(JsonNode path:info.path("sourceFiles")) {
                String base=path.asText().substring(path.asText().lastIndexOf('/')+1);
                if(!base.equalsIgnoreCase("install.sh"))wanted.add(base);
            }
            Map<String,Path> found=new HashMap<>();
            if(sqlZip!=null)collect(zip,sqlZip,wanted,found,workspace);
            if(tsfZip!=null)collect(zip,tsfZip,wanted,found,workspace);
            List<String> missing=new ArrayList<>();
            for(String name:wanted)if(!found.containsKey(name.toLowerCase(Locale.ROOT)))missing.add(name);
            if(!missing.isEmpty())throw new IllegalArgumentException(label+" 的版本包内找不到以下源文件，无法解析："+String.join("、",missing));
            LinkedHashMap<String,Path> result=new LinkedHashMap<>();
            for(String name:wanted)result.put(name,found.get(name.toLowerCase(Locale.ROOT)));
            return layout==null?result:renameArtifacts(result,info,workspace,layout,label);
        }
    }

    private LinkedHashMap<String,Path> renameArtifacts(Map<String,Path> files,JsonNode info,Path workspace,DeliveryLayout layout,String label) throws IOException {
        Map<String,Set<String>> names = new HashMap<>();
        for (JsonNode node : info.path("tsfModules")) {
            TsfModuleType component = TsfModuleType.fromCode(node.asText());
            String old = info.path("tsfArtifactNames").path(component.getCode()).asText(component.getArtifactName());
            names.computeIfAbsent(old.toLowerCase(Locale.ROOT), key -> new LinkedHashSet<>()).add(layout.artifact(component).getFileName());
        }
        LinkedHashMap<String,Path> result = new LinkedHashMap<>();
        Map<String,Path> seen = new HashMap<>();
        for (Map.Entry<String,Path> source : files.entrySet()) {
            Set<String> targets = names.getOrDefault(source.getKey().toLowerCase(Locale.ROOT), Collections.singleton(source.getKey()));
            boolean first = true;
            for (String target : targets) {
                Path prior = seen.putIfAbsent(target.toLowerCase(Locale.ROOT), source.getValue());
                if (prior != null) {
                    if (!prior.equals(source.getValue())) throw new IllegalArgumentException(label + " 有多个制品映射到 " + target + "，请检查 JAR 文件名配置");
                    continue;
                }
                Path path = source.getValue();
                if (!first) {
                    path = workspace.resolve("part-" + UUID.randomUUID());
                    try { Files.createLink(path, source.getValue()); }
                    catch (IOException | UnsupportedOperationException ex) { Files.copy(source.getValue(), path); }
                }
                result.put(target, path);first = false;
            }
        }
        return result;
    }

    /** Copies the wanted entries (matched by file name, ignoring case; the first match wins) out of an inner ZIP. */
    private void collect(ZipFile outer,ZipEntry inner,Set<String> wanted,Map<String,Path> found,Path workspace) throws IOException {
        long total=0;
        try(ZipInputStream input=new ZipInputStream(outer.getInputStream(inner))) {
            ZipEntry entry;
            while((entry=input.getNextEntry())!=null) {
                if(entry.isDirectory())continue;
                String base=entry.getName().substring(entry.getName().lastIndexOf('/')+1),key=base.toLowerCase(Locale.ROOT);
                if(found.containsKey(key)||wanted.stream().noneMatch(name->name.equalsIgnoreCase(base)))continue;
                Path file=workspace.resolve("part-"+UUID.randomUUID());long size=0;
                try(OutputStream output=Files.newOutputStream(file)) {
                    byte[] buffer=new byte[65536];int n;
                    while((n=input.read(buffer))!=-1) {
                        size+=n;total+=n;
                        if(size>ExecutionArchiveReader.MAX_UPLOAD_BYTES||total>ExecutionArchiveReader.MAX_EXPANDED_BYTES)throw new IllegalArgumentException("版本包内的源文件过大，无法解析");
                        output.write(buffer,0,n);
                    }
                }
                found.put(key,file);
            }
        }
    }
}
