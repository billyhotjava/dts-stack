package com.yuzhi.dts.platform.service.openmetadata;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The OM payload can include samples, value distributions and min/max values. Keep only safe profile statistics. */
public final class OpenMetadataProfileData {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> JSON_OBJECT = new TypeReference<>() {};
    private static final Set<String> PROFILE_KEYS = Set.of("profile", "tableProfile", "columnProfile");
    private static final List<String> COUNTS = List.of(
        "timestamp", "rowCount", "columnCount", "sizeInByte", "valuesCount", "nullCount", "distinctCount", "uniqueCount"
    );

    private OpenMetadataProfileData() {}

    public static Map<String, Object> profile(Object raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (!(raw instanceof Map<?, ?> values)) return result;
        for (String key : COUNTS) {
            if (values.get(key) instanceof Number value && isNonNegativeNumber(value)) result.put(key, value);
        }
        if (values.get("profileSampleType") instanceof String type && ("ROWS".equals(type) || "PERCENTAGE".equals(type)) &&
            values.get("profileSample") instanceof Number sample && isNonNegativeNumber(sample) &&
            sample.doubleValue() > 0 && (!"PERCENTAGE".equals(type) || sample.doubleValue() <= 100)) {
            result.put("profileSampleType", type);
            result.put("profileSample", sample);
        }
        return result;
    }

    private static boolean isNonNegativeNumber(Number value) {
        double number = value.doubleValue();
        return Double.isFinite(number) && number >= 0;
    }

    public static Map<String, Object> metadata(Map<?, ?> raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        raw.forEach((key, value) -> {
            if (!(key instanceof String name) || "sampleData".equals(name)) return;
            if (PROFILE_KEYS.contains(name)) {
                var safeProfile = profile(value);
                if (!safeProfile.isEmpty()) result.put(name, safeProfile);
            } else {
                result.put(name, sanitizeValue(value));
            }
        });
        return result;
    }

    private static Object sanitizeValue(Object value) {
        if (value instanceof Map<?, ?> map) return metadata(map);
        if (value instanceof List<?> list) return list.stream().map(OpenMetadataProfileData::sanitizeValue).toList();
        return value;
    }

    public static String profileJson(String json) {
        return sanitizeJson(json, true);
    }

    public static String metadataJson(String json) {
        return sanitizeJson(json, false);
    }

    private static String sanitizeJson(String json, boolean profileOnly) {
        if (json == null) return null;
        try {
            Map<String, Object> parsed = JSON.readValue(json, JSON_OBJECT);
            if (parsed == null) return null;
            var sanitized = profileOnly ? profile(parsed) : metadata(parsed);
            return sanitized.isEmpty() ? null : JSON.writeValueAsString(sanitized);
        } catch (JsonProcessingException ex) {
            // Old or malformed cache entries cannot safely supply a diagnostics block.
            return null;
        }
    }
}
