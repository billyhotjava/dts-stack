package com.yuzhi.dts.mdm.service;

public class MdmApiException extends RuntimeException {

    private final int httpStatus;
    private final String code;

    public MdmApiException(int httpStatus, String code, String message) {
        super(message);
        this.httpStatus = httpStatus;
        this.code = code;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String code() {
        return code;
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
