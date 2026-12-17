package com.yuzhi.dts.ingestion.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.security.AuthoritiesConstants;
import com.yuzhi.dts.ingestion.security.SecurityUtils;
import com.yuzhi.dts.ingestion.service.etl.IngestionTargetResolver;
import com.yuzhi.dts.ingestion.service.mapper.IngestionExecutionMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class IngestionResourceAdmissionTest {
    private final ObjectMapper json = new ObjectMapper();
    private final EntityManager entity = mock(EntityManager.class);
    private final IngestionExecutionRepository executions = mock(IngestionExecutionRepository.class);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final IngestionResourceAdmission service = new IngestionResourceAdmission(
        entity, executions, json, metrics, 8, 20, 30, 3600, new IngestionTargetResolver()
    );

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    private IngestionResourceAdmission.Spec spec(
        long task, String source, int taskLimit, int sourceLimit,
        String project, int projectLimit, String target, boolean exclusive
    ) {
        return new IngestionResourceAdmission.Spec(
            task, "任务-" + task, "dept-a", 1000L + task,
            source, project, taskLimit, sourceLimit, projectLimit,
            Set.of(target), exclusive, 1
        );
    }

    @Test
    void samePhysicalTableExecutionsAreMutuallyExclusiveRegardlessOfWriteMode() {
        setViewer("dept-a", AuthoritiesConstants.DEPT_DATA_OWNER);
        var append = spec(1, "s1", 2, 0, "p", 0, "db|ods.orders", false);
        var parallel = spec(2, "s2", 2, 0, "p", 0, "db|ods.orders", false);
        String reason = IngestionResourceAdmission.blocked(append, List.of(parallel), 8);
        assertThat(reason)
            .startsWith("INGESTION_SHARED_TARGET_ACTIVE")
            .contains("ods.orders", "任务-2", "#2", "执行 #1002")
            .doesNotContain("或选择排队执行");

        // Same task conflicting with its own running execution says "正由本任务"
        var selfOther = spec(1, "s1", 2, 0, "p", 0, "db|ods.orders", false);
        assertThat(IngestionResourceAdmission.blocked(append, List.of(selfOther), 8))
            .contains("正由本任务（#1")
            .doesNotContain("其他任务")
            .doesNotContain("或选择排队执行");

        // Cross-department viewer sees masked label
        setViewer("dept-b", AuthoritiesConstants.DEPT_DATA_OWNER);
        String maskedReason = IngestionResourceAdmission.blocked(append, List.of(parallel), 8);
        assertThat(maskedReason)
            .startsWith("INGESTION_SHARED_TARGET_ACTIVE")
            .contains("ods.orders", "其他部门任务 #2", "执行 #1002")
            .doesNotContain("任务-2")
            .doesNotContain("或选择排队执行");
    }

    @Test
    void registeredSourceAndProjectLimitsUseTheStrictestActiveVersion() {
        var requested = spec(1, "source", 3, 4, "project", 4, "db|one", false);
        assertThat(IngestionResourceAdmission.blocked(requested,
            List.of(spec(2, "source", 3, 1, "other", 0, "db|two", false)), 8)).startsWith("SOURCE_CONCURRENCY_LIMIT");
        assertThat(IngestionResourceAdmission.blocked(requested,
            List.of(spec(2, "other", 3, 0, "project", 1, "db|two", false)), 8)).startsWith("PROJECT_CONCURRENCY_LIMIT");
    }

    @Test
    void taskQuotaAndServerCapacityAreIndependent() {
        var request = spec(1, "", 1, 0, "p", 0, "db|one", false);
        var differentTarget = spec(1, "", 1, 0, "p", 0, "db|two", false);
        assertThat(IngestionResourceAdmission.blocked(request, List.of(differentTarget), 8)).startsWith("TASK_CONCURRENCY_LIMIT");
        assertThat(IngestionResourceAdmission.blocked(request, List.of(differentTarget), 1)).startsWith("RESOURCE_ACTIVE_LIMIT");
    }

    @Test
    void unknownTargetExclusivityCoversEveryTableOnTheSameConnection() {
        var replace = spec(1, "", 1, 0, "p", 0, "db|*", true);
        assertThat(IngestionResourceAdmission.blocked(replace,
            List.of(spec(2, "", 1, 0, "p", 0, "db|ods.orders", false)), 8)).startsWith("INGESTION_SHARED_TARGET_ACTIVE");
        assertThat(IngestionResourceAdmission.blocked(replace,
            List.of(spec(2, "", 1, 0, "p", 0, "otherdb|ods.orders", false)), 8)).isNull();
    }

    @Test
    void manualResBatchWaitsForItsPhysicalTableEvenWithDefaultRejectPolicy() throws Exception {
        Query lock = mock(Query.class);
        when(entity.createNativeQuery(anyString())).thenReturn(lock);
        when(lock.getSingleResult()).thenReturn(true);
        var task = new IngestionTask();
        task.setId(12L);
        task.setName("RES_B");
        task.setSourceType("txtfilereader");
        task.setSyncMode("full_refresh");
        task.setSourceConfig(json.readTree("""
            {"_fileType":"res","_resCase":{"batchId":"batch"},"_fileLanding":{"targetTable":"public.ods_wind_res_series"}}
            """));
        task.setDestinationConfig(json.readTree("""
            {"targetDataSourceId":"ds-1","table":["public.ods_wind_res_series"]}
            """));
        var execution = new IngestionExecution();
        execution.setId(202L);
        execution.setTask(task);
        execution.setTriggerMode("MANUAL");
        execution.setStatus("preparing");
        execution.setCreatedAt(Instant.now());
        var active = occupant(201L, 11L, "RES_A", "wind", "running", """
            {"taskId":11,"executionId":201,"targets":["ds-1|public.ods_wind_res_series"],"reserved":true,"exclusive":true}
            """);
        when(executions.findResourceOccupants(any())).thenReturn(List.of(active));
        assertThat(service.submit(execution, task)).isFalse();
        assertThat(execution.getAdmissionSnapshot().path("waitingForExecutionId").asLong()).isEqualTo(201L);
        assertThat(service.dispatch(execution)).isFalse();
        var laterWaiter = occupant(203L, 13L, "RES_C", "wind", "preparing", """
            {"taskId":13,"executionId":203,"targets":["ds-1|public.ods_wind_res_series"],"reserved":false,"priority":2}
            """);
        // Even if the native result reports an earlier timestamp, the later execution must not block this one.
        when(executions.findResourceOccupants(any())).thenReturn(List.of(laterWaiter));
        execution.setCreatedAt(Instant.now().minusSeconds(120));
        assertThat(service.dispatch(execution)).isTrue();
        assertThat(service.dispatch(execution)).isTrue();
        assertThat(execution.getStatus()).isEqualTo("preparing");
    }

    @Test
    void scheduledTriggerQueuesOnSameTableConflictAndDispatchesOncePredecessorFinishes() throws Exception {
        Query lock = mock(Query.class);
        when(entity.createNativeQuery(anyString())).thenReturn(lock);
        when(lock.getSingleResult()).thenReturn(true);

        IngestionTask task1 = new IngestionTask();
        task1.setId(11L);
        task1.setName("订单同步A");
        task1.setOwnerDept("finance");
        task1.setSyncMode("incremental");
        task1.setDestinationConfig(json.readTree("{\"targetDataSourceId\":\"ds-1\",\"schema\":\"ods\",\"table\":\"ods_orders\"}"));

        IngestionTask task2 = new IngestionTask();
        task2.setId(12L);
        task2.setName("订单同步B");
        task2.setOwnerDept("finance");
        task2.setSyncMode("full_refresh");
        task2.setDestinationConfig(json.readTree("{\"targetDataSourceId\":\"ds-1\",\"schema\":\"ods\",\"table\":\"ods_orders\"}"));

        IngestionExecution exec2 = new IngestionExecution();
        exec2.setId(202L);
        exec2.setTask(task2);
        exec2.setStatus("preparing");
        exec2.setTriggerMode("SCHEDULED");
        exec2.setCreatedAt(Instant.now());

        IngestionExecutionRepository.ResourceOccupant activeHolder = occupant(
            201L, 11L, "订单同步A", "finance", "running",
            "{\"taskId\":11,\"taskName\":\"订单同步A\",\"ownerDept\":\"finance\",\"executionId\":201,\"source\":\"\",\"project\":\"default\",\"taskLimit\":1,\"sourceLimit\":0,\"projectLimit\":0,\"targets\":[\"ds-1|ods.ods_orders\"],\"exclusive\":true,\"priority\":2,\"reserved\":true}"
        );
        when(executions.findResourceOccupants(any())).thenReturn(List.of(activeHolder));

        // Scheduled execution automatically enters preparing queue instead of throwing
        boolean admitted = service.submit(exec2, task2);
        assertThat(admitted).isFalse();
        assertThat(exec2.getAdmissionSnapshot().path("waitingForTarget").asText()).isEqualTo("ods.ods_orders");
        assertThat(exec2.getAdmissionSnapshot().path("waitingForExecutionId").asLong()).isEqualTo(201L);

        // Even after 120 seconds (> maxWaitSeconds=30), still waiting on healthy active predecessor under targetWaitMaxSeconds=3600
        exec2.setCreatedAt(Instant.now().minusSeconds(120));
        assertThat(service.dispatch(exec2)).isFalse();
        assertThat(exec2.getStatus()).isEqualTo("preparing");

        // Once predecessor completes, dispatch succeeds immediately
        when(executions.findResourceOccupants(any())).thenReturn(List.of());
        assertThat(service.dispatch(exec2)).isTrue();
        assertThat(exec2.getAdmissionSnapshot().path("reserved").asBoolean()).isTrue();
        assertThat(exec2.getAdmissionSnapshot().has("waitingForTarget")).isFalse();
    }

    @Test
    void targetWaitTimeoutPersistsNeutralMessageAndResolvesViewerSpecificMaskingAtReadTime() throws Exception {
        IngestionExecution exec = execution();
        service.observe(exec, exec.getTask());
        ObjectNode snap = (ObjectNode) exec.getAdmissionSnapshot();
        snap.put("reserved", false)
            .put("waitingForTarget", "ods.orders")
            .put("waitingForTaskId", 11L)
            .put("waitingForTaskName", "绝密财务同步")
            .put("waitingForOwnerDept", "finance")
            .put("waitingForExecutionId", 201L);
        exec.setCreatedAt(Instant.now().minusSeconds(3700));

        assertThat(service.dispatch(exec)).isFalse();
        assertThat(exec.getStatus()).isEqualTo("failed");
        assertThat(exec.getFailureCategory()).isEqualTo("GOVERNANCE_QUEUE_TIMEOUT");
        // Persisted DB errorMessage never stores cross-task plaintext name
        assertThat(exec.getErrorMessage())
            .contains("ods.orders", "#11", "#201")
            .doesNotContain("绝密财务同步");

        IngestionExecutionMapper dtoMapper = new IngestionExecutionMapper();
        setViewer("finance", AuthoritiesConstants.DEPT_DATA_OWNER);
        assertThat(dtoMapper.toDto(exec).getErrorMessage())
            .contains("ods.orders", "绝密财务同步", "#11", "#201");

        setViewer("other-dept", AuthoritiesConstants.DEPT_DATA_OWNER);
        assertThat(dtoMapper.toDto(exec).getErrorMessage())
            .contains("ods.orders", "其他部门任务 #11", "#201")
            .doesNotContain("绝密财务同步");
    }

    @Test
    void longTargetWaitFollowedByGlobalCapacityBlockDoesNotImmediatelyExpireOnNextPoll() throws Exception {
        IngestionResourceAdmission singleSlotService = new IngestionResourceAdmission(
            entity, executions, json, metrics, 1, 20, 30, 3600, new IngestionTargetResolver()
        );
        Query lock = mock(Query.class);
        when(entity.createNativeQuery(anyString())).thenReturn(lock);
        when(lock.getSingleResult()).thenReturn(true);

        IngestionTask task2 = new IngestionTask();
        task2.setId(12L);
        task2.setName("订单同步B");
        task2.setOwnerDept("finance");
        task2.setSyncMode("full_refresh");
        task2.setDestinationConfig(json.readTree("{\"targetDataSourceId\":\"ds-1\",\"schema\":\"ods\",\"table\":\"ods_orders\"}"));

        IngestionExecution exec2 = new IngestionExecution();
        exec2.setId(202L);
        exec2.setTask(task2);
        exec2.setStatus("preparing");
        exec2.setTriggerMode("SCHEDULED");
        exec2.setCreatedAt(Instant.now());

        IngestionExecutionRepository.ResourceOccupant sameTableHolder = occupant(
            201L, 11L, "订单同步A", "finance", "running",
            "{\"taskId\":11,\"taskName\":\"订单同步A\",\"ownerDept\":\"finance\",\"executionId\":201,\"source\":\"\",\"project\":\"default\",\"taskLimit\":1,\"sourceLimit\":0,\"projectLimit\":0,\"targets\":[\"ds-1|ods.ods_orders\"],\"exclusive\":true,\"priority\":2,\"reserved\":true}"
        );
        when(executions.findResourceOccupants(any())).thenReturn(List.of(sameTableHolder));
        assertThat(singleSlotService.submit(exec2, task2)).isFalse();

        // Simulate 10 minutes waiting on same-table predecessor
        exec2.setCreatedAt(Instant.now().minusSeconds(600));
        assertThat(singleSlotService.dispatch(exec2)).isFalse();
        assertThat(exec2.getStatus()).isEqualTo("preparing");

        // Predecessor finishes, but global maxActive=1 is momentarily occupied by an unrelated task
        IngestionExecutionRepository.ResourceOccupant otherTableHolder = occupant(
            203L, 13L, "库存同步", "finance", "running",
            "{\"taskId\":13,\"taskName\":\"库存同步\",\"ownerDept\":\"finance\",\"executionId\":203,\"source\":\"\",\"project\":\"default\",\"taskLimit\":1,\"sourceLimit\":0,\"projectLimit\":0,\"targets\":[\"ds-1|ods.ods_stock\"],\"exclusive\":true,\"priority\":2,\"reserved\":true}"
        );
        when(executions.findResourceOccupants(any())).thenReturn(List.of(otherTableHolder));
        assertThat(singleSlotService.dispatch(exec2)).isFalse();
        assertThat(exec2.getStatus()).isEqualTo("preparing");
        assertThat(exec2.getAdmissionSnapshot().has("waitingForTarget")).isFalse();

        // Next poll 5s later (waitingOnTarget=false, createdAt=10m ago) MUST NOT falsely fail with GOVERNANCE_QUEUE_TIMEOUT!
        assertThat(singleSlotService.dispatch(exec2)).isFalse();
        assertThat(exec2.getStatus()).isEqualTo("preparing");

        // Slot frees up within maxWaitSeconds -> dispatches cleanly!
        when(executions.findResourceOccupants(any())).thenReturn(List.of());
        assertThat(singleSlotService.dispatch(exec2)).isTrue();
        assertThat(exec2.getAdmissionSnapshot().path("reserved").asBoolean()).isTrue();
    }

    @Test
    void targetlessTaskDoesNotAcquireDatasourceWildcardLock() {
        var run = execution();
        service.observe(run, run.getTask());
        assertThat(run.getAdmissionSnapshot().path("targets")).isEmpty();
    }

    private IngestionExecution execution() {
        var task = new IngestionTask();
        task.setId(10L);
        task.setName("task-10");
        task.setSyncMode("append");
        var run = new IngestionExecution();
        run.setTask(task);
        run.setId(100L);
        run.setStatus("preparing");
        run.setCreatedAt(Instant.now());
        return run;
    }

    @Test
    void lockContentionQueuesWithoutOccupyingAWorker() {
        Query lock = mock(Query.class);
        when(entity.createNativeQuery(anyString())).thenReturn(lock);
        when(lock.getSingleResult()).thenReturn(false);
        var run = execution();
        run.getTask().setSyncConfig(json.createObjectNode().set("governance",
            json.createObjectNode().put("rejectPolicy", "QUEUE")));
        assertThatThrownBy(() -> service.submit(run, run.getTask()))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("RESOURCE_ADMISSION_BUSY");
        verify(executions, never()).findResourceOccupants(any());
    }

    @Test
    void expiredOrphanWaitFailsFastUnderShortMaxWaitSeconds() {
        var run = execution();
        service.observe(run, run.getTask());
        ((ObjectNode) run.getAdmissionSnapshot()).put("reserved", false);
        run.setCreatedAt(Instant.now().minusSeconds(60));
        assertThat(service.dispatch(run)).isFalse();
        assertThat(run.getStatus()).isEqualTo("failed");
        assertThat(run.getFailureCategory()).isEqualTo("GOVERNANCE_QUEUE_TIMEOUT");
        verifyNoInteractions(entity);
    }

    @Test
    void cancellingLegacyRunRemainsAReservationAndDispatchRejectionReleasesOnlyUnclaimedWork() {
        var run = execution();
        service.observe(run, run.getTask());
        run.setStatus("cancel_requested");
        service.dispatchRejected(run);
        assertThat(run.getAdmissionSnapshot().path("reserved").asBoolean()).isTrue();
        run.setStatus("preparing");
        run.setPreparationClaimId(java.util.UUID.randomUUID());
        service.dispatchRejected(run);
        assertThat(run.getAdmissionSnapshot().path("reserved").asBoolean()).isTrue();
        run.setPreparationClaimId(null);
        service.dispatchRejected(run);
        assertThat(run.getAdmissionSnapshot().path("reserved").asBoolean()).isFalse();
    }

    private void setViewer(String dept, String role) {
        var auth = new UsernamePasswordAuthenticationToken(
            "tester", null, List.of(new SimpleGrantedAuthority(role))
        );
        auth.setDetails(new SecurityUtils.ForwardedUserContextDetails(null, dept));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private IngestionExecutionRepository.ResourceOccupant occupant(
        Long id, Long taskId, String taskName, String ownerDept, String status, String snapshot
    ) {
        return new IngestionExecutionRepository.ResourceOccupant() {
            @Override public Long getId() { return id; }
            @Override public Long getTaskId() { return taskId; }
            @Override public String getTaskName() { return taskName; }
            @Override public String getOwnerDept() { return ownerDept; }
            @Override public Instant getCreatedAt() { return Instant.now().minusSeconds(10); }
            @Override public String getStatus() { return status; }
            @Override public String getSnapshot() { return snapshot; }
            @Override public String getTaskSnapshot() { return null; }
        };
    }
}
