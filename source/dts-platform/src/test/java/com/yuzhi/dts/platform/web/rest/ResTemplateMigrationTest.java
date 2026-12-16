package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class ResTemplateMigrationTest {
    @ParameterizedTest
    @ValueSource(strings = {"fresh", "referenced", "custom"})
    @EnabledIfEnvironmentVariable(named = "RES_TEST_JDBC_URL", matches = "jdbc:postgresql://127[.]0[.]0[.]1:.*")
    void retiresOnlyBuiltinAndPreservesReferences(String mode) throws Exception {
        var data = new DriverManagerDataSource(System.getenv("RES_TEST_JDBC_URL"));
        var db = new JdbcTemplate(data);
        String schema = "res_tpl_" + UUID.randomUUID().toString().replace("-", "");
        db.execute("CREATE SCHEMA " + schema);
        data.setSchema(schema);
        try {
            var change = new SpringLiquibase();
            change.setDataSource(data);
            change.setDefaultSchema(schema);
            String base = "classpath:config/liquibase/changelog/";
            change.setChangeLog(base + "20260405_03_gov_indicator_template.xml");
            change.afterPropertiesSet();
            db.execute("CREATE TABLE gov_indicator_definition(template_id uuid REFERENCES gov_indicator_template(id))");
            change.setChangeLog(base + "20261215_01_wind_design_indicator_template.xml");
            change.afterPropertiesSet();
            assertThat(db.queryForObject("SELECT count(*) FROM gov_indicator_template", Integer.class)).isOne();
            if (mode.equals("referenced")) db.execute("INSERT INTO gov_indicator_definition SELECT id FROM gov_indicator_template");
            if (mode.equals("custom")) db.execute("UPDATE gov_indicator_template SET builtin=false");
            change.setChangeLog(base + "20261216_02_remove_wind_indicator.xml");
            change.afterPropertiesSet();
            change.afterPropertiesSet();
            assertThat(db.queryForObject("SELECT count(*) FROM gov_indicator_template", Integer.class))
                .isEqualTo(mode.equals("fresh") ? 0 : 1);
            assertThat(db.queryForObject("SELECT count(*) FROM gov_indicator_template WHERE enabled", Integer.class))
                .isEqualTo(mode.equals("custom") ? 1 : 0);
        } finally {
            db.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }
}
