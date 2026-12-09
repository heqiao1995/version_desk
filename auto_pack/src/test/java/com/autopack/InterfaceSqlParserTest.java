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
}
