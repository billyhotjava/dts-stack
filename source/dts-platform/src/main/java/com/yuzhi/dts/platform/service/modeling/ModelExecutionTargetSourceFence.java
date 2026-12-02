package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Model SQL reads TABLE sources through the single dbt execution target connection, which only sees
 * {@code schema.table} names. A source table that lives in another data source would otherwise resolve
 * to whatever same-named relation exists in the target database, so such bindings are rejected with
 * structured State-Pull remediation guidance pointing back to data ingestion.
 */
@Component
public class ModelExecutionTargetSourceFence {

    public static final String OUTSIDE_TARGET = "MODEL_SOURCE_OUTSIDE_EXECUTION_TARGET";
    public static final String SUGGESTED_INGESTION_ROUTE_BASE = "/foundation/data-sources/access";
    public static final String REMEDIATION_ACTION_INGEST = "INGEST_TO_EXECUTION_TARGET";
    private static final Logger LOG = LoggerFactory.getLogger(ModelExecutionTargetSourceFence.class);

    private final DbtConfigService dbtConfig;

    public ModelExecutionTargetSourceFence(DbtConfigService dbtConfig) {
        this.dbtConfig = dbtConfig;
    }

    /** Structured State-Pull guidance telling callers how to ingest an external source table into the target DB. */
    public record SuggestedIngestionAction(
        String actionType,
        String label,
        UUID sourceDataSourceId,
        String schemaName,
        String tableName,
        UUID targetDataSourceId,
        String recommendedRoute
    ) {
        public Map<String, Object> toMetadataMap() {
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("actionType", actionType);
            metadata.put("label", label);
            if (sourceDataSourceId != null) {
                metadata.put("sourceDataSourceId", sourceDataSourceId.toString());
            }
            if (schemaName != null) {
                metadata.put("schemaName", schemaName);
            }
            if (tableName != null) {
                metadata.put("tableName", tableName);
            }
            if (targetDataSourceId != null) {
                metadata.put("targetDataSourceId", targetDataSourceId.toString());
            }
            metadata.put("recommendedRoute", recommendedRoute);
            return Collections.unmodifiableMap(metadata);
        }
    }

    /** The execution target's data source, or empty when no dbt target is configured yet. */
    public Optional<UUID> targetDataSourceId() {
        try {
            DbtConfigService.DbtWorkspaceConfig config = dbtConfig.loadRuntimeConfig();
            return Optional.ofNullable(config == null ? null : config.targetDataSourceId());
        } catch (RuntimeException unavailable) {
            // Without a target nothing can be materialized; the build itself reports that state.
            LOG.debug("dbt execution target is unavailable ({})", unavailable.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /** True only when both data sources are known and differ. */
    public boolean isOutsideTarget(UUID sourceDataSourceId) {
        if (sourceDataSourceId == null) return false;
        return targetDataSourceId().map(target -> !Objects.equals(target, sourceDataSourceId)).orElse(false);
    }

    /**
     * Builds a pure State-Pull ingestion remediation hint without coupling to the ingestion module.
     */
    public static SuggestedIngestionAction buildSuggestedIngestionAction(
        UUID sourceDataSourceId,
        String schemaName,
        String tableName,
        UUID targetDataSourceId
    ) {
        String normalizedSchema = trimToNull(schemaName);
        String normalizedTable = trimToNull(tableName);
        String qualifiedTable = qualifiedTableName(normalizedSchema, normalizedTable);
        String route = buildIngestionRoute(sourceDataSourceId, qualifiedTable);
        return new SuggestedIngestionAction(
            REMEDIATION_ACTION_INGEST,
            "前往数据接入将外部源表同步至模型执行目标库",
            sourceDataSourceId,
            normalizedSchema,
            normalizedTable,
            targetDataSourceId,
            route
        );
    }

    /** Convenience overload that pulls the active dbt target datasource ID directly. */
    public SuggestedIngestionAction buildSuggestedIngestionAction(
        UUID sourceDataSourceId,
        String schemaName,
        String tableName
    ) {
        Optional<UUID> target = targetDataSourceId();
        return buildSuggestedIngestionAction(sourceDataSourceId, schemaName, tableName, target == null ? null : target.orElse(null));
    }

    public void requireInsideTarget(UUID sourceBindingId, UUID sourceDataSourceId) {
        if (!isOutsideTarget(sourceDataSourceId)) return;
        throwOutsideTarget(sourceBindingId, sourceDataSourceId, null, null);
    }

    public void requireInsideTarget(
        UUID sourceBindingId,
        UUID sourceDataSourceId,
        String schemaName,
        String tableName
    ) {
        if (!isOutsideTarget(sourceDataSourceId)) return;
        throwOutsideTarget(sourceBindingId, sourceDataSourceId, schemaName, tableName);
    }

    public void requireInsideTarget(UUID sourceBindingId, UUID sourceDataSourceId, String qualifiedTableRef) {
        if (!isOutsideTarget(sourceDataSourceId)) return;
        String normalizedRef = trimToNull(qualifiedTableRef);
        String schemaName = null;
        String tableName = normalizedRef;
        if (normalizedRef != null) {
            int dot = normalizedRef.lastIndexOf('.');
            if (dot > 0 && dot < normalizedRef.length() - 1) {
                schemaName = trimToNull(normalizedRef.substring(0, dot));
                tableName = trimToNull(normalizedRef.substring(dot + 1));
            }
        }
        throwOutsideTarget(sourceBindingId, sourceDataSourceId, schemaName, tableName);
    }

    private void throwOutsideTarget(
        UUID sourceBindingId,
        UUID sourceDataSourceId,
        String schemaName,
        String tableName
    ) {
        Optional<UUID> target = targetDataSourceId();
        UUID targetId = target == null ? null : target.orElse(null);
        SuggestedIngestionAction suggestedAction = buildSuggestedIngestionAction(
            sourceDataSourceId,
            schemaName,
            tableName,
            targetId
        );
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sourceBindingId", String.valueOf(sourceBindingId));
        details.put("dataSourceId", String.valueOf(sourceDataSourceId));
        details.put("sourceDataSourceId", String.valueOf(sourceDataSourceId));
        if (targetId != null) {
            details.put("targetDataSourceId", targetId.toString());
        }
        if (suggestedAction.schemaName() != null) {
            details.put("schemaName", suggestedAction.schemaName());
        }
        if (suggestedAction.tableName() != null) {
            details.put("tableName", suggestedAction.tableName());
        }
        details.put("recommendedRoute", suggestedAction.recommendedRoute());
        details.put("suggestedIngestionAction", suggestedAction.toMetadataMap());
        throw new ModelSpecException(
            OUTSIDE_TARGET,
            "源表不在模型执行目标库所在的数据源中，无法物化；请先接入到执行目标库再引用",
            ModelSpecException.Kind.UNPROCESSABLE,
            Collections.unmodifiableMap(details)
        );
    }

    private static String qualifiedTableName(String schemaName, String tableName) {
        if (schemaName != null && tableName != null) {
            return schemaName + "." + tableName;
        }
        return tableName != null ? tableName : schemaName;
    }

    private static String buildIngestionRoute(UUID sourceDataSourceId, String qualifiedTable) {
        StringBuilder route = new StringBuilder(SUGGESTED_INGESTION_ROUTE_BASE);
        boolean hasQuery = false;
        if (sourceDataSourceId != null) {
            route.append("?prefillSourceId=").append(URLEncoder.encode(sourceDataSourceId.toString(), StandardCharsets.UTF_8));
            hasQuery = true;
        }
        if (qualifiedTable != null) {
            route
                .append(hasQuery ? "&" : "?")
                .append("prefillTable=")
                .append(URLEncoder.encode(qualifiedTable, StandardCharsets.UTF_8));
        }
        return route.toString();
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
