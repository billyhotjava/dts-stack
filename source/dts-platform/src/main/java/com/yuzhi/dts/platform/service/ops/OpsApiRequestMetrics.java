package com.yuzhi.dts.platform.service.ops;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.stereotype.Component;

@Component
class OpsApiRequestMetrics implements ObservationHandler<ServerRequestObservationContext> {

    static final String METER = "dts.ops.api.requests";
    static final String RESULT = "result";
    static final String SERVER_ERROR = "server_error";
    static final String OTHER = "other";
    private static final Object API_REQUEST = new Object();

    private final Counter serverErrors;
    private final Counter other;

    OpsApiRequestMetrics(MeterRegistry registry) {
        serverErrors = registry.counter(METER, RESULT, SERVER_ERROR);
        other = registry.counter(METER, RESULT, OTHER);
    }

    @Override
    public boolean supportsContext(Observation.Context context) {
        return context instanceof ServerRequestObservationContext;
    }

    @Override
    public void onStart(ServerRequestObservationContext context) {
        HttpServletRequest request = context.getCarrier();
        if (request != null && request.getRequestURI().startsWith(request.getContextPath() + "/api/")) {
            context.put(API_REQUEST, Boolean.TRUE);
        }
    }

    @Override
    public void onStop(ServerRequestObservationContext context) {
        HttpServletResponse response = context.getResponse();
        if (!Boolean.TRUE.equals(context.remove(API_REQUEST)) || response == null) {
            return;
        }
        int status = response.getStatus();
        (status >= 500 && status < 600 ? serverErrors : other).increment();
    }
}
