package com.yuzhi.dts.ingestion.service.etl.api;

public class ApiHttpException extends RuntimeException {

    private final String code;
    private final Integer statusCode;
    private final int attempts;
    private final boolean retryableTokenFailure;

    public ApiHttpException(String code, String message, Integer statusCode, int attempts) {
        this(code, message, statusCode, attempts, null, false);
    }

    public ApiHttpException(String code, String message, Integer statusCode, int attempts, Throwable cause) {
        this(code, message, statusCode, attempts, cause, false);
    }

    private ApiHttpException(
        String code,
        String message,
        Integer statusCode,
        int attempts,
        Throwable cause,
        boolean retryableTokenFailure
    ) {
        super(message, cause);
        this.code = code;
        this.statusCode = statusCode;
        this.attempts = attempts;
        this.retryableTokenFailure = retryableTokenFailure;
    }

    static ApiHttpException tokenExpired(int statusCode, int attempts) {
        return new ApiHttpException("API_RUNTIME_AUTH", "API 访问令牌已失效，请重新获取令牌", statusCode, attempts, null, true);
    }

    public String getCode() {
        return code;
    }

    public Integer getStatusCode() {
        return statusCode;
    }

    public int getAttempts() {
        return attempts;
    }

    boolean isRetryableTokenFailure() {
        return retryableTokenFailure;
    }
}
