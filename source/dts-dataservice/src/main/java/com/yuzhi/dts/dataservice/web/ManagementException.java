package com.yuzhi.dts.dataservice.web;

/** A management API error with a stable code and a fixed message for the UI. */
public class ManagementException extends RuntimeException {

    private final int httpStatus;
    private final String code;

    public ManagementException(int httpStatus, String code, String message) {
        super(message, null, false, false);
        this.httpStatus = httpStatus;
        this.code = code;
    }

    public static ManagementException badRequest(String code, String message) {
        return new ManagementException(400, code, message);
    }

    public static ManagementException notFound(String message) {
        return new ManagementException(404, "NOT_FOUND", message);
    }

    public static ManagementException conflict(String code, String message) {
        return new ManagementException(409, code, message);
    }

    public static ManagementException unavailable(String code, String message) {
        return new ManagementException(503, code, message);
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String code() {
        return code;
    }
}
