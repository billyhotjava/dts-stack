package com.yuzhi.dts.platform.service.modeling;

import java.util.Set;

/**
 * What a blocked build needs before another attempt can succeed. A candidate's artifacts are
 * immutable, so a block caused by the model content itself fails again on every retry of the
 * same candidate; only a new model revision or a new candidate can change the outcome.
 */
public enum ModelBuildFailureKind {
    /** The candidate's own SQL or configuration is rejected; retrying the same candidate cannot pass. */
    MODEL_CHANGE_REQUIRED,
    /** An upstream ODS table has no confirmed data yet; retry after ingestion. */
    WAITING_FOR_DATA,
    /** Environment or unknown failure; retrying the same candidate may succeed. */
    RETRYABLE;

    private static final Set<String> MODEL_CHANGE_CODES = Set.of(ModelingSqlReadSetGuard.CODE);
    private static final Set<String> WAITING_CODES = Set.of("ODS_UPSTREAM_DATA_NOT_READY");

    public static ModelBuildFailureKind of(String blockedCode) {
        if (blockedCode == null) return RETRYABLE;
        String code = blockedCode.trim();
        if (MODEL_CHANGE_CODES.contains(code)) return MODEL_CHANGE_REQUIRED;
        if (WAITING_CODES.contains(code)) return WAITING_FOR_DATA;
        return RETRYABLE;
    }
}
