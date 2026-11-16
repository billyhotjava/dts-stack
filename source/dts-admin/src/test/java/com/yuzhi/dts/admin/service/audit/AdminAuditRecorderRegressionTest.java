package com.yuzhi.dts.admin.service.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.audit.AuditEntry;
import com.yuzhi.dts.admin.repository.audit.AuditEntryRepository;
import java.time.Instant;
import java.util.Map;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.Test;

class AdminAuditRecorderRegressionTest {
    @Test
    void differentWorkflowFiltersAreNotDeduplicated() {
        var repository = mock(AuditEntryRepository.class);
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
        var recorder = new AuditRecorder(repository, null, new ObjectMapper());
        query(recorder, "DATASET_DATA_ACCESS", AuditResultStatus.SUCCESS);
        query(recorder, "REPORT_ACCESS", AuditResultStatus.SUCCESS);
        verify(repository, times(2)).save(any(AuditEntry.class));
    }

    @Test
    void failedQueryIsNotHiddenByAnEarlierSuccessfulQuery() {
        var repository = mock(AuditEntryRepository.class);
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
        var recorder = new AuditRecorder(repository, null, new ObjectMapper());
        query(recorder, "REPORT_ACCESS", AuditResultStatus.SUCCESS);
        query(recorder, "REPORT_ACCESS", AuditResultStatus.FAILED);
        verify(repository, times(2)).save(any(AuditEntry.class));
    }

    @Test
    void identicalSuccessfulQueriesCanStillBeDeduplicated() {
        var repository = mock(AuditEntryRepository.class);
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
        var recorder = new AuditRecorder(repository, null, new ObjectMapper());
        query(recorder, "REPORT_ACCESS", AuditResultStatus.SUCCESS);
        query(recorder, "REPORT_ACCESS", AuditResultStatus.SUCCESS);
        verify(repository).save(any(AuditEntry.class));
    }

    @Test
    void producerOccurredAtIsKeptForResentAudits() {
        var repository = mock(AuditEntryRepository.class);
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
        var recorder = new AuditRecorder(repository, null, new ObjectMapper());
        Instant calledAt = Instant.parse("2026-11-16T12:34:32Z");
        recorder.start("_system:open-api").sourceSystem("dataservice").module("services.external-apps")
            .buttonCode("OPEN_MDM_QUERY").operation("OPEN_MDM_QUERY", "调用主数据接口", AuditOperationKind.QUERY)
            .occurredAt(calledAt).metadata("ingestEventId", "dataservice-1").allowEmptyTargets().emit();
        var saved = ArgumentCaptor.forClass(AuditEntry.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getOccurredAt()).isEqualTo(calledAt);
    }

    @Test
    void auditWithoutOccurredAtUsesRecordTime() {
        var repository = mock(AuditEntryRepository.class);
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
        var recorder = new AuditRecorder(repository, null, new ObjectMapper());
        Instant before = Instant.now();
        query(recorder, "REPORT_ACCESS", AuditResultStatus.SUCCESS);
        var saved = ArgumentCaptor.forClass(AuditEntry.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getOccurredAt()).isBetween(before, Instant.now());
    }

    private void query(AuditRecorder recorder, String type, AuditResultStatus result) {
        recorder.start("sysadmin").sourceSystem("admin").module("system-admin")
            .buttonCode("ADMIN_WORKFLOW_TEMPLATE_LIST")
            .operation("WORKFLOW_TEMPLATE_LIST", "查看审批工作流配置", AuditOperationKind.QUERY)
            .summary("查看审批工作流配置").request("/api/workflows/templates", "GET")
            .metadata("workflowType", type).result(result).allowEmptyTargets().emit();
    }
}
