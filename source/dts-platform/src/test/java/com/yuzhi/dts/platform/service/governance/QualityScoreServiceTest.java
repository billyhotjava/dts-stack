package com.yuzhi.dts.platform.service.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.governance.GovQualityRun;
import com.yuzhi.dts.platform.domain.governance.GovRule;
import com.yuzhi.dts.platform.repository.governance.GovQualityRunRepository;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QualityScoreServiceTest {

    private static final UUID DATASET_ID = UUID.fromString("50000000-0000-0000-0000-000000000093");

    @Test
    void failedExecutionWithCountedRowsDoesNotProduceAMeasuredScore() {
        GovQualityRunRepository repository = mock(GovQualityRunRepository.class);
        QualityDatasetReadGuard readGuard = mock(QualityDatasetReadGuard.class);
        GovQualityRun failed = run("FAILED", 100, 5);
        failed.getRule().setId(UUID.fromString("60000000-0000-0000-0000-000000000099"));
        failed.setId(UUID.randomUUID());
        failed.setErrorCategory("SQL_EXECUTION_FAILED");
        when(repository.findByDatasetIdAndFinishedAtAfterOrderByFinishedAtAsc(eq(DATASET_ID), org.mockito.ArgumentMatchers.any()))
            .thenReturn(List.of(failed));
        when(repository.findByDatasetId(eq(DATASET_ID), org.mockito.ArgumentMatchers.any(org.springframework.data.domain.Pageable.class)))
            .thenReturn(List.of(failed));

        var result = new QualityScoreService(repository, readGuard).calculate(DATASET_ID, 30, "dept-a");

        assertThat(result.overall()).isZero();
        assertThat(result.dimensions()).isEmpty();
        assertThat(result.trend()).isEmpty();
        assertThat(result.ruleLatestRuns()).singleElement().satisfies(summary -> {
            assertThat(summary.executionOutcome()).isEqualTo("FAILED");
            assertThat(summary.passRate()).isNull();
            assertThat(summary.failingRowCount()).isNull();
        });
    }

    @Test
    void dataQualityFailureStillUsesObservedFailingRows() {
        GovQualityRunRepository repository = mock(GovQualityRunRepository.class);
        QualityDatasetReadGuard readGuard = mock(QualityDatasetReadGuard.class);
        GovQualityRun failed = run("FAILED", 20, 5);
        failed.setErrorCategory(QualityRunOutcomeSemantics.QUALITY_VIOLATION);
        when(repository.findByDatasetIdAndFinishedAtAfterOrderByFinishedAtAsc(eq(DATASET_ID), org.mockito.ArgumentMatchers.any()))
            .thenReturn(List.of(failed));

        var result = new QualityScoreService(repository, readGuard).calculate(DATASET_ID, 30, "dept-a");

        assertThat(result.overall()).isEqualTo(75);
    }

    @Test
    void rejectsUnboundedScoringPeriodsBeforeReadingTheDataset() {
        GovQualityRunRepository repository = mock(GovQualityRunRepository.class);
        QualityDatasetReadGuard readGuard = mock(QualityDatasetReadGuard.class);
        QualityScoreService service = new QualityScoreService(repository, readGuard);

        for (int periodDays : List.of(-1, 0, 366)) {
            assertThatThrownBy(() -> service.calculate(DATASET_ID, periodDays, "dept-a"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("统计周期必须在 1 到 365 天之间");
        }
        org.mockito.Mockito.verifyNoInteractions(readGuard, repository);
    }

    @Test
    void returnsRuleLatestRunsWithTwoDecimalPassRateExcludingDryRunAndSupportsStandardDerived() {
        GovQualityRunRepository repository = mock(GovQualityRunRepository.class);
        QualityDatasetReadGuard readGuard = mock(QualityDatasetReadGuard.class);
        UUID ruleId = UUID.fromString("60000000-0000-0000-0000-000000000093");

        GovRule rule = new GovRule();
        rule.setId(ruleId);
        rule.setType("STANDARD_DERIVED");
        rule.setSeverity("HIGH");

        Instant now = Instant.now();
        GovQualityRun older = new GovQualityRun();
        older.setId(UUID.randomUUID());
        older.setRule(rule);
        older.setStatus("SUCCEEDED");
        older.setTriggerType("MANUAL");
        older.setRowsTotal(100_000);
        older.setFailingRowCount(0);
        older.setCreatedDate(now.minusSeconds(120));
        older.setFinishedAt(now.minusSeconds(120));

        GovQualityRun latest = new GovQualityRun();
        latest.setId(UUID.randomUUID());
        latest.setRule(rule);
        latest.setStatus("FAILED");
        latest.setTriggerType("MANUAL");
        latest.setErrorCategory(QualityRunOutcomeSemantics.QUALITY_VIOLATION);
        latest.setRowsTotal(100_000);
        latest.setFailingRowCount(100);
        latest.setCreatedDate(now);
        latest.setFinishedAt(now);

        GovQualityRun dryRun = new GovQualityRun();
        dryRun.setId(UUID.randomUUID());
        dryRun.setRule(rule);
        dryRun.setStatus("SUCCEEDED");
        dryRun.setTriggerType("DRY_RUN");
        dryRun.setRowsTotal(100);
        dryRun.setFailingRowCount(0);
        dryRun.setCreatedDate(now.plusSeconds(60));
        dryRun.setFinishedAt(now.plusSeconds(60));

        when(repository.findByDatasetIdAndFinishedAtAfterOrderByFinishedAtAsc(eq(DATASET_ID), org.mockito.ArgumentMatchers.any()))
            .thenReturn(List.of(older, latest, dryRun));
        when(repository.findByDatasetId(eq(DATASET_ID), org.mockito.ArgumentMatchers.any(org.springframework.data.domain.Pageable.class)))
            .thenReturn(List.of(dryRun, latest, older));

        var result = new QualityScoreService(repository, readGuard).calculate(DATASET_ID, 30, "dept-a");

        assertThat(result.dimensions()).singleElement().satisfies(dim -> assertThat(dim.type()).isEqualTo("STANDARD_DERIVED"));
        assertThat(result.ruleLatestRuns()).singleElement().satisfies(summary -> {
            assertThat(summary.ruleId()).isEqualTo(ruleId);
            assertThat(summary.latestRunId()).isEqualTo(latest.getId());
            assertThat(summary.status()).isEqualTo("FAILED");
            assertThat(summary.passRate()).isEqualByComparingTo("99.90");
            assertThat(summary.failingRowCount()).isEqualTo(100);
            assertThat(summary.statisticsStatus()).isEqualTo("EXACT");
            assertThat(summary.executionOutcome()).isEqualTo("OK");
        });
    }

    private static GovQualityRun run(String status, int rowsTotal, int failingRows) {
        GovRule rule = new GovRule();
        rule.setType("COMPLETENESS");
        rule.setSeverity("MEDIUM");
        GovQualityRun run = new GovQualityRun();
        run.setRule(rule);
        run.setStatus(status);
        run.setRowsTotal(rowsTotal);
        run.setFailingRowCount(failingRows);
        run.setFinishedAt(Instant.now());
        return run;
    }
}
