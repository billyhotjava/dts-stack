package com.yuzhi.dts.dataservice.mdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.dataservice.config.DataserviceProperties;
import com.yuzhi.dts.dataservice.mdm.AdminOpenMdmClient.SyncFailure;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class MdmSnapshotSyncServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-16T02:05:00Z");

    private AdminOpenMdmClient client;
    private MdmSnapshotRepository repository;
    private MdmSnapshotSyncService service;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        client = mock(AdminOpenMdmClient.class);
        repository = mock(MdmSnapshotRepository.class);
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service = new MdmSnapshotSyncService(
            client,
            repository,
            new TransactionTemplate(tm),
            mapper,
            new DataserviceProperties(),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        when(repository.findState(any())).thenReturn(Optional.empty());
    }

    @Test
    void firstSyncReplacesSnapshotWithGeneratedAtAsOf() {
        when(client.fetchDepts()).thenReturn(response(depts(3)));
        assertThat(service.syncDepts()).isEqualTo(MdmSnapshotSyncService.Outcome.REPLACED);
        verify(repository).replaceDepts(anyList(), eq(Instant.parse("2026-11-16T02:00:00Z")), any(), eq(NOW));
    }

    @Test
    void identicalPayloadOnlyConfirmsFreshness() throws Exception {
        List<MdmDept> items = depts(3);
        String sha = java.util.HexFormat.of().formatHex(
            java.security.MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsBytes(items))
        );
        when(repository.findState(MdmDataset.DEPTS)).thenReturn(Optional.of(state(3, sha)));
        when(client.fetchDepts()).thenReturn(response(items));
        assertThat(service.syncDepts()).isEqualTo(MdmSnapshotSyncService.Outcome.UNCHANGED);
        verify(repository).markUnchanged(eq(MdmDataset.DEPTS), any(), eq(NOW));
        verify(repository, never()).replaceDepts(anyList(), any(), any(), any());
    }

    @Test
    void adminFailureKeepsOldSnapshot() {
        when(client.fetchDepts()).thenThrow(new SyncFailure("HTTP_503"));
        assertThat(service.syncDepts()).isEqualTo(MdmSnapshotSyncService.Outcome.FAILED);
        verify(repository).markFailure(MdmDataset.DEPTS, "HTTP_503", NOW);
        verify(repository, never()).replaceDepts(anyList(), any(), any(), any());
    }

    @Test
    void suddenDropIsRejected() {
        when(repository.findState(MdmDataset.DEPTS)).thenReturn(Optional.of(state(100, "x")));
        when(client.fetchDepts()).thenReturn(response(depts(49)));
        assertThat(service.syncDepts()).isEqualTo(MdmSnapshotSyncService.Outcome.FAILED);
        verify(repository).markFailure(MdmDataset.DEPTS, "ROW_COUNT_DROP:49/100", NOW);
        verify(repository, never()).replaceDepts(anyList(), any(), any(), any());
    }

    @Test
    void wrongVersionCountOrKeysAreRejected() {
        when(client.fetchDepts()).thenReturn(new MdmExportResponse<>("v2", "2026-11-16 10:00:00", 1, depts(1)));
        service.syncDepts();
        verify(repository).markFailure(MdmDataset.DEPTS, "UNSUPPORTED_VERSION", NOW);

        when(client.fetchDepts()).thenReturn(new MdmExportResponse<>("v1", "2026-11-16 10:00:00", 5, depts(1)));
        service.syncDepts();
        verify(repository).markFailure(MdmDataset.DEPTS, "COUNT_MISMATCH", NOW);

        List<MdmDept> dup = new ArrayList<>(depts(2));
        dup.add(dup.get(0));
        when(client.fetchDepts()).thenReturn(response(dup));
        service.syncDepts();
        verify(repository).markFailure(MdmDataset.DEPTS, "DUPLICATE_KEY", NOW);

        when(client.fetchDepts()).thenReturn(response(List.of(dept("D1", "2"))));
        service.syncDepts();
        verify(repository).markFailure(MdmDataset.DEPTS, "INVALID_ITEM:dept_status", NOW);
        verify(repository, never()).replaceDepts(anyList(), any(), any(), any());
    }

    @Test
    void userValidationChecksStatusAndSecurityLevel() {
        MdmUser bad = new MdmUser("", "u1", "U", 1, "1", "3", "9012", "D1", "", "", "");
        when(client.fetchUsers()).thenReturn(new MdmExportResponse<>("v1", "2026-11-16 10:00:00", 1, List.of(bad)));
        service.syncUsers();
        verify(repository).markFailure(MdmDataset.USERS, "INVALID_ITEM:user_security_level", NOW);
    }

    private static SnapshotState state(int rows, String sha) {
        return new SnapshotState("mdm.depts", NOW, NOW, NOW, null, rows, sha);
    }

    private static <T> MdmExportResponse<T> response(List<T> items) {
        return new MdmExportResponse<>("v1", "2026-11-16 10:00:00", items.size(), items);
    }

    private static List<MdmDept> depts(int n) {
        List<MdmDept> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(dept("D" + i, "1"));
        }
        return out;
    }

    private static MdmDept dept(String code, String status) {
        return new MdmDept("", "部门", "部门" + code, "", code, "", status, "1", "9012", "2025-11-17 10:00:00", "2025-11-17 10:00:00");
    }
}
