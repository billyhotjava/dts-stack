package com.yuzhi.dts.platform.service.ops;

import static com.yuzhi.dts.platform.security.AuthoritiesConstants.ADMIN;
import static com.yuzhi.dts.platform.security.AuthoritiesConstants.DEPT_DATA_OWNER;
import static com.yuzhi.dts.platform.security.AuthoritiesConstants.INST_DATA_OWNER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.AirflowProperties;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionHealthRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionHealthRepository.RunScope;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentity;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityException;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import com.yuzhi.dts.platform.service.etl.AirflowClient.AirflowApiException;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanApplicationService;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanAuthorizationGuard;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.WarehousePlanHeader;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanOperationsReadAdapter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.web.server.ResponseStatusException;

class ModelRunReadServiceTest {

    private static final UUID BINDING = UUID.fromString("20000000-0000-0000-0000-000000000002");
    private static final UUID PLAN = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID GROUP = UUID.fromString("30000000-0000-0000-0000-000000000003");
    private static final String DAG = "dts_plan_20000000000000000000000000000002";
    private static final String RUN = "scheduled__2026-07-28T08:00:00+00:00";
    private static final String DIRECTORY_ID = "operator-id";

    private final PlanExecutionHealthRepository repository = mock(PlanExecutionHealthRepository.class);
    private final AdminDirectoryGateway directory = mock(AdminDirectoryGateway.class);
    private final WarehousePlanApplicationService plans = mock(WarehousePlanApplicationService.class);
    private final AirflowClient airflow = mock(AirflowClient.class);

    private final ModelRunReadService service = new ModelRunReadService(
        repository,
        new ModelingIdentityService(directory),
        new WarehousePlanOperationsReadAdapter(
            plans, new WarehousePlanActorProvider(), new WarehousePlanAuthorizationGuard(directory), "tenant-a"
        ),
        airflow, new AirflowProperties(), "tenant-a"
    );

    @BeforeEach
    void setUp() {
        var authorities = List.<GrantedAuthority>of(new SimpleGrantedAuthority(DEPT_DATA_OWNER));
        var principal = new DefaultOAuth2AuthenticatedPrincipal("operator", Map.of("directory_user_id", DIRECTORY_ID), authorities);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, authorities));
        directoryUser("FIN", DEPT_DATA_OWNER);
        var plan = mock(WarehousePlanHeader.class);
        when(plan.ownerDepartmentId()).thenReturn("FIN");
        when(plans.get("tenant-a", PLAN)).thenReturn(plan);
    }

    @AfterEach
    void clearIdentity() {
        SecurityContextHolder.clearContext();
    }

    private void directoryUser(String department, String role) {
        when(directory.currentModelingUser(DIRECTORY_ID)).thenReturn(
            new ModelingUser(DIRECTORY_ID, "operator", "Operator", department, null, List.of(role), true, null)
        );
    }

    @Test
    void findsAnAirflowRunWithoutAnOpsRowOrPlatformDispatch() {
        when(repository.findRunScope("tenant-a", BINDING, DAG, RUN))
            .thenReturn(Optional.of(new RunScope(PLAN, null, null, null)));
        when(airflow.getDagRun(DAG, RUN)).thenReturn(Optional.of(Map.of(
            "state", "failed", "start_date", "2026-07-28T08:00:05Z", "end_date", "2026-07-28T08:00:08Z"
        )));
        when(airflow.readTaskInstanceLog(DAG, RUN, "dbt_build", 2)).thenReturn("failed step on second attempt");

        var result = service.instance(DAG, RUN);

        assertThat(result.externalRunId()).isEqualTo(RUN);
        assertThat(result.status()).isEqualTo("failed");
        assertThat(result.platformStatus()).isEqualTo("UNKNOWN");
        assertThat(result.durationMs()).isEqualTo(3_000L);
        assertThat(service.log(DAG, RUN, "dbt_build", 2)).isEqualTo("failed step on second attempt");
        assertThat(ModelingIdentity.optional()).isEmpty();
    }

    @Test
    void keepsTheSubmittedRunWhenAirflowHasNotExposedItYet() {
        when(repository.findRunScope("tenant-a", BINDING, DAG, RUN))
            .thenReturn(Optional.of(new RunScope(PLAN, GROUP, "SUBMITTED", null)));
        when(airflow.getDagRun(DAG, RUN)).thenReturn(Optional.empty());

        var result = service.instance(DAG, RUN);

        assertThat(result.id()).isEqualTo(GROUP.toString());
        assertThat(result.status()).isEqualTo("SUBMITTED");
        assertThat(result.startedAt()).isNull();
    }

    @Test
    void deniesCrossDepartmentReadsThroughBothEntryPointsBeforeCallingAirflow() {
        directoryUser("OTHER", DEPT_DATA_OWNER);
        when(repository.findRunScope("tenant-a", BINDING, DAG, RUN))
            .thenReturn(Optional.of(new RunScope(PLAN, GROUP, "SUBMITTED", null)));
        when(repository.findRunScope("tenant-a", BINDING, DAG, null))
            .thenReturn(Optional.of(new RunScope(PLAN, null, null, null)));

        assertThat(catchThrowableOfType(ResponseStatusException.class, () -> service.instance(DAG, RUN)).getStatusCode())
            .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(catchThrowableOfType(ResponseStatusException.class, () -> service.tasks(DAG, RUN)).getStatusCode())
            .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(catchThrowableOfType(ResponseStatusException.class, () -> service.log(DAG, RUN, "dbt_run", 1)).getStatusCode())
            .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(catchThrowableOfType(ResponseStatusException.class, () -> service.requireDagAccess(DAG)).getStatusCode())
            .isEqualTo(HttpStatus.NOT_FOUND);
        verifyNoInteractions(airflow);
    }

    @Test
    void acceptsInstituteReleaseDutyAndShowsConfirmedCancellation() {
        directoryUser("OTHER", INST_DATA_OWNER);
        when(repository.findRunScope("tenant-a", BINDING, DAG, RUN))
            .thenReturn(Optional.of(new RunScope(PLAN, GROUP, "FAILED", "MODEL_RUN_CANCELLED")));
        when(airflow.getDagRun(DAG, RUN)).thenReturn(Optional.of(Map.of("state", "failed")));

        assertThat(service.instance(DAG, RUN).status()).isEqualTo("CANCELLED");
    }

    @Test
    void honorsTheCurrentDirectoryDutyOverTheSessionRole() {
        directoryUser("FIN", ADMIN);

        assertThat(catchThrowableOfType(ResponseStatusException.class, () -> service.instance(DAG, RUN)).getStatusCode())
            .isEqualTo(HttpStatus.FORBIDDEN);
        verifyNoInteractions(repository, airflow);
    }

    @Test
    void requiresAnAuthenticatedDirectoryIdentity() {
        SecurityContextHolder.clearContext();

        var error = catchThrowableOfType(ModelingIdentityException.class, () -> service.instance(DAG, RUN));
        assertThat(error.status()).isEqualTo(401);
        verifyNoInteractions(repository, airflow);
    }

    @Test
    void upstreamErrorsStayDistinctFromAnEmptyRun() {
        when(repository.findRunScope("tenant-a", BINDING, DAG, RUN))
            .thenReturn(Optional.of(new RunScope(PLAN, null, null, null)));
        when(airflow.getDagRun(DAG, RUN)).thenReturn(Optional.empty());
        assertThat(service.instance(DAG, RUN)).isNull();

        var failure = new AirflowApiException("upstream failure", 500, null);
        when(airflow.readTaskInstances(DAG, RUN)).thenThrow(failure);
        var error = catchThrowableOfType(ResponseStatusException.class, () -> service.tasks(DAG, RUN));
        assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(error).hasCause(failure);
    }
}
