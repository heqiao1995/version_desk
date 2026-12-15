package com.autopack;

import com.autopack.service.*;
import com.autopack.service.WorkstationModel.*;
import com.autopack.util.XlsxTables;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DfilePublicationTest {
    private final InterfaceSqlParser parser=new InterfaceSqlParser();
    private final InterfaceCatalogService service;
    DfilePublicationTest() throws Exception {service=new InterfaceCatalogService(new ObjectMapper());}

    private Catalog baseline() {
        byte[] workbook=XlsxTables.build("UCIF（统一客户信息管理组件）",Arrays.asList("系统标识","文件类型","申请渠道"),
                Collections.singletonList(Arrays.asList("UC","OLD","A.WEB渠道")));
        return service.read("DFILE","初版.xlsx",workbook).getCatalog();
    }
    private Version version(String... scripts){
        Version v=new Version();v.setModule("DFILE");v.setVersion("T-BPS_V02.0D_B1");v.setBatchNo("2701");
        for(int i=0;i<scripts.length;i++){
            InterfaceSqlParser.Result parsed=parser.parse(scripts[i],"input"+i+".sql");
            assertTrue(parsed.getIssues().isEmpty(),parsed.getIssues().toString());
            v.getMenuRows().addAll(parsed.getMenuRows());v.getOperations().addAll(parsed.getOperations());
        }
        return v;
    }
    private String rule(String type,String flag){
        return "insert into wttfileregexp(apsysid,script,namerule,isforauto,ftpsrvcde,retsrvcde) values('UC"+type
                +"','个人客户信息调整','规则示例','"+flag+"','00000_A_B_SEND_UC"+type+"','00000_B_A_GET_UC"+type+"');";
    }
    private String ftp(String type,boolean send){
        String prefix=send?"00000_A_B_SEND_UC":"00000_B_A_GET_UC";
        return "insert into bpsftpconf(srvcde,opflag,ftpuser,remark) select '"+prefix+type+"' as srvcde,opflag,ftpuser,'new' as remark from bpsftpconf where srvcde='"+prefix+"OLD';";
    }
    private String menus(String type,String... actions){
        StringBuilder sql=new StringBuilder("insert into bptoption(optionid,optionsn,value,description) values('000100',18,'"+type+"','UC"+type+"');");
        for(int i=0;i<actions.length;i++){
            String id="017"+i;
            sql.append("insert into wttfunction(funcid,funcgrpid,entry) values('").append(id).append("','91','").append(type).append("个人客户信息调整").append(actions[i]).append("');");
            sql.append("insert into wttoptionfuncrelation(functionid,optionid,parentfid,optionsn) values('").append(id).append("','000100','0101',18);");
        }
        return sql.toString();
    }
    @Test void realStyleMenuAndClonesMapAlphaSystemAcrossSqlFilesDespiteAnotherDefaultPermissionGroup(){
        Catalog original=baseline();original.getFtp().put("00000_A_B_SEND_UCOLD",Collections.singletonMap("opflag","P"));
        Version v=version(ftp("NEW",true),rule("NEW","1"),menus("NEW","上传","复核","查询","下载"),ftp("NEW",false));
        List<String> warnings=new ArrayList<>();Catalog result=service.apply(original,v,warnings);
        Entry entry=result.getEntries().get("UCNEW");assertEquals("UCIF",entry.getSystemGroup());assertEquals("NEW",entry.getFileType());
        assertEquals("个人客户信息调整",entry.getFields().get("文件名称"));assertEquals("规则示例",entry.getFields().get("文本格式"));
        assertEquals("C.WEB渠道+自动转发渠道",entry.getFields().get("申请渠道"));assertEquals("模式1：上传+复核+下载",entry.getFields().get("WEB渠道模式"));
        assertEquals(Arrays.asList("0170","0171","0172","0173"),entry.getPermissionIds());
        assertEquals("91",entry.getPermissionGroups().get("0170"));assertTrue(service.autoForward(entry));
        assertTrue(service.missingMetadata(service.changes(original,result)).isEmpty());
        assertEquals("P",result.getFtp().get("00000_A_B_SEND_UCNEW").get("opflag"));
        assertFalse(result.getFtp().get("00000_B_A_GET_UCNEW").containsKey("opflag"));
        assertFalse(original.getEntries().containsKey("UCNEW"));
    }
    @Test void ftpOnlyTypesHaveNoPermissionsAndNoMissingPermissionWarning(){
        for(boolean send:Arrays.asList(true,false)){
            Version v=version(rule("NEW","1"),ftp("NEW",send));List<String>warnings=new ArrayList<>();
            Catalog result=service.apply(baseline(),v,warnings);Entry entry=result.getEntries().get("UCNEW");
            assertTrue(service.onlyAuto(entry));assertTrue(service.autoForward(entry));assertTrue(entry.getPermissionIds().isEmpty());
            assertTrue(warnings.stream().noneMatch(msg->msg.contains("权限")));assertEquals(1,result.getFtp().size());
        }
    }
    @Test void oneDirectionRequiresItsOwnPermissionsAndWarnsOnDifferentActions(){
        for(boolean send:Arrays.asList(true,false)){
            List<String> warnings=new ArrayList<>();
            Version v=version(rule("NEW","0"),ftp("NEW",send),menus("NEW",send?new String[]{"上传","复核","查询"}:new String[]{"下载"}));
            Entry entry=service.apply(baseline(),v,warnings).getEntries().get("UCNEW");
            assertEquals(send?"模式2：上传+复核":"模式3：下载",entry.getFields().get("WEB渠道模式"));
            assertEquals("A.WEB渠道",entry.getFields().get("申请渠道"));assertFalse(service.autoForward(entry));
            assertTrue(warnings.stream().noneMatch(msg->msg.contains("不一致")));
        }
        List<String> warnings=new ArrayList<>();
        service.apply(baseline(),version(rule("NEW","1"),ftp("NEW",true),menus("NEW","复核","查询","下载")),warnings);
        assertTrue(warnings.stream().anyMatch(s->s.contains("缺少上传")&&s.contains("多出下载")));
        warnings.clear();
        service.apply(baseline(),version(rule("NEW","0"),ftp("NEW",true)),warnings);
        assertTrue(warnings.stream().anyMatch(s->s.contains("未找到明确关联的菜单权限")&&s.contains("上传、复核、查询")));
    }
    @Test void missingEvidencePromptsForChannelAndManualConfirmationMustAgreeWithSqlFlag(){
        Catalog initial=baseline();Version v=version(rule("NEW","1"));
        Catalog result=service.apply(initial,v,new ArrayList<>());
        assertTrue(service.missingMetadata(service.changes(initial,result)).get(0).contains("申请渠道"));
        v.getOverrides().put("UCNEW",Collections.singletonMap("申请渠道","A.WEB渠道"));
        assertThrows(IllegalArgumentException.class,()->service.apply(initial,v,new ArrayList<>()));
        v.getOverrides().put("UCNEW",Collections.singletonMap("申请渠道","B.自动转发"));
        assertTrue(service.onlyAuto(service.apply(initial,v,new ArrayList<>()).getEntries().get("UCNEW")));
    }
    @Test void associatedIdsAreRecheckedAgainstCurrentCatalogAndWithinTheSameRelease(){
        Version v=version(rule("NEW","1"),ftp("NEW",false),menus("NEW","下载"));
        Catalog current=baseline();current.getFunctions().put("0170",new Permission());
        assertTrue(assertThrows(IllegalArgumentException.class,()->service.apply(current,v,new ArrayList<>())).getMessage().contains("0170"));
        current.getFunctions().clear();current.getFtp().put("00000_B_A_GET_UCNEW",new HashMap<>());
        assertTrue(assertThrows(IllegalArgumentException.class,()->service.apply(current,v,new ArrayList<>())).getMessage().contains("00000_B_A_GET_UCNEW"));
        current.getFtp().clear();
        Version repeated=version(rule("NEW","1"),menus("NEW","下载"),ftp("NEW",true),ftp("NEW",true));
        assertTrue(assertThrows(IllegalArgumentException.class,()->service.apply(current,repeated,new ArrayList<>())).getMessage().contains("重复新增"));
        Version functionRepeated=version(rule("NEW","1"),menus("NEW","下载"),"insert into wttfunction(funcid,entry) values('0170','其他');");
        assertTrue(assertThrows(IllegalArgumentException.class,()->service.apply(current,functionRepeated,new ArrayList<>())).getMessage().contains("重复新增"));
    }
}
