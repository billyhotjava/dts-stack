package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.ChangeKind;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.DateRange;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Mode;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Request;

/** Chooses only supported replacement semantics. It cannot infer historical before-images from a latest-batch receipt. */
public final class ModelChangeImpactPolicy {
    private ModelChangeImpactPolicy() {}

    public static void requireSupported(Request request) {
        var intent = request.changeIntent();
        if (request.mode() == Mode.INITIALIZE && (request.outputRange() != null
            || request.sources().stream().anyMatch(source -> source.range() != null))) {
            throw invalid("初始化全量数据不能带日期范围；如需替换指定日期，请使用范围补数");
        }
        if (request.mode() == Mode.INCREMENTAL) {
            if (intent == null || intent.kind() != ChangeKind.KEY_STABLE_UPSERTS || !intent.affectedScopeConfirmed()
                || !intent.affectedRanges().isEmpty()) {
                throw invalid("逐键增量须确认本次仅新增或更新、业务键保持稳定且不含删除；键变化、删除和维度影响请使用完整范围补数");
            }
            return;
        }
        if (intent == null) return; // A plain range rebuild retains its existing explicit completeness confirmation.
        if (request.mode() != Mode.BACKFILL || intent.kind() == ChangeKind.KEY_STABLE_UPSERTS) {
            throw invalid("更正影响只用于范围补数，不能通过试算或首次装载声明已修复");
        }
        if (!intent.affectedScopeConfirmed() || intent.affectedRanges().isEmpty()) {
            throw invalid("请核对并确认更正影响范围；接入批次记录不能自动证明历史影响完整");
        }
        if (intent.kind() == ChangeKind.KEY_OR_DATE_CHANGE && intent.affectedRanges().size() != 2) {
            throw invalid("业务键或日期变化必须同时提供变更前、变更后的两段影响范围");
        }
        DateRange replacement = request.outputRange();
        if (replacement == null || intent.affectedRanges().stream().anyMatch(range -> !contains(replacement, range))) {
            throw invalid("补数范围必须包含全部已声明影响范围，且日期字段一致；请明确选择范围，系统不会自行扩大");
        }
        if (request.sources().stream().anyMatch(source -> source.range() != null)) {
            throw invalid("更正重算需要完整有效输入，不能再按变化行的来源日期裁剪；请移除来源过滤后重新计划");
        }
    }

    private static boolean contains(DateRange replacement, DateRange affected) {
        return replacement.field().equals(affected.field())
            && !affected.fromInclusive().isBefore(replacement.fromInclusive())
            && !affected.toExclusive().isAfter(replacement.toExclusive());
    }

    private static ModelSpecException invalid(String message) {
        return new ModelSpecException("MODEL_CHANGE_SCOPE_UNSUPPORTED", message, ModelSpecException.Kind.UNPROCESSABLE);
    }
}
