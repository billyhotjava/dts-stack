package com.yuzhi.dts.platform.service.ops;

import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
class OpsApiRequestMetrics extends OncePerRequestFilter {

    static final String METER = "dts.ops.api.requests";
    static final String RESULT = "result";
    static final String SERVER_ERROR = "server_error";
    static final String OTHER = "other";
    private final LongAdder serverErrors = new LongAdder();
    private final LongAdder other = new LongAdder();

    OpsApiRequestMetrics(@Nullable MeterRegistry registry) {
        if (registry != null) {
            FunctionCounter.builder(METER, serverErrors, LongAdder::sum).tag(RESULT, SERVER_ERROR).register(registry);
            FunctionCounter.builder(METER, other, LongAdder::sum).tag(RESULT, OTHER).register(registry);
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(request.getContextPath() + "/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        boolean completed = false;
        try {
            chain.doFilter(request, response);
            completed = true;
        } finally {
            if (request.isAsyncStarted()) {
                request.getAsyncContext().addListener(new ApiRequestCompletion(response));
            } else {
                record(completed || response.isCommitted() ? response.getStatus() : 500);
            }
        }
    }

    Counts counts() {
        long errors = serverErrors.sum();
        return new Counts(errors + other.sum(), errors);
    }

    private void record(int status) {
        (status >= 500 && status < 600 ? serverErrors : other).increment();
    }

    record Counts(long requests, long serverErrors) {}

    private final class ApiRequestCompletion implements AsyncListener {

        private final HttpServletResponse response;

        private ApiRequestCompletion(HttpServletResponse response) {
            this.response = response;
        }

        @Override
        public void onComplete(AsyncEvent event) {
            record(response.getStatus());
        }

        @Override
        public void onStartAsync(AsyncEvent event) {
            event.getAsyncContext().addListener(this);
        }

        @Override
        public void onTimeout(AsyncEvent event) {
            // The async dispatch can still determine the final status.
        }

        @Override
        public void onError(AsyncEvent event) {
            // Record the response once after container error handling.
        }
    }
}
