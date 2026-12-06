package com.yuzhi.dts.platform.service.governance.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record QualityScoreResult(
    int overall,
    Integer overallDelta,
    List<DimensionScore> dimensions,
    List<TrendPoint> trend,
    List<RuleLatestRunSummaryDto> ruleLatestRuns
) {
    public QualityScoreResult(
        int overall,
        Integer overallDelta,
        List<DimensionScore> dimensions,
        List<TrendPoint> trend
    ) {
        this(overall, overallDelta, dimensions, trend, List.of());
    }

    public record DimensionScore(String type, int score, Integer delta) {}

    public record TrendPoint(String date, int overall) {}

    public record RuleLatestRunSummaryDto(
        UUID ruleId,
        UUID latestRunId,
        String status,
        BigDecimal passRate,
        Integer failingRowCount,
        Integer rowsTotal,
        String statisticsStatus,
        String executionOutcome,
        Instant finishedAt
    ) {}
}
