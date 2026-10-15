package com.yuzhi.dts.analytics.service.analysis;

/**
 * The target database rejected the query itself (syntax error, unknown table/column, bad cast, read-only
 * violation ...). This is an authoring error, not a datasource outage: it must not be reported as 503 /
 * retryable, otherwise every incomplete SQL typed in the screen editor looks like an infrastructure failure.
 */
public class AnalysisQueryRejectedException extends AnalysisSpecValidationException {

    public static final String ERROR_CODE = "ANALYSIS_SQL_INVALID";

    private final String reason;

    public AnalysisQueryRejectedException(String reason, Throwable cause) {
        super(ERROR_CODE, "sql", reason);
        this.reason = reason;
        if (cause != null) initCause(cause);
    }

    public String getReason() {
        return reason;
    }
}
