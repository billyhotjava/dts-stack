package com.yuzhi.dts.ingestion.service.etl.api;

/** A possible/confirmed target commit must be reconciled before retry or failure finalization. */
public final class ApiCommitUnconfirmedException extends ApiHttpException {
    public ApiCommitUnconfirmedException(String message, Throwable cause) {
        super("API_RUNTIME_COMMIT_UNCONFIRMED", message, null, 0, cause);
    }
}
