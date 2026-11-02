package com.yuzhi.dts.admin.service.audit;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Reuses the production-entity schema and isolated PostgreSQL lifecycle of the existing query fixture. */
class PlatformAuditCatalogPostgresTest extends AdminAuditQueryPostgresTest {
    @Test void newPlatformMigrationIsRepeatableAndPreservesSiteClassification() throws Exception {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()));
        jdbc.execute("CREATE UNIQUE INDEX IF NOT EXISTS platform_repair_module_key ON audit_module_catalog(source_system,module_key)");
        jdbc.execute("CREATE UNIQUE INDEX IF NOT EXISTS platform_repair_action_key ON audit_action_catalog(source_system,action_code)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS audit_resource_dictionary(resource_key varchar(128) PRIMARY KEY,display_name varchar(128),category varchar(64),enabled boolean,order_value integer,updated_at timestamptz)");
        String sql;
        try(var input=getClass().getClassLoader().getResourceAsStream("config/liquibase/changelog/20261103-01_platform_audit_coverage.xml")) {
            assertThat(input).isNotNull();var xml=new String(input.readAllBytes(),StandardCharsets.UTF_8);sql=xml.substring(xml.indexOf("<![CDATA[")+9,xml.indexOf("]]>"));
        }
        jdbc.execute(sql);jdbc.execute(sql);
        for(String code:java.util.List.of("PLATFORM_MODEL_SPEC_LIST","PLATFORM_MODEL_SUMMARY_QUERY","PLATFORM_SQL_SAVED_QUERY_LIST","PLATFORM_DBT_SYNC_STATUS")) {
            assertThat(jdbc.queryForObject("SELECT operation_kind FROM audit_action_catalog WHERE source_system='platform' AND action_code=?",String.class,code)).isEqualTo("QUERY");
        }
        jdbc.update("UPDATE audit_action_catalog SET module_name='现场人工分类' WHERE source_system='platform' AND action_code='PLATFORM_MODEL_SPEC_LIST'");jdbc.execute(sql);
        assertThat(jdbc.queryForObject("SELECT module_name FROM audit_action_catalog WHERE source_system='platform' AND action_code='PLATFORM_MODEL_SPEC_LIST'",String.class)).isEqualTo("现场人工分类");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_action_catalog WHERE source_system='platform' AND action_code='MODELING_COLUMN_SYNC'",Integer.class)).isEqualTo(1);
    }
}
