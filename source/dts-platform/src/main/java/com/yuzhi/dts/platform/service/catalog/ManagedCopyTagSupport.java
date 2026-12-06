package com.yuzhi.dts.platform.service.catalog;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.lang.Nullable;
import org.springframework.util.StringUtils;

/**
 * Format-aware tag helpers for DTS-managed physical copy ownership markers.
 */
public final class ManagedCopyTagSupport {

    public static final String TAG_MANAGED_COPY = "dts-managed-copy";
    public static final String TAG_DBT_MATERIALIZATION = "dbt-materialization";

    private static final ObjectMapper DEFAULT_MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<Object>> LIST_TYPE = new TypeReference<>() {};

    private ManagedCopyTagSupport() {}

    public static boolean hasManagedCopyTag(@Nullable String tags) {
        return hasTag(tags, TAG_MANAGED_COPY);
    }

    public static boolean hasDbtMaterializationTag(@Nullable String tags) {
        return hasTag(tags, TAG_DBT_MATERIALIZATION);
    }

    /**
     * Strictly evaluate whether {@code tagName} is enabled in {@code tags}.
     * Supports JSON objects ({@code true}/{@code "true"} only), JSON string arrays,
     * semicolon-delimited {@code key=value}/token strings, and CSV/whitespace tokens.
     * Malformed JSON objects/arrays and explicit {@code false} values fail closed ({@code false}).
     */
    public static boolean hasTag(@Nullable String tags, @Nullable String tagName) {
        if (!StringUtils.hasText(tags) || !StringUtils.hasText(tagName)) {
            return false;
        }
        String expected = tagName.trim();
        String trimmed = tags.trim();
        if (trimmed.startsWith("{")) {
            try {
                Map<String, Object> map = DEFAULT_MAPPER.readValue(trimmed, MAP_TYPE);
                Boolean matched = null;
                for (Map.Entry<String, Object> entry : map.entrySet()) {
                    if (entry.getKey() != null && expected.equalsIgnoreCase(entry.getKey().trim())) {
                        if (!isTruthyTagValue(entry.getValue())) {
                            return false;
                        }
                        matched = Boolean.TRUE;
                    }
                }
                return Boolean.TRUE.equals(matched);
            } catch (Exception ex) {
                return false;
            }
        }
        if (trimmed.startsWith("[")) {
            try {
                List<Object> list = DEFAULT_MAPPER.readValue(trimmed, LIST_TYPE);
                for (Object item : list) {
                    if (item instanceof String s && expected.equalsIgnoreCase(s.trim())) {
                        return true;
                    }
                }
                return false;
            } catch (Exception ex) {
                return false;
            }
        }
        if (trimmed.contains(";")) {
            return hasTokenMatch(trimmed.split(";"), expected);
        }
        return hasTokenMatch(trimmed.split(","), expected);
    }

    private static boolean hasTokenMatch(String[] parts, String expectedTag) {
        boolean matched = false;
        for (String part : parts) {
            String entry = part == null ? "" : part.trim();
            if (!StringUtils.hasText(entry)) {
                continue;
            }
            String normalized = entry.replaceAll("\\s*=\\s*", "=");
            int eqIdx = normalized.indexOf('=');
            if (eqIdx >= 0 && expectedTag.equalsIgnoreCase(normalized.substring(0, eqIdx).trim())) {
                String val = normalized.substring(eqIdx + 1).trim();
                if (!"true".equalsIgnoreCase(val)) {
                    return false;
                }
                matched = true;
            } else {
                for (String token : normalized.split("\\s+")) {
                    if (!StringUtils.hasText(token)) {
                        continue;
                    }
                    int tokEq = token.indexOf('=');
                    if (tokEq >= 0) {
                        String key = token.substring(0, tokEq).trim();
                        String val = token.substring(tokEq + 1).trim();
                        if (expectedTag.equalsIgnoreCase(key)) {
                            if (!"true".equalsIgnoreCase(val)) {
                                return false;
                            }
                            matched = true;
                        }
                    } else if (expectedTag.equalsIgnoreCase(token)) {
                        matched = true;
                    }
                }
            }
        }
        return matched;
    }

    private static boolean isTruthyTagValue(@Nullable Object value) {
        if (value instanceof Boolean b) {
            return Boolean.TRUE.equals(b);
        }
        if (value instanceof String s) {
            return "true".equalsIgnoreCase(s.trim());
        }
        return false;
    }

    /**
     * Append managed copy ownership tags while preserving the existing tag format and entries
     * (JSON object, semicolon-delimited key-value evidence, or comma-separated tokens).
     */
    public static String appendManagedTags(
        @Nullable String existingTags,
        @Nullable ObjectMapper mapper,
        boolean includeDbt
    ) {
        ObjectMapper effectiveMapper = mapper != null ? mapper : DEFAULT_MAPPER;
        if (!StringUtils.hasText(existingTags)) {
            if (includeDbt) {
                Map<String, Object> initial = new LinkedHashMap<>();
                initial.put(TAG_MANAGED_COPY, Boolean.TRUE);
                initial.put(TAG_DBT_MATERIALIZATION, Boolean.TRUE);
                return writeJson(effectiveMapper, initial);
            }
            return TAG_MANAGED_COPY;
        }

        String trimmed = existingTags.trim();
        if (trimmed.startsWith("{")) {
            try {
                Map<String, Object> map = new LinkedHashMap<>(effectiveMapper.readValue(trimmed, MAP_TYPE));
                map.put(TAG_MANAGED_COPY, Boolean.TRUE);
                if (includeDbt) {
                    map.put(TAG_DBT_MATERIALIZATION, Boolean.TRUE);
                }
                return writeJson(effectiveMapper, map);
            } catch (Exception ignored) {
                // Fall back to token merge when a tag string merely starts with '{'
            }
        }

        if (trimmed.contains(";") && trimmed.contains("=")) {
            Set<String> tokens = new LinkedHashSet<>();
            Set<String> lower = new LinkedHashSet<>();
            for (String part : trimmed.split(";")) {
                String token = stripManagedKeyValueTokens(part, includeDbt);
                if (!StringUtils.hasText(token)) {
                    continue;
                }
                if (lower.add(token.toLowerCase(Locale.ROOT))) {
                    tokens.add(token);
                }
            }
            if (lower.add(TAG_MANAGED_COPY)) {
                tokens.add(TAG_MANAGED_COPY);
            }
            if (includeDbt && lower.add(TAG_DBT_MATERIALIZATION)) {
                tokens.add(TAG_DBT_MATERIALIZATION);
            }
            return String.join(";", tokens);
        }

        boolean spaceSeparated = !trimmed.contains(",") && trimmed.matches(".*\\S\\s+\\S.*");
        List<String> tokens = new ArrayList<>();
        Set<String> lower = new LinkedHashSet<>();
        for (String part : trimmed.split(",")) {
            String cleaned = part == null ? "" : part.trim();
            if (!StringUtils.hasText(cleaned)) {
                continue;
            }
            String normalizedPart = cleaned.replaceAll("\\s*=\\s*", "=");
            if (spaceSeparated || normalizedPart.contains(" ")) {
                List<String> kept = new ArrayList<>();
                for (String sub : normalizedPart.split("\\s+")) {
                    if (!StringUtils.hasText(sub) || isReplacedManagedEntry(sub, includeDbt)) {
                        continue;
                    }
                    kept.add(sub);
                }
                if (kept.isEmpty()) {
                    continue;
                }
                if (spaceSeparated) {
                    for (String sub : kept) {
                        if (lower.add(sub.toLowerCase(Locale.ROOT))) {
                            tokens.add(sub);
                        }
                    }
                } else {
                    String rejoined = String.join(" ", kept);
                    if (lower.add(rejoined.toLowerCase(Locale.ROOT))) {
                        tokens.add(rejoined);
                    }
                }
            } else {
                if (isReplacedManagedEntry(normalizedPart, includeDbt)) {
                    continue;
                }
                String retained = normalizedPart.equals(cleaned.replaceAll("\\s*=\\s*", "=")) ? normalizedPart : cleaned;
                if (lower.add(retained.toLowerCase(Locale.ROOT))) {
                    tokens.add(retained);
                }
            }
        }
        if (lower.add(TAG_MANAGED_COPY)) {
            tokens.add(TAG_MANAGED_COPY);
        }
        if (includeDbt && lower.add(TAG_DBT_MATERIALIZATION)) {
            tokens.add(TAG_DBT_MATERIALIZATION);
        }
        return String.join(spaceSeparated ? " " : ",", tokens);
    }

    private static String stripManagedKeyValueTokens(@Nullable String part, boolean includeDbt) {
        if (!StringUtils.hasText(part)) {
            return "";
        }
        String normalized = part.trim().replaceAll("\\s*=\\s*", "=");
        if (isReplacedManagedEntry(normalized, includeDbt)) {
            return "";
        }
        if (!normalized.contains(" ")) {
            return normalized;
        }
        List<String> kept = new ArrayList<>();
        for (String sub : normalized.split("\\s+")) {
            if (!StringUtils.hasText(sub) || isReplacedManagedEntry(sub, includeDbt)) {
                continue;
            }
            kept.add(sub);
        }
        return String.join(" ", kept);
    }

    private static boolean isReplacedManagedEntry(String token, boolean includeDbt) {
        String normalized = token == null ? "" : token.trim().replaceAll("\\s*=\\s*", "=");
        int eqIdx = normalized.indexOf('=');
        String key = eqIdx >= 0 ? normalized.substring(0, eqIdx).trim() : normalized;
        if (TAG_MANAGED_COPY.equalsIgnoreCase(key)) {
            return eqIdx >= 0;
        }
        return includeDbt && TAG_DBT_MATERIALIZATION.equalsIgnoreCase(key) && eqIdx >= 0;
    }

    /**
     * Merge existing tags (JSON or legacy non-JSON) with incoming JSON attributes so the
     * resulting string is always a valid JSON object without clobbering existing keys.
     */
    public static String mergeJsonTags(
        @Nullable String existingTags,
        @Nullable Map<String, Object> incoming,
        @Nullable ObjectMapper mapper
    ) {
        ObjectMapper effectiveMapper = mapper != null ? mapper : new ObjectMapper();
        Map<String, Object> merged = parseAsJsonBase(existingTags, effectiveMapper);
        if (incoming != null) {
            for (Map.Entry<String, Object> entry : incoming.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && StringUtils.hasText(String.valueOf(entry.getValue()))) {
                    merged.put(entry.getKey(), entry.getValue());
                }
            }
        }
        return writeJson(effectiveMapper, merged);
    }

    /**
     * Merge existing tags (JSON or legacy non-JSON) with an incoming JSON object string.
     */
    public static String mergeJsonTags(
        @Nullable String existingTags,
        @Nullable String incomingJson,
        @Nullable ObjectMapper mapper
    ) {
        ObjectMapper effectiveMapper = mapper != null ? mapper : new ObjectMapper();
        Map<String, Object> incoming = new LinkedHashMap<>();
        if (StringUtils.hasText(incomingJson)) {
            String trimmed = incomingJson.trim();
            if (trimmed.startsWith("{")) {
                try {
                    incoming.putAll(effectiveMapper.readValue(trimmed, MAP_TYPE));
                } catch (Exception ex) {
                    throw new IllegalArgumentException("Failed to parse incoming JSON tags", ex);
                }
            }
        }
        return mergeJsonTags(existingTags, incoming, effectiveMapper);
    }

    /**
     * Convert any existing tag text (JSON or legacy CSV/semicolon) into a valid JSON object string
     * so PostgreSQL {@code cast(tags as jsonb)} never fails on legacy non-JSON rows.
     */
    public static String normalizeExistingToJsonObject(@Nullable String existingTags, @Nullable ObjectMapper mapper) {
        ObjectMapper effectiveMapper = mapper != null ? mapper : new ObjectMapper();
        return writeJson(effectiveMapper, parseAsJsonBase(existingTags, effectiveMapper));
    }

    private static Map<String, Object> parseAsJsonBase(@Nullable String existingTags, ObjectMapper mapper) {
        Map<String, Object> merged = new LinkedHashMap<>();
        if (!StringUtils.hasText(existingTags)) {
            return merged;
        }
        String trimmed = existingTags.trim();
        if (trimmed.startsWith("{")) {
            try {
                merged.putAll(mapper.readValue(trimmed, MAP_TYPE));
                return merged;
            } catch (Exception ignored) {
                // Fall through to legacy token preservation
            }
        }
        List<String> preserved = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String part : trimmed.split("[,;]")) {
            String token = part.trim();
            if (!StringUtils.hasText(token)) {
                continue;
            }
            if (seen.add(token.toLowerCase(Locale.ROOT))) {
                preserved.add(token);
            }
            if (TAG_MANAGED_COPY.equalsIgnoreCase(token)) {
                merged.put(TAG_MANAGED_COPY, Boolean.TRUE);
            } else if (TAG_DBT_MATERIALIZATION.equalsIgnoreCase(token)) {
                merged.put(TAG_DBT_MATERIALIZATION, Boolean.TRUE);
            }
        }
        if (!preserved.isEmpty()) {
            merged.put("preservedTags", preserved);
        }
        return merged;
    }

    private static String writeJson(ObjectMapper mapper, Map<String, Object> map) {
        try {
            return mapper.writeValueAsString(map);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Failed to serialize managed-copy tags", ex);
        }
    }
}
