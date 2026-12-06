package com.yuzhi.dts.platform.service.governance;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.governance.GovQualityRun;
import com.yuzhi.dts.platform.domain.governance.GovRule;
import com.yuzhi.dts.platform.domain.governance.GovRuleBinding;
import com.yuzhi.dts.platform.repository.governance.GovQualityRunRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleBindingRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.service.governance.dto.QualityDashboardDto;
import com.yuzhi.dts.platform.service.governance.dto.QualityDashboardDto.FailingDataset;
import com.yuzhi.dts.platform.service.governance.dto.QualityDashboardDto.RecentRun;
import com.yuzhi.dts.platform.service.governance.dto.QualityDashboardDto.TrendPoint;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class QualityDashboardService {

    private static final Logger log = LoggerFactory.getLogger(QualityDashboardService.class);

    private final GovRuleRepository ruleRepository;
    private final GovRuleBindingRepository bindingRepository;
    private final GovQualityRunRepository runRepository;
    private final CatalogDatasetRepository datasetRepository;
    private final QualityDatasetReadGuard datasetReadGuard;

    public QualityDashboardService(
        GovRuleRepository ruleRepository,
        GovRuleBindingRepository bindingRepository,
        GovQualityRunRepository runRepository,
        CatalogDatasetRepository datasetRepository,
        QualityDatasetReadGuard datasetReadGuard
    ) {
        this.ruleRepository = ruleRepository;
        this.bindingRepository = bindingRepository;
        this.runRepository = runRepository;
        this.datasetRepository = datasetRepository;
        this.datasetReadGuard = datasetReadGuard;
    }

    public QualityDashboardDto getDashboard(String activeDeptHeader) {
        var datasets = datasetRepository.findAll();
        Set<UUID> readableDatasetIds = datasetReadGuard.readableDatasetIds(datasets, activeDeptHeader);
        Map<UUID, String> catalogDatasetNames = new LinkedHashMap<>();
        Map<UUID, String> catalogHiveTables = new LinkedHashMap<>();
        for (CatalogDataset ds : datasets) {
            if (ds == null || ds.getId() == null) {
                continue;
            }
            if (StringUtils.isNotBlank(ds.getName())) {
                catalogDatasetNames.put(ds.getId(), ds.getName().trim());
            }
            if (StringUtils.isNotBlank(ds.getHiveTable())) {
                catalogHiveTables.put(ds.getId(), ds.getHiveTable().trim());
            }
        }

        // 1. ruleCount: enabled rules
        int ruleCount = (int) ruleRepository
            .findAll()
            .stream()
            .filter(rule -> Boolean.TRUE.equals(rule.getEnabled()))
            .filter(rule -> rule.getDatasetId() != null && readableDatasetIds.contains(rule.getDatasetId()))
            .count();

        // 2. coveredDatasets: distinct readable dataset IDs from bindings
        long coveredDatasets = bindingRepository
            .findAll()
            .stream()
            .map(GovRuleBinding::getDatasetId)
            .filter(readableDatasetIds::contains)
            .distinct()
            .count();

        // 3. totalDatasets: only assets readable in the current department scope
        int totalDatasets = readableDatasetIds.size();

        // 4 & 5. todayPassed / todayFailed (exclude DRY_RUN)
        ZoneId zone = ZoneId.systemDefault();
        Instant todayStart = LocalDate.now(zone).atStartOfDay(zone).toInstant();
        List<GovQualityRun> todayRuns = visibleRuns(
            runRepository.findByCreatedDateAfterOrderByCreatedDateAsc(todayStart),
            readableDatasetIds
        );

        int todayPassed = 0;
        int todayFailed = 0;
        for (GovQualityRun run : todayRuns) {
            if (isPassed(run.getStatus())) {
                todayPassed++;
            } else if ("FAILED".equalsIgnoreCase(run.getStatus())) {
                todayFailed++;
            }
        }

        // 5. pendingFixRows: deduplicate latest non-DRY_RUN run per (ruleId, datasetId), require EXACT & OK
        List<GovQualityRun> candidateRuns = runRepository.findLatestNonDryRuns(PageRequest.of(0, 1000));
        if (candidateRuns == null || candidateRuns.isEmpty()) {
            candidateRuns = runRepository.findTop100ByStatusOrderByCreatedDateDesc("FAILED");
        }
        List<GovQualityRun> failedRuns = latestFailedExactRuns(
            visibleRuns(candidateRuns, readableDatasetIds)
        );
        long pendingFixRows = failedRuns
            .stream()
            .map(GovQualityRun::getFailingRowCount)
            .filter(Objects::nonNull)
            .mapToLong(value -> Math.max(0, value))
            .sum();

        // 6. trend7d: pass rate per day for the last 7 days (exclude DRY_RUN)
        Instant sevenDaysAgo = Instant.now().minus(7, ChronoUnit.DAYS);
        List<GovQualityRun> recentRuns = visibleRuns(
            runRepository.findByCreatedDateAfterOrderByCreatedDateAsc(sevenDaysAgo),
            readableDatasetIds
        );
        List<TrendPoint> trend7d = computeTrend(recentRuns, zone);

        // 7. topFailingDatasets: group deduplicated FAILED EXACT runs by datasetId, sum failingRows, top 5
        List<FailingDataset> topFailingDatasets = computeTopFailingDatasets(
            failedRuns,
            catalogDatasetNames,
            catalogHiveTables
        );

        // 8. recentFailedRuns: last 10 deduplicated failed runs
        List<RecentRun> recentFailedRuns = failedRuns.stream()
            .limit(10)
            .map(run -> toRecentRun(run, catalogDatasetNames, catalogHiveTables))
            .toList();

        return new QualityDashboardDto(
            ruleCount,
            (int) coveredDatasets,
            totalDatasets,
            todayPassed,
            todayFailed,
            pendingFixRows,
            trend7d,
            topFailingDatasets,
            recentFailedRuns
        );
    }

    private List<GovQualityRun> visibleRuns(List<GovQualityRun> runs, Set<UUID> readableDatasetIds) {
        if (runs == null || runs.isEmpty() || readableDatasetIds.isEmpty()) {
            return List.of();
        }
        return runs
            .stream()
            .filter(run -> run != null && run.getDatasetId() != null && readableDatasetIds.contains(run.getDatasetId()))
            .filter(run -> !"DRY_RUN".equalsIgnoreCase(StringUtils.trimToEmpty(run.getTriggerType())))
            .toList();
    }

    private List<GovQualityRun> latestFailedExactRuns(List<GovQualityRun> runs) {
        if (runs == null || runs.isEmpty()) {
            return List.of();
        }
        Map<String, GovQualityRun> latestByRuleAndDataset = new LinkedHashMap<>();
        runs
            .stream()
            .filter(run -> run != null && isTerminalEvaluationStatus(run.getStatus()))
            .sorted(
                Comparator.comparing(
                    (GovQualityRun r) -> r.getCreatedDate() != null ? r.getCreatedDate() : r.getFinishedAt(),
                    Comparator.nullsLast(Comparator.reverseOrder())
                ).thenComparing(
                    GovQualityRun::getFinishedAt,
                    Comparator.nullsLast(Comparator.reverseOrder())
                )
            )
            .forEach(run -> {
                String ruleKey = resolveRuleKey(run);
                String key = ruleKey + ":" + run.getDatasetId();
                latestByRuleAndDataset.putIfAbsent(key, run);
            });

        List<GovQualityRun> failedExact = new ArrayList<>();
        for (GovQualityRun latest : latestByRuleAndDataset.values()) {
            if (!isFailedStatus(latest.getStatus())) {
                continue;
            }
            QualityExecutionOutcome outcome = QualityExecutionOutcome.read(latest);
            if ("EXACT".equals(outcome.statisticsStatus()) && "OK".equals(outcome.executionOutcome())) {
                failedExact.add(latest);
            }
        }
        return failedExact;
    }

    private String resolveRuleKey(GovQualityRun run) {
        if (run == null) {
            return "unknown";
        }
        if (run.getRule() != null && run.getRule().getId() != null) {
            return run.getRule().getId().toString();
        }
        if (
            run.getRuleVersion() != null &&
            run.getRuleVersion().getRule() != null &&
            run.getRuleVersion().getRule().getId() != null
        ) {
            return run.getRuleVersion().getRule().getId().toString();
        }
        return run.getId() != null ? "run:" + run.getId() : "unknown";
    }

    private boolean isTerminalEvaluationStatus(String status) {
        return isPassed(status) || isFailedStatus(status);
    }

    private boolean isFailedStatus(String status) {
        return "FAILED".equalsIgnoreCase(status) ||
            "ERROR".equalsIgnoreCase(status) ||
            "ABORTED".equalsIgnoreCase(status) ||
            "BLOCKED".equalsIgnoreCase(status) ||
            "TIMED_OUT".equalsIgnoreCase(status);
    }

    private List<TrendPoint> computeTrend(List<GovQualityRun> runs, ZoneId zone) {
        DateTimeFormatter fmt = DateTimeFormatter.ISO_LOCAL_DATE;
        LocalDate today = LocalDate.now(zone);
        LocalDate startDate = today.minusDays(6); // 7 days including today

        Map<LocalDate, List<GovQualityRun>> byDay = runs.stream()
            .filter(r -> r.getFinishedAt() != null || r.getCreatedDate() != null)
            .collect(Collectors.groupingBy(r -> {
                Instant ts = r.getFinishedAt() != null ? r.getFinishedAt() : r.getCreatedDate();
                return ts.atZone(zone).toLocalDate();
            }));

        List<TrendPoint> trend = new ArrayList<>();
        for (LocalDate day = startDate; !day.isAfter(today); day = day.plusDays(1)) {
            List<GovQualityRun> dayRuns = byDay.get(day);
            if (dayRuns != null && !dayRuns.isEmpty()) {
                long total = dayRuns.size();
                long passed = dayRuns.stream().filter(r -> isPassed(r.getStatus())).count();
                double passRate = Math.round((double) passed / total * 10000.0) / 100.0;
                trend.add(new TrendPoint(day.format(fmt), passRate));
            } else {
                trend.add(new TrendPoint(day.format(fmt), 0.0));
            }
        }
        return trend;
    }

    private List<FailingDataset> computeTopFailingDatasets(
        List<GovQualityRun> failedRuns,
        Map<UUID, String> catalogDatasetNames,
        Map<UUID, String> catalogHiveTables
    ) {
        Map<UUID, Long> byDataset = new LinkedHashMap<>();
        Map<UUID, String> datasetNames = new LinkedHashMap<>();

        for (GovQualityRun run : failedRuns) {
            if (run.getDatasetId() == null) {
                continue;
            }
            long failingRows = run.getFailingRowCount() != null ? Math.max(0, run.getFailingRowCount()) : 0L;
            byDataset.merge(run.getDatasetId(), failingRows, Long::sum);
            if (!datasetNames.containsKey(run.getDatasetId())) {
                String resolved = resolveDatasetName(run, catalogDatasetNames, catalogHiveTables);
                if (StringUtils.isNotBlank(resolved)) {
                    datasetNames.put(run.getDatasetId(), resolved);
                }
            }
        }

        return byDataset.entrySet().stream()
            .sorted(Map.Entry.<UUID, Long>comparingByValue().reversed())
            .limit(5)
            .map(e -> new FailingDataset(
                datasetNames.getOrDefault(e.getKey(), e.getKey().toString()),
                e.getValue()
            ))
            .toList();
    }

    private RecentRun toRecentRun(
        GovQualityRun run,
        Map<UUID, String> catalogDatasetNames,
        Map<UUID, String> catalogHiveTables
    ) {
        String ruleName = "";
        if (run.getRule() != null && run.getRule().getName() != null) {
            ruleName = run.getRule().getName();
        } else if (
            run.getRuleVersion() != null &&
            run.getRuleVersion().getRule() != null &&
            run.getRuleVersion().getRule().getName() != null
        ) {
            ruleName = run.getRuleVersion().getRule().getName();
        }
        String dataset = resolveDatasetName(run, catalogDatasetNames, catalogHiveTables);
        String time = run.getFinishedAt() != null ? run.getFinishedAt().toString() : "";
        String status = run.getStatus() != null ? run.getStatus() : "";
        return new RecentRun(ruleName, dataset, time, status);
    }

    private String resolveDatasetName(
        GovQualityRun run,
        Map<UUID, String> catalogDatasetNames,
        Map<UUID, String> catalogHiveTables
    ) {
        if (run == null || run.getDatasetId() == null) {
            return "";
        }
        String catalogName = catalogDatasetNames != null ? catalogDatasetNames.get(run.getDatasetId()) : null;
        if (StringUtils.isNotBlank(catalogName)) {
            return catalogName;
        }
        if (run.getBinding() != null && StringUtils.isNotBlank(run.getBinding().getDatasetAlias())) {
            return run.getBinding().getDatasetAlias().trim();
        }
        String hiveTable = catalogHiveTables != null ? catalogHiveTables.get(run.getDatasetId()) : null;
        if (StringUtils.isNotBlank(hiveTable)) {
            return hiveTable;
        }
        return run.getDatasetId().toString();
    }

    private boolean isPassed(String status) {
        return "SUCCESS".equalsIgnoreCase(status) || "SUCCEEDED".equalsIgnoreCase(status) || "PASSED".equalsIgnoreCase(status);
    }
}
