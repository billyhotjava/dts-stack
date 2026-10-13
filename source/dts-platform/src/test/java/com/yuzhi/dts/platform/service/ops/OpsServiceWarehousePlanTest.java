package com.yuzhi.dts.platform.service.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.infra.InfraExternalRunLog;
import com.yuzhi.dts.platform.repository.governance.GovQualityRunRepository;
import com.yuzhi.dts.platform.repository.infra.InfraExternalRunLogRepository;
import com.yuzhi.dts.platform.repository.ops.OpsBackfillRequestRepository;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import com.yuzhi.dts.platform.service.ops.WarehousePlanOperationsReadPort.WarehousePlanProjection;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;

class OpsServiceWarehousePlanTest {

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private ModelingIdentityService modelingIdentities(String role) {
        var directory = mock(AdminDirectoryGateway.class);
        java.util.Collection<org.springframework.security.core.GrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_INST_DATA_OWNER"));
        var principal = new DefaultOAuth2AuthenticatedPrincipal("alice", Map.of("sub", "old-subject", "directory_user_id", "stable-id"), authorities);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, authorities));
        when(directory.currentModelingUser("stable-id"))
            .thenReturn(new ModelingUser("stable-id", "alice", "Alice", "FIN", "财务部", List.of(role), true, "GENERAL"));
        return new ModelingIdentityService(directory);
    }

    @Test
    void devCenterMetricsUsesCanonicalWarehousePlanProjection() {
        UUID planId = UUID.fromString("10000000-0000-0000-0000-000000000001");
        InfraExternalRunLogRepository runLogs = mock(InfraExternalRunLogRepository.class);
        WarehousePlanOperationsReadPort warehousePlans = mock(WarehousePlanOperationsReadPort.class);
        InfraExternalRunLog run = new InfraExternalRunLog();
        run.setArtifactId(planId);
        run.setArtifactName("finance_budget_fact");
        run.setEntryKey("dbt");
        run.setStatus("SUCCESS");
        run.setStartedAt(Instant.now());

        when(runLogs.findForMetrics(any(), any(), any(), any(), any(), any())).thenReturn(List.of(run));
        when(warehousePlans.listPlans())
            .thenReturn(List.of(new WarehousePlanProjection(planId, "财务预算规划", "FIN", "DESIGNING")));

        OpsService service = new OpsService(
            runLogs,
            mock(GovQualityRunRepository.class),
            warehousePlans,
            mock(OpsBackfillRequestRepository.class),
            mock(AirflowClient.class),
            new ObjectMapper(),
            modelingIdentities("ROLE_INST_DATA_OWNER")
        );

        Map<String, Object> result = service.devCenterMetrics(7, null, null, null, null, planId);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> availablePlans = (List<Map<String, Object>>) result.get("availablePlans");
        assertThat(availablePlans)
            .containsExactly(
                Map.of(
                    "id",
                    planId,
                    "name",
                    "财务预算规划",
                    "ownerDept",
                    "FIN",
                    "status",
                    "DESIGNING",
                    "runCount",
                    1L
                )
            );
    }

    @Test
    void devCenterMetricsStillReportRunsWhenNoModelingIdentityIsBound() {
        InfraExternalRunLogRepository runLogs = mock(InfraExternalRunLogRepository.class);
        WarehousePlanOperationsReadPort warehousePlans = mock(WarehousePlanOperationsReadPort.class);
        InfraExternalRunLog run = new InfraExternalRunLog();
        run.setArtifactName("finance_budget_fact");
        run.setEntryKey("dbt");
        run.setStatus("SUCCESS");
        run.setStartedAt(Instant.now());

        when(runLogs.findForMetrics(any(), any(), any(), any(), any(), any())).thenReturn(List.of(run));

        OpsService service = new OpsService(
            runLogs,
            mock(GovQualityRunRepository.class),
            warehousePlans,
            mock(OpsBackfillRequestRepository.class),
            mock(AirflowClient.class),
            new ObjectMapper(),
            modelingIdentities("ROLE_EMPLOYEE")
        );

        Map<String, Object> result = service.devCenterMetrics(7, null, null, null, null, null);

        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) result.get("summary");
        assertThat(summary).containsEntry("totalRuns", 1L);
        assertThat((List<?>) result.get("availablePlans")).isEmpty();
        verifyNoInteractions(warehousePlans);
    }
}
