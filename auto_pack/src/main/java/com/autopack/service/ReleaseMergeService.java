package com.autopack.service;

import com.autopack.dto.VersionInfo;
import com.autopack.util.ReleaseFiles;
import com.autopack.util.ReleaseVersion;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Merges registered feature-test (B) versions of one batch and one module, supplements included, into one SP release.
 * A batch may be split: any subset of its versions can make an SP release, and other subsets further SP releases.
 * Original inputs are not stored, so they are rebuilt from each package: {@code sourceFiles} in its metadata names the
 * uploaded files, SQL / Shell are read from the SQL ZIP and JAR / batch artifacts from the TSF ZIP. Generated files
 * (install.sh, automatic backup and rollback scripts, workbooks) are not carried over; they are generated again for the SP package.
 */
@Service
@RequiredArgsConstructor
public class ReleaseMergeService {
    private final WorkstationStore store;
    private final ReleasePackService packs;
    private final ObjectMapper mapper;
    private final ReleaseSourceReader reader;
    private final SystemSettings settings;
    private final ReleaseBatchService batches;
    private final InterfaceSqlParser interfaceSqlParser;

    @Data public static class Request {private String version;private List<String> versionIds=new ArrayList<>();}
    @Value public static class Result {ReleasePackService.ReleaseFile file;Map<String,Object> summary;}

    @Value private static class Source {WorkstationModel.Version record;VersionInfo info;Path release;int major,supplement;}
    private static class Piece {String name,from;Path file;}

    public Result merge(String targetVersion,List<String> ids) throws IOException {
        if(ids==null||ids.isEmpty())throw new IllegalArgumentException("请选择需要合并的功能测试版本");
        VersionInfo target=ReleaseVersion.parse(targetVersion);
        if(!"SP".equals(target.getVersionType()))throw new IllegalArgumentException("合并后的版本号必须是 SP 正式版本，例如 "+target.getBaseVersion().replaceAll("_[A-Z]+[0-9]+$","_SP"+target.getVersionNumber().replaceAll("\\..*","")));
        if(store.versionExists(targetVersion))throw new ResponseStatusException(HttpStatus.CONFLICT,"版本发布清单中已有 "+targetVersion+"，请更换版本号或先删除未发布记录");
        return store.withVersions(ids,records->{
            List<Source> sources=new ArrayList<>();
            // Formal releases are packed per product module: the SP version number, install script and deploy flow belong to one module.
            Map<String,List<String>> modules=new TreeMap<>();
            for(WorkstationStore.MergeSource item:records)modules.computeIfAbsent(item.getVersion().getModule(),key->new ArrayList<>()).add(item.getVersion().getVersion());
            if(modules.size()>1) {
                List<String> parts=new ArrayList<>();for(Map.Entry<String,List<String>> entry:modules.entrySet())parts.add(entry.getKey()+"："+String.join("、",entry.getValue()));
                throw new IllegalArgumentException("所选版本属于不同产品模块（"+String.join("；",parts)+"），正式版本需按模块分开合并");
            }
            for(WorkstationStore.MergeSource item:records) {
                WorkstationModel.Version record=item.getVersion();VersionInfo info=ReleaseVersion.parse(record.getVersion());
                if(record.isConfigurationOnly())throw new IllegalArgumentException(record.getVersion()+" 仅包含参数配置，请在版本打包中用 SP 版本号生成正式包");
                if(record.getVoidedAt()!=null)throw new IllegalArgumentException(record.getVersion()+" 已作废，不能参与合并");
                if(!"B".equals(info.getVersionType()))throw new IllegalArgumentException(record.getVersion()+" 不是功能测试（B）版本，不能合并为正式版本");
                if(!info.getModuleCode().equals(target.getModuleCode()))throw new IllegalArgumentException(record.getVersion()+" 与 "+targetVersion+" 不是同一产品模块");
                String[] parts=info.getVersionNumber().split("\\.");
                sources.add(new Source(record,info,item.getRelease(),Integer.parseInt(parts[0]),parts.length>1?Integer.parseInt(parts[1]):0));
            }
            String batch=sources.get(0).getRecord().getBatchNo();
            for(Source source:sources)if(!batch.equals(source.getRecord().getBatchNo()))throw new IllegalArgumentException("所选版本不属于同一投产批次："+sources.get(0).getRecord().getVersion()+"（"+batch+"）与 "+source.getRecord().getVersion()+"（"+source.getRecord().getBatchNo()+"）");
            // The page shows the same verdicts: unreviewed conflicts and superseded versions cannot be merged.
            Map<String,Map<String,Object>> verdicts=batches.nodes(sources.get(0).getRecord().getModule(),batch);
            for(Source source:sources) {
                Map<String,Object> node=verdicts.get(source.getRecord().getId());if(node==null)continue;
                if("pending".equals(node.get("relation")))throw new IllegalArgumentException(source.getRecord().getVersion()+" 与上一版有内容冲突，请先在版本合并页复核并标记为增量或覆盖");
                if(Boolean.TRUE.equals(node.get("skipped")))throw new IllegalArgumentException(source.getRecord().getVersion()+" 已被 "+node.get("skippedBy")+" 覆盖，不能参与合并");
            }
            sources.sort(Comparator.comparingInt(Source::getMajor).thenComparingInt(Source::getSupplement)
                    .thenComparing(source->source.getRecord().getCreatedAt()==null?"":source.getRecord().getCreatedAt()));
            Path workspace=Files.createTempDirectory("auto-pack-release-merge-");
            try {
                DeliveryLayout layout=settings.delivery();
                // Later versions overwrite same-named files but keep the original position, like a supplement upload.
                Map<String,Piece> merged=new LinkedHashMap<>();List<Map<String,String>> overrides=new ArrayList<>();
                for(Source source:sources)extract(source,workspace,merged,overrides,layout);
                List<String> sqlWarnings=Collections.emptyList();
                if ("DFILE".equals(target.getModuleEnglishName())) sqlWarnings=checkDfileScripts(merged.values());
                List<MultipartFile> files=new ArrayList<>();
                for(Piece piece:merged.values())files.add(new DiskPart(piece.name,piece.file));
                List<String> from=new ArrayList<>(),fromIds=new ArrayList<>();
                for(Source source:sources){from.add(source.getRecord().getVersion());fromIds.add(source.getRecord().getId());}
                String environment=sources.get(sources.size()-1).getRecord().getEnvironment();
                Map<String,Object> info=new LinkedHashMap<>();info.put("mergedFrom",from);info.put("mergedFromIds",fromIds);info.put("mergeOverrides",overrides);
                ReleasePackService.ReleaseFile file=packs.prepareMerged(targetVersion,batch,environment,files,info,layout);
                Map<String,Object> summary=new LinkedHashMap<>();summary.put("version",targetVersion);summary.put("batchNo",batch);summary.put("environment",environment);
                summary.put("from",from);Set<String> taskNos=new LinkedHashSet<>();for(Source source:sources)taskNos.addAll(source.getRecord().getTaskNos());summary.put("taskNos",taskNos);summary.put("fileCount",merged.size());summary.put("overrides",overrides);
                summary.put("warnings",sqlWarnings);
                return new Result(file,summary);
            } finally {ReleaseFiles.deleteTree(workspace);}
        });
    }

    private List<String> checkDfileScripts(Collection<Piece> pieces) throws IOException {
        DfileMergeAudit audit = new DfileMergeAudit();
        long bytes = 0;
        for (Piece piece : pieces) {
            if (!piece.name.toLowerCase(Locale.ROOT).endsWith(".sql")) continue;
            bytes += Files.size(piece.file);
            if (bytes > ExecutionArchiveReader.MAX_TEXT_BYTES) throw new IllegalArgumentException("合并后 SQL 内容超过 50 MB");
            String content;
            try {
                content = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(Files.readAllBytes(piece.file))).toString();
            } catch (CharacterCodingException ex) {
                throw new IllegalArgumentException(piece.from + " / " + piece.name + " 不是有效的 UTF-8");
            }
            audit.accept(piece.from, piece.name, interfaceSqlParser.parse(content, piece.name, true));
        }
        return audit.finish();
    }

    private void extract(Source source,Path workspace,Map<String,Piece> merged,List<Map<String,String>> overrides,DeliveryLayout layout) throws IOException {
        String label=source.getRecord().getVersion();
        for(Map.Entry<String,Path> item:reader.read(source.getRelease(),label,workspace,layout).entrySet()) {
            String name=item.getKey(),key=name.toLowerCase(Locale.ROOT);Piece piece=new Piece();piece.name=name;piece.from=label;piece.file=item.getValue();
            Piece previous=merged.put(key,piece);
            if(previous!=null) {
                Map<String,String> change=new LinkedHashMap<>();change.put("file",name);change.put("from",previous.from);change.put("by",label);overrides.add(change);
                Files.deleteIfExists(previous.file);
            }
        }
    }

    /** A file on disk presented as an upload so the normal supplement merge can process it. */
    private static final class DiskPart implements MultipartFile {
        private final String name;private final Path path;
        DiskPart(String name,Path path){this.name=name;this.path=path;}
        public String getName(){return "supplements";}
        public String getOriginalFilename(){return name;}
        public String getContentType(){return "application/octet-stream";}
        public boolean isEmpty(){return getSize()==0;}
        public long getSize(){try{return Files.size(path);}catch(IOException ex){throw new UncheckedIOException(ex);}}
        public byte[] getBytes() throws IOException{return Files.readAllBytes(path);}
        public InputStream getInputStream() throws IOException{return Files.newInputStream(path);}
        public void transferTo(File destination) throws IOException{Files.copy(path,destination.toPath(),StandardCopyOption.REPLACE_EXISTING);}
    }
}
