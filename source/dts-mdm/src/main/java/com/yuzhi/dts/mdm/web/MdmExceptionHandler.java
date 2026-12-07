package com.yuzhi.dts.mdm.web;

import com.yuzhi.dts.mdm.service.MdmApiException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;

@RestControllerAdvice
public class MdmExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(MdmExceptionHandler.class);

    @ExceptionHandler(MdmApiException.class)
    ResponseEntity<ApiEnvelope<?>> apiException(MdmApiException ex) {
        var data = ex.field() == null ? null : Map.of("field", ex.field());
        return ResponseEntity.status(ex.httpStatus()).body(new ApiEnvelope<>(ApiEnvelope.FAILURE, ex.code(), ex.getMessage(), data));
    }

    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<ApiEnvelope<Void>> duplicateKey(DuplicateKeyException ex) {
        return ResponseEntity.status(409).body(ApiEnvelope.error("DUPLICATE_KEY", "编码或唯一键已存在"));
    }

    @ExceptionHandler(
        {
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class,
            IllegalArgumentException.class,
        }
    )
    ResponseEntity<ApiEnvelope<Void>> badInput(Exception ex) {
        return ResponseEntity.status(400).body(ApiEnvelope.error("PARAM_INVALID", "请求参数无效"));
    }

    @ExceptionHandler(NoHandlerFoundException.class)
    ResponseEntity<ApiEnvelope<Void>> notFound(NoHandlerFoundException ex) {
        return ResponseEntity.status(404).body(ApiEnvelope.error("NOT_FOUND", "接口不存在"));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ApiEnvelope<Void>> methodNotAllowed(HttpRequestMethodNotSupportedException ex) {
        return ResponseEntity.status(405).body(ApiEnvelope.error("METHOD_NOT_ALLOWED", "不支持的请求方法"));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiEnvelope<Void>> database(DataAccessException ex, HttpServletRequest request) {
        log.error("mdm.request.db_error path={} cause={}", request.getRequestURI(), ex.getClass().getSimpleName());
        return ResponseEntity.status(503).body(ApiEnvelope.error("SERVICE_UNAVAILABLE", "主数据服务数据库不可用"));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiEnvelope<Void>> unexpected(Exception ex, HttpServletRequest request) {
        log.error("mdm.request.failed path={} cause={}", request.getRequestURI(), ex.getClass().getSimpleName(), ex);
        return ResponseEntity.status(500).body(ApiEnvelope.error("INTERNAL_ERROR", "主数据服务内部错误"));
    }
}
