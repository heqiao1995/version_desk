package com.autopack.service;

import com.autopack.dto.*;
import com.autopack.enums.TsfModuleType;
import com.autopack.util.XlsxWorkbook;
import lombok.RequiredArgsConstructor;
import lombok.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.util.*;
import static com.autopack.service.DeployFlowTemplateService.*;

/** Content-based flow generation and advisory-only inspection of user-authored workbooks. */
@Service
@RequiredArgsConstructor
public class DeployFlowService {
    private final DeployFlowTemplateService templates;
    private final DeployFlowValidator validator;
    static final String FRONTEND_STAGE="静态资源部署";
    private static final java.util.regex.Pattern STATIC_SERVER=java.util.regex.Pattern.compile("(F[JK])静态服务器([12])"),
            BATCH_SERVER=java.util.regex.Pattern.compile("(F[JK])批量服务器([12])"),
            DIRECTORY_SERVER=java.util.regex.Pattern.compile("(F[JK])建目录服务器");
    /** FJ / FK node groups become 机房1 / 机房2 and 节点1 / 节点2, as in the DFILE template. */
    private static String room(java.util.regex.Matcher match) {
        return "机房"+(match.group(1).equals("FJ")?"1":"2")+"节点"+match.group(2);
    }

    public Result create(ReleaseContent content, ServerGroupWorkbookService.Plan groups, MultipartFile manual) throws IOException {
        return create(content,groups,manual,Collections.emptySet());
    }

    public Result create(ReleaseContent content,ServerGroupWorkbookService.Plan groups,MultipartFile manual,Set<String> configurationGroups) throws IOException {
        String module=content.getVersion().getModuleEnglishName();
        String name=templates.fileName(module,content.getBatchFileName());
        List<List<String>> stages=values(templates.template(module),STAGES,2);
        List<List<String>> jobs=values(templates.template(module),JOBS,3);
        List<List<String>> scripts=values(templates.template(module),SCRIPTS,3);
        Set<String> tsfJobs=expectedTsf(content,jobs);
        tsfJobs.addAll(configurationGroups);
        boolean hasPublication=!tsfJobs.isEmpty();
        boolean gatewayWithExecution=content.isGateway()&&!content.getShells().isEmpty();
        boolean batch=content.getComponents().stream().anyMatch(component->component.getArtifactName().equals("T-BPS-DBSE.zip"));
        List<List<String>> generatedScripts=new ArrayList<>(), generatedJobs=new ArrayList<>();
        Set<String> presentGroups=new LinkedHashSet<>();
        for(List<String> job:jobs) {
            String type=job.get(1), jobName=job.get(2);
            if(type.equals("TSF部署组") && !tsfJobs.contains(jobName)) continue;
            if(type.equals("批量") && !batch) continue;
            if(type.equals("脚本")) {
                List<String> mapping=scripts.stream().filter(row->row.get(0).equals(jobName)).findFirst().orElse(null);
                if(mapping==null) continue;
                String group=normalizeGroup(content,mapping.get(1));
                boolean gatewayStop=gatewayWithExecution && jobName.equals("停止文件收发进程");
                if(!groups.getGroups().contains(group) && !gatewayStop) continue;
                generatedScripts.add(Arrays.asList(jobName,group,isLifecycle(group)?"":"version_sql"));
                presentGroups.add(group);
            }
            List<String> updated=new ArrayList<>(job);
            if(!content.hasTsf() && type.equals("人工审核") && (jobName.contains("JAR")||jobName.contains("jar"))) updated.set(2,"确认本次部署结果");
            generatedJobs.add(updated);
        }
        for(String group:groups.getGroups()) if(!presentGroups.contains(group)) {
            String suffix=group.substring(content.groupPrefix().length());
            java.util.regex.Matcher staticServer=STATIC_SERVER.matcher(suffix);
            boolean frontend=staticServer.matches();
            // Text modules use the DFILE template names (提前建立共享目录 / 批量配置更新); gateways keep the generic ones.
            boolean text=!content.isGateway();
            String directoryStage=text?"提前建立共享目录":"提前建立目录";
            String stage=frontend?FRONTEND_STAGE:suffix.contains("建目录")?directoryStage:suffix.contains("批量")?(text?"批量配置更新":"批量脚本部署"):suffix.equals("备份服务器")?"安装前备份":"SQL安装";
            if(stages.stream().noneMatch(row->row.get(1).equals(stage))) {
                List<String> added=Arrays.asList(stage.equals(directoryStage)||stage.equals("安装前备份")?"前置任务":"版本部署",stage);
                int insert=0;
                if(frontend) {
                    // The front-end is installed right before the forward SQL deployment.
                    while(insert<stages.size() && !stages.get(insert).get(1).startsWith("正向SQL")) insert++;
                    if(insert==stages.size()) { insert=0; while(insert<stages.size() && !Arrays.asList("版本部署","应用启动","后置任务","技术验证").contains(stages.get(insert).get(0))) insert++; }
                } else if(added.get(0).equals("前置任务")) {
                    while(insert<stages.size() && stages.get(insert).get(0).equals("前置任务")) insert++;
                } else {
                    // Deploy ordinary scripts after all existing backup phases, before version deployment.
                    while(insert<stages.size() && !Arrays.asList("版本部署","应用启动","后置任务","技术验证").contains(stages.get(insert).get(0))) insert++;
                }
                stages.add(insert,added);
            }
            java.util.regex.Matcher batchServer=BATCH_SERVER.matcher(suffix), directoryServer=DIRECTORY_SERVER.matcher(suffix);
            String jobName;
            if(frontend) jobName=room(staticServer)+FRONTEND_STAGE;
            // Text modules name jobs like the DFILE template (机房1节点1参数更新, FJ机房建共享目录); gateways keep the generic name.
            else if(text && batchServer.matches()) jobName=room(batchServer)+"参数更新";
            else if(text && directoryServer.matches()) jobName=directoryServer.group(1)+"机房建共享目录";
            else jobName=suffix+"作业";
            generatedJobs.add(Arrays.asList(stage,"脚本",jobName));
            generatedScripts.add(Arrays.asList(jobName,group,isLifecycle(group)?"":"version_sql"));
        }
        if(batch && generatedJobs.stream().noneMatch(row->row.get(1).equals("批量"))) generatedJobs.add(Arrays.asList("应用发布","批量","批量作业"));
        for(String group:configurationGroups) if(generatedJobs.stream().noneMatch(row->row.get(1).equals("TSF部署组")&&row.get(2).equals(group)))
            generatedJobs.add(Arrays.asList("应用发布","TSF部署组",group));
        Set<String> used=new LinkedHashSet<>();generatedJobs.forEach(row->used.add(row.get(0)));
        stages.removeIf(row->!used.contains(row.get(1)) || (!hasPublication&&row.get(1).equals("应用发布")));
        List<List<String>> orderedJobs=new ArrayList<>();
        for(List<String> stage:stages) for(List<String> job:generatedJobs) if(stage.get(1).equals(job.get(0))) orderedJobs.add(job);
        byte[] bytes;
        if(manual==null) bytes=templates.populate(module,stages,orderedJobs,generatedScripts);
        else {
            String filename=manual.getOriginalFilename();
            if(filename==null || !filename.toLowerCase(Locale.ROOT).endsWith(".xlsx")) throw new IllegalArgumentException("手工流程编排必须为 XLSX 文件");
            if(manual.isEmpty() || manual.getSize()>10L*1024*1024) throw new IllegalArgumentException("手工流程编排须为非空文件且不能超过 10 MB");
            bytes=manual.getBytes();
        }
        FlowValidationResult report;
        try {
            XlsxWorkbook workbook=new XlsxWorkbook(bytes), template=templates.template(module);
            Set<String> types=template.listValues(JOBS);
            // The instructions and historical dropdowns describe a reference range, not a closed enum.
            types.addAll(Arrays.asList("批量启停","容器ConfigMap","容器Secret","容器命名空间"));
            report=validator.validate(workbook,template.listValues(STAGES),types,groups.getGroups());
            validator.compareContent(workbook,tsfJobs,groups.getGroups(),batch,report);
            for(String fixed:Arrays.asList("【填写说明】","附属信息-TSF启停","附属信息-TSF重启")) {
                try {
                    if(!cellValues(workbook,fixed).equals(cellValues(template,fixed))) report.error("FIXED_SHEET_CHANGED",fixed,0,"该工作表应与当前模块原始模板保持一致");
                } catch(IllegalArgumentException ex) { report.error("FIXED_SHEET_MISSING",fixed,0,ex.getMessage()); }
            }
        } catch(IllegalArgumentException ex) {
            report=new FlowValidationResult();report.error("WORKBOOK_UNREADABLE","",0,"无法解析手工流程表："+ex.getMessage()+"；原文件仍随包交付，请修复文件后重新校验");
        }
        if(gatewayWithExecution) report.suggest("GATEWAY_STOP_MAPPING",SCRIPTS,0,
                "停服脚本映射待完善。自动编排保留网关停服流程行；所有上传 SQL 仍由 install.sh 按原顺序执行，未拆分独立停服脚本");
        report.setFileName(name);report.setSource(manual==null?"auto":"manual");
        return new Result(name,bytes,report);
    }
    private Set<String> expectedTsf(ReleaseContent content,List<List<String>> jobs) {
        Set<String> expected=new LinkedHashSet<>();
        for(List<String> job:jobs) if(job.get(1).equals("TSF部署组")) for(TsfModuleType component:content.getComponents())
            if(job.get(2).contains("-"+component.getFolderName()+"-")) expected.add(job.get(2));
        return expected;
    }
    private List<List<String>> cellValues(XlsxWorkbook workbook,String sheet) {
        List<List<String>> rows=new ArrayList<>();for(XlsxWorkbook.Row row:workbook.rows(sheet,20)) rows.add(row.values);return rows;
    }
    private List<List<String>> values(XlsxWorkbook workbook,String sheet,int width) {
        List<List<String>> result=new ArrayList<>();List<XlsxWorkbook.Row> rows=workbook.rows(sheet,width);
        for(int i=1;i<rows.size();i++) result.add(new ArrayList<>(rows.get(i).values));return result;
    }
    private String normalizeGroup(ReleaseContent content,String group) {
        String role;
        if(group.contains("指令服务器")) role="指令服务器";
        else if(group.contains("备份服务器")) role="备份服务器";
        else if(group.contains("停服服务器")) role="停服服务器";
        else if(group.contains("启服服务器")) role="启服服务器";
        else if(group.contains("FJ")) role=group.substring(group.indexOf("FJ"));
        else if(group.contains("FK")) role=group.substring(group.indexOf("FK"));
        else role=group;
        return content.groupPrefix()+role;
    }
    private boolean isLifecycle(String group) { return group.endsWith("_停服服务器")||group.endsWith("_启服服务器"); }
    @Value public static class Result { String fileName; byte[] bytes; FlowValidationResult report; }
}
