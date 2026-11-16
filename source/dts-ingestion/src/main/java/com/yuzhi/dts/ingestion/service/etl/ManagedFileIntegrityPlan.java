package com.yuzhi.dts.ingestion.service.etl;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;

/** Managed file imports are complete batches. Business bad-row splitting belongs to F3. */
final class ManagedFileIntegrityPlan {
    private ManagedFileIntegrityPlan() {}
    @SuppressWarnings("unchecked")
    static void configure(Map<String, Object> job, Map<String, Object> source) {
        if (source == null || source.get("_fileId") == null || !(source.get("_fileLanding") instanceof Map<?, ?>)) return;
        Map<String, Object> body = (Map<String, Object>) job.get("job");
        Map<String, Object> settings = body.get("setting") instanceof Map<?, ?> existing
            ? new LinkedHashMap<>((Map<String, Object>) existing) : new LinkedHashMap<>();
        settings.put("errorLimit", Map.of("record", 0, "percentage", 0));
        body.put("setting", settings);
        for (Object entry : (List<?>) body.get("content")) {
            var content = (Map<String, Object>) entry;
            var writer = (Map<String, Object>) content.get("writer");
            if (!"postgresqlwriter".equalsIgnoreCase(String.valueOf(writer.get("name")))) continue;
            var parameters = (Map<String, Object>) writer.get("parameter");
            parameters.put("strictFileTypes", true);
            protectErrorDetails(parameters);
            if (parameters.get("connection") instanceof List<?> connections) {
                List<Map<String, Object>> protectedConnections = new ArrayList<>();
                for (Object connection : connections) {
                    var value = new LinkedHashMap<>((Map<String, Object>) connection);
                    protectErrorDetails(value);
                    protectedConnections.add(value);
                }
                parameters.put("connection", protectedConnections);
            }
        }
    }

    private static void protectErrorDetails(Map<String, Object> connection) {
        Object jdbc = connection.get("jdbcUrl");
        if (jdbc instanceof String url) connection.put("jdbcUrl", JdbcErrorPrivacy.connectionUrl(url));
        else if (jdbc instanceof List<?> urls) connection.put("jdbcUrl", urls.stream().map(value -> JdbcErrorPrivacy.connectionUrl((String) value)).toList());
    }
}
