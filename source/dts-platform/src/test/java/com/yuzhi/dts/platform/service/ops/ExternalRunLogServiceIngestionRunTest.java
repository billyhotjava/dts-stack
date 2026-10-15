package com.yuzhi.dts.platform.service.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.infra.InfraExternalRunLog;
import com.yuzhi.dts.platform.repository.infra.InfraExternalRunLogRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** S10DC-175: one ingestion execution must stay one INGESTION_TASK instance across its run-id change. */
class ExternalRunLogServiceIngestionRunTest {

    private final List<InfraExternalRunLog> rows = new ArrayList<>();
    private ExternalRunLogService service;

    @BeforeEach
    void setUp() {
        InfraExternalRunLogRepository repository = mock(InfraExternalRunLogRepository.class);
        when(repository.findFirstByEntryKeyIgnoreCaseAndExternalRunId(anyString(), anyString())).thenAnswer(invocation -> {
            String entryKey = invocation.getArgument(0);
            String runId = invocation.getArgument(1);
            return rows.stream().filter(row -> row.getEntryKey().equalsIgnoreCase(entryKey) && runId.equals(row.getExternalRunId())).findFirst();
        });
        when(repository.findByEntryKeyIgnoreCaseAndArtifactId(anyString(), any(UUID.class))).thenAnswer(invocation -> {
            String entryKey = invocation.getArgument(0);
            UUID artifactId = invocation.getArgument(1);
            return rows.stream().filter(row -> row.getEntryKey().equalsIgnoreCase(entryKey) && artifactId.equals(row.getArtifactId())).toList();
        });
        when(repository.findByEntryKeyIgnoreCaseAndExternalRunIdStartingWith(anyString(), anyString())).thenAnswer(invocation -> {
            String entryKey = invocation.getArgument(0);
            String prefix = invocation.getArgument(1);
            return rows
                .stream()
                .filter(row -> row.getEntryKey().equalsIgnoreCase(entryKey) && row.getExternalRunId() != null && row.getExternalRunId().startsWith(prefix))
                .toList();
        });
        when(repository.save(any(InfraExternalRunLog.class))).thenAnswer(invocation -> {
            InfraExternalRunLog row = invocation.getArgument(0);
            if (row.getId() == null) {
                row.setId(UUID.randomUUID());
            }
            if (rows.stream().noneMatch(existing -> existing == row)) {
                rows.add(row);
            }
            return row;
        });
        doAnswer(invocation -> {
            Iterable<InfraExternalRunLog> deleted = invocation.getArgument(0);
            deleted.forEach(target -> rows.removeIf(row -> row == target));
            return null;
        })
            .when(repository)
            .deleteAll(any());
        service = new ExternalRunLogService(repository, new ObjectMapper());
    }

    @Test
    void preparingPlaceholderIsMergedIntoTheRealRunOfTheSameExecution() {
        service.syncIngestionExecutions(page(execution(1L, "preparing-722734ca", "preparing", null, null)), "dept");
        assertThat(rows).singleElement().satisfies(row -> assertThat(row.getStatus()).isEqualTo("PREPARING"));

        service.syncIngestionExecutions(
            page(execution(1L, "manual__2026-10-15T03:24:34.296331+00:00", "success", "2026-10-15T03:24:29Z", "2026-10-15T03:24:49Z")),
            "dept"
        );

        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.getEntryKey()).isEqualTo(ExternalRunLogService.ENTRY_INGESTION);
            assertThat(row.getExternalRunId()).isEqualTo("manual__2026-10-15T03:24:34.296331+00:00");
            assertThat(row.getStatus()).isEqualTo("SUCCESS");
            assertThat(row.getFinishedAt()).isEqualTo(Instant.parse("2026-10-15T03:24:49Z"));
            assertThat(row.getDurationMs()).isEqualTo(20_000L);
            assertThat(row.getMetricsJson()).contains("\"executionDbId\":1");
        });
    }

    @Test
    void stalePreparingSnapshotDoesNotRecreateOrOverwriteTheRealRun() {
        service.recordIngestionExecution(
            execution(7L, "manual__2026-10-15T03:24:34+00:00", "success", "2026-10-15T03:24:29Z", "2026-10-15T03:24:49Z"),
            "dept"
        );

        service.recordIngestionExecution(execution(7L, "preparing-aaaa0001", "preparing", null, null), "dept");

        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.getExternalRunId()).isEqualTo("manual__2026-10-15T03:24:34+00:00");
            assertThat(row.getStatus()).isEqualTo("SUCCESS");
        });
    }

    @Test
    void leftoverPlaceholderOfAnAlreadyRecordedExecutionIsRemovedOnNextPreparingSync() {
        service.recordIngestionExecution(execution(8L, "preparing-bbbb0001", "preparing", null, null), "dept");
        InfraExternalRunLog real = new InfraExternalRunLog();
        real.setId(UUID.randomUUID());
        real.setEntryKey(ExternalRunLogService.ENTRY_INGESTION);
        real.setArtifactId(rows.get(0).getArtifactId());
        real.setExternalRunId("manual__real");
        real.setStatus("RUNNING");
        real.setMetricsJson("{\"executionDbId\":8}");
        rows.add(real);

        service.recordIngestionExecution(execution(8L, "preparing-bbbb0001", "preparing", null, null), "dept");

        assertThat(rows).singleElement().satisfies(row -> assertThat(row.getExternalRunId()).isEqualTo("manual__real"));
    }

    @Test
    void separateExecutionsStaySeparateInstances() {
        service.recordIngestionExecution(execution(1L, "manual__a", "success", "2026-10-15T03:00:00Z", "2026-10-15T03:01:00Z"), "dept");
        service.recordIngestionExecution(execution(2L, "manual__b", "success", "2026-10-15T04:00:00Z", "2026-10-15T04:01:00Z"), "dept");

        assertThat(rows).extracting(InfraExternalRunLog::getExternalRunId).containsExactlyInAnyOrder("manual__a", "manual__b");
    }

    @Test
    void expireIngestionPlaceholdersDropsOnlyOrphanPreparingRowsPastTheCutoff() {
        Instant now = Instant.now();
        InfraExternalRunLog legacyOrphan = placeholderRow("preparing-722734ca", "PREPARING", now.minus(Duration.ofHours(3)));
        InfraExternalRunLog freshPreparing = placeholderRow("preparing-fresh001", "PREPARING", now.minus(Duration.ofMinutes(1)));
        InfraExternalRunLog failedDuringPreparing = placeholderRow("preparing-failed01", "FAILED", now.minus(Duration.ofHours(3)));
        rows.addAll(List.of(legacyOrphan, freshPreparing, failedDuringPreparing));

        int expired = service.expireIngestionPlaceholders(now.minus(Duration.ofMinutes(30)));

        assertThat(expired).isEqualTo(1);
        assertThat(rows).containsExactlyInAnyOrder(freshPreparing, failedDuringPreparing);
    }

    private InfraExternalRunLog placeholderRow(String runId, String status, Instant startedAt) {
        InfraExternalRunLog row = new InfraExternalRunLog();
        row.setId(UUID.randomUUID());
        row.setEntryKey(ExternalRunLogService.ENTRY_INGESTION);
        row.setArtifactName("项目节点计划导入-1014");
        row.setExternalRunId(runId);
        row.setStatus(status);
        row.setStartedAt(startedAt);
        row.setMetricsJson("{\"taskId\":1}");
        return row;
    }

    private Map<String, Object> page(Map<String, Object> execution) {
        return Map.of("content", List.of(execution));
    }

    private Map<String, Object> execution(Long id, String executionId, String status, String start, String end) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", id);
        payload.put("taskId", 1L);
        payload.put("taskName", "项目节点计划导入-1014");
        payload.put("executionId", executionId);
        payload.put("status", status);
        payload.put("createdAt", "2026-10-15T03:24:29Z");
        payload.put("startTime", start);
        payload.put("endTime", end);
        payload.put("airflowDagId", "ingestion_revision_2_execution_1_task_1");
        payload.put("retryCount", 0);
        return payload;
    }
}
