package com.yuzhi.dts.ingestion.service.etl.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.util.StringUtils;

public final class ApiRequestReplayPolicy {
    public static final String SNAPSHOT_FIELD = "apiReplayKey";
    private static final String READ_ONLY = "read-only";
    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    private ApiRequestReplayPolicy() {}

    public static String recordedKey(JsonNode runtimeSnapshot) {
        return runtimeSnapshot == null ? null : runtimeSnapshot.path(SNAPSHOT_FIELD).textValue();
    }

    public static String planKey(ExecutionPlan plan) {
        if (plan == null || plan.payload() == null) return null;
        Map<?, ?> source = map(plan.payload().get("sourceConfig"));
        // ApiHttpSourceConnector normalizes every supported task shape into this list.
        if (!(source.get("resources") instanceof List<?> resources) || resources.isEmpty()) return null;
        List<String> requestKeys = new ArrayList<>(resources.size());
        for (Object item : resources) {
            if (!(item instanceof Map<?, ?> resource) || resource.isEmpty()) return null;
            String key = requestKey(resource, source);
            if (key == null) return null;
            requestKeys.add(key);
        }
        if (requestKeys.stream().allMatch(READ_ONLY::equals)) return READ_ONLY;
        // Managed connection headers and credentials may change independently of the task revision.
        // Persist only a digest. Include effective keys because header spelling and insertion order affect overrides.
        try {
            byte[] config = MAPPER.writeValueAsBytes(List.of(
                String.valueOf(plan.payload().get("sourceDataSourceId")), source, requestKeys));
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(config));
        } catch (JsonProcessingException | NoSuchAlgorithmException ex) {
            throw new IllegalStateException("无法计算 API 请求重试标识", ex);
        }
    }

    static boolean retryAllowed(Map<?, ?> resource, Map<?, ?> source) {
        return requestKey(resource, source) != null;
    }

    private static String requestKey(Map<?, ?> resource, Map<?, ?> source) {
        Object method = resource.get("method");
        String verb = method == null || method.toString().isBlank() ? "GET" : method.toString().trim().toUpperCase(Locale.ROOT);
        return switch (verb) {
            case "GET", "HEAD" -> READ_ONLY;
            case "PUT", "DELETE" -> {
                Map<?, ?> override = map(resource.get("retryPolicy"));
                Object idempotent = override.containsKey("idempotent") ? override.get("idempotent") : map(source.get("retryPolicy")).get("idempotent");
                yield Boolean.parseBoolean(String.valueOf(idempotent)) || Boolean.parseBoolean(String.valueOf(resource.get("idempotent")))
                    ? "idempotent" : null;
            }
            case "POST", "PATCH" -> {
                Map<?, ?> auth = map(source.get("auth"));
                // A credential (especially a refreshed JWT) cannot act as a stable request key.
                if (("apiKey".equalsIgnoreCase(authField(auth, "provider")) && !"query".equalsIgnoreCase(authField(auth, "location"))
                        && IDEMPOTENCY_KEY.equalsIgnoreCase(authField(auth, "name")))
                    || ("jwtLogin".equalsIgnoreCase(authField(auth, "provider")) && "header".equalsIgnoreCase(authField(auth, "tokenPlacement"))
                        && IDEMPOTENCY_KEY.equalsIgnoreCase(authField(auth, "tokenHeaderName")))) yield null;
                Map<Object, Object> headers = new LinkedHashMap<>(map(source.get("defaultHeaders")));
                headers.putAll(map(resource.get("headers")));
                String key = null;
                for (var header : headers.entrySet()) {
                    if (IDEMPOTENCY_KEY.equalsIgnoreCase(String.valueOf(header.getKey())) && header.getValue() != null) {
                        key = header.getValue().toString();
                    }
                }
                yield StringUtils.hasText(key) ? "key:" + key : null;
            }
            default -> null;
        };
    }

    private static String authField(Map<?, ?> auth, String field) {
        Object value = auth.get(field);
        if (value == null) value = map(auth.get("config")).get(field);
        return value == null ? null : value.toString().trim();
    }

    private static Map<?, ?> map(Object value) {
        return value instanceof Map<?, ?> map ? map : Map.of();
    }
}
