package com.yuzhi.dts.dataservice.web;

/**
 * Error codes of the integration guide §6. Messages are fixed Chinese text; exception details are
 * never appended (F3/T02).
 */
public enum OpenApiError {
    PARAM_INVALID(400, "请求参数不正确"),
    TOKEN_INVALID(401, "无效令牌或令牌已过期"),
    IP_NOT_ALLOWED(403, "调用方 IP 不在白名单内"),
    API_NOT_AUTHORIZED(403, "该令牌未开通此接口"),
    FORBIDDEN(403, "该应用未开通此接口的写入权限"),
    LEVEL_NOT_ALLOWED(403, "接口密级高于应用允许的最高密级"),
    NOT_FOUND(404, "接口不存在"),
    METHOD_NOT_ALLOWED(405, "不支持的请求方法"),
    API_NOT_READY(409, "接口尚未配置完成，请联系 DTS 管理员"),
    RATE_LIMITED(429, "超过调用上限，请稍后重试"),
    INTERNAL_ERROR(500, "DTS 内部错误"),
    SERVICE_UNAVAILABLE(503, "服务暂不可用，请稍后重试");

    private final int httpStatus;
    private final String message;

    OpenApiError(int httpStatus, String message) {
        this.httpStatus = httpStatus;
        this.message = message;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String message() {
        return message;
    }

    public ApiEnvelope<Void> envelope() {
        return ApiEnvelope.error(name(), message);
    }
}
