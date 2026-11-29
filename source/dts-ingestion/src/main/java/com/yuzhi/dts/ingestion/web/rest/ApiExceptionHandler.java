package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.etl.api.ApiHttpException;
import com.yuzhi.dts.ingestion.service.security.IngestionSensitiveConfigSupport;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.util.StringUtils;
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
    private static final Pattern CODED_REASON = Pattern.compile("^([A-Z][A-Z0-9_]{2,80})(?:[：:]\\s*(.*))?$", Pattern.DOTALL);
    private static final List<String> SAFE_PASS_THROUGH_PREFIXES = List.of(
        "INGESTION_",
        "MODEL_INGESTION_",
        "MODEL_REFRESH_",
        "FILE_",
        "ODS_",
        "RESOURCE_",
        "TASK_CONCURRENCY_",
        "SOURCE_CONCURRENCY_",
        "PROJECT_CONCURRENCY_",
        "EXECUTION_WINDOW_",
        "SHARED_TARGET_"
    );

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
        String reason = ex.getReason();
        if (status == HttpStatus.BAD_REQUEST.value() && "INGESTION_RAW_CREDENTIALS_FORBIDDEN".equals(reason)) {
            return stableError(status, "接入配置不能包含明文凭据，请使用托管连接或密钥引用", "INGESTION_RAW_CREDENTIALS_FORBIDDEN");
        }
        if (status == HttpStatus.CONFLICT.value() && StringUtils.hasText(reason)) {
            Matcher staleMatcher = CODED_REASON.matcher(reason.trim());
            if (staleMatcher.matches() && "CLASSIFICATION_SEAL_STALE".equals(staleMatcher.group(1))) {
                return stableError(
                    status,
                    "CLASSIFICATION_SEAL_STALE: 数据密级封存已变化，请刷新页面后重试",
                    "CLASSIFICATION_SEAL_STALE"
                );
            }
        }
        if (StringUtils.hasText(reason)) {
            Matcher matcher = CODED_REASON.matcher(reason.trim());
            if (matcher.matches()) {
                String code = matcher.group(1);
                if (isSafePassThroughCode(code)) {
                    String detail = matcher.group(2);
                    String sanitized = StringUtils.hasText(detail)
                        ? IngestionSensitiveConfigSupport.sanitizeText(detail.trim())
                        : stableStatusMessage(status);
                    return stableError(status, sanitized, code);
                }
            }
        }
        return stableError(status, stableStatusMessage(status), "HTTP_" + status);
    }

    private static boolean isSafePassThroughCode(String code) {
        if (!StringUtils.hasText(code)) {
            return false;
        }
        for (String prefix : SAFE_PASS_THROUGH_PREFIXES) {
            if (code.startsWith(prefix)) {
                return true;
            }
        }
        return false;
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

    private String summarizeErrors(List<ObjectError> errors) {
        if (errors == null || errors.isEmpty()) {
            return "参数校验失败";
        }
        return errors.stream().map(ObjectError::getDefaultMessage).distinct().collect(Collectors.joining("; "));
    }
}
