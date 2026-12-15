package com.autopack.service;

import com.autopack.dto.ReleaseContent;
import com.autopack.util.ShellParameterUtils;
import com.autopack.util.XlsxWorkbook;
import lombok.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import java.io.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Builds the runtime server groups from delivered scripts using the approved workbook layout. */
@Service
public class ServerGroupWorkbookService {
    public Plan plan(ReleaseContent content) {
        List<List<String>> rows = new ArrayList<>();
        Map<String,String> shells = content.getShells();
        String prefix = content.groupPrefix();
        Map<String,String> names = new LinkedHashMap<>();
        shells.keySet().forEach(name -> names.put(name.toLowerCase(Locale.ROOT),name));
        if (!content.getSqlFiles().isEmpty() || names.containsKey("uninstall.sh"))
            add(rows,content,prefix+"指令服务器", "sh install.sh", command(names.get("uninstall.sh")), "");
        if (names.containsKey("pre_install.sh")) add(rows,content,prefix+"备份服务器",command(names.get("pre_install.sh")),"#echo","");
        if (content.hasTsf() && !content.isGateway()) {
            String stop = "cd /appuser/batch-dbse/ap/encrypt\necho -e \"1\" | ./support.sh";
            String start = "cd /appuser/batch-dbse/ap/encrypt\n./encryption.sh\necho -e \"2\" | ./support.sh";
            String rollback = "cd /appuser/batch-dbse/ap/encrypt\necho -e \"2\" | ./support.sh";
            add(rows,content,prefix+"停服服务器",stop,stop,"");
            add(rows,content,prefix+"启服服务器",start,rollback,"");
        }
        Set<String> pairedRollbacks = new HashSet<>();
        Map<String,String> pairs = new LinkedHashMap<>();
        for (String name : shells.keySet()) {
            String lower = name.toLowerCase(Locale.ROOT);
            if (Arrays.asList("install.sh","uninstall.sh","pre_install.sh").contains(lower)) continue;
            String stem = lower.substring(0,lower.length()-3);
            List<String> candidates = Arrays.asList(stem.replaceFirst("_install$","_uninstall")+".sh", stem+"_rollback.sh", "rollback_"+lower);
            for (String candidate : candidates) if (!candidate.equals(lower) && names.containsKey(candidate)) {
                pairs.put(name,names.get(candidate)); pairedRollbacks.add(names.get(candidate)); break;
            }
        }
        for (Map.Entry<String,String> script : shells.entrySet()) {
            String name = script.getKey();
            if (Arrays.asList("install.sh","uninstall.sh","pre_install.sh").contains(name.toLowerCase(Locale.ROOT)) || pairedRollbacks.contains(name)) continue;
            // Only a mkdir that actually runs counts; comments and quoted text such as echo "please mkdir" do not.
            boolean mkdir = ShellParameterUtils.runsCommand(script.getValue(), "mkdir");
            for (String node : Arrays.asList("FJ","FK")) {
                if (mkdir) add(rows,content,prefix+node+"建目录服务器",command(name),"#echo","");
                else for (int i=1;i<=2;i++) add(rows,content,prefix+node+"批量服务器"+i,command(name),command(pairs.get(name)),"");
            }
        }
        // The front-end dist.zip is installed on two static servers per machine room.
        if (content.isFrontend()) for (String node : Arrays.asList("FJ","FK")) for (int i=1;i<=2;i++)
            add(rows,content,prefix+node+"静态服务器"+i,command(FrontendScripts.INSTALL),command(FrontendScripts.UNINSTALL),"");
        Set<String> groups = new LinkedHashSet<>(); rows.forEach(row -> groups.add(row.get(2)));
        return new Plan(rows,groups);
    }

    public String fileName(ReleaseContent content) {
        String stamp=ZonedDateTime.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ofPattern("yyMMdd_HHmmss"));
        return "脚本服务器分组__"+content.groupPrefix().substring(0,content.groupPrefix().length()-1)+"_"+stamp+".xlsx";
    }

    public byte[] generate(ReleaseContent content, Plan plan) throws IOException {
        XlsxWorkbook workbook;
        try(InputStream input=new ClassPathResource("templates/server-groups/"+content.getVersion().getModuleEnglishName()+".xlsx").getInputStream()) {
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] buffer=new byte[8192];int read;
            while((read=input.read(buffer))!=-1) bytes.write(buffer,0,read);
            workbook=new XlsxWorkbook(bytes.toByteArray());
        }
        List<List<String>> ips=new ArrayList<>(), variables=new ArrayList<>();
        Set<String> database=databaseParameters(content);
        // DFILE / OFILE database parameters are maintained in the deployment platform and are not referenced here.
        Set<String> backend=com.autopack.enums.ModuleType.fromCode(content.getVersion().getModuleCode()).backendDatabaseParameters();
        Set<String> instruction=new LinkedHashSet<>(), batch=new LinkedHashSet<>();
        for(Map.Entry<String,String> shell:content.getShells().entrySet()) {
            Set<String> keys=ShellParameterUtils.extractExternalVariables(Collections.singletonList(shell.getValue()));
            keys.removeIf(database::contains);
            if(Arrays.asList("install.sh","uninstall.sh","pre_install.sh").contains(shell.getKey().toLowerCase(Locale.ROOT))) instruction.addAll(keys);
            else batch.addAll(keys);
        }
        for(String group:plan.groups) {
            ips.add(Arrays.asList("T-BPS",content.getEnvironment(),group,"XXX.XXX.XXX.XXX"));
            Set<String> keys=new LinkedHashSet<>();
            for(List<String> row:plan.rows) if(group.equals(row.get(2))) for(int i:Arrays.asList(6,7)) {
                String command=row.get(i);
                if(command.startsWith("sh ")) {
                    for(Map.Entry<String,String> shell:content.getShells().entrySet()) if(command.equals(command(shell.getKey())))
                        for(String key:ShellParameterUtils.extractExternalVariables(Collections.singletonList(shell.getValue()))) if(database.contains(key)&&!backend.contains(key)) keys.add(key);
                }
            }
            if(group.endsWith("_指令服务器")) keys.addAll(instruction);
            if(group.matches(".*_F[JK]批量服务器[12]")) keys.addAll(batch);
            for(String key:keys) variables.add(Arrays.asList("T-BPS",content.getEnvironment(),group,key));
        }
        workbook.replaceRows("服务器分组",plan.rows);workbook.replaceRows("引用服务器IP",ips);workbook.replaceRows("引用环境变量",variables);
        return workbook.bytes();
    }
    private Set<String> databaseParameters(ReleaseContent content) {
        String module=content.getVersion().getModuleEnglishName();
        if(module.equals("DFILE")||module.equals("OFILE")) {
            String prefix=module.equals("DFILE")?"TBPSD_BATCH_GAUSS_":"TBPSH_BATCH_GAUSS_";
            Set<String> keys=new LinkedHashSet<>();for(String key:Arrays.asList("HOST","PORT","SID","USER","PASSWORD")) keys.add(prefix+key);return keys;
        }
        String prefix=module.equals("FILEGD")?"gd_":"go_";
        return new LinkedHashSet<>(Arrays.asList(prefix+"dbhost",prefix+"db_port",prefix+"dbname",prefix+"db_user",prefix+"db_passwd"));
    }
    private static String command(String name) {
        if(name==null) return "#echo";
        return "sh "+(name.matches("[A-Za-z0-9_.-]+")?name:"'"+name.replace("'","'\\''")+"'");
    }
    private void add(List<List<String>> rows,ReleaseContent content,String group,String forward,String rollback,String remark) {
        rows.add(Arrays.asList("T-BPS",content.getEnvironment(),group,"/appuser","10","appuser",forward,rollback,"20",remark));
    }
    @Value public static class Plan { List<List<String>> rows; Set<String> groups; }
}
