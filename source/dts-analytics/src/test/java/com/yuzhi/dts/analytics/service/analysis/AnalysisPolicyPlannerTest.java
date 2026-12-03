package com.yuzhi.dts.analytics.service.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.service.PlatformPermissionClient;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AnalysisPolicyPlannerTest {

    private final AnalysisPolicyPlanner planner = new AnalysisPolicyPlanner();

    @Test
    void policyHashAndDepartmentPredicateAreActorScoped() {
        AnalyticsUser actor = new AnalyticsUser();
        actor.setId(7L);
        actor.setActive(true);
        GovernedAnalysisDatasetContract contract = contract("DATA_INTERNAL", List.of("rls:department:dept_code"));

        AnalysisPolicyPlanner.PolicyPlan left = planner.plan(actor, new AnalysisRequestContext("D1", "INTERNAL", "ROLE_ANALYST", "r1", "/api/analysis/1/query", null), contract);
        AnalysisPolicyPlanner.PolicyPlan right = planner.plan(actor, new AnalysisRequestContext("D2", "INTERNAL", "ROLE_ANALYST", "r2", "/api/analysis/1/query", null), contract);

        assertThat(left.rowPredicates()).containsExactly(new AnalysisSqlCompiler.RowPredicate("dept_code", "EQ", List.of("D1")));
        assertThat(left.policyContextHash()).isNotEqualTo(right.policyContextHash());
    }

    @Test
    void doesNotBlockOnOptionalDatasetClassificationAndExpandsMultiDeptPredicate() {
        AnalyticsUser actor = new AnalyticsUser();
        actor.setId(7L);
        actor.setActive(true);

        AnalysisPolicyPlanner.PolicyPlan plan = planner.plan(
            actor,
            new AnalysisRequestContext("D1,D2", null, "ROLE_ANALYST", "r1", "/api/analysis/1/query", null),
            contract("DATA_SECRET", List.of("rls:department:dept_code"))
        );

        assertThat(plan.rowPredicates()).containsExactly(
            new AnalysisSqlCompiler.RowPredicate("dept_code", "IN", List.of("D1", "D2"))
        );
    }

    @Test
    void pullsPlatformSqlPredicatesAndSkipsWhenBypassed() {
        PlatformPermissionClient client = mock(PlatformPermissionClient.class);
        AnalysisPolicyPlanner platformPlanner = new AnalysisPolicyPlanner(client, true);
        GovernedAnalysisDatasetContract contract = contract("DATA_INTERNAL", List.of());

        AnalyticsUser analyst = new AnalyticsUser();
        analyst.setId(7L);
        analyst.setPlatformUsername("alice");
        analyst.setActive(true);

        when(client.sourceReadPolicy(
            eq("alice"), eq("ROLE_EMPLOYEE"), eq("D1"), eq("INTERNAL"), eq(contract.datasetId().toString()), eq("DATA_INTERNAL")
        )).thenReturn(new PlatformPermissionClient.SourcePolicy(
            true,
            true,
            List.of("region = 'NORTH'"),
            List.of("phone"),
            Map.of("phone", "MASK_PHONE"),
            false,
            "platform-row-filter+masking",
            "READY"
        ));

        AnalysisPolicyPlanner.PolicyPlan restricted = platformPlanner.plan(
            analyst,
            new AnalysisRequestContext("D1", "INTERNAL", "ROLE_EMPLOYEE", "r1", "/api/analysis/1/query", null),
            contract
        );
        assertThat(restricted.sqlPredicates()).containsExactly("region = 'NORTH'");
        assertThat(restricted.sourcePolicy()).isNotNull();
        assertThat(restricted.sourcePolicy().maskingStrategies()).containsEntry("phone", "MASK_PHONE");

        when(client.sourceReadPolicy(
            eq("alice"), eq("ROLE_INST_DATA_OWNER"), eq("D1"), eq("CONFIDENTIAL"), eq(contract.datasetId().toString()), eq("DATA_INTERNAL")
        )).thenReturn(new PlatformPermissionClient.SourcePolicy(
            true,
            true,
            List.of("region = 'NORTH'"),
            List.of("phone"),
            Map.of("phone", "MASK_PHONE"),
            true,
            "platform-permission",
            "READY"
        ));

        AnalysisPolicyPlanner.PolicyPlan bypassed = platformPlanner.plan(
            analyst,
            new AnalysisRequestContext("D1", "CONFIDENTIAL", "ROLE_INST_DATA_OWNER", "r2", "/api/analysis/1/query", null),
            contract
        );
        assertThat(bypassed.sqlPredicates()).isEmpty();
        assertThat(bypassed.sourcePolicy().bypassed()).isTrue();
    }

    @Test
    void failsClosedWhenPlatformPolicyDeniesDataset() {
        PlatformPermissionClient client = mock(PlatformPermissionClient.class);
        AnalysisPolicyPlanner platformPlanner = new AnalysisPolicyPlanner(client, true);
        GovernedAnalysisDatasetContract contract = contract("DATA_SECRET", List.of());

        AnalyticsUser analyst = new AnalyticsUser();
        analyst.setId(8L);
        analyst.setPlatformUsername("bob");
        analyst.setActive(true);

        when(client.sourceReadPolicy(eq("bob"), any(), any(), any(), eq(contract.datasetId().toString()), any()))
            .thenReturn(PlatformPermissionClient.SourcePolicy.denied());

        assertThatThrownBy(() -> platformPlanner.plan(
            analyst,
            new AnalysisRequestContext("D2", "PUBLIC", "ROLE_EMPLOYEE", "r3", "/api/analysis/1/query", null),
            contract
        )).isInstanceOf(AnalysisForbiddenException.class);
    }

    @Test
    void failsClosedWhenPlatformPolicyUnavailableNotResolvedOrUserUnidentified() {
        PlatformPermissionClient client = mock(PlatformPermissionClient.class);
        AnalysisPolicyPlanner platformPlanner = new AnalysisPolicyPlanner(client, true);
        GovernedAnalysisDatasetContract contract = contract("DATA_INTERNAL", List.of());

        AnalyticsUser anonymous = new AnalyticsUser();
        anonymous.setId(9L);
        anonymous.setActive(true);
        assertThatThrownBy(() -> platformPlanner.plan(
            anonymous,
            new AnalysisRequestContext("D1", "INTERNAL", "ROLE_EMPLOYEE", "r4", "/api/analysis/1/query", null),
            contract
        )).isInstanceOf(AnalysisForbiddenException.class);

        AnalyticsUser analyst = new AnalyticsUser();
        analyst.setId(10L);
        analyst.setPlatformUsername("carol");
        analyst.setActive(true);

        when(client.sourceReadPolicy(eq("carol"), any(), any(), any(), eq(contract.datasetId().toString()), any()))
            .thenReturn(PlatformPermissionClient.SourcePolicy.unavailable());
        assertThatThrownBy(() -> platformPlanner.plan(
            analyst,
            new AnalysisRequestContext("D1", "INTERNAL", "ROLE_EMPLOYEE", "r5", "/api/analysis/1/query", null),
            contract
        )).isInstanceOf(AnalysisForbiddenException.class);

        when(client.sourceReadPolicy(eq("carol"), any(), any(), any(), eq(contract.datasetId().toString()), any()))
            .thenReturn(PlatformPermissionClient.SourcePolicy.notResolved());
        assertThatThrownBy(() -> platformPlanner.plan(
            analyst,
            new AnalysisRequestContext("D1", "INTERNAL", "ROLE_EMPLOYEE", "r6", "/api/analysis/1/query", null),
            contract
        )).isInstanceOf(AnalysisForbiddenException.class);
    }

    private GovernedAnalysisDatasetContract contract(String classification, List<String> policyRefs) {
        return new GovernedAnalysisDatasetContract(
            UUID.randomUUID(),
            1,
            "PUBLISHED",
            UUID.randomUUID(),
            "select dept_code from ads_demo",
            List.of(new GovernedAnalysisDatasetContract.Dimension("dept_code", "部门", "text", List.of(), null, List.of("EQ"))),
            List.of(),
            List.of(),
            policyRefs,
            classification,
            "r1",
            "checksum"
        );
    }
}
