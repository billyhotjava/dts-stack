package com.yuzhi.dts.mdm.service;

public class MdmApiException extends RuntimeException {

    private final int httpStatus;
    private final String code;
    private final String field;

    public MdmApiException(int httpStatus, String code, String message) {
        this(httpStatus, code, message, null);
    }

    MdmApiException(int httpStatus, String code, String message, String field) {
        super(message);
        this.httpStatus = httpStatus;
        this.code = code;
        this.field = field;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String code() {
        return code;
    }

    public String field() {
        return field;
    }

    public static MdmApiException badRequest(String code, String message) {
        return new MdmApiException(400, code, message);
    }

    public static MdmApiException notFound(String code, String message) {
        return new MdmApiException(404, code, message);
    }

    public static MdmApiException conflict(String code, String message) {
        return new MdmApiException(409, code, message);
    }
}
