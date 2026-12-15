package com.autopack;

import com.autopack.service.InterfaceSqlParser;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class InterfaceSqlParserTest {
    private final InterfaceSqlParser parser=new InterfaceSqlParser();
    @Test void commentsQuotedSemicolonsDollarValuesAndMultipleRowsDoNotChangeOrder() {
        String sql="-- wttfileregexp ignored\n/* outer /* inner */ done */\nINSERT INTO public.\"wttfileregexp\" (apsysid,fileregexp,reserved2) VALUES ('01ONE','^a,b;''x\\d$','08:00'),('01TWO',$tag$^a;--b$tag$,NULL);\nUPDATE wttfileregexp SET fileregexp=E'a\\\\d\\\'x', reserved2='09' WHERE apsysid='01ONE';";
        InterfaceSqlParser.Result result=parser.parse(sql,"release.sql");assertTrue(result.getIssues().isEmpty(),result.getIssues().toString());assertEquals(3,result.getOperations().size());
        assertEquals("^a,b;'x\\d$",result.getOperations().get(0).getValues().get("fileregexp"));assertEquals(3,result.getOperations().get(0).getLine());
        assertEquals("^a;--b",result.getOperations().get(1).getValues().get("fileregexp"));assertNull(result.getOperations().get(1).getValues().get("reserved2"));assertEquals("a\\d'x",result.getOperations().get(2).getValues().get("fileregexp"));
    }
    @Test void explicitKeysKeepLeadingZerosAndSensitiveFtpColumnsAreNotRetained() {
        InterfaceSqlParser.Result result=parser.parse("UPDATE s.wttfunction AS f SET entry='ONE上传' WHERE f.funcid IN ('0738','0739'); DELETE FROM wttfileregexp WHERE (apsysid='01OLD'); INSERT INTO bpsftpconf(srvcde,ftpuser,ftppasswd,remark) VALUES ('GET_01ONE',:'private_user',:'private_secret','ONE服务'); UPDATE bpsftpconf SET ftppasswd=:'private_secret' WHERE srvcde='GET_01ONE';","a.sql");
        assertTrue(result.getIssues().isEmpty());assertEquals(Arrays.asList("0738","0739"),result.getOperations().get(0).getKeys());
        assertEquals(3,result.getOperations().size());assertFalse(result.getOperations().get(2).getValues().containsKey("ftppasswd"));assertFalse(result.toString().contains("private_secret"));assertFalse(result.toString().contains("private_user"));
    }
    @Test void unsupportedBusinessStatementsAreReportedWithoutPartialRowApplication() {
        for(String sql:Arrays.asList("DELETE FROM wttfileregexp;","UPDATE wttfileregexp SET reserved2='09' WHERE apsysid LIKE '01%';","DELETE FROM wttfileregexp WHERE apsysid='01A' OR apsysid='01B';","INSERT INTO wttfileregexp(apsysid,fileregexp) VALUES('01A','a'),('01B',concat('a','b'));","DO $$ BEGIN DELETE FROM wttfileregexp; END $$;","UPDATE wttfileregexp SET apsysid='01B' WHERE apsysid='01A';")) {
            InterfaceSqlParser.Result result=parser.parse(sql,"a.sql");assertFalse(result.getIssues().isEmpty(),sql);assertTrue(result.getOperations().isEmpty(),sql);
        }
    }
    @Test void unrelatedSqlAndCommentsAreIgnoredAndColumnlessInsertsUseTheConfirmedSchema() {
        assertTrue(parser.parse("SELECT 'wttfileregexp'; -- DELETE FROM wttfunction\nCREATE TABLE demo(id int);SELECT :record_id;","misc.sql").getIssues().isEmpty());
        assertTrue(parser.parse("SELECT '${unresolved}'", "misc.sql").getOperations().isEmpty());
        String[] values=new String[21];Arrays.fill(values,"''");values[0]="'01ONE'";values[1]="'^one$'";values[13]="'08:00-18:00'";
        InterfaceSqlParser.Result result=parser.parse("INSERT INTO wttfileregexp VALUES("+String.join(",",values)+");","a.sql");
        assertTrue(result.getIssues().isEmpty());assertEquals("08:00-18:00",result.getOperations().get(0).getValues().get("reserved2"));
    }
    @Test void dfileFtpCloneRetainsOnlyStaticLedgerValuesAndItsExactSource() {
        String sql="INSERT INTO public.bpsftpconf(srvcde,opflag,ftpuser,ftppasswd,remotepath,remark) "
                +"SELECT '00000_A_B_SEND_UCNEW' AS srvcde,opflag,ftpuser,'private-password','/new/','new ref' AS remark "
                +"FROM public.bpsftpconf WHERE srvcde='00000_A_B_SEND_UCOLD';";
        InterfaceSqlParser.Result result=parser.parse(sql,"ftp.sql");
        assertTrue(result.getIssues().isEmpty(),result.getIssues().toString());
        InterfaceSqlParser.Operation op=result.getOperations().get(0);
        assertEquals(Arrays.asList("00000_A_B_SEND_UCNEW"),op.getKeys());
        assertEquals("00000_A_B_SEND_UCOLD",op.getSourceService());
        assertEquals(Arrays.asList("opflag"),op.getCopiedFields());
        assertEquals(new HashSet<>(Arrays.asList("srvcde","remark")),op.getValues().keySet());
        assertFalse(op.toString().contains("private-password"));
        for(String invalid:Arrays.asList(sql.replace("opflag,ftpuser,'","(select opflag from bpsftpconf),ftpuser,'"),
                sql.replace("WHERE srvcde=","WHERE srvcde LIKE "),sql.replace("FROM public.bpsftpconf","FROM other_table"),
                sql.replace("SELECT '00000_A_B_SEND_UCNEW'","SELECT srvcde"),sql.replace("AS remark","AS other"),
                sql.replace(";"," OR srvcde='SECOND';"))){
            InterfaceSqlParser.Result rejected=parser.parse(invalid,"bad.sql");
            assertFalse(rejected.getIssues().isEmpty(),invalid);assertTrue(rejected.getOperations().isEmpty(),invalid);
        }
        assertFalse(parser.parse(sql,"ftp.sql",false).getIssues().isEmpty());
    }
    @Test void menuEvidenceIsSeparateFromLedgerOperationsAndScopedToDfile() {
        String sql="INSERT INTO bptoption(optionid,optionsn,label,value,description) VALUES('000100',18,'文件','NEW','UCNEW');"
                +"INSERT INTO wttoptionfuncrelation(functionid,optionid,parentfid,optionsn) VALUES('0177','000100','0101',18);"
                +"INSERT INTO wttfileregexp(apsysid,script,namerule,isforauto) VALUES('UCNEW','个人调整','文件名规则','1');";
        InterfaceSqlParser.Result dfile=parser.parse(sql,"menu.sql");
        assertTrue(dfile.getIssues().isEmpty());assertEquals(2,dfile.getMenuRows().size());assertEquals(1,dfile.getOperations().size());
        assertEquals("0177",dfile.getMenuRows().get(1).getValues().get("functionid"));
        assertEquals("文件名规则",dfile.getOperations().get(0).getValues().get("namerule"));
        InterfaceSqlParser.Result other=parser.parse(sql,"menu.sql",false);
        assertTrue(other.getMenuRows().isEmpty());assertFalse(other.getOperations().get(0).getValues().containsKey("isforauto"));
    }
    @Test void roleAndMenuMergeKeysRequireTheCompleteCompositeKeyAndRetainLeadingZeros() {
        String sql="INSERT INTO wttrolefuncrelation(roleid,funcid,adminflag) VALUES('000005','0177','1');"
                +"DELETE FROM wttrolefuncrelation WHERE (roleid='000005' AND funcid='0177');"
                +"UPDATE bptoption SET label='renamed' WHERE optionsn=18 AND optionid='000100';"
                +"DELETE FROM wttoptionfuncrelation WHERE functionid='0177';"
                +"DELETE FROM bptoption WHERE optionid='000100';";
        InterfaceSqlParser.Result result=parser.parse(sql,"role.sql");
        assertTrue(result.getIssues().isEmpty());assertEquals(1,result.getMenuIssues().size());
        assertEquals(4,result.getMenuRows().size());assertTrue(result.getOperations().isEmpty());
        assertEquals(Arrays.asList("0177","000005"),result.getMenuRows().get(0).getKeys());
        assertEquals(Arrays.asList("0177","000005"),result.getMenuRows().get(1).getKeys());
        assertEquals(Arrays.asList("000100","18"),result.getMenuRows().get(2).getKeys());
        assertEquals("0177",result.getMenuRows().get(3).getValues().get("functionid"));
    }
}
