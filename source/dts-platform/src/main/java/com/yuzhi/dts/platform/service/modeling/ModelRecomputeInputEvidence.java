package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputFact;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.SourceBatch;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.View;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class ModelRecomputeInputEvidence {

    private static final int MAX_TASK_LOOKUPS = 8;
    private static final long LOOKUP_WINDOW_NANOS = Duration.ofSeconds(2).toNanos();

    public enum Status { CHANGED, MATCH, UNKNOWN }

    public record Comparison(Status status, String reason) {}

    private record LatestBatch(InputFact fact, String unavailableReason) {}

    private final ModelRunInputFactsClient factsClient;

    public ModelRecomputeInputEvidence(ModelRunInputFactsClient factsClient) {
        this.factsClient = factsClient;
    }

    public Map<UUID, Comparison> compare(String environment, Collection<View> previousPlans) {
        Map<UUID, Comparison> comparisons = new LinkedHashMap<>();
        Map<Long, LatestBatch> latestByTask = new HashMap<>();
        long deadline = System.nanoTime() + LOOKUP_WINDOW_NANOS;
        for (var plan : previousPlans) {
            comparisons.put(plan.id(), comparePlan(environment, plan, latestByTask, deadline));
        }
        return Map.copyOf(comparisons);
    }

    private Comparison comparePlan(String environment, View plan, Map<Long, LatestBatch> latestByTask, long deadline) {
        if (!Objects.equals(environment, plan.environment()) || plan.request() == null || plan.inputs() == null
            || plan.upstreams() == null) {
            return unknown("缺少可核对的历史输入回执");
        }
        if (plan.request().sources().isEmpty()) {
            return unknown(plan.upstreams().isEmpty() ? "缺少可核对的历史接入批次" : "尚未核对外部上游的数据回执");
        }

        Map<UUID, InputFact> previousByBinding = new HashMap<>();
        var duplicateBindings = new HashSet<UUID>();
        String unknownReason = plan.upstreams().isEmpty() ? null : "尚未核对外部上游的数据回执";
        for (var previous : plan.inputs()) {
            if (previous == null) {
                unknownReason = "部分历史接入批次缺少回执";
            } else if (previousByBinding.putIfAbsent(previous.sourceBindingId(), previous) != null) {
                duplicateBindings.add(previous.sourceBindingId());
                unknownReason = "部分历史接入批次的回执重复";
            }
        }
        if (previousByBinding.size() != plan.request().sources().size()) {
            unknownReason = "部分历史接入批次缺少回执";
        }

        for (var source : plan.request().sources()) {
            InputFact previous = previousByBinding.get(source.sourceBindingId());
            if (duplicateBindings.contains(source.sourceBindingId()) || !matchesHistoricalBatch(source, previous)) {
                unknownReason = "部分历史接入批次缺少可核对的回执";
                continue;
            }

            LatestBatch lookup = latestByTask.get(source.ingestionTaskId());
            if (lookup == null) {
                if (latestByTask.size() >= MAX_TASK_LOOKUPS || System.nanoTime() - deadline >= 0) {
                    unknownReason = "预览读取达到上限，部分接入批次尚未核对";
                    continue;
                }
                lookup = readLatest(source, environment);
                latestByTask.put(source.ingestionTaskId(), lookup);
            }
            if (lookup.fact() == null) {
                unknownReason = lookup.unavailableReason();
                continue;
            }

            var latest = lookup.fact();
            if (!sameTarget(previous, latest)) {
                unknownReason = "接入目标与历史回执不一致";
                continue;
            }
            if (latest.executionId() != previous.executionId() && !latest.batchId().equals(previous.batchId())
                && latest.committedAt().isAfter(previous.committedAt())) {
                return new Comparison(Status.CHANGED, "发现较新的已提交接入批次");
            }
            if (latest.executionId() != previous.executionId() || !latest.batchId().equals(previous.batchId())
                || latest.committedRows() != previous.committedRows() || !latest.committedAt().equals(previous.committedAt())
                || latest.coverageStatus() != previous.coverageStatus()) {
                unknownReason = "无法确认接入批次的提交顺序或回执一致性";
            }
        }
        return unknownReason == null
            ? new Comparison(Status.MATCH, "已核对的接入批次与上次成功运行一致")
            : unknown(unknownReason);
    }

    private LatestBatch readLatest(SourceBatch source, String environment) {
        try {
            var latest = factsClient.latest(source.sourceBindingId(), source.resolvedVersion(), source.ingestionTaskId(), environment);
            return new LatestBatch(latest, null);
        } catch (ModelSpecException | DateTimeParseException unavailable) {
            return new LatestBatch(null, "部分接入批次缺少可读取的已提交回执");
        }
    }

    private static boolean matchesHistoricalBatch(SourceBatch source, InputFact previous) {
        return previous != null && source.resolvedVersion().equals(previous.resolvedVersion())
            && source.ingestionTaskId() == previous.taskId() && source.executionId() == previous.executionId()
            && source.batchId().equals(previous.batchId()) && previous.committedAt() != null && previous.committedRows() >= 0
            && previous.dataSourceId() != null && previous.schemaName() != null && previous.tableName() != null;
    }

    private static boolean sameTarget(InputFact previous, InputFact latest) {
        return previous.taskId() == latest.taskId() && previous.dataSourceId().equals(latest.dataSourceId())
            && previous.schemaName().equals(latest.schemaName()) && previous.tableName().equals(latest.tableName())
            && Objects.equals(previous.physicalVersion(), latest.physicalVersion()) && Objects.equals(previous.objectId(), latest.objectId());
    }

    private static Comparison unknown(String reason) {
        return new Comparison(Status.UNKNOWN, reason);
    }
}
