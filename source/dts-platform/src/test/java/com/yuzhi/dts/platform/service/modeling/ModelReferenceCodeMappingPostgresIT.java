package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named="DTS_F3_PG_URL",matches=".+")
class ModelReferenceCodeMappingPostgresIT {
    @BeforeAll static void requireIsolatedDatabase() { assertThat(System.getenv("DTS_F3_PG_URL")).contains("/f3_"); }
    @Test void mappingPoliciesKeepTextCodesAndDistinguishMissingFromUnmatchedWithoutDisclosingInput() throws Exception {
        try(Connection connection=DriverManager.getConnection(System.getenv("DTS_F3_PG_URL"),System.getenv("DTS_F3_PG_USER"),System.getenv("DTS_F3_PG_PASSWORD"))) {
            connection.setReadOnly(true);
            String strict=ModelReferenceCodeMappingTest.rule("FAIL","FAIL");
            assertThat(map(connection,"A",strict)).isEqualTo("001");
            assertThat(map(connection,"B",strict)).isEqualTo("010");
            SQLException missing=catchThrowableOfType(()->map(connection,null,strict),SQLException.class);
            assertThat((Throwable)missing).isNotNull();assertThat(missing.getMessage()).contains("DTS_REFERENCE_CODE_MISSING_0");
            String sensitive="PRIVATE_UNMAPPED_123";
            SQLException unmatched=catchThrowableOfType(()->map(connection,sensitive,strict),SQLException.class);
            assertThat((Throwable)unmatched).isNotNull();assertThat(unmatched.getMessage()).contains("DTS_REFERENCE_CODE_UNMATCHED_").doesNotContain(sensitive);
            String explicitNull=ModelReferenceCodeMappingTest.rule("NULL","NULL");
            assertThat(map(connection,sensitive,explicitNull)).isNull();assertThat(map(connection,null,explicitNull)).isNull();
        }
    }
    private static String map(Connection connection,String raw,String rule) throws Exception {
        try(var query=connection.prepareStatement("select "+ModelReferenceCodeMapping.render("cast(? as text)",rule,"varchar(3)"))) {
            query.setQueryTimeout(5);query.setString(1,raw);
            try(var rows=query.executeQuery()) { assertThat(rows.next()).isTrue();return rows.getString(1); }
        }
    }
}
