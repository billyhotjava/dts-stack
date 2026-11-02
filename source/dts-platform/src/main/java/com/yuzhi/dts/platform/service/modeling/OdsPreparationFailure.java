package com.yuzhi.dts.platform.service.modeling;

import java.sql.SQLException;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Stable ODS error classification; no SQL, connection or business values are copied into messages.
 */
public final class OdsPreparationFailure extends IllegalStateException {
    private final String code;
    private final boolean retryable;

    public OdsPreparationFailure(String code, boolean retryable) {
        this(code, retryable, null);
    }

    public OdsPreparationFailure(String code, boolean retryable, Throwable cause) {
        super(code, cause);
        this.code = code;
        this.retryable = retryable;
    }

    public String code() {
        return code;
    }

    public boolean retryable() {
        return retryable;
    }

    public boolean claimLost() {
        return "ODS_DISPATCH_CLAIM_LOST".equals(code);
    }

    public static OdsPreparationFailure database(String fallback, SQLException failure) {
        String state = failure.getSQLState();
        if(failure instanceof java.sql.SQLTransientException || failure instanceof java.sql.SQLRecoverableException)
            return new OdsPreparationFailure("ODS_SCHEMA_CONNECTION_UNAVAILABLE",true,failure);
        if (Set.of("55P03", "40P01", "40001", "57014").contains(state == null ? "" : state))
            return new OdsPreparationFailure("ODS_TARGET_BUSY", true, failure);
        if (state != null
                && (state.startsWith("08") || state.startsWith("53") || state.startsWith("57")))
            return new OdsPreparationFailure("ODS_SCHEMA_CONNECTION_UNAVAILABLE", true, failure);
        if ("42P07".equals(state))
            return new OdsPreparationFailure("ODS_SCHEMA_PREVIEW_STALE", false, failure);
        return new OdsPreparationFailure(fallback, false, failure);
    }

    public static OdsPreparationFailure from(RuntimeException failure) {
        if (failure instanceof OdsPreparationFailure typed) return typed;
        String code = failure instanceof ModelReleaseCandidateException typed ? typed.code() : null;
        if (code == null) {
            var matcher =
                    Pattern.compile("^ODS_[A-Z0-9_]+")
                            .matcher(String.valueOf(failure.getMessage()));
            code = matcher.find() ? matcher.group() : "ODS_PREPARATION_FAILED";
        }
        return new OdsPreparationFailure(
                code,
                Set.of(
                                "ODS_TARGET_BUSY",
                                "ODS_SCHEMA_CONNECTION_UNAVAILABLE",
                                "ODS_SCHEMA_INSPECTION_FAILED",
                                "ODS_PREPARATION_BUSY",
                                "ODS_CREATION_PROVENANCE_UNAVAILABLE")
                        .contains(code),
                failure);
    }
}
