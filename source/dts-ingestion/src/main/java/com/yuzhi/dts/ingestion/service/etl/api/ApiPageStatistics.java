package com.yuzhi.dts.ingestion.service.etl.api;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Retains counters and one cursor/endpoint per resource, never response bodies or row trees. */
final class ApiPageStatistics {
    private final Map<String, Map<String, Object>> resources = new LinkedHashMap<>();
    private long rowsRead;
    private long pages;
    private long bytes;

    void accept(ApiHttpEngine.ApiHttpResult page) {
        accept(page, page.records().size(), page.body() == null ? 0L : page.body().length);
    }

    void accept(ApiHttpEngine.ApiHttpResult page, long rows, long responseBytes) {
        rowsRead += rows;
        pages++;
        bytes += responseBytes;
        Map<String, Object> resource = resources.computeIfAbsent(page.resourceId(), id -> {
            Map<String, Object> stat = new LinkedHashMap<>();
            stat.put("resourceId", id);
            stat.put("status", "SUCCESS");
            stat.put("pageCount", 0L);
            stat.put("rowsRead", 0L);
            return stat;
        });
        resource.put("pageCount", (Long) resource.get("pageCount") + 1L);
        resource.put("rowsRead", (Long) resource.get("rowsRead") + rows);
        resource.put("httpStatus", page.statusCode());
        if (page.uri() != null) resource.put("endpoint", ApiRawLandingService.safeEndpoint(page.uri()));
        if (page.cursorValue() != null) resource.put("cursorValue", page.cursorValue());
    }

    long rowsRead() { return rowsRead; }

    Map<String, Object> metrics() {
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("pages", pages);
        metrics.put("resources", pages);
        metrics.put("resourceCount", resources.size());
        metrics.put("rowsRead", rowsRead);
        metrics.put("bytesRead", bytes);
        metrics.put("resourceStats", List.copyOf(resources.values()));
        return metrics;
    }
}
