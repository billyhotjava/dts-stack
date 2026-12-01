package com.yuzhi.dts.admin.web.rest;

import com.yuzhi.dts.admin.service.audit.AdminAuditRequestState;
import com.yuzhi.dts.admin.web.rest.api.ApiResponse;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/** ApiResponse may report a business rejection with HTTP 200; preserve its actual audit outcome. */
@RestControllerAdvice
public class AdminAuditResponseAdvice implements ResponseBodyAdvice<Object> {
    @Override
    public boolean supports(MethodParameter method, Class<? extends HttpMessageConverter<?>> converter) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter method, MediaType contentType,
        Class<? extends HttpMessageConverter<?>> converter, ServerHttpRequest request, ServerHttpResponse response) {
        if (body instanceof ApiResponse<?> api && !"SUCCESS".equals(String.valueOf(api.getStatus()))
            && request instanceof ServletServerHttpRequest servlet) {
            servlet.getServletRequest().setAttribute(AdminAuditRequestState.BUSINESS_FAILURE, true);
            if (api.getMessage() != null && !api.getMessage().isBlank()) {
                servlet.getServletRequest().setAttribute(AdminAuditRequestState.BUSINESS_FAILURE_MESSAGE, api.getMessage().trim());
            }
        }
        return body;
    }
}
