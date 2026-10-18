package com.yuzhi.dts.platform.service.modeling.imports;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Server-side size limits of the dbt archive import chain (S106 F4-T04).
 *
 * <p>Each limit has a default and a hard cap. Defaults admit a single package of about 2,000 dbt models
 * (S106 Q5, measured with {@code ModelImportScaleProbe -Dscale.limits=defaults}). Configured values above the
 * hard cap, below one, or under unknown keys do not take effect: the default is kept and a warning
 * is logged, so a misconfiguration can neither exhaust resources nor stop the platform from starting.
 *
 * <p>Only limits of trusted, server-read input live here. Limits that bound browser-supplied JSON
 * ({@code ModelSpecImportPreviewRequestParser}) stay constants until the package is staged server-side.
 */
public final class ModelImportLimits {

    public static final String PROPERTY_PREFIX = "dts.modeling.import.limits";

    private static final Logger LOG = LoggerFactory.getLogger(ModelImportLimits.class);
    private static final long MIB = 1024L * 1024L;
    private static final ModelImportLimits DEFAULTS = new ModelImportLimits(new EnumMap<>(Limit.class));

    public enum Limit {
        ARCHIVE_BYTES("archive-bytes", 64 * MIB, 256 * MIB),
        ARCHIVE_ENTRIES("archive-entries", 10_000, 20_000),
        ARCHIVE_ENTRY_BYTES("archive-entry-bytes", 128 * MIB, 256 * MIB),
        ARCHIVE_EXPANDED_BYTES("archive-expanded-bytes", 512 * MIB, 1024 * MIB),
        MANIFEST_BYTES("manifest-bytes", 128 * MIB, 256 * MIB),
        CATALOG_BYTES("catalog-bytes", 64 * MIB, 256 * MIB),
        // dbt tests are about two thirds of manifest nodes and are not imported; 2,000 models need ~6,500.
        GRAPH_NODES("graph-nodes", 8_000, 20_000),
        GRAPH_EDGES("graph-edges", 40_000, 200_000),
        COLUMNS("columns", 150_000, 200_000),
        TOTAL_MODEL_SQL_BYTES("total-model-sql-bytes", 64 * MIB, 256 * MIB),
        SCHEMA_FILES("schema-files", 2_000, 4_000),
        SCHEMA_BYTES("schema-bytes", 32 * MIB, 128 * MIB),
        PREVIEW_PLAN_RUNS("preview-plan-runs", 50, 500),
        PREVIEW_PLAN_BYTES("preview-plan-bytes", 512 * MIB, 2048 * MIB),
        PREVIEW_TENANT_RUNS("preview-tenant-runs", 200, 2_000),
        PREVIEW_TENANT_BYTES("preview-tenant-bytes", 2048 * MIB, 8192 * MIB),
        PACKAGE_BYTES("package-bytes", 64 * MIB, 256 * MIB),
        STAGED_PACKAGES_PER_ACTOR("staged-packages-per-actor", 5, 50);

        private final String key;
        private final long defaultValue;
        private final long hardCap;

        Limit(String key, long defaultValue, long hardCap) {
            this.key = key;
            this.defaultValue = defaultValue;
            this.hardCap = hardCap;
        }

        public String key() {
            return key;
        }

        public String property() {
            return PROPERTY_PREFIX + "." + key;
        }

        public long defaultValue() {
            return defaultValue;
        }

        public long hardCap() {
            return hardCap;
        }

        static Limit fromKey(String key) {
            String normalized = key == null ? "" : key.trim().toLowerCase(Locale.ROOT).replace('_', '-').replace('.', '-');
            for (Limit limit : values()) {
                if (limit.key.equals(normalized)) {
                    return limit;
                }
            }
            return null;
        }
    }

    private final Map<Limit, Long> overrides;

    private ModelImportLimits(Map<Limit, Long> overrides) {
        this.overrides = Collections.unmodifiableMap(new EnumMap<>(overrides));
    }

    public static ModelImportLimits defaults() {
        return DEFAULTS;
    }

    /** Builds the effective limits; invalid entries are reported and ignored, never fatal. */
    public static ModelImportLimits fromConfigured(Map<String, Long> configured) {
        if (configured == null || configured.isEmpty()) {
            return DEFAULTS;
        }
        Map<Limit, Long> accepted = new EnumMap<>(Limit.class);
        configured.forEach((key, value) -> {
            Limit limit = Limit.fromKey(key);
            if (limit == null) {
                LOG.warn("Ignoring unknown model import limit {}.{}", PROPERTY_PREFIX, key);
                return;
            }
            if (value == null || value < 1 || value > limit.hardCap) {
                LOG.warn(
                    "Ignoring model import limit {}={}: allowed range is 1..{}; keeping default {}",
                    limit.property(),
                    value,
                    limit.hardCap,
                    limit.defaultValue
                );
                return;
            }
            accepted.put(limit, value);
        });
        accepted.forEach((limit, value) -> {
            if (value != limit.defaultValue) {
                LOG.info("Model import limit {}={} (default {})", limit.property(), value, limit.defaultValue);
            }
        });
        return new ModelImportLimits(accepted);
    }

    public long get(Limit limit) {
        return overrides.getOrDefault(limit, limit.defaultValue);
    }

    /** Count limits; every count hard cap fits an int. */
    public int count(Limit limit) {
        return Math.toIntExact(get(limit));
    }

    /** Operator-facing message naming the limit, its value and, when known, the actual size. */
    public String exceeded(Limit limit, long actual) {
        String observed = actual < 0 ? "" : "，实际 " + actual;
        return "超过导入限额 " + limit.property() + " = " + get(limit) + observed + "；请拆分导入包，或由管理员在硬上限 " + limit.hardCap + " 内调整该配置";
    }

    public String exceeded(Limit limit) {
        return exceeded(limit, -1);
    }
}
