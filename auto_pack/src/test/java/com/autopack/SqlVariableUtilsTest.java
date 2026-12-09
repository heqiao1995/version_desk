package com.autopack;

import com.autopack.util.SqlVariableUtils;
import com.autopack.service.SqlTypeClassifier;
import com.autopack.dto.PackRequest;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.jupiter.api.Assertions.*;

class SqlVariableUtilsTest {
    @Test
    void ignoresCastsCommentsAndQuotedRegionsAndPreservesOrder() {
        String sql = "-- :comment\nSELECT :first::text, :'second', :first, ':literal', \"id:quoted\", "
                + "$$:body$$, $tag$:tagged$tag$, E'escaped\\\':hidden' /* :block /* :nested */ */\n"
                + "FROM t WHERE host = :ftp_host AND port = :ftp_port;";
        assertEquals(Arrays.asList("first", "second", "ftp_host", "ftp_port"),
                new ArrayList<>(SqlVariableUtils.extractVariables(sql)));
    }

    @Test
    void handlesDoubledQuotesAndUnterminatedComments() {
        assertEquals(Collections.singleton("real"), SqlVariableUtils.extractVariables(
                "SELECT 'it''s :fake', :real; /* :unfinished"));
        assertTrue(SqlVariableUtils.extractVariables("SELECT 1::integer, '12:34', x := 2").isEmpty());
        assertTrue(SqlVariableUtils.extractVariables(null).isEmpty());
    }

    @Test
    void filtersOnlyExactDbNamesAndKeepsGatewayUserException() {
        assertTrue(SqlVariableUtils.isDbVariable("TBPSD_BATCH_GAUSS_USER", "TBPSD_BATCH_GAUSS_", "02.0D"));
        assertTrue(SqlVariableUtils.isDbVariable("TBPSD_BATCH_GAUSS_PASSWORD", "TBPSD_BATCH_GAUSS_", "02.0D"));
        assertTrue(SqlVariableUtils.isDbVariable("TBPSH_BATCH_GAUSS_PASSWORD", "TBPSH_BATCH_GAUSS_", "02.0H"));
        assertTrue(SqlVariableUtils.isDbVariable("go_db_passwd", "go_db", "02.1H"));
        assertFalse(SqlVariableUtils.isDbVariable("gd_db_user", "gd_db", "02.1D"));
        for (String name : Arrays.asList("ftp_host", "ftp_port", "business_sid", "target_dbname", "HOST")) {
            assertFalse(SqlVariableUtils.isDbVariable(name, "TBPSD_BATCH_GAUSS_", "02.0D"), name);
        }
    }

    @Test
    void classifierHandlesBomInlineAndNestedCommentsWithoutSplittingFiles() {
        PackRequest.SqlFile file = PackRequest.SqlFile.builder().name("change.sql")
                .content("\uFEFF/* outer /* nested */ end */CREATE/* gap */TABLE t(id int);\nINSERT INTO t VALUES(1);").build();
        assertTrue(new SqlTypeClassifier().classify(Collections.singletonList(file)).containsKey("sqls/02_sql_ddl/"));
    }
}
