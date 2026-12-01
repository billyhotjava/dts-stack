package com.yuzhi.dts.dataservice.web;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;

/** Every error leaves as {@code {status:-1, code, message, data:null}} without internal details. */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(OpenApiException.class)
    ResponseEntity<ApiEnvelope<Void>> openApi(OpenApiException ex, HttpServletRequest request) {
        request.setAttribute(com.yuzhi.dts.dataservice.access.OpenApiAccessFilter.ERROR_ATTRIBUTE, ex.error().name());
        return ResponseEntity.status(ex.error().httpStatus())
            .contentType(MediaType.APPLICATION_JSON)
            .body(ex.error().envelope());
    }

    @ExceptionHandler(ManagementException.class)
    ResponseEntity<ApiEnvelope<Void>> management(ManagementException ex) {
        return ResponseEntity.status(ex.httpStatus()).body(ApiEnvelope.error(ex.code(), ex.getMessage()));
    }

    @ExceptionHandler(
        {
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class,
        }
    )
    ResponseEntity<ApiEnvelope<Void>> badInput(Exception ex) {
        return ResponseEntity.status(400).body(OpenApiError.PARAM_INVALID.envelope());
    }

    @ExceptionHandler(NoHandlerFoundException.class)
    ResponseEntity<ApiEnvelope<Void>> notFound(NoHandlerFoundException ex) {
        return ResponseEntity.status(404).body(OpenApiError.NOT_FOUND.envelope());
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ApiEnvelope<Void>> method(HttpRequestMethodNotSupportedException ex) {
        return ResponseEntity.status(405).body(OpenApiError.METHOD_NOT_ALLOWED.envelope());
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiEnvelope<Void>> database(DataAccessException ex, HttpServletRequest request) {
        log.error("event=request_db_error path={} cause={}", request.getRequestURI(), ex.getClass().getSimpleName());
        return ResponseEntity.status(503).body(OpenApiError.SERVICE_UNAVAILABLE.envelope());
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiEnvelope<Void>> unexpected(Exception ex, HttpServletRequest request) {
        log.error("event=request_failed path={} cause={}", request.getRequestURI(), ex.getClass().getSimpleName(), ex);
        return ResponseEntity.status(500).body(OpenApiError.INTERNAL_ERROR.envelope());
    }
}
