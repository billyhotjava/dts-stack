package com.yuzhi.dts.platform.service.services;

/**
 * A data API query that cannot run, with the HTTP status dts-dataservice turns into its external error code.
 */
public class DataApiQueryException extends RuntimeException {

    public static final String NOT_FOUND = "API_NOT_FOUND";
    public static final String NOT_READY = "API_NOT_READY";
    public static final String LEVEL_NOT_ALLOWED = "LEVEL_NOT_ALLOWED";
    public static final String WRITE_NOT_ALLOWED = "WRITE_NOT_ALLOWED";
    public static final String BAD_REQUEST = "BAD_REQUEST";

    private final int status;
    private final String code;

    public DataApiQueryException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static DataApiQueryException notFound() {
        return new DataApiQueryException(404, NOT_FOUND, "接口不存在或未发布");
    }

    public static DataApiQueryException notReady(String message) {
        return new DataApiQueryException(409, NOT_READY, message);
    }

    public static DataApiQueryException levelNotAllowed() {
        return new DataApiQueryException(403, LEVEL_NOT_ALLOWED, "接口密级高于应用允许的最高密级");
    }

    public static DataApiQueryException writeNotAllowed(String message) {
        return new DataApiQueryException(403, WRITE_NOT_ALLOWED, message);
    }

    public static DataApiQueryException badRequest(String message) {
        return new DataApiQueryException(400, BAD_REQUEST, message);
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }
}
