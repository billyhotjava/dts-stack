package com.yuzhi.dts.ingestion.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.*;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class IngestionResourceAdmissionTest {
    private final ObjectMapper json = new ObjectMapper();
    private final EntityManager entity = mock(EntityManager.class);
    private final IngestionExecutionRepository executions = mock(IngestionExecutionRepository.class);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final IngestionResourceAdmission service = new IngestionResourceAdmission(entity, executions, json, metrics, 8, 20, 30);

    private IngestionResourceAdmission.Spec spec(long task, String source, int taskLimit, int sourceLimit,
        String project, int projectLimit, String target, boolean exclusive) {
        return new IngestionResourceAdmission.Spec(task, source, project, taskLimit, sourceLimit, projectLimit,
            Set.of(target), exclusive, 1);
    }
    @Test void appendCanShareATargetWhileReplacementCannot() {
        var append = spec(1,"s1",2,0,"p",0,"db|ods.orders",false);
        var parallel = spec(2,"s2",2,0,"p",0,"db|ods.orders",false);
        assertThat(IngestionResourceAdmission.blocked(append,List.of(parallel),8)).isNull();
        var replace = spec(2,"s2",2,0,"p",0,"db|ods.orders",true);
        assertThat(IngestionResourceAdmission.blocked(append,List.of(replace),8)).startsWith("SHARED_TARGET_CONFLICT");
        assertThat(IngestionResourceAdmission.blocked(replace,List.of(append),8)).startsWith("SHARED_TARGET_CONFLICT");
    }
    @Test void registeredSourceAndProjectLimitsUseTheStrictestActiveVersion() {
        var requested = spec(1,"source",3,4,"project",4,"db|one",false);
        assertThat(IngestionResourceAdmission.blocked(requested,
            List.of(spec(2,"source",3,1,"other",0,"db|two",false)),8)).startsWith("SOURCE_CONCURRENCY_LIMIT");
        assertThat(IngestionResourceAdmission.blocked(requested,
            List.of(spec(2,"other",3,0,"project",1,"db|two",false)),8)).startsWith("PROJECT_CONCURRENCY_LIMIT");
    }
    @Test void taskQuotaAndServerCapacityAreIndependent() {
        var request=spec(1,"",1,0,"p",0,"db|one",false);
        assertThat(IngestionResourceAdmission.blocked(request,List.of(request),8)).startsWith("TASK_CONCURRENCY_LIMIT");
        assertThat(IngestionResourceAdmission.blocked(request,List.of(request),1)).startsWith("RESOURCE_ACTIVE_LIMIT");
    }
    @Test void unknownTargetExclusivityCoversEveryTableOnTheSameConnection() {
        var replace=spec(1,"",1,0,"p",0,"db|*",true);
        assertThat(IngestionResourceAdmission.blocked(replace,
            List.of(spec(2,"",1,0,"p",0,"db|ods.orders",false)),8)).startsWith("SHARED_TARGET_CONFLICT");
        assertThat(IngestionResourceAdmission.blocked(replace,
            List.of(spec(2,"",1,0,"p",0,"otherdb|ods.orders",false)),8)).isNull();
    }
    private IngestionExecution execution() {
        var task=new IngestionTask(); task.setId(10L); task.setSyncMode("append");
        var run=new IngestionExecution(); run.setTask(task); run.setId(100L); run.setStatus("preparing");
        run.setCreatedAt(Instant.now()); return run;
    }
    @Test void lockContentionQueuesWithoutOccupyingAWorker() {
        Query lock=mock(Query.class); when(entity.createNativeQuery(anyString())).thenReturn(lock);
        when(lock.getSingleResult()).thenReturn(false);
        var run=execution(); run.getTask().setSyncConfig(json.createObjectNode().set("governance",
            json.createObjectNode().put("rejectPolicy","QUEUE")));
        assertThatThrownBy(() -> service.submit(run,run.getTask()))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("RESOURCE_ADMISSION_BUSY");
        verify(executions,never()).findResourceOccupants(any());
    }
    @Test void expiredWaitFailsOnlyTheNeverStartedExecution() {
        var run=execution(); service.observe(run,run.getTask());
        ((com.fasterxml.jackson.databind.node.ObjectNode)run.getAdmissionSnapshot()).put("reserved",false);
        run.setCreatedAt(Instant.now().minusSeconds(60));
        assertThat(service.dispatch(run)).isFalse();
        assertThat(run.getStatus()).isEqualTo("failed");
        assertThat(run.getFailureCategory()).isEqualTo("GOVERNANCE_QUEUE_TIMEOUT");
        verifyNoInteractions(entity);
    }
    @Test void cancellingLegacyRunRemainsAReservationAndDispatchRejectionReleasesOnlyUnclaimedWork() {
        var run=execution(); service.observe(run,run.getTask());
        run.setStatus("cancel_requested"); service.dispatchRejected(run);
        assertThat(run.getAdmissionSnapshot().path("reserved").asBoolean()).isTrue();
        run.setStatus("preparing"); run.setPreparationClaimId(java.util.UUID.randomUUID());
        service.dispatchRejected(run);
        assertThat(run.getAdmissionSnapshot().path("reserved").asBoolean()).isTrue();
        run.setPreparationClaimId(null); service.dispatchRejected(run);
        assertThat(run.getAdmissionSnapshot().path("reserved").asBoolean()).isFalse();
    }
}
