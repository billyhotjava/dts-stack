package com.yuzhi.dts.dataservice.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * Response wrapper of the integration guide §3.4: {@code {status, code, message, data}}.
 * status is 200 on success and -1 on failure; code is null on success.
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
@JsonPropertyOrder({ "status", "code", "message", "data" })
public record ApiEnvelope<T>(int status, String code, String message, T data) {

    public static final int SUCCESS = 200;
    public static final int FAILURE = -1;

    public static <T> ApiEnvelope<T> ok(T data) {
        return new ApiEnvelope<>(SUCCESS, null, "OK", data);
    }

    public static ApiEnvelope<Void> error(String code, String message) {
        return new ApiEnvelope<>(FAILURE, code, message, null);
    }
}
