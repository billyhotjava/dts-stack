package com.yuzhi.dts.ingestion.service.etl.api;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Keeps the most recent {@code event=api_*} diagnostic log lines in memory so maintainers can read them from the
 * web page when the server itself is out of reach. Only lines produced by this module's sanitized API diagnostics
 * are kept (see {@link ApiDiagnosticLogSupport}); the buffer is per process and cleared on restart.
 */
@Component
public class ApiDiagnosticEventBuffer {

    /** MDC key set while a connection diagnosis runs, so its own lines can be collected afterwards. */
    public static final String RUN_ID_MDC_KEY = "dtsApiDiagRun";
    public static final int CAPACITY = 500;
    static final int MAX_MESSAGE_CHARS = 4_000;
    private static final String MODULE_LOGGER = "com.yuzhi.dts.ingestion";
    private static final String EVENT_PREFIX = "event=api_";

    public record Event(Instant time, String level, String logger, String runId, String message) {}

    private final Deque<Event> events = new ArrayDeque<>(CAPACITY);
    private final Instant startedAt = Instant.now();
    private final BufferAppender appender = new BufferAppender();

    @PostConstruct
    public void attach() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        appender.setContext(context);
        appender.setName("API_DIAGNOSTIC_BUFFER");
        appender.start();
        context.getLogger(MODULE_LOGGER).addAppender(appender);
    }

    @PreDestroy
    public void detach() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        context.getLogger(MODULE_LOGGER).detachAppender(appender);
        appender.stop();
    }

    public Instant startedAt() {
        return startedAt;
    }

    /** Most recent events, oldest first. */
    public List<Event> recent(int limit) {
        int bounded = Math.max(1, Math.min(limit, CAPACITY));
        synchronized (events) {
            List<Event> all = new ArrayList<>(events);
            return List.copyOf(all.subList(Math.max(0, all.size() - bounded), all.size()));
        }
    }

    public List<Event> forRun(String runId) {
        synchronized (events) {
            return events.stream().filter(event -> runId.equals(event.runId())).toList();
        }
    }

    void record(ILoggingEvent event) {
        String message = event.getFormattedMessage();
        if (message == null || !message.startsWith(EVENT_PREFIX)) {
            return;
        }
        if (message.length() > MAX_MESSAGE_CHARS) {
            message = message.substring(0, MAX_MESSAGE_CHARS) + "...";
        }
        String loggerName = event.getLoggerName();
        Event entry = new Event(
            Instant.ofEpochMilli(event.getTimeStamp()),
            event.getLevel().toString(),
            loggerName.substring(loggerName.lastIndexOf('.') + 1),
            event.getMDCPropertyMap().get(RUN_ID_MDC_KEY),
            message
        );
        synchronized (events) {
            if (events.size() >= CAPACITY) {
                events.removeFirst();
            }
            events.addLast(entry);
        }
    }

    private final class BufferAppender extends AppenderBase<ILoggingEvent> {
        @Override
        protected void append(ILoggingEvent event) {
            record(event);
        }
    }
}
