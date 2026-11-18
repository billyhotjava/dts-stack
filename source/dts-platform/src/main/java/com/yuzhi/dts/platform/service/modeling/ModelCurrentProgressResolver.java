package com.yuzhi.dts.platform.service.modeling;

import static com.yuzhi.dts.platform.service.modeling.ModelCurrentProgress.State.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Shared presentation rules. Execution permission and readiness receipts keep their existing owners. */
public final class ModelCurrentProgressResolver {
    private static final Set<String> RUNNING = Set.of("preparing", "pending", "queued", "running");
    private static final Set<String> READY_DATA = Set.of("READY_CONFIRMED", "READY_INGESTED", "READY_EMPTY");

    private ModelCurrentProgressResolver() {}

    public static ModelCurrentProgress ods(ModelOdsIngestionObservation source) {
        if (source.suspended())
            return odsResult(source, NEEDS_ATTENTION, "ODS_TARGET_SUSPENDED", "目标表暂不可接入，请检查重建状态");
        if (!source.currentStructure())
            return odsResult(source, source.dataState() == null ? NOT_READY : NEEDS_ATTENTION,
                "ODS_STRUCTURE_NOT_CURRENT", "目标表结构尚未就绪，请检查当前模型版本");
        if (source.taskId() == null) {
            if ("READY_CONFIRMED".equals(source.dataState()))
                return odsResult(source, READY, "ODS_DATA_CONFIRMED", "数据已确认");
            if ("EXISTING_UNVERIFIED".equals(source.dataState()))
                return odsResult(source, NOT_READY, "ODS_HISTORY_CONFIRMATION_REQUIRED", "原表已复用 · 历史数据待确认");
            return odsResult(source, NOT_READY, "ODS_NOT_INGESTED", "尚未接入当前模型表");
        }
        if (!source.currentBinding())
            return odsResult(source, NEEDS_ATTENTION, "ODS_BINDING_STALE", "接入绑定已失效，请重新选择当前模型表");
        if (source.executionId() == null)
            return odsResult(source, NOT_READY, "ODS_TASK_NOT_RUN", "接入任务尚未执行");
        if (!source.currentExecution())
            return odsResult(source, NOT_READY, "ODS_EXECUTION_STALE", "绑定已更新，请重新执行接入");
        String status = source.executionStatus() == null ? "" : source.executionStatus().toLowerCase(java.util.Locale.ROOT);
        if (RUNNING.contains(status))
            return odsResult(source, PROCESSING, "ODS_INGESTION_RUNNING", "正在导入数据");
        if (!source.sealed())
            return odsResult(source, NEEDS_ATTENTION, "ODS_EXECUTION_UNVERIFIED", "接入执行记录未核验，请查看任务");
        long rejected = source.rowsFailed() == null ? 0 : source.rowsFailed();
        if (rejected > 0)
            return odsResult(source, NEEDS_ATTENTION, "ODS_ROWS_REJECTED",
                (source.overflow() ? "字段超长" : "接入校验失败") + "，拒绝 " + rejected + " 行");
        if ("failed".equals(status) || "cancelled".equals(status) || "cancel_requested".equals(status))
            return odsResult(source, NEEDS_ATTENTION, "ODS_INGESTION_FAILED",
                source.overflow() ? "字段超长，接入失败" : "接入未完成，请查看任务失败原因");
        if (!"success".equals(status))
            return odsResult(source, NEEDS_ATTENTION, "ODS_EXECUTION_UNVERIFIED", "接入结果尚未核验，请查看任务");
        if (!"full_refresh".equalsIgnoreCase(source.syncMode()))
            return odsResult(source, NOT_READY, "ODS_FULL_INGESTION_REQUIRED", "尚未确认完整接入，请执行全量接入");
        if (source.rowsRead() == null || source.rowsWritten() == null || source.rowsWritten() < 0
            || !source.rowsWritten().equals(source.rowsRead()))
            return odsResult(source, NEEDS_ATTENTION, "ODS_EXECUTION_UNVERIFIED", "接入行数未核对一致，请查看任务");
        if (!READY_DATA.contains(source.dataState()))
            return odsResult(source, PROCESSING, "ODS_RECEIPT_PENDING", "接入成功，正在确认数据");
        return odsResult(source, READY, "ODS_DATA_READY",
            source.rowsWritten() == 0 ? "接入成功，数据为空" : "接入成功");
    }

    public static ModelCurrentProgress model(String structure, String data, boolean ods,
        List<ModelOdsIngestionObservation> sources, boolean sourceReadFailed) {
        if ("BUILDING".equals(structure) || "RUNNING".equals(structure))
            return result(PROCESSING, "MODEL_STRUCTURE_RUNNING", "正在创建表结构", List.of());
        if ("FAILED".equals(structure))
            return result(NEEDS_ATTENTION, "MODEL_STRUCTURE_FAILED", "表结构准备失败，请查看构建记录", List.of());
        if (ods) {
            if (sourceReadFailed) return readFailed();
            if (!"READY".equals(structure))
                return result(NOT_READY, "MODEL_STRUCTURE_REQUIRED", "尚未创建当前模型表", List.of());
            return sources.isEmpty()
                ? result(NOT_READY, "ODS_NOT_INGESTED", "尚未接入当前模型表", List.of())
                : ods(sources.getFirst());
        }
        if ("SUCCEEDED".equals(data))
            return result(READY, "MODEL_RUN_COMMITTED", "最近一次运行已提交并核验", List.of());
        if ("TRIAL_SUCCEEDED".equals(data))
            return result(NOT_READY, "MODEL_TRIAL_SUCCEEDED", "隔离试算完成，尚未执行正式装载", List.of());
        if (Set.of("RUNNING", "QUEUED", "PENDING", "CLAIMED", "SUBMITTED").contains(data))
            return result(PROCESSING, "MODEL_BUILD_RUNNING", "数据运行中", List.of());
        if (Set.of("FAILED", "CANCELLED", "UNKNOWN", "UNVERIFIED").contains(data))
            return result(NEEDS_ATTENTION, "MODEL_BUILD_FAILED", "最近一次运行未完成或尚未核验，请查看运行记录", List.of());
        if (sourceReadFailed) return readFailed();
        List<ModelCurrentProgress.Upstream> upstreams = new ArrayList<>();
        ModelCurrentProgress failed = null, running = null, pending = null;
        String failedName = null, runningName = null, pendingName = null;
        for (var source : sources) {
            ModelCurrentProgress current = ods(source);
            upstreams.add(new ModelCurrentProgress.Upstream(source.modelSpecId(), source.tableName(),
                current.state(), current.reasonCode(), current.message(), current.taskId(), current.executionId()));
            if (current.state() == NEEDS_ATTENTION && failed == null) {
                failed = current; failedName = source.tableName();
            } else if (current.state() == PROCESSING && running == null) {
                running = current; runningName = source.tableName();
            } else if (current.state() == NOT_READY && pending == null) {
                pending = current; pendingName = source.tableName();
            }
        }
        if (failed != null)
            return result(NEEDS_ATTENTION, "MODEL_UPSTREAM_INGESTION_FAILED",
                "上游 " + failedName + "：" + failed.message(), upstreams);
        if (running != null)
            return result(PROCESSING, "MODEL_UPSTREAM_INGESTION_RUNNING",
                "上游 " + runningName + "：" + running.message(), upstreams);
        if (pending != null)
            return result(NOT_READY, "MODEL_UPSTREAM_NOT_READY",
                "等待 " + pendingName + " 接入数据；" + pending.message(), upstreams);
        if ("QUEUED".equals(data) || "WAITING_DATA".equals(data))
            return result(PROCESSING, "MODEL_BUILD_QUEUED",
                upstreams.isEmpty() ? "正在检查上游并安排构建" : "上游已就绪，等待构建", upstreams);
        return result(NOT_READY, "MODEL_BUILD_REQUIRED",
            "READY".equals(structure) ? "表结构已创建，尚未执行数据运行" : "尚未创建表结构", upstreams);
    }

    public static ModelCurrentProgress readFailed() {
        return result(NEEDS_ATTENTION, "MODEL_PROGRESS_READ_FAILED", "状态读取失败，请刷新重试", List.of());
    }

    private static ModelCurrentProgress odsResult(ModelOdsIngestionObservation source,
        ModelCurrentProgress.State state, String code, String message) {
        return new ModelCurrentProgress(state, code, message, source.taskId(), source.executionId(),
            List.of(), source.completedAt());
    }

    private static ModelCurrentProgress result(ModelCurrentProgress.State state, String code, String message,
        List<ModelCurrentProgress.Upstream> upstreams) {
        return new ModelCurrentProgress(state, code, message, null, null, upstreams, null);
    }
}
