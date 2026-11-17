package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.etl.api.ApiHttpException;
import com.yuzhi.dts.ingestion.service.security.IngestionSensitiveConfigSupport;
import jakarta.validation.ConstraintViolationException;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.BindException;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ApiExceptionHandler.class);
    private static final Pattern FILE_TARGET_EXISTS_REASON = Pattern.compile(
        "目标表 (?:[A-Za-z_][A-Za-z0-9_]*\\.)?[A-Za-z_][A-Za-z0-9_]* 已存在，且不是本任务建的；"
            + "“新建目标表”不会覆盖已有表。请换一个表名，或改用“全量重建原表”并确认"
    );
    private static final Pattern FILE_TARGET_IN_USE_REASON = Pattern.compile(
        "目标表 (?:[A-Za-z_][A-Za-z0-9_]*\\.)?[A-Za-z_][A-Za-z0-9_]* 已被入湖任务“[^\\r\\n]{1,200}”（ID \\d{1,19}）使用；"
            + "一张落地表只能由一个任务写入，请换一个表名，或先删除原任务"
    );
    static final String FILE_TARGET_IN_USE_MESSAGE =
        "目标表已被其他接入任务使用，一张落地表只能由一个任务写入。请更换新表名；如果这张表是模型贴源表，可把写入目标改为“追加写入已有模型表”。";

    @ExceptionHandler(ApiHttpException.class)
    public ResponseEntity<ApiResponse<Object>> handleApiHttp(ApiHttpException ex) {
        LOG.warn(
            "External API call failed code={} status={} attempts={} detail={}",
            ex.getCode(),
            ex.getStatusCode(),
            ex.getAttempts(),
            IngestionSensitiveConfigSupport.sanitizeText(ex.getMessage())
        );
        return stableError(HttpStatus.BAD_GATEWAY.value(), "外部 API 调用失败", ex.getCode());
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Object>> handleStatus(ResponseStatusException ex) {
        int status = ex.getStatusCode().value();
        LOG.warn(
            "Request rejected status={} detail={}",
            status,
            IngestionSensitiveConfigSupport.sanitizeText(ex.getMessage())
        );
        if (status == HttpStatus.BAD_REQUEST.value() && "INGESTION_RAW_CREDENTIALS_FORBIDDEN".equals(ex.getReason())) {
            return stableError(status, "接入配置不能包含明文凭据，请使用托管连接或密钥引用", "INGESTION_RAW_CREDENTIALS_FORBIDDEN");
        }
        if (status == HttpStatus.CONFLICT.value() && ex.getReason() != null
            && FILE_TARGET_EXISTS_REASON.matcher(ex.getReason()).matches()) {
            return stableError(status, "目标表已存在，新建模式不会覆盖已有表。请选择已有模型表或更换新表名。", "INGESTION_FILE_TARGET_EXISTS");
        }
        if (status == HttpStatus.CONFLICT.value() && ex.getReason() != null
            && FILE_TARGET_IN_USE_REASON.matcher(ex.getReason()).matches()) {
            return stableError(status, FILE_TARGET_IN_USE_MESSAGE, "INGESTION_FILE_TARGET_IN_USE");
        }
        return stableError(status, stableStatusMessage(status), "HTTP_" + status);
    }

    @ExceptionHandler({ MethodArgumentNotValidException.class, BindException.class })
    public ResponseEntity<ApiResponse<Object>> handleValidation(Exception ex) {
        String message = "参数校验失败";
        if (ex instanceof MethodArgumentNotValidException manve) {
            message = summarizeErrors(manve.getAllErrors());
        } else if (ex instanceof BindException be) {
            message = summarizeErrors(be.getAllErrors());
        }
        return stableError(HttpStatus.BAD_REQUEST.value(), message, "VALIDATION_ERROR");
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Object>> handleConstraint(ConstraintViolationException ex) {
        String message = ex.getConstraintViolations()
            .stream()
            .map(v -> v.getPropertyPath() + ":" + v.getMessage())
            .collect(Collectors.joining("; "));
        if (message.isBlank()) {
            message = "参数校验失败";
        }
        return stableError(HttpStatus.BAD_REQUEST.value(), message, "VALIDATION_ERROR");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Object>> handleReadable(HttpMessageNotReadableException ex) {
        LOG.warn("Request body parse failed detail={}", IngestionSensitiveConfigSupport.sanitizeText(ex.getMessage()));
        return stableError(HttpStatus.BAD_REQUEST.value(), "请求体解析失败", "INVALID_REQUEST_BODY");
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Object>> handleAccessDenied(AccessDeniedException ex) {
        LOG.warn("Request forbidden type={}", ex.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(
            new ApiResponse<>(HttpStatus.FORBIDDEN.value(), "无权访问", "HTTP_403", null)
        );
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Object>> handleGeneric(Exception ex) {
        LOG.error(
            "Unhandled API error type={} detail={}",
            ex.getClass().getSimpleName(),
            IngestionSensitiveConfigSupport.sanitizeText(ex.getMessage())
        );
        return stableError(HttpStatus.INTERNAL_SERVER_ERROR.value(), "服务内部错误", "INTERNAL_ERROR");
    }

    @ExceptionHandler({ NoHandlerFoundException.class, NoResourceFoundException.class })
    public ResponseEntity<ApiResponse<Object>> handleNotFound(Exception ex) {
        return stableError(HttpStatus.NOT_FOUND.value(), "资源不存在", "HTTP_404");
    }

    private ResponseEntity<ApiResponse<Object>> stableError(int status, String message, String code) {
        return ResponseEntity.status(status).body(new ApiResponse<>(status, message, code, null));
    }

    private String stableStatusMessage(int status) {
        return switch (status) {
            case 400 -> "请求参数错误";
            case 401 -> "未认证";
            case 403 -> "无权访问";
            case 404 -> "资源不存在";
            case 409 -> "请求状态冲突";
            default -> status >= 500 ? "服务内部错误" : "请求失败";
        };
    }

    private String summarizeErrors(java.util.List<ObjectError> errors) {
        if (errors == null || errors.isEmpty()) {
            return "参数校验失败";
        }
        return errors.stream().map(ObjectError::getDefaultMessage).distinct().collect(Collectors.joining("; "));
    }
}
