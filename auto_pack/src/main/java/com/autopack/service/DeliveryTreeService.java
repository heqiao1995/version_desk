package com.autopack.service;

import lombok.Data;
import org.apache.commons.compress.archivers.zip.*;
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.springframework.stereotype.Service;
import java.io.*;
import java.nio.file.Path;
import java.util.*;

/** Actual ZIP central-directory metadata. Large JAR entries are never read or inflated. */
@Service
public class DeliveryTreeService {
    @Data public static class Node {
        private final String name, path;
        private String type = "directory", sourceName;
        private long size;
        private final List<Node> children = new ArrayList<>();
    }

    public List<Node> read(Path release,String sqlPath,byte[] sql, String tsfPath,Path tsf,
                           Map<String,byte[]> configuration,List<ExecutionArchiveReader.DiskFile> inputs) throws IOException {
        Map<String,String> sources=new HashMap<>();
        for(ExecutionArchiveReader.DiskFile file:inputs) if(!file.getName().equalsIgnoreCase("install.sh"))
            sources.put(file.getName().toLowerCase(Locale.ROOT),file.getName());
        Node root=new Node("","");Map<String,Node> nodes=new HashMap<>();
        try(ZipFile zip=new ZipFile(release.toFile())) { addEntries(root,nodes,"",zip.getEntries(),Collections.emptyMap()); }
        Map<String,String> sqlSources=new HashMap<>(), artifacts=new HashMap<>();
        for(Map.Entry<String,String> source:sources.entrySet()) {
            if(source.getKey().endsWith(".sql")||source.getKey().endsWith(".sh")||source.getKey().equals(ExecutionArchiveReader.FRONTEND_ARCHIVE))sqlSources.put(source.getKey(),source.getValue());
            else artifacts.put(source.getKey(),source.getValue());
        }
        if(sql!=null)expand(nodes.get(sqlPath),nodes,sql,sqlSources);
        if(tsf!=null)try(ZipFile zip=new ZipFile(tsf.toFile())) {
            Node node=nodes.get(tsfPath);
            if(node==null)throw new IOException("生成的 TSF 制品未出现在交付 ZIP 目录中："+tsfPath);
            node.type="archive";addEntries(node,nodes,node.path+"!/",zip.getEntries(),artifacts);
        }
        for(Map.Entry<String,byte[]> item:configuration.entrySet()) if(item.getKey().endsWith(".zip"))
            expand(nodes.get(item.getKey()),nodes,item.getValue(),Collections.emptyMap());
        return root.children;
    }
    private void expand(Node node,Map<String,Node> nodes,byte[] bytes,Map<String,String> sources) throws IOException {
        if(node==null)throw new IOException("生成的内层 ZIP 未出现在交付 ZIP 目录中");
        node.type="archive";
        try(ZipFile zip=new ZipFile(new SeekableInMemoryByteChannel(bytes))) {
            addEntries(node,nodes,node.path+"!/",zip.getEntries(),sources);
        }
    }
    private void addEntries(Node root,Map<String,Node> nodes,String prefix,Enumeration<ZipArchiveEntry> entries,Map<String,String> sources) throws IOException {
        while(entries.hasMoreElements()) {
            ZipArchiveEntry entry=entries.nextElement();String name=entry.getName();
            if(name.startsWith("/")||name.contains("\\")||Arrays.asList(name.split("/")).contains(".."))throw new IOException("Invalid generated delivery path");
            String[] parts=name.split("/");Node parent=root;String path=prefix;
            for(int i=0;i<parts.length;i++) {
                String part=parts[i];if(part.isEmpty())continue;
                path+=part;Node node=nodes.get(path);
                if(node==null) {node=new Node(part,path);parent.children.add(node);nodes.put(path,node);}
                if(i==parts.length-1&&!entry.isDirectory()) {
                    node.type="file";node.size=entry.getSize();node.sourceName=sources.get(part.toLowerCase(Locale.ROOT));
                }
                parent=node;path+="/";
                if(nodes.size()>20000)throw new IOException("Delivery tree exceeds 20000 entries");
            }
        }
    }
}
