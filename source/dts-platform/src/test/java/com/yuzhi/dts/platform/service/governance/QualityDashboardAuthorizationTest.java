package com.yuzhi.dts.platform.service.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.governance.GovQualityRun;
import com.yuzhi.dts.platform.domain.governance.GovRule;
import com.yuzhi.dts.platform.domain.governance.GovRuleBinding;
import com.yuzhi.dts.platform.domain.governance.GovRuleVersion;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.governance.GovQualityRunRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleBindingRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

class QualityDashboardAuthorizationTest {

    private static final UUID READABLE_ID = UUID.fromString("40000000-0000-0000-0000-000000000091");
    private static final UUID HIDDEN_ID = UUID.fromString("40000000-0000-0000-0000-000000000092");

    @Test
    void excludesRulesBindingsAndRunsForUnreadableDatasets() {
        GovRuleRepository ruleRepository = mock(GovRuleRepository.class);
        GovRuleBindingRepository bindingRepository = mock(GovRuleBindingRepository.class);
        GovQualityRunRepository runRepository = mock(GovQualityRunRepository.class);
        CatalogDatasetRepository datasetRepository = mock(CatalogDatasetRepository.class);
        QualityDatasetReadGuard readGuard = mock(QualityDatasetReadGuard.class);

        CatalogDataset readable = dataset(READABLE_ID);
        CatalogDataset hidden = dataset(HIDDEN_ID);
        GovRule readableRule = rule("readable-rule", READABLE_ID);
        GovRule hiddenRule = rule("hidden-rule", HIDDEN_ID);
        GovRuleBinding readableBinding = binding(READABLE_ID, "readable-table");
        GovRuleBinding hiddenBinding = binding(HIDDEN_ID, "hidden-table");
        GovQualityRun readableRun = run(readableRule, readableBinding, READABLE_ID);
        GovQualityRun hiddenRun = run(hiddenRule, hiddenBinding, HIDDEN_ID);
        readableRun.setFailingRowCount(12);
        hiddenRun.setFailingRowCount(99);

        when(datasetRepository.findAll()).thenReturn(List.of(readable, hidden));
        when(readGuard.readableDatasetIds(List.of(readable, hidden), "dept-a")).thenReturn(Set.of(READABLE_ID));
        when(ruleRepository.findAll()).thenReturn(List.of(readableRule, hiddenRule));
        when(bindingRepository.findAll()).thenReturn(List.of(readableBinding, hiddenBinding));
        when(runRepository.findByCreatedDateAfterOrderByCreatedDateAsc(org.mockito.ArgumentMatchers.any()))
            .thenReturn(List.of(readableRun, hiddenRun));
        when(runRepository.findLatestNonDryRuns(org.mockito.ArgumentMatchers.any(Pageable.class)))
            .thenReturn(List.of(readableRun, hiddenRun));

        QualityDashboardService service = new QualityDashboardService(
            ruleRepository,
            bindingRepository,
            runRepository,
            datasetRepository,
            readGuard
        );

        var dashboard = service.getDashboard("dept-a");

        assertThat(dashboard.ruleCount()).isEqualTo(1);
        assertThat(dashboard.coveredDatasets()).isEqualTo(1);
        assertThat(dashboard.totalDatasets()).isEqualTo(1);
        assertThat(dashboard.todayFailed()).isEqualTo(1);
        assertThat(dashboard.pendingFixRows()).isEqualTo(12);
        assertThat(dashboard.topFailingDatasets()).singleElement().satisfies(dataset ->
            assertThat(dataset.name()).isEqualTo("readable-table")
        );
        assertThat(dashboard.topFailingDatasets().get(0).failingRows()).isEqualTo(12);
        assertThat(dashboard.recentFailedRuns()).singleElement().satisfies(run -> {
            assertThat(run.ruleName()).isEqualTo("readable-rule");
            assertThat(run.dataset()).isEqualTo("readable-table");
        });
    }

    @Test
    void excludesDryRunAndNonExactAndDeduplicatesByLatestRuleRunAndPrefersCatalogDatasetName() {
        GovRuleRepository ruleRepository = mock(GovRuleRepository.class);
        GovRuleBindingRepository bindingRepository = mock(GovRuleBindingRepository.class);
        GovQualityRunRepository runRepository = mock(GovQualityRunRepository.class);
        CatalogDatasetRepository datasetRepository = mock(CatalogDatasetRepository.class);
        QualityDatasetReadGuard readGuard = mock(QualityDatasetReadGuard.class);

        CatalogDataset dataset = dataset(READABLE_ID);
        dataset.setName("核心订单资产");
        GovRule ruleA = rule("规则A", READABLE_ID);
        ruleA.setId(UUID.fromString("40000000-0000-0000-0000-000000000101"));
        GovRule ruleB = rule("规则B", READABLE_ID);
        ruleB.setId(UUID.fromString("40000000-0000-0000-0000-000000000102"));
        GovRule ruleC = rule("规则C", READABLE_ID);
        ruleC.setId(UUID.fromString("40000000-0000-0000-0000-000000000103"));
        GovRule ruleD = rule("规则D", READABLE_ID);
        ruleD.setId(UUID.fromString("40000000-0000-0000-0000-000000000104"));

        GovRuleBinding binding = binding(READABLE_ID, "alias_orders");
        Instant now = Instant.now();

        // ruleA: failed earlier (20), then failed later (7) -> only latest (7) should count
        GovQualityRun ruleAOldFail = run(ruleA, binding, READABLE_ID);
        ruleAOldFail.setFailingRowCount(20);
        ruleAOldFail.setCreatedDate(now.minus(3, ChronoUnit.HOURS));
        GovQualityRun ruleALatestFail = run(ruleA, binding, READABLE_ID);
        ruleALatestFail.setFailingRowCount(7);
        ruleALatestFail.setCreatedDate(now.minus(1, ChronoUnit.HOURS));

        // ruleB: failed earlier (15), cleared by newer SUCCEEDED run -> 0 pending rows
        GovQualityRun ruleBOldFail = run(ruleB, binding, READABLE_ID);
        ruleBOldFail.setFailingRowCount(15);
        ruleBOldFail.setCreatedDate(now.minus(2, ChronoUnit.HOURS));
        GovQualityRun ruleBRecovered = run(ruleB, binding, READABLE_ID);
        ruleBRecovered.setStatus("SUCCEEDED");
        ruleBRecovered.setFailingRowCount(0);
        ruleBRecovered.setCreatedDate(now.minus(30, ChronoUnit.MINUTES));

        // ruleC: DRY_RUN failure -> must be excluded everywhere
        GovQualityRun ruleCDryRun = run(ruleC, binding, READABLE_ID);
        ruleCDryRun.setTriggerType("DRY_RUN");
        ruleCDryRun.setFailingRowCount(50);

        // ruleD: UNAVAILABLE / execution error -> excluded from pendingFixRows & topFailingDatasets
        GovQualityRun ruleDUnavailable = run(ruleD, binding, READABLE_ID);
        ruleDUnavailable.setRowsTotal(null);
        ruleDUnavailable.setFailingRowCount(99);
        ruleDUnavailable.setErrorCategory("SQL_EXECUTION_FAILED");

        when(datasetRepository.findAll()).thenReturn(List.of(dataset));
        when(readGuard.readableDatasetIds(List.of(dataset), "dept-a")).thenReturn(Set.of(READABLE_ID));
        when(ruleRepository.findAll()).thenReturn(List.of(ruleA, ruleB, ruleC, ruleD));
        when(bindingRepository.findAll()).thenReturn(List.of(binding));
        when(runRepository.findByCreatedDateAfterOrderByCreatedDateAsc(org.mockito.ArgumentMatchers.any()))
            .thenReturn(List.of(ruleALatestFail, ruleBRecovered, ruleCDryRun));
        when(runRepository.findLatestNonDryRuns(org.mockito.ArgumentMatchers.any(Pageable.class)))
            .thenReturn(List.of(ruleBRecovered, ruleALatestFail, ruleBOldFail, ruleAOldFail, ruleCDryRun, ruleDUnavailable));

        QualityDashboardService service = new QualityDashboardService(
            ruleRepository,
            bindingRepository,
            runRepository,
            datasetRepository,
            readGuard
        );

        var dashboard = service.getDashboard("dept-a");

        assertThat(dashboard.todayPassed()).isEqualTo(1);
        assertThat(dashboard.todayFailed()).isEqualTo(1);
        assertThat(dashboard.pendingFixRows()).isEqualTo(7);
        assertThat(dashboard.topFailingDatasets()).singleElement().satisfies(item -> {
            assertThat(item.name()).isEqualTo("核心订单资产");
            assertThat(item.failingRows()).isEqualTo(7);
        });
        assertThat(dashboard.recentFailedRuns()).singleElement().satisfies(item -> {
            assertThat(item.ruleName()).isEqualTo("规则A");
            assertThat(item.dataset()).isEqualTo("核心订单资产");
        });
    }

    @Test
    void ignoresNonTerminalRunsWhenEvaluatingPendingFixRowsAndDeduplicatesRuleVersionRuns() {
        GovRuleRepository ruleRepository = mock(GovRuleRepository.class);
        GovRuleBindingRepository bindingRepository = mock(GovRuleBindingRepository.class);
        GovQualityRunRepository runRepository = mock(GovQualityRunRepository.class);
        CatalogDatasetRepository datasetRepository = mock(CatalogDatasetRepository.class);
        QualityDatasetReadGuard readGuard = mock(QualityDatasetReadGuard.class);

        CatalogDataset dataset = dataset(READABLE_ID);
        dataset.setName("账务明细表");
        GovRule ruleA = rule("规则A", READABLE_ID);
        ruleA.setId(UUID.fromString("40000000-0000-0000-0000-000000000201"));
        GovRule ruleB = rule("规则B", READABLE_ID);
        ruleB.setId(UUID.fromString("40000000-0000-0000-0000-000000000202"));
        GovRuleVersion versionB = new GovRuleVersion();
        versionB.setId(UUID.fromString("40000000-0000-0000-0000-000000000302"));
        versionB.setRule(ruleB);

        GovRuleBinding binding = binding(READABLE_ID, "dwd_ledger");
        Instant now = Instant.now();

        // ruleA: failed (42 rows), then newer QUEUED / RUNNING / SKIPPED runs must NOT clear 42 pendingFixRows
        GovQualityRun ruleAFail = run(ruleA, binding, READABLE_ID);
        ruleAFail.setFailingRowCount(42);
        ruleAFail.setCreatedDate(now.minus(1, ChronoUnit.HOURS));
        GovQualityRun ruleARunning = run(ruleA, binding, READABLE_ID);
        ruleARunning.setStatus("RUNNING");
        ruleARunning.setCreatedDate(now.minus(10, ChronoUnit.MINUTES));
        GovQualityRun ruleASkipped = run(ruleA, binding, READABLE_ID);
        ruleASkipped.setStatus("SKIPPED");
        ruleASkipped.setCreatedDate(now.minus(5, ChronoUnit.MINUTES));
        GovQualityRun ruleAQueued = run(ruleA, binding, READABLE_ID);
        ruleAQueued.setStatus("QUEUED");
        ruleAQueued.setCreatedDate(now);

        // ruleB: historical runs linked ONLY via ruleVersion.rule (run.rule == null) must deduplicate & clear on recovery
        GovQualityRun ruleBOldFail = run(null, binding, READABLE_ID);
        ruleBOldFail.setRuleVersion(versionB);
        ruleBOldFail.setFailingRowCount(25);
        ruleBOldFail.setCreatedDate(now.minus(2, ChronoUnit.HOURS));
        GovQualityRun ruleBRecovered = run(null, binding, READABLE_ID);
        ruleBRecovered.setRuleVersion(versionB);
        ruleBRecovered.setStatus("SUCCEEDED");
        ruleBRecovered.setFailingRowCount(0);
        ruleBRecovered.setCreatedDate(now.minus(20, ChronoUnit.MINUTES));

        when(datasetRepository.findAll()).thenReturn(List.of(dataset));
        when(readGuard.readableDatasetIds(List.of(dataset), "dept-a")).thenReturn(Set.of(READABLE_ID));
        when(ruleRepository.findAll()).thenReturn(List.of(ruleA, ruleB));
        when(bindingRepository.findAll()).thenReturn(List.of(binding));
        when(runRepository.findByCreatedDateAfterOrderByCreatedDateAsc(org.mockito.ArgumentMatchers.any()))
            .thenReturn(List.of(ruleAFail, ruleBRecovered));
        when(runRepository.findLatestNonDryRuns(org.mockito.ArgumentMatchers.any(Pageable.class)))
            .thenReturn(List.of(ruleAQueued, ruleASkipped, ruleARunning, ruleBRecovered, ruleAFail, ruleBOldFail));

        QualityDashboardService service = new QualityDashboardService(
            ruleRepository,
            bindingRepository,
            runRepository,
            datasetRepository,
            readGuard
        );

        var dashboard = service.getDashboard("dept-a");

        assertThat(dashboard.pendingFixRows()).isEqualTo(42);
        assertThat(dashboard.topFailingDatasets()).singleElement().satisfies(item -> {
            assertThat(item.name()).isEqualTo("账务明细表");
            assertThat(item.failingRows()).isEqualTo(42);
        });
        assertThat(dashboard.recentFailedRuns()).singleElement().satisfies(item ->
            assertThat(item.ruleName()).isEqualTo("规则A")
        );
    }

    private static CatalogDataset dataset(UUID id) {
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(id);
        return dataset;
    }

    private static GovRule rule(String name, UUID datasetId) {
        GovRule rule = new GovRule();
        rule.setName(name);
        rule.setDatasetId(datasetId);
        rule.setEnabled(true);
        return rule;
    }

    private static GovRuleBinding binding(UUID datasetId, String alias) {
        GovRuleBinding binding = new GovRuleBinding();
        binding.setDatasetId(datasetId);
        binding.setDatasetAlias(alias);
        return binding;
    }

    private static GovQualityRun run(GovRule rule, GovRuleBinding binding, UUID datasetId) {
        GovQualityRun run = new GovQualityRun();
        run.setId(UUID.randomUUID());
        run.setRule(rule);
        run.setBinding(binding);
        run.setDatasetId(datasetId);
        run.setStatus("FAILED");
        run.setTriggerType("MANUAL");
        run.setRowsTotal(100);
        run.setCreatedDate(Instant.now());
        run.setFinishedAt(Instant.now());
        return run;
    }
}
