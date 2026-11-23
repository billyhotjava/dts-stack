package com.yuzhi.dts.platform.service.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.AirflowProperties;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionHealthRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionHealthRepository.RunScope;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import com.yuzhi.dts.platform.service.etl.AirflowClient.AirflowApiException;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionHealthService;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class ModelRunReadServiceTest {

    private static final UUID BINDING = UUID.fromString("20000000-0000-0000-0000-000000000002");
    private static final UUID PLAN = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID GROUP = UUID.fromString("30000000-0000-0000-0000-000000000003");
    private static final String DAG = "dts_plan_20000000000000000000000000000002";
    private static final String RUN = "scheduled__2026-07-28T08:00:00+00:00";

    private final PlanExecutionHealthRepository repository = mock(PlanExecutionHealthRepository.class);
    private final PlanExecutionHealthService health = mock(PlanExecutionHealthService.class);
    private final WarehousePlanActorProvider actors = mock(WarehousePlanActorProvider.class);
    private final AirflowClient airflow = mock(AirflowClient.class);

    private final ModelRunReadService service = new ModelRunReadService(
        repository, health, actors, airflow, new AirflowProperties(), "tenant-a"
    );

    @BeforeEach
    void setUp() {
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("operator", "department"));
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
        assertThat(result.durationMs()).isEqualTo(3_000L);
        assertThat(service.log(DAG, RUN, "dbt_build", 2)).isEqualTo("failed step on second attempt");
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
    void deniesCrossPlanReadsBeforeCallingAirflow() {
        when(repository.findRunScope("tenant-a", BINDING, DAG, RUN))
            .thenReturn(Optional.of(new RunScope(PLAN, GROUP, "SUBMITTED", null)));
        doThrow(new PlanExecutionException("FORBIDDEN", "denied", PlanExecutionException.Kind.FORBIDDEN))
            .when(health).requireReadAccess("tenant-a", "operator", PLAN);

        assertThat(catchThrowableOfType(ResponseStatusException.class, () -> service.instance(DAG, RUN)).getStatusCode())
            .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(catchThrowableOfType(ResponseStatusException.class, () -> service.tasks(DAG, RUN)).getStatusCode())
            .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(catchThrowableOfType(ResponseStatusException.class, () -> service.log(DAG, RUN, "dbt_run", 1)).getStatusCode())
            .isEqualTo(HttpStatus.FORBIDDEN);
        verifyNoInteractions(airflow);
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
