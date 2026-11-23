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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class ModelRecomputeInputEvidence {

    static final int DEFAULT_MAX_TASK_LOOKUPS = 32;
    private static final long DEFAULT_LOOKUP_WINDOW_NANOS = Duration.ofSeconds(5).toNanos();

    public enum Status { CHANGED, MATCH, UNKNOWN }

    public record Comparison(Status status, String reason) {}

    record PreviewComparisons(Map<UUID, Comparison> byModel, Map<UUID, Comparison> byPlan) {}

    private record LatestBatch(InputFact fact, String unavailableReason) {}

    private final ModelRunInputFactsClient factsClient;
    private final int maxTaskLookups;
    private final long lookupWindowNanos;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ModelRunPlanEstimator estimator;

    @org.springframework.beans.factory.annotation.Autowired
    public ModelRecomputeInputEvidence(ModelRunInputFactsClient factsClient) {
        this(factsClient, DEFAULT_MAX_TASK_LOOKUPS, DEFAULT_LOOKUP_WINDOW_NANOS);
    }

    ModelRecomputeInputEvidence(ModelRunInputFactsClient factsClient, int maxTaskLookups, long lookupWindowNanos) {
        this.factsClient = factsClient;
        this.maxTaskLookups = maxTaskLookups;
        this.lookupWindowNanos = lookupWindowNanos;
    }

    PreviewComparisons compare(String environment, Map<UUID, ModelRecomputeModelReads.Inputs> models,
        Collection<View> previousPlans) {
        Map<Long, LatestBatch> latestByTask = new HashMap<>();
        Map<String, LatestBatch> latestBySnapshot = new HashMap<>();
        long deadline = System.nanoTime() + lookupWindowNanos;
        Map<UUID, Comparison> byModel = new LinkedHashMap<>();
        models.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            var reads = entry.getValue();
            byModel.put(entry.getKey(), compareBatches(environment, reads.sources(), reads.facts(), null, latestByTask, latestBySnapshot, deadline));
        });
        Map<UUID, Comparison> byPlan = new LinkedHashMap<>();
        for (var plan : previousPlans) {
            byPlan.put(plan.id(), comparePlan(environment, plan, latestByTask, latestBySnapshot, deadline));
        }
        return new PreviewComparisons(Map.copyOf(byModel), Map.copyOf(byPlan));
    }

    private Comparison comparePlan(String environment, View plan, Map<Long, LatestBatch> latestByTask,
        Map<String, LatestBatch> latestBySnapshot, long deadline) {
        if (!Objects.equals(environment, plan.environment()) || plan.request() == null || plan.inputs() == null
            || plan.upstreams() == null) {
            return unknown("缺少可核对的历史输入回执");
        }
        if (plan.request().sources().isEmpty()) {
            return unknown(plan.upstreams().isEmpty() ? "缺少可核对的历史接入批次" : "尚未核对外部上游的数据回执");
        }

        String unknownReason = plan.upstreams().isEmpty() ? null : "尚未核对外部上游的数据回执";
        return compareBatches(environment, plan.request().sources(), plan.inputs(), unknownReason, latestByTask, latestBySnapshot, deadline);
    }

    private Comparison compareBatches(String environment, List<SourceBatch> sources, List<InputFact> previousInputs,
        String unknownReason, Map<Long, LatestBatch> latestByTask, Map<String, LatestBatch> latestBySnapshot, long deadline) {
        Map<UUID, InputFact> previousByBinding = new HashMap<>();
        var duplicateBindings = new HashSet<UUID>();
        for (var previous : previousInputs) {
            if (previous == null) {
                unknownReason = "部分历史接入批次缺少回执";
            } else if (previousByBinding.putIfAbsent(previous.sourceBindingId(), previous) != null) {
                duplicateBindings.add(previous.sourceBindingId());
                unknownReason = "部分历史接入批次的回执重复";
            }
        }
        if (previousByBinding.size() != sources.size()) {
            unknownReason = "部分历史接入批次缺少回执";
        }

        for (var source : sources) {
            InputFact previous = previousByBinding.get(source.sourceBindingId());
            if (duplicateBindings.contains(source.sourceBindingId()) || !matchesHistoricalBatch(source, previous)) {
                unknownReason = "部分历史接入批次缺少可核对的回执";
                continue;
            }

            if (source.effectiveScope() == ModelRunPlanContract.InputScope.TABLE_SNAPSHOT) {
                String relation = previous.schemaName() + "." + previous.tableName();
                LatestBatch lookup = latestBySnapshot.get(relation);
                if (lookup == null) {
                    if (estimator == null) {
                        unknownReason = "部分来源表的全量快照暂时无法核对";
                        continue;
                    }
                    if (latestByTask.size() + latestBySnapshot.size() >= maxTaskLookups || System.nanoTime() - deadline >= 0) {
                        unknownReason = "预览读取达到上限，部分接入批次尚未核对";
                        continue;
                    }
                    lookup = readLatestSnapshot(source, previous, relation);
                    latestBySnapshot.put(relation, lookup);
                }
                if (lookup.fact() == null) {
                    unknownReason = lookup.unavailableReason();
                    continue;
                }
                var latest = lookup.fact();
                if (!previous.dataSourceId().equals(latest.dataSourceId())
                    || !previous.schemaName().equals(latest.schemaName())
                    || !previous.tableName().equals(latest.tableName())) {
                    unknownReason = "来源表目标与历史快照不一致";
                    continue;
                }
                if (!Objects.equals(latest.batchId(), previous.batchId())
                    || latest.committedRows() != previous.committedRows()
                    || !Objects.equals(latest.objectId(), previous.objectId())
                    || !Objects.equals(latest.columnDigest(), previous.columnDigest())) {
                    return new Comparison(Status.CHANGED, "发现来源表全量快照已更新");
                }
                continue;
            }

            LatestBatch lookup = latestByTask.get(source.ingestionTaskId());
            if (lookup == null) {
                if (latestByTask.size() + latestBySnapshot.size() >= maxTaskLookups || System.nanoTime() - deadline >= 0) {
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
            ? new Comparison(Status.MATCH, "已核对的输入与上次成功运行一致")
            : unknown(unknownReason);
    }

    private LatestBatch readLatestSnapshot(SourceBatch source, InputFact previous, String relation) {
        try {
            var latest = estimator.inspectTableSnapshot(source.sourceBindingId(), source.resolvedVersion(), relation, previous.committedAt());
            return new LatestBatch(latest, null);
        } catch (ModelSpecException unavailable) {
            return new LatestBatch(null, "部分来源表的全量快照暂时无法核对");
        }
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
        if (previous == null || source.effectiveScope() != previous.effectiveScope()
            || !source.resolvedVersion().equals(previous.resolvedVersion())
            || source.ingestionTaskId() != previous.taskId() || source.executionId() != previous.executionId()
            || !source.batchId().equals(previous.batchId()) || previous.committedRows() < 0
            || previous.dataSourceId() == null || previous.schemaName() == null || previous.tableName() == null) {
            return false;
        }
        if (source.effectiveScope() == ModelRunPlanContract.InputScope.TABLE_SNAPSHOT) {
            return Objects.equals(source.objectId(), previous.objectId())
                && Objects.equals(source.columnDigest(), previous.columnDigest());
        }
        return previous.committedAt() != null;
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
