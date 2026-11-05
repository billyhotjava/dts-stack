package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.config.GovernanceProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** PostgreSQL projection adapter for the platform-global model governance policy. */
@Component
public class JdbcModelGovernancePolicyAdapter implements ModelGovernancePolicyPort {

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    private GovernanceProperties governanceProperties = new GovernanceProperties();

    public JdbcModelGovernancePolicyAdapter(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Policy resolve() {
        try {
            Policy policy = jdbcTemplate
                .query(
                    """
                    select standard_coverage, quality_gate
                      from modeling_platform_governance_policy
                     where policy_key = 'PLATFORM_DEFAULT'
                    """,
                    (row, rowNumber) ->
                        Policy.available(
                            StandardCoverage.valueOf(row.getString("standard_coverage")),
                            QualityGate.valueOf(row.getString("quality_gate"))
                        )
                )
                .stream()
                .findFirst()
                .orElseGet(() -> Policy.unavailable("PLATFORM_MODEL_GOVERNANCE_POLICY_NOT_FOUND"));
            return governanceProperties.isRelaxed() && policy.available()
                ? Policy.available(StandardCoverage.NONE, QualityGate.ADVISORY, policy.qualityEvidenceMaxAgeSeconds())
                : policy;
        } catch (RuntimeException unavailable) {
            return Policy.unavailable("PLATFORM_MODEL_GOVERNANCE_POLICY_UNREADABLE");
        }
    }
}
