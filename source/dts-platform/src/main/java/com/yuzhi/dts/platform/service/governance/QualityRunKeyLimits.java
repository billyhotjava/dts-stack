package com.yuzhi.dts.platform.service.governance;

/**
 * Length limits for quality workflow identifiers. They mirror the {@code gov_quality_workflow_run.idempotency_key}
 * (varchar 160) and {@code gov_quality_workflow_run/gov_quality_run.trigger_ref} (varchar 128) columns; callers that
 * derive identifiers must size them against these values instead of copying the numbers.
 */
public final class QualityRunKeyLimits {

    public static final int MAX_IDEMPOTENCY_KEY_LENGTH = 160;
    public static final int MAX_TRIGGER_REF_LENGTH = 128;
    /** A multi-rule workflow appends the rule index to its trigger ref for each child run. */
    public static final int MAX_MULTI_RULE_TRIGGER_REF_LENGTH = MAX_TRIGGER_REF_LENGTH - 3;

    private QualityRunKeyLimits() {}
}
