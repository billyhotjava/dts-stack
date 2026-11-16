package com.yuzhi.dts.dataservice.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/** Writes JSON envelopes from servlet filters, where MVC message converters are not available. */
public final class JsonResponses {

    private JsonResponses() {}

    public static void write(HttpServletResponse response, ObjectMapper mapper, int httpStatus, Object body)
        throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.resetBuffer();
        response.setStatus(httpStatus);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.getOutputStream().write(mapper.writeValueAsBytes(body));
        response.flushBuffer();
    }

    public static void write(HttpServletResponse response, ObjectMapper mapper, OpenApiError error) throws IOException {
        write(response, mapper, error.httpStatus(), error.envelope());
    }
}
