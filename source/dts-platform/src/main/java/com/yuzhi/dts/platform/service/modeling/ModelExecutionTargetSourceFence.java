package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.etl.DbtConfigService;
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
 * to whatever same-named relation exists in the target database, so such bindings are rejected.
 */
@Component
public class ModelExecutionTargetSourceFence {

    public static final String OUTSIDE_TARGET = "MODEL_SOURCE_OUTSIDE_EXECUTION_TARGET";
    private static final Logger LOG = LoggerFactory.getLogger(ModelExecutionTargetSourceFence.class);

    private final DbtConfigService dbtConfig;

    public ModelExecutionTargetSourceFence(DbtConfigService dbtConfig) {
        this.dbtConfig = dbtConfig;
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

    public void requireInsideTarget(UUID sourceBindingId, UUID sourceDataSourceId) {
        if (!isOutsideTarget(sourceDataSourceId)) return;
        throw new ModelSpecException(
            OUTSIDE_TARGET,
            "源表不在模型执行目标库所在的数据源中，无法物化；请先接入到执行目标库再引用",
            ModelSpecException.Kind.UNPROCESSABLE,
            Map.of("sourceBindingId", String.valueOf(sourceBindingId), "dataSourceId", String.valueOf(sourceDataSourceId))
        );
    }
}
