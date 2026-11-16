package com.yuzhi.dts.dataservice.web;

public class OpenApiException extends RuntimeException {

    private final OpenApiError error;

    public OpenApiException(OpenApiError error) {
        super(error.name(), null, false, false);
        this.error = error;
    }

    public OpenApiError error() {
        return error;
    }
}
