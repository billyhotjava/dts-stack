package com.yuzhi.dts.platform.web.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ResultStatus;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Rejects oversized or chunked model-archive uploads before Spring resolves multipart parts.
 *
 * <p>The one MiB allowance covers multipart boundaries around the configured archive limit
 * ({@code dts.modeling.import.limits.archive-bytes}). Nginx admits up to the hard cap; this filter
 * enforces the configured value, including for direct backend access in development.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public final class ModelArchiveUploadLimitFilter extends OncePerRequestFilter {

    static final String ARCHIVE_INSPECT_PATH = "/api/modeling/model-spec-imports/dbt/archive/inspect";
    static final long MULTIPART_OVERHEAD_BYTES = 1024L * 1024;

    private final ObjectMapper objectMapper;
    private final long maxRequestBytes;

    /**
     * Web slices load servlet filters without service beans, so the limits are optional here and fall back
     * to the defaults; the full application always provides the configured {@link ModelImportLimits}.
     */
    @Autowired
    public ModelArchiveUploadLimitFilter(ObjectMapper objectMapper, ObjectProvider<ModelImportLimits> limits) {
        this(objectMapper, limits.getIfAvailable(ModelImportLimits::defaults));
    }

    ModelArchiveUploadLimitFilter(ObjectMapper objectMapper, ModelImportLimits limits) {
        this.objectMapper = objectMapper;
        this.maxRequestBytes = limits.get(ModelImportLimits.Limit.ARCHIVE_BYTES) + MULTIPART_OVERHEAD_BYTES;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !HttpMethod.POST.matches(request.getMethod()) || !ARCHIVE_INSPECT_PATH.equals(request.getServletPath());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
        throws ServletException, IOException {
        long contentLength = request.getContentLengthLong();
        if (contentLength < 0) {
            reject(
                response,
                HttpStatus.LENGTH_REQUIRED,
                "MODEL_IMPORT_ARCHIVE_LENGTH_REQUIRED",
                "dbt ZIP 上传必须提供 Content-Length"
            );
            return;
        }
        if (contentLength > maxRequestBytes) {
            reject(
                response,
                HttpStatus.PAYLOAD_TOO_LARGE,
                "MODEL_IMPORT_ARCHIVE_TOO_LARGE",
                "dbt ZIP 请求体为 " + contentLength + " bytes，超过导入限额（ZIP 上限 " + (maxRequestBytes - MULTIPART_OVERHEAD_BYTES) + " bytes，配置项 dts.modeling.import.limits.archive-bytes）"
            );
            return;
        }
        filterChain.doFilter(request, response);
    }

    private void reject(HttpServletResponse response, HttpStatus status, String code, String message) throws IOException {
        response.setStatus(status.value());
        response.setCharacterEncoding(java.nio.charset.StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(
            response.getOutputStream(),
            new ApiResponse<>(ResultStatus.ERROR.getCode(), message, code, null)
        );
    }
}
