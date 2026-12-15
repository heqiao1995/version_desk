package com.autopack.service;

import com.autopack.dto.ConfigurationUploads;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Data;
import org.springframework.web.multipart.MultipartFile;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Private disk-only editable inputs. Never serialized into a public response. */
@Data
class ReleaseInputSnapshot {
    private String version, batch, environment, sourceArchive, configurationVersion;
    private DeliveryLayout deliveryLayout;
    private List<Source> sources = new ArrayList<>();
    private Map<String, Upload> configurations = new LinkedHashMap<>();
    private Upload customization, manual;
    @Data public static class Source { private String path,name,file; private long size; }
    @Data public static class Upload { private String name,originalName,file; }

    static ReleaseInputSnapshot capture(String version,String batch,String environment,String archive,
            List<ExecutionArchiveReader.DiskFile> files,MultipartFile manual,ConfigurationUploads configuration,DeliveryLayout deliveryLayout,Path workspace) throws IOException {
        ReleaseInputSnapshot snapshot=new ReleaseInputSnapshot();
        snapshot.version=version;snapshot.batch=batch;snapshot.environment=environment;snapshot.sourceArchive=archive;
        snapshot.deliveryLayout=deliveryLayout;
        for(ExecutionArchiveReader.DiskFile file:files) {
            Source source=new Source();source.path=file.getPath();source.name=file.getName();source.file=file.getFile().getFileName().toString();source.size=file.getSize();snapshot.sources.add(source);
        }
        if(configuration!=null) {
            snapshot.configurationVersion=configuration.getVersion();
            for(Map.Entry<String,MultipartFile> part:configuration.getFiles().entrySet()) snapshot.configurations.put(part.getKey(),store(part.getValue(),workspace));
            snapshot.customization=store(configuration.getCustomization(),workspace);
        }
        snapshot.manual=store(manual,workspace);return snapshot;
    }
    private static Upload store(MultipartFile part,Path workspace) throws IOException {
        if(part==null)return null;
        Upload upload=new Upload();upload.name=part.getName();upload.originalName=part.getOriginalFilename();
        if(part instanceof StoredPart && ((StoredPart)part).path.getParent().equals(workspace)) upload.file=((StoredPart)part).path.getFileName().toString();
        else {
            upload.file="config-"+UUID.randomUUID();
            try(InputStream input=part.getInputStream()){Files.copy(input,workspace.resolve(upload.file));}
        }
        return upload;
    }
    void save(ObjectMapper mapper,Path workspace) throws IOException {mapper.writeValue(workspace.resolve("inputs.json").toFile(),this);}
    static ReleaseInputSnapshot cloneFrom(ObjectMapper mapper,Path base,Path destination) throws IOException {
        Path manifest=base.resolve("inputs.json");
        if(!Files.isRegularFile(manifest))throw new IllegalArgumentException("该版本没有可编辑的执行码，请重新上传主 ZIP");
        ReleaseInputSnapshot input=mapper.readValue(manifest.toFile(),ReleaseInputSnapshot.class);
        for(String name:input.retainedFiles()) {
            if(name.equals("inputs.json"))continue;
            Path source=owned(base,name),target=destination.resolve(name);
            try {Files.createLink(target,source);}catch(IOException|UnsupportedOperationException ex){Files.copy(source,target);}
        }
        return input;
    }
    Set<String> retainedFiles() {
        Set<String> result=new HashSet<>();result.add("inputs.json");
        for(Source source:sources)result.add(source.file);
        for(Upload upload:configurations.values())result.add(upload.file);
        if(customization!=null)result.add(customization.file);if(manual!=null)result.add(manual.file);return result;
    }
    List<ExecutionArchiveReader.DiskFile> files(Path workspace) throws IOException {
        List<ExecutionArchiveReader.DiskFile> result=new ArrayList<>();
        for(Source source:sources) {Path path=owned(workspace,source.file);result.add(new ExecutionArchiveReader.DiskFile(source.path,source.name,path,Files.size(path)));}
        return result;
    }
    ConfigurationUploads configuration(Path workspace) throws IOException {
        Map<String,MultipartFile> files=new LinkedHashMap<>();
        for(Map.Entry<String,Upload> entry:configurations.entrySet())files.put(entry.getKey(),part(entry.getValue(),workspace));
        return new ConfigurationUploads(configurationVersion,files,part(customization,workspace),false);
    }
    MultipartFile manual(Path workspace) throws IOException {return part(manual,workspace);}
    private static MultipartFile part(Upload upload,Path workspace) throws IOException {return upload==null?null:new StoredPart(upload,owned(workspace,upload.file));}
    private static Path owned(Path workspace,String name) throws IOException {
        Path file=workspace.resolve(name).normalize();
        if(!file.getParent().equals(workspace) || Files.isSymbolicLink(file) || !Files.isRegularFile(file))throw new IOException("Missing or invalid cached input");
        return file;
    }
    private static class StoredPart implements MultipartFile {
        private final Upload upload;private final Path path;
        StoredPart(Upload upload,Path path){this.upload=upload;this.path=path;}
        public String getName(){return upload.name;}
        public String getOriginalFilename(){return upload.originalName;}
        public String getContentType(){return "application/octet-stream";}
        public boolean isEmpty(){return getSize()==0;}
        public long getSize(){try{return Files.size(path);}catch(IOException ex){throw new UncheckedIOException(ex);}}
        public byte[] getBytes() throws IOException{return Files.readAllBytes(path);}
        public InputStream getInputStream() throws IOException{return Files.newInputStream(path);}
        public void transferTo(File destination) throws IOException{Files.copy(path,destination.toPath(),StandardCopyOption.REPLACE_EXISTING);}
    }
}
