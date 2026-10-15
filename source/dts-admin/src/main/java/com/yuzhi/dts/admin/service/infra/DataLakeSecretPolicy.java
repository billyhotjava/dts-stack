package com.yuzhi.dts.admin.service.infra;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Secret handling rules for data lake writer templates (S10DC-165).
 *
 * <p>The writer template (Addax {@code destinationConfig}) must never carry the database password in clear text. The
 * stored template references the data lake password through {@link #PASSWORD_PLACEHOLDER}; the real value lives only
 * in the encrypted {@code secrets.password} entry and is substituted server side when the template is handed to the
 * platform runtime. Other secret-like keys are masked before a template leaves the admin API.
 */
public final class DataLakeSecretPolicy {

    /** Reference to the data lake password inside a writer template; resolved server side at runtime. */
    public static final String PASSWORD_PLACEHOLDER = "${password}";

    /** Display mask for secret-like template values other than the password reference. */
    public static final String MASK = "******";

    private static final Set<String> PASSWORD_KEYS = Set.of("password", "passwd", "pwd");

    private static final List<String> SENSITIVE_KEY_MARKERS = List.of(
        "password",
        "passwd",
        "passphrase",
        "pwd",
        "secret",
        "token",
        "credential",
        "authorization",
        "apikey",
        "accesskey",
        "privatekey",
        "keytab",
        "cookie"
    );

    private DataLakeSecretPolicy() {}

    public static boolean isPasswordKey(Object key) {
        return key != null && PASSWORD_KEYS.contains(normalizeKey(key));
    }

    public static boolean isSensitiveKey(Object key) {
        if (key == null) {
            return false;
        }
        String normalized = normalizeKey(key);
        return SENSITIVE_KEY_MARKERS.stream().anyMatch(normalized::contains);
    }

    /**
     * Result of normalizing a writer template for storage.
     *
     * @param config the template safe to persist (password replaced by the placeholder)
     * @param extractedPassword the clear text password found in the template, or {@code null}
     */
    public record StorageNormalization(Map<String, Object> config, String extractedPassword) {}

    /**
     * Prepare a writer template for persistence: a clear text password is lifted out (so it can be stored in the
     * encrypted secrets) and replaced by {@link #PASSWORD_PLACEHOLDER}; masked values sent back by the UI are restored
     * from the previously stored template.
     */
    public static StorageNormalization normalizeForStorage(Map<String, Object> incoming, Map<String, Object> previous) {
        if (incoming == null || incoming.isEmpty()) {
            return new StorageNormalization(incoming, null);
        }
        String[] extracted = new String[1];
        Map<String, Object> normalized = normalizeMap(incoming, previous, extracted);
        return new StorageNormalization(normalized, extracted[0]);
    }

    /** Copy of the template safe to return to UI/API callers. */
    public static Map<String, Object> maskForDisplay(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return config;
        }
        return maskMap(config);
    }

    /** Copy of the template with the password reference resolved, for trusted server-to-server runtime use only. */
    public static Map<String, Object> resolveForRuntime(Map<String, Object> config, String password) {
        if (config == null || config.isEmpty()) {
            return config;
        }
        return resolveMap(config, password);
    }

    public static boolean containsPasswordPlaceholder(Object value) {
        return value instanceof String text && PASSWORD_PLACEHOLDER.equals(text.trim());
    }

    private static Map<String, Object> normalizeMap(
        Map<?, ?> incoming,
        Map<?, ?> previous,
        String[] extracted
    ) {
        Map<String, Object> out = new LinkedHashMap<>();
        incoming.forEach((rawKey, value) -> {
            if (rawKey == null) {
                return;
            }
            String key = rawKey.toString();
            Object previousValue = previous == null ? null : previous.get(key);
            if (isPasswordKey(key) && value instanceof String text) {
                String trimmed = text.trim();
                boolean reference = trimmed.isEmpty() || containsPasswordPlaceholder(trimmed) || MASK.equals(trimmed);
                if (!reference && extracted[0] == null) {
                    extracted[0] = text;
                }
                out.put(key, PASSWORD_PLACEHOLDER);
                return;
            }
            if (isSensitiveKey(key) && value instanceof String text && MASK.equals(text.trim())) {
                out.put(key, previousValue != null ? previousValue : text);
                return;
            }
            out.put(key, normalizeValue(value, previousValue, extracted));
        });
        return out;
    }

    private static Object normalizeValue(Object value, Object previous, String[] extracted) {
        if (value instanceof Map<?, ?> map) {
            return normalizeMap(map, previous instanceof Map<?, ?> prev ? prev : null, extracted);
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            List<?> prevList = previous instanceof List<?> pl ? pl : null;
            for (int i = 0; i < list.size(); i++) {
                Object prevItem = prevList != null && i < prevList.size() ? prevList.get(i) : null;
                out.add(normalizeValue(list.get(i), prevItem, extracted));
            }
            return out;
        }
        return value;
    }

    private static Map<String, Object> maskMap(Map<?, ?> config) {
        Map<String, Object> out = new LinkedHashMap<>();
        config.forEach((rawKey, value) -> {
            if (rawKey == null) {
                return;
            }
            String key = rawKey.toString();
            if (isPasswordKey(key) && (value instanceof String || value == null)) {
                out.put(key, PASSWORD_PLACEHOLDER);
                return;
            }
            if (isSensitiveKey(key) && value instanceof String text && !text.isBlank()) {
                out.put(key, MASK);
                return;
            }
            out.put(key, maskValue(value));
        });
        return out;
    }

    private static Object maskValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            return maskMap(map);
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            list.forEach(item -> out.add(maskValue(item)));
            return out;
        }
        return value;
    }

    private static Map<String, Object> resolveMap(Map<?, ?> config, String password) {
        Map<String, Object> out = new LinkedHashMap<>();
        config.forEach((rawKey, value) -> {
            if (rawKey == null) {
                return;
            }
            out.put(rawKey.toString(), resolveValue(value, password));
        });
        return out;
    }

    private static Object resolveValue(Object value, String password) {
        if (value instanceof Map<?, ?> map) {
            return resolveMap(map, password);
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            list.forEach(item -> out.add(resolveValue(item, password)));
            return out;
        }
        if (containsPasswordPlaceholder(value)) {
            return password;
        }
        return value;
    }

    private static String normalizeKey(Object key) {
        return key.toString().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }
}
