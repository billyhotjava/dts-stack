package com.yuzhi.dts.admin.service.dept;

import org.springframework.http.HttpStatus;

/**
 * Structured domain exception for department code validation, collision, and maintenance authority rules.
 * Extends {@link IllegalArgumentException} for backwards compatibility with existing callers/handlers.
 */
public class DepartmentCodeException extends IllegalArgumentException {

    private final String errorCode;
    private final HttpStatus httpStatus;

    public DepartmentCodeException(String errorCode, HttpStatus httpStatus, String message) {
        super(message);
        this.errorCode = errorCode;
        this.httpStatus = httpStatus == null ? HttpStatus.BAD_REQUEST : httpStatus;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }
}
