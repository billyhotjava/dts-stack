package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/** Data-operation intent; a plan never changes a definition, deployment or successful data receipt. */
public final class ModelRunPlanContract {
    private ModelRunPlanContract() {}

    public enum Mode { TRIAL, INITIALIZE, INCREMENTAL, BACKFILL }
    public enum InputScope { SINGLE_BATCH, TABLE_SNAPSHOT }
    public enum InputCoverage { RANGE, AS_OF, UNSPECIFIED, UNKNOWN }
    public enum ChangeKind { KEY_STABLE_UPSERTS, VALUE_CORRECTION, DELETE, KEY_OR_DATE_CHANGE, DIMENSION_CHANGE }
    /** Operator-supplied impact evidence; it is never a producer's coverage guarantee. */
    public record ChangeIntent(ChangeKind kind, List<DateRange> affectedRanges, boolean affectedScopeConfirmed) {
        public ChangeIntent {
            if (kind == null || affectedRanges == null || affectedRanges.size() > 32
                || affectedRanges.stream().anyMatch(java.util.Objects::isNull)) throw invalid("请明确变更类型及影响范围，最多32段");
            affectedRanges = List.copyOf(affectedRanges);
        }
    }

    public record DateRange(String field, LocalDate fromInclusive, LocalDate toExclusive) {
        public DateRange {
            identifier(field);
            if (fromInclusive == null || toExclusive == null || !fromInclusive.isBefore(toExclusive)) {
                throw invalid("请提供有效的开始日期和结束日期，结束日期不包含在范围内");
            }
        }
    }

    /** Only committed producer receipts or verified physical table snapshots can identify an input. */
    public record SourceBatch(UUID sourceBindingId, String resolvedVersion, long ingestionTaskId,
                              String batchId, long executionId, DateRange range,
                              @JsonInclude(JsonInclude.Include.NON_NULL) InputScope inputScope,
                              @JsonInclude(JsonInclude.Include.NON_NULL) Long objectId,
                              @JsonInclude(JsonInclude.Include.NON_NULL) String columnDigest) {
        public SourceBatch(UUID sourceBindingId, String resolvedVersion, long ingestionTaskId,
            String batchId, long executionId, DateRange range) {
            this(sourceBindingId, resolvedVersion, ingestionTaskId, batchId, executionId, range, null, null, null);
        }
        public SourceBatch {
            if (sourceBindingId == null || resolvedVersion == null || resolvedVersion.isBlank() || resolvedVersion.length() > 512) {
                throw invalid("请明确来源版本、已提交执行和批次");
            }
            if (inputScope == InputScope.TABLE_SNAPSHOT) {
                if (ingestionTaskId != 0 || executionId != 0 || batchId == null
                    || !batchId.matches("table-snapshot:(?:v1|r1):[0-9a-f]{32}")
                    || objectId == null || objectId < 1 || objectId > 4294967295L
                    || columnDigest == null || !columnDigest.matches("[0-9a-f]{32}")) {
                    throw invalid("请先读取有效的来源物理表全量快照");
                }
            } else {
                if (ingestionTaskId < 1 || executionId < 1 || batchId == null
                    || !batchId.matches("[A-Za-z0-9_.:-]{1,200}")) {
                    throw invalid("请明确来源版本、已提交执行和批次");
                }
            }
        }
        public InputScope effectiveScope() {
            return inputScope == null ? InputScope.SINGLE_BATCH : inputScope;
        }
    }

    public record Budget(long maxInputRows, long maxOutputRowsPerModel, BigDecimal maxEstimatedCost,
                         int timeoutSeconds, int threads) {
        public Budget {
            if (maxInputRows < 1 || maxOutputRowsPerModel < 1 || maxEstimatedCost == null
                || maxEstimatedCost.signum() <= 0 || maxEstimatedCost.precision() > 24
                || maxEstimatedCost.scale() > 8 || maxEstimatedCost.scale() < -8) {
                throw invalid("请明确输入行数、输出估算和查询成本预算");
            }
            new ModelExecutionBudget(timeoutSeconds, threads);
        }
    }

    public record Request(int bindingVersion, Mode mode, List<SourceBatch> sources,
                          DateRange outputRange, Budget budget,String replacementReason, boolean completeRangeReplacementConfirmed,
                          ChangeIntent changeIntent,
                          @JsonInclude(JsonInclude.Include.NON_EMPTY) List<UUID> selectedModelSpecIds,
                          @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean includeDownstream,
                          @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean initializeFromSelectedBatches) {
        public Request(int bindingVersion, Mode mode, List<SourceBatch> sources, DateRange outputRange, Budget budget,
            String replacementReason, boolean completeRangeReplacementConfirmed, ChangeIntent changeIntent,
            List<UUID> selectedModelSpecIds, boolean includeDownstream) {
            this(bindingVersion, mode, sources, outputRange, budget, replacementReason, completeRangeReplacementConfirmed,
                changeIntent, selectedModelSpecIds, includeDownstream, false);
        }
        public Request(int bindingVersion, Mode mode, List<SourceBatch> sources, DateRange outputRange, Budget budget,
            String replacementReason, boolean completeRangeReplacementConfirmed, ChangeIntent changeIntent) {
            this(bindingVersion, mode, sources, outputRange, budget, replacementReason, completeRangeReplacementConfirmed,
                changeIntent, List.of(), false);
        }
        public Request(int bindingVersion,Mode mode,List<SourceBatch> sources,DateRange outputRange,Budget budget) {
            this(bindingVersion,mode,sources,outputRange,budget,null,false,null);
        }
        public Request(int bindingVersion,Mode mode,List<SourceBatch> sources,DateRange outputRange,Budget budget,String replacementReason) {
            this(bindingVersion,mode,sources,outputRange,budget,replacementReason,false,null);
        }
        public Request(int bindingVersion,Mode mode,List<SourceBatch> sources,DateRange outputRange,Budget budget,
            String replacementReason,boolean completeRangeReplacementConfirmed) {
            this(bindingVersion,mode,sources,outputRange,budget,replacementReason,completeRangeReplacementConfirmed,null);
        }
        public Request {
            if (bindingVersion < 1 || mode == null || budget == null || sources == null
                || sources.size() > 100 || sources.stream().anyMatch(java.util.Objects::isNull)) {
                throw invalid("请明确任务版本、运行方式、输入批次和资源预算");
            }
            sources = List.copyOf(sources);
            if (initializeFromSelectedBatches && (mode != Mode.INITIALIZE || sources.isEmpty())) {
                throw invalid("以所选批次作为完整文件快照只适用于有输入来源的全量重算");
            }
            if (initializeFromSelectedBatches && sources.stream().anyMatch(source -> source.effectiveScope() == InputScope.TABLE_SNAPSHOT)) {
                throw invalid("来源物理表全量快照与按所选批次快照不能混用");
            }
            selectedModelSpecIds = validateModelSelection(selectedModelSpecIds, includeDownstream);
            var seen = new HashSet<UUID>();
            for (var source : sources) {
                if (!seen.add(source.sourceBindingId())) throw invalid("同一来源不能重复指定批次");
                if (mode == Mode.INCREMENTAL && source.effectiveScope() == InputScope.TABLE_SNAPSHOT) {
                    throw invalid("逐键增量仅支持单次已提交接入批次；如需基于全表重算，请选择全量重算或按日期范围补数");
                }
            }
            if ((mode == Mode.TRIAL || mode == Mode.BACKFILL) && outputRange == null) {
                throw invalid("试算和补数必须明确输出日期范围");
            }
            if(mode==Mode.BACKFILL && (replacementReason==null || replacementReason.trim().length()<5 || replacementReason.length()>500)) {
                throw invalid("范围补数会重建该范围的目标数据，请说明本次替换依据（5至500字）");
            }
            if (mode==Mode.BACKFILL && !completeRangeReplacementConfirmed) {
                throw invalid("范围替换前须确认所选输入包含该业务范围的完整有效明细（含未变更行）；仅有变化行请先准备完整范围输入");
            }
        }

        Request freezeModelSelection(List<UUID> modelIds) {
            return new Request(bindingVersion, mode, sources, outputRange, budget, replacementReason,
                completeRangeReplacementConfirmed, changeIntent, modelIds, false, initializeFromSelectedBatches);
        }
    }

    static List<UUID> validateModelSelection(List<UUID> ids, boolean includeDownstream) {
        if (ids == null || ids.isEmpty()) {
            if (includeDownstream) throw invalid("请先选择需要计算的模型");
            return List.of();
        }
        if (ids.size() > 100 || ids.stream().anyMatch(java.util.Objects::isNull) || new HashSet<>(ids).size() != ids.size()) {
            throw invalid("请选择不重复的模型，单次最多 100 个");
        }
        return List.copyOf(ids);
    }

    public record InputFact(UUID sourceBindingId, String resolvedVersion, long taskId, long executionId,
                            String batchId, long committedRows, String schemaName, String tableName,
                            String dataSourceId, String physicalVersion, Instant committedAt, InputCoverage coverageStatus, Long objectId,
                            @JsonInclude(JsonInclude.Include.NON_NULL) InputScope inputScope,
                            @JsonInclude(JsonInclude.Include.NON_NULL) String columnDigest) {
        public InputFact(UUID sourceBindingId,String resolvedVersion,long taskId,long executionId,String batchId,long committedRows,
            String schemaName,String tableName,String dataSourceId,String physicalVersion,Instant committedAt) {
            this(sourceBindingId,resolvedVersion,taskId,executionId,batchId,committedRows,schemaName,tableName,dataSourceId,physicalVersion,committedAt,InputCoverage.UNKNOWN,null,null,null);
        }
        public InputFact(UUID sourceBindingId,String resolvedVersion,long taskId,long executionId,String batchId,long committedRows,
            String schemaName,String tableName,String dataSourceId,String physicalVersion,Instant committedAt,InputCoverage coverageStatus) {
            this(sourceBindingId,resolvedVersion,taskId,executionId,batchId,committedRows,schemaName,tableName,dataSourceId,physicalVersion,committedAt,coverageStatus,null,null,null);
        }
        public InputFact(UUID sourceBindingId,String resolvedVersion,long taskId,long executionId,String batchId,long committedRows,
            String schemaName,String tableName,String dataSourceId,String physicalVersion,Instant committedAt,InputCoverage coverageStatus,Long objectId) {
            this(sourceBindingId,resolvedVersion,taskId,executionId,batchId,committedRows,schemaName,tableName,dataSourceId,physicalVersion,committedAt,coverageStatus,objectId,null,null);
        }
        public InputFact { if (coverageStatus==null) coverageStatus=InputCoverage.UNKNOWN; }
        public InputScope effectiveScope() {
            return inputScope == null ? InputScope.SINGLE_BATCH : inputScope;
        }
    }

    public record Estimate(String kind, UUID objectId, BigDecimal totalCost, long outputRows) {}
    public record Target(UUID dataSourceId,String database,String schema,String credentialVersionRef) {}
    public record ConfirmedTable(UUID physicalVersion, long objectId, String schemaFingerprint, String columnDigest) {}
    public record UpstreamInput(OperationalModelDependencies.Pin pin,UUID dataRunGroupId,String receiptChecksum,
        String databaseName,String schemaName,String identifier,long estimatedRows,Instant committedAt,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) ConfirmedTable confirmedTable) {
        public UpstreamInput(OperationalModelDependencies.Pin pin,UUID group,String checksum,String database,
                String schema,String table,long estimatedRows,Instant committedAt) {
            this(pin,group,checksum,database,schema,table,estimatedRows,committedAt,null);
        }
    }

    public record View(UUID id, UUID planId, UUID bindingId, int bindingVersion, String environment,
                       String targetKey, Target target, String scopeChecksum, String deploymentChecksum, String bundleChecksum,
                       String checksum, Request request, List<InputFact> inputs,List<UpstreamInput> upstreams,List<Estimate> estimates,
                       Instant createdAt, Instant expiresAt, UUID consumedRunGroupId) {}

    static String identifier(String value) {
        if (value == null || !value.matches("[A-Za-z_][A-Za-z0-9_]{0,62}")) {
            throw invalid("范围字段名称不合法");
        }
        return value;
    }

    static ModelSpecException invalid(String message) {
        return new ModelSpecException("MODEL_RUN_PLAN_REQUEST_INVALID", message, ModelSpecException.Kind.BAD_REQUEST);
    }
}
