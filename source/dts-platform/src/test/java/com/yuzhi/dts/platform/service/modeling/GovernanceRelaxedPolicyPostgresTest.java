package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.service.modeling.ModelGovernancePolicyPort.QualityGate;
import com.yuzhi.dts.platform.service.modeling.ModelGovernancePolicyPort.StandardCoverage;
import com.yuzhi.dts.platform.service.modeling.imports.support.ImportDbFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.test.util.ReflectionTestUtils;

/** The effective mode is a read projection over the unchanged historical platform policy. */
@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class GovernanceRelaxedPolicyPostgresTest {

    @Test
    void modeChangesNeverRewriteThePersistedPolicyOrItsAudit() throws Exception {
        try (ImportDbFixture database = new ImportDbFixture()) {
            database.migrate("20260811_01_platform_model_governance_policy.xml");
            database.migrate("20260811_02_seed_platform_model_governance_policy.xml");
            String policySql = "select * from modeling_platform_governance_policy where policy_key = 'PLATFORM_DEFAULT'";
            var stored = database.jdbc.queryForMap(policySql);
            assertThat(stored).containsEntry("standard_coverage", "KEY_AND_MEASURE")
                .containsEntry("quality_gate", "BLOCKING").containsEntry("revision", 1);

            GovernanceProperties properties = new GovernanceProperties();
            properties.setRelaxed(true);
            JdbcModelGovernancePolicyAdapter adapter = new JdbcModelGovernancePolicyAdapter(database.jdbc);
            ReflectionTestUtils.setField(adapter, "governanceProperties", properties);
            var relaxed = adapter.resolve();
            assertThat(relaxed.available()).isTrue();
            assertThat(relaxed.standardCoverage()).isEqualTo(StandardCoverage.NONE);
            assertThat(relaxed.qualityGate()).isEqualTo(QualityGate.ADVISORY);
            assertThat(database.jdbc.queryForMap(policySql)).isEqualTo(stored);

            properties.setRelaxed(false);
            var strict = adapter.resolve();
            assertThat(strict.available()).isTrue();
            assertThat(strict.standardCoverage()).isEqualTo(StandardCoverage.KEY_AND_MEASURE);
            assertThat(strict.qualityGate()).isEqualTo(QualityGate.BLOCKING);
            assertThat(database.jdbc.queryForMap(policySql)).isEqualTo(stored);
        }
    }
}
