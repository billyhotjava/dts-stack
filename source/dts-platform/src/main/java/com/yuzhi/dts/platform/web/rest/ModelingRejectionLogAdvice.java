package com.yuzhi.dts.platform.web.rest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * Writes one WARN line for every rejected modeling request (code, reason, path, HTTP status).
 * The modeling resources map their business exceptions to error bodies without logging, so the
 * failures users actually hit could not be counted or traced before.
 */
@ControllerAdvice
public class ModelingRejectionLogAdvice implements ResponseBodyAdvice<Object> {

    private static final Logger LOG = LoggerFactory.getLogger(ModelingRejectionLogAdvice.class);
    private static final String MODELING_PATH = "/api/modeling/";
    private static final int MAX_MESSAGE = 500;

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(
        Object body,
        MethodParameter returnType,
        MediaType selectedContentType,
        Class<? extends HttpMessageConverter<?>> selectedConverterType,
        ServerHttpRequest request,
        ServerHttpResponse response
    ) {
        if (!(body instanceof ApiResponse<?> api) || api.getStatus() != ResultStatus.ERROR.getCode()) return body;
        String path = request.getURI().getPath();
        if (path == null || !path.contains(MODELING_PATH)) return body;
        int status = response instanceof ServletServerHttpResponse servlet ? servlet.getServletResponse().getStatus() : 0;
        LOG.warn(
            "event=modeling_request_rejected method={} path={} status={} code={} message={}",
            request.getMethod(),
            path,
            status,
            api.getCode(),
            shorten(api.getMessage())
        );
        return body;
    }

    private static String shorten(String message) {
        if (message == null) return "";
        String flat = message.replaceAll("[\\r\\n]+", " ").strip();
        return flat.length() > MAX_MESSAGE ? flat.substring(0, MAX_MESSAGE) + "…" : flat;
    }
}
