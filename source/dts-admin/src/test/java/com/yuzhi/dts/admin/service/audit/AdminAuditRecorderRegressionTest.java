package com.yuzhi.dts.admin.service.audit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.audit.AuditEntry;
import com.yuzhi.dts.admin.repository.audit.AuditEntryRepository;
import java.util.Map;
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

    private void query(AuditRecorder recorder, String type, AuditResultStatus result) {
        recorder.start("sysadmin").sourceSystem("admin").module("system-admin")
            .buttonCode("ADMIN_WORKFLOW_TEMPLATE_LIST")
            .operation("WORKFLOW_TEMPLATE_LIST", "查看审批工作流配置", AuditOperationKind.QUERY)
            .summary("查看审批工作流配置").request("/api/workflows/templates", "GET")
            .metadata("workflowType", type).result(result).allowEmptyTargets().emit();
    }
}
