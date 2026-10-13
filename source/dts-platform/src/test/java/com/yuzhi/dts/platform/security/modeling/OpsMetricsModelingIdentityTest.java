package com.yuzhi.dts.platform.security.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.infra.InfraExternalRunLog;
import com.yuzhi.dts.platform.repository.governance.GovQualityRunRepository;
import com.yuzhi.dts.platform.repository.infra.InfraExternalRunLogRepository;
import com.yuzhi.dts.platform.repository.ops.OpsBackfillRequestRepository;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import com.yuzhi.dts.platform.service.ops.OpsService;
import com.yuzhi.dts.platform.service.ops.WarehousePlanOperationsReadPort;
import com.yuzhi.dts.platform.service.ops.WarehousePlanOperationsReadPort.WarehousePlanProjection;
import com.yuzhi.dts.platform.web.rest.ModelingIdentityExceptionHandler;
import com.yuzhi.dts.platform.web.rest.OpsResource;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class OpsMetricsModelingIdentityTest {
    private static final UUID PLAN_A = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID PLAN_B = UUID.fromString("10000000-0000-0000-0000-000000000002");
    private static final String URL = "/api/ops/metrics/dev-center";
    private final AdminDirectoryGateway directory = mock(AdminDirectoryGateway.class);
    private final ModelingIdentityService identities = new ModelingIdentityService(directory);
    private final InfraExternalRunLogRepository runs = mock(InfraExternalRunLogRepository.class);
    private final WarehousePlanOperationsReadPort plans = mock(WarehousePlanOperationsReadPort.class);

    @BeforeEach
    void setup() {
        authenticate(true, "ROLE_INST_DATA_OWNER");
        when(directory.currentModelingUser("stable-id")).thenReturn(user("ROLE_DEPT_DATA_OWNER", true));
        when(runs.findForMetrics(any(), any(), any(), any(), any(), any())).thenReturn(List.of(run(PLAN_A)));
        when(plans.listPlans()).thenAnswer(invocation -> List.of(
            new WarehousePlanProjection(PLAN_A, "A 部门规划", "dept-a", "DESIGNING"),
            new WarehousePlanProjection(PLAN_B, "B 部门规划", "dept-b", "DESIGNING")
        ).stream().filter(plan -> ModelingIdentity.department(plan.ownerDepartmentId())).toList());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        ModelingIdentity.set(null);
    }

    @ParameterizedTest
    @CsvSource({
        "ROLE_DEPT_DATA_OWNER,false", "ROLE_DEPT_LEADER,false", "ROLE_INST_DATA_OWNER,true",
        "ROLE_INST_LEADER,true", "ROLE_ADMIN,true", "ROLE_OP_ADMIN,true"
    })
    void readsVisiblePlansWithCurrentDirectoryFactsAndRestoresContext(String role, boolean institute) throws Exception {
        authenticate(true, "ROLE_EMPLOYEE"); // Session roles and department are deliberately stale.
        var previous = SecurityContextHolder.getContext();
        when(directory.currentModelingUser("stable-id")).thenReturn(user(role, true));
        when(runs.findForMetrics(any(), any(), any(), any(), any(), any())).thenReturn(List.of(run(PLAN_A), run(PLAN_B)));
        when(plans.listPlans()).thenAnswer(invocation -> {
            var current = ModelingIdentity.current();
            assertThat(current.id()).isEqualTo("stable-id");
            assertThat(current.deptCode()).isEqualTo("dept-a");
            assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities())
                .extracting("authority").containsExactly(role);
            assertThat(ModelingIdentity.department("dept-b")).isEqualTo(institute);
            return List.of(
                new WarehousePlanProjection(PLAN_A, "A 部门规划", "dept-a", "DESIGNING"),
                new WarehousePlanProjection(PLAN_B, "B 部门规划", "dept-b", "DESIGNING")
            ).stream().filter(plan -> ModelingIdentity.department(plan.ownerDepartmentId())).toList();
        });
        mvc().perform(get(URL)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.availablePlans.length()").value(institute ? 2 : 1))
            .andExpect(jsonPath("$.data.availablePlans[0].name").value("A 部门规划"))
            .andExpect(jsonPath("$.data.topFailures[*].planName").value(hasItem("A 部门规划")));
        verify(directory).currentModelingUser("stable-id");
        assertThat(ModelingIdentity.optional()).isEmpty();
        assertThat(SecurityContextHolder.getContext()).isSameAs(previous);
    }

    @ParameterizedTest
    @ValueSource(strings = { "ROLE_EMPLOYEE", "ROLE_USER" })
    void operationsViewerKeepsMetricsWithoutReusingRevokedModelingPrivileges(String role) throws Exception {
        when(directory.currentModelingUser("stable-id")).thenReturn(user(role, true));
        mvc().perform(get(URL)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.summary.totalRuns").value(1))
            .andExpect(jsonPath("$.data.availablePlans").isEmpty());
        verify(directory).currentModelingUser("stable-id");
        verifyNoInteractions(plans);
        assertThat(ModelingIdentity.optional()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = { "missing-id", "anonymous", "username-only", "unauthenticated" })
    void doesNotInferTrustedDirectoryIdentityFromOtherSessionValues(String kind) throws Exception {
        if (kind.equals("missing-id")) authenticate(false, "ROLE_INST_DATA_OWNER");
        else if (kind.equals("anonymous")) SecurityContextHolder.clearContext();
        else if (kind.equals("username-only")) SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("stable-id", null, List.of(new SimpleGrantedAuthority("ROLE_INST_DATA_OWNER"))));
        else SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("stable-id", null));
        mvc().perform(get(URL)).andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("MODELING_REAUTHENTICATION_REQUIRED"));
        verifyNoInteractions(directory, plans);
    }

    @ParameterizedTest
    @CsvSource({ "disabled,401,MODELING_IDENTITY_INACTIVE", "unavailable,503,MODELING_IDENTITY_UNAVAILABLE" })
    void identityFailuresKeepTheirHttpStatusAndNeverReadPlans(String kind, int status, String code) throws Exception {
        var previous = SecurityContextHolder.getContext();
        if (kind.equals("disabled")) when(directory.currentModelingUser("stable-id")).thenReturn(user("ROLE_DEPT_DATA_OWNER", false));
        else when(directory.currentModelingUser("stable-id")).thenThrow(new IllegalStateException("directory offline"));
        mvc().perform(get(URL)).andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code));
        verifyNoInteractions(plans);
        assertThat(ModelingIdentity.optional()).isEmpty();
        assertThat(SecurityContextHolder.getContext()).isSameAs(previous);
    }

    @ParameterizedTest
    @CsvSource({ "503,MODELING_IDENTITY_UNAVAILABLE", "403,PLAN_READ_DENIED" })
    void unrelatedIdentityErrorsFromPlanReadAreNotSilentlyDowngraded(int status, String code) throws Exception {
        var previous = SecurityContextHolder.getContext();
        when(plans.listPlans()).thenAnswer(invocation -> {
            assertThat(ModelingIdentity.current().id()).isEqualTo("stable-id");
            throw new ModelingIdentityException(status, code, "plan read failed");
        });
        mvc().perform(get(URL)).andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code));
        assertThat(ModelingIdentity.optional()).isEmpty();
        assertThat(SecurityContextHolder.getContext()).isSameAs(previous);
    }

    @Test
    void planStorageFailureRestoresIdentityAndRemainsAFailure() {
        var previous = SecurityContextHolder.getContext();
        var failure = new IllegalStateException("plan storage unavailable");
        when(plans.listPlans()).thenAnswer(invocation -> {
            assertThat(ModelingIdentity.current().id()).isEqualTo("stable-id");
            throw failure;
        });
        assertThatThrownBy(() -> service().devCenterMetrics(7, null, null, null, null, null)).isSameAs(failure);
        assertThat(ModelingIdentity.optional()).isEmpty();
        assertThat(SecurityContextHolder.getContext()).isSameAs(previous);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void nestedScopeRestoresTheOuterIdentityAfterSuccessOrFailure(boolean fail) {
        var previous = SecurityContextHolder.getContext();
        var outer = new ModelingUser("stable-id", "old", "Old", "dept-old", "旧部门", List.of("ROLE_EMPLOYEE"), true, "GENERAL");
        ModelingIdentity.set(outer);
        var failure = new IllegalStateException("read failure");
        when(plans.listPlans()).thenAnswer(invocation -> {
            assertThat(ModelingIdentity.current().deptCode()).isEqualTo("dept-a");
            if (fail) throw failure;
            return List.of();
        });
        if (fail) assertThatThrownBy(() -> service().devCenterMetrics(7, null, null, null, null, null)).isSameAs(failure);
        else service().devCenterMetrics(7, null, null, null, null, null);
        assertThat(ModelingIdentity.current()).isSameAs(outer);
        assertThat(SecurityContextHolder.getContext()).isSameAs(previous);
    }

    @Test
    void rechecksDirectoryRolesOnTheNextMetricsRequest() {
        when(directory.currentModelingUser("stable-id")).thenReturn(user("ROLE_DEPT_DATA_OWNER", true), user("ROLE_EMPLOYEE", true));
        assertThat((List<?>) service().devCenterMetrics(7, null, null, null, null, null).get("availablePlans")).hasSize(1);
        assertThat((List<?>) service().devCenterMetrics(7, null, null, null, null, null).get("availablePlans")).isEmpty();
        verify(directory, times(2)).currentModelingUser("stable-id");
        verify(plans).listPlans();
    }

    @Test
    void visiblePlanWithNoAttributedRunsRemainsSelectableWithoutInventingHistory() throws Exception {
        var historical = run(null);
        when(runs.findForMetrics(any(), any(), any(), any(), any(), any())).thenReturn(List.of(historical));
        mvc().perform(get(URL)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.availablePlans[0].id").value(PLAN_A.toString()))
            .andExpect(jsonPath("$.data.availablePlans[0].runCount").value(0))
            .andExpect(jsonPath("$.data.topFailures[0].planName").isEmpty());
        mvc().perform(get(URL).param("planId", PLAN_A.toString())).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.summary.totalRuns").value(0))
            .andExpect(jsonPath("$.data.availablePlans[0].id").value(PLAN_A.toString()));
    }

    @Test
    void filteringAnInvisiblePlanNeverAddsItToTheGrantedOptions() throws Exception {
        mvc().perform(get(URL).param("planId", PLAN_B.toString())).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.summary.totalRuns").value(0))
            .andExpect(jsonPath("$.data.availablePlans.length()").value(1))
            .andExpect(jsonPath("$.data.availablePlans[0].id").value(PLAN_A.toString()));
    }

    @Test
    void otherOperationsReadsDoNotRequireModelingIdentity() {
        SecurityContextHolder.clearContext();
        var service = service();
        assertThat(service.overview()).containsEntry("totalRuns", 0L);
        assertThat(service.listInstances(null, null, null, 10)).isEmpty();
        assertThat(service.listAlerts(10)).isEmpty();
        assertThat(service.listBackfills()).isEmpty();
        verifyNoInteractions(directory, plans);
    }

    private OpsService service() {
        return new OpsService(runs, mock(GovQualityRunRepository.class), plans, mock(OpsBackfillRequestRepository.class), mock(AirflowClient.class), new ObjectMapper(), identities);
    }

    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new OpsResource(service(), mock(AuditService.class)))
            .setControllerAdvice(new ModelingIdentityExceptionHandler()).build();
    }

    private ModelingUser user(String role, boolean enabled) {
        return new ModelingUser("stable-id", "alice", "Alice", "dept-a", "甲部门", List.of(role), enabled, "GENERAL");
    }

    private InfraExternalRunLog run(UUID planId) {
        var run = new InfraExternalRunLog();
        run.setArtifactId(planId);
        run.setArtifactName("task");
        run.setEntryKey("dbt");
        run.setStatus("FAILED");
        run.setStartedAt(Instant.now());
        return run;
    }

    private void authenticate(boolean stableId, String role) {
        java.util.Collection<org.springframework.security.core.GrantedAuthority> roles = List.of(new SimpleGrantedAuthority(role));
        Map<String, Object> attributes = stableId
            ? Map.of("sub", "old-subject", "directory_user_id", "stable-id", "dept_code", "dept-old")
            : Map.of("sub", "stable-id");
        var principal = new DefaultOAuth2AuthenticatedPrincipal("old-user", attributes, roles);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, roles));
    }
}
