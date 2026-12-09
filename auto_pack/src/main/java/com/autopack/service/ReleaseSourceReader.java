package com.autopack.service;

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
        try(ZipFile zip=new ZipFile(release.toFile())) {
            ZipEntry manifest=null,sqlZip=null,tsfZip=null;
            for(ZipEntry entry:Collections.list(zip.entries())) {
                String name=entry.getName();if(entry.isDirectory())continue;
                if(name.equals("exe/release-info.json")||name.endsWith("/exe/release-info.json"))manifest=entry;
                else if(name.matches("(.*/)?exe/script/[^/]+\\.zip"))sqlZip=entry;
                else if(name.matches("(.*/)?exe/tsf/[^/]+\\.zip"))tsfZip=entry;
            }
            // Current packages keep their metadata beside the ZIP; packages made earlier carry it inside.
            Path sidecar=release.getParent().resolve(ReleasePackService.METADATA_FILE);
            if(manifest==null&&!Files.isRegularFile(sidecar))throw new IllegalArgumentException(label+" 的版本包缺少打包信息，无法解析");
            JsonNode info;
            if(Files.isRegularFile(sidecar)){try(InputStream input=Files.newInputStream(sidecar)){info=mapper.readTree(input);}}
            else{try(InputStream input=zip.getInputStream(manifest)){info=mapper.readTree(input);}}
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
            return result;
        }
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
