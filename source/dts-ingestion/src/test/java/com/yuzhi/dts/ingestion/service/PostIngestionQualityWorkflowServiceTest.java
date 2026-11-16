package com.yuzhi.dts.ingestion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.service.audit.AuditService;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@ExtendWith(MockitoExtension.class)
class PostIngestionQualityWorkflowServiceTest {

    @Mock private IngestionExecutionRepository executionRepository;
    @Mock private PlatformInfraClient platformInfraClient;
    @Mock private AuditService auditService;

    private PostIngestionQualityWorkflowService service;
    private IngestionExecution execution;

    @BeforeEach
    void setUp() {
        var attemptStore = new PostIngestionQualityWorkflowAttemptStore(executionRepository, auditService);
        service = new PostIngestionQualityWorkflowService(attemptStore, platformInfraClient);
        IngestionTask task = new IngestionTask();
        task.setId(21L);
        task.setName("PJM ODS 接入");
        execution = new IngestionExecution();
        execution.setId(203L);
        execution.setTask(task);
        execution.setQualityPolicyRef("dataset:00000000-0000-0000-0000-000000000021");
        when(executionRepository.findByIdForQualityWorkflowUpdate(203L)).thenReturn(Optional.of(execution));
    }

    @Test
    void dispatchesPersistedPendingIntentAndStoresWorkflowIdentity() throws Exception {
        for (String method : new String[] { "prepare", "complete", "fail" }) {
            var signature = switch (method) {
                case "prepare" -> new Class<?>[] { Long.class };
                case "complete" -> new Class<?>[] { Long.class, PlatformInfraClient.QualityWorkflowReceipt.class };
                default -> new Class<?>[] { Long.class, int.class, RuntimeException.class };
            };
            Transactional transaction = PostIngestionQualityWorkflowAttemptStore.class
                .getMethod(method, signature)
                .getAnnotation(Transactional.class);
            assertThat(transaction).isNotNull();
            assertThat(transaction.propagation()).isEqualTo(Propagation.REQUIRES_NEW);
        }
        when(
            platformInfraClient.triggerQualityWorkflowByPolicyRef(
                "dataset:00000000-0000-0000-0000-000000000021",
                "INGESTION",
                "203"
            )
        ).thenReturn(new PlatformInfraClient.QualityWorkflowReceipt("workflow-21", "run-21"));
        execution.setStatus("success");
        execution.setQualityWorkflowStatus("PENDING");
        execution.setQualityWorkflowNextRetryAt(Instant.now().minusSeconds(1));

        var result = service.trigger(203L);

        assertThat(result.status()).isEqualTo("TRIGGERED");
        assertThat(result.workflowId()).isEqualTo("workflow-21");
        assertThat(result.attemptCount()).isEqualTo(1);
        assertThat(result.nextRetryAt()).isNull();
        assertThat(execution.getQualityWorkflowError()).isNull();
        verify(auditService).auditAction(eq("INGESTION_TASK_QUALITY_TRIGGER"), eq(AuditStage.SUCCESS), eq("PJM ODS 接入"), any());
    }

    @Test
    void registersBoundedAutomaticRetriesWithoutChangingTheIngestionOutcome() {
        execution.setStatus("success");
        when(platformInfraClient.triggerQualityWorkflowByPolicyRef(any(), any(), any()))
            .thenThrow(new org.springframework.web.client.ResourceAccessException("platform unavailable"));

        var first = service.trigger(203L);
        var deferred = service.trigger(203L);

        assertThat(first.status()).isEqualTo("RETRY_WAIT");
        assertThat(first.nextRetryAt()).isNotNull();
        assertThat(deferred.attemptCount()).isEqualTo(1);
        verify(platformInfraClient, times(1)).triggerQualityWorkflowByPolicyRef(any(), any(), any());

        execution.setQualityWorkflowNextRetryAt(Instant.now().minusSeconds(1));
        var second = service.trigger(203L);
        assertThat(second.status()).isEqualTo("RETRY_WAIT");
        execution.setQualityWorkflowNextRetryAt(Instant.now().minusSeconds(1));
        var third = service.trigger(203L);

        assertThat(third.status()).isEqualTo("EXHAUSTED");
        assertThat(third.attemptCount()).isEqualTo(3);
        assertThat(third.error()).contains("平台质量验证启动失败");
        assertThat(execution.getStatus()).isEqualTo("success");
        assertThat(execution.getQualityWorkflowNextRetryAt()).isNull();
        verify(platformInfraClient, times(3)).triggerQualityWorkflowByPolicyRef(any(), any(), any());
    }

    @Test
    void doesNotRelabelLocalReceiptCommitFailureAsPlatformFailure() {
        org.mockito.Mockito.reset(executionRepository);
        var store = mock(PostIngestionQualityWorkflowAttemptStore.class);
        var receipt = new PlatformInfraClient.QualityWorkflowReceipt("workflow-21", "run-21");
        var result = new PostIngestionQualityWorkflowService.AttemptResult(203L, null, null, "TRIGGERING", 1,
            Instant.now().plusSeconds(120), null);
        when(store.prepare(203L)).thenReturn(new PostIngestionQualityWorkflowAttemptStore.AttemptDecision(true,
            "dataset:00000000-0000-0000-0000-000000000021", result));
        when(platformInfraClient.triggerQualityWorkflowByPolicyRef(any(), any(), eq("203"))).thenReturn(receipt);
        when(store.complete(203L, receipt)).thenThrow(new org.springframework.dao.DataIntegrityViolationException("commit failed"));
        var isolated = new PostIngestionQualityWorkflowService(store, platformInfraClient);

        assertThatThrownBy(() -> isolated.trigger(203L))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        verify(store).prepare(203L);
        verify(store).complete(203L, receipt);
        org.mockito.Mockito.verifyNoMoreInteractions(store);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = { "running", "failed", "cancel_requested", "cancelled" })
    void doesNotDispatchBeforeDataSuccess(String dataStatus) {
        execution.setStatus(dataStatus);
        var result = service.trigger(203L);
        assertThat(result.status()).isEqualTo("DATA_NOT_COMMITTED");
        assertThat(execution.getQualityWorkflowAttemptCount()).isZero();
        verify(platformInfraClient, never()).triggerQualityWorkflowByPolicyRef(any(), any(), any());
    }

    @Test
    void doesNotAutomaticallyRetryPermanentPlatformRejection() {
        execution.setStatus("success");
        when(platformInfraClient.triggerQualityWorkflowByPolicyRef(any(), any(), any()))
            .thenThrow(org.springframework.web.client.HttpClientErrorException.create(
                org.springframework.http.HttpStatus.FORBIDDEN, "Forbidden",
                org.springframework.http.HttpHeaders.EMPTY, new byte[0], null));

        var first = service.trigger(203L);
        var repeated = service.trigger(203L);
        assertThat(first.status()).isEqualTo("FAILED");
        assertThat(first.nextRetryAt()).isNull();
        assertThat(repeated.attemptCount()).isEqualTo(1);
        assertThat(execution.getStatus()).isEqualTo("success");
        verify(platformInfraClient, times(1)).triggerQualityWorkflowByPolicyRef(any(), any(), any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "400,FAILED", "401,FAILED", "403,FAILED", "404,FAILED", "409,FAILED",
        "408,RETRY_WAIT", "429,RETRY_WAIT", "500,RETRY_WAIT", "501,FAILED",
        "502,RETRY_WAIT", "503,RETRY_WAIT", "504,RETRY_WAIT", "505,FAILED"
    })
    void retriesOnlyExplicitlyTemporaryHttpFailures(int httpStatus, String expectedStatus) {
        execution.setStatus("success");
        when(platformInfraClient.triggerQualityWorkflowByPolicyRef(any(), any(), any()))
            .thenThrow(org.springframework.web.client.HttpClientErrorException.create(
                org.springframework.http.HttpStatus.valueOf(httpStatus), "rejected",
                org.springframework.http.HttpHeaders.EMPTY, new byte[0], null));
        var result = service.trigger(203L);
        assertThat(result.status()).isEqualTo(expectedStatus);
        assertThat(result.nextRetryAt() != null).isEqualTo("RETRY_WAIT".equals(expectedStatus));
        assertThat(execution.getStatus()).isEqualTo("success");
    }

    @Test
    void missingWorkflowIdentityIsAnIndependentFailureWithoutAutomaticReplay() {
        execution.setStatus("success");
        when(platformInfraClient.triggerQualityWorkflowByPolicyRef(any(), any(), any()))
            .thenReturn(new PlatformInfraClient.QualityWorkflowReceipt(null, null));
        var result = service.trigger(203L);
        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.nextRetryAt()).isNull();
        assertThat(execution.getStatus()).isEqualTo("success");
    }

    @Test
    void workflowWithoutARepresentativeRuleRunIsNotAQualityPass() {
        execution.setStatus("success");
        when(platformInfraClient.triggerQualityWorkflowByPolicyRef(any(), any(), any()))
            .thenReturn(new PlatformInfraClient.QualityWorkflowReceipt("workflow-no-rule", null));
        var result = service.trigger(203L);
        assertThat(result.status()).isEqualTo("TRIGGERED");
        assertThat(result.workflowId()).isEqualTo("workflow-no-rule");
        assertThat(result.qualityRunId()).isNull();
        assertThat(execution.getStatus()).isEqualTo("success");
    }

    @Test
    void staleFailureCannotReplaceTheNewerAttemptLease() {
        execution.setStatus("success");
        var store = new PostIngestionQualityWorkflowAttemptStore(executionRepository, auditService);
        var first = store.prepare(203L);
        execution.setQualityWorkflowNextRetryAt(Instant.now().minusSeconds(1));
        var second = store.prepare(203L);
        var lease = execution.getQualityWorkflowNextRetryAt();

        var stale = store.fail(203L, first.result().attemptCount(),
            new org.springframework.web.client.ResourceAccessException("late failure"));

        assertThat(second.result().attemptCount()).isEqualTo(2);
        assertThat(stale.status()).isEqualTo("TRIGGERING");
        assertThat(stale.nextRetryAt()).isEqualTo(lease);
        assertThat(stale.error()).isNull();
    }

    @Test
    void replaysAStaleTriggerLeaseWithTheSameExecutionIdentity() {
        execution.setStatus("success");
        execution.setQualityWorkflowStatus("TRIGGERING");
        execution.setQualityWorkflowAttemptCount(1);
        execution.setQualityWorkflowNextRetryAt(Instant.now().minusSeconds(1));
        when(platformInfraClient.triggerQualityWorkflowByPolicyRef(any(), any(), eq("203")))
            .thenReturn(new PlatformInfraClient.QualityWorkflowReceipt("workflow-replayed", "run-replayed"));

        var result = service.trigger(203L);

        assertThat(result.status()).isEqualTo("TRIGGERED");
        assertThat(result.workflowId()).isEqualTo("workflow-replayed");
        assertThat(result.attemptCount()).isEqualTo(2);
        assertThat(execution.getStatus()).isEqualTo("success");
    }

}
