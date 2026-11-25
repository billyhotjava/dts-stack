package com.yuzhi.dts.ingestion.service.etl.api;

import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnector;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnectorContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class ApiHttpSourceConnector implements SourceConnector {

    private final ApiProperties apiProperties;

    public ApiHttpSourceConnector() {
        this(new ApiProperties());
    }

    @Autowired
    public ApiHttpSourceConnector(ApiProperties apiProperties) {
        this.apiProperties = apiProperties == null ? new ApiProperties() : apiProperties;
    }

    @Override
    public String connectorType() {
        return ApiConnectorTypes.CONNECTOR_TYPE;
    }

    @Override
    public boolean supports(SourceConnectorContext context) {
        return context != null && ApiConnectorTypes.isApiSourceType(context.sourceType());
    }

    @Override
    public void validate(SourceConnectorContext context) {
        if (context == null) {
            throw new IllegalArgumentException("API source context 不能为空");
        }
        if (context.sourceDataSourceId() == null) {
            throw new IllegalArgumentException("API 数据源不能为空");
        }
        String syncMode = syncMode(context);
        if (!"full_refresh".equalsIgnoreCase(syncMode) && !"incremental".equalsIgnoreCase(syncMode)) {
            throw new IllegalArgumentException("API 数据接入暂只支持 full_refresh/incremental");
        }
        Map<String, Object> normalized = ApiSourceConfigNormalizer.normalize(
            context.sourceConfig(), context.sourceDataSourceId(), context.taskName(), apiProperties.getTablePrefix()
        );
        ApiSnapshotConfig.resolve(normalized, syncMode);
        if ("incremental".equals(syncMode)) {
            requireIncrementalCursors(normalized);
        }
    }

    @Override
    public ExecutionPlan buildExecutionPlan(SourceConnectorContext context) {
        validate(context);
        Map<String, Object> sourceConfig = ApiSourceConfigNormalizer.normalize(
            context.sourceConfig(),
            context.sourceDataSourceId(),
            context.taskName(),
            apiProperties.getTablePrefix()
        );
        if ("full_refresh".equals(syncMode(context))) {
            // Normalization owns these maps; the saved task keeps its configuration.
            sourceConfig.remove("cursor");
            if (sourceConfig.get("resources") instanceof List<?> resources) {
                for (Object value : resources) {
                    ((Map<?, ?>) value).remove("cursor");
                }
            }
        }
        List<String> streams = context.streams() == null || context.streams().isEmpty()
            ? ApiSourceConfigNormalizer.resolveResourceIds(sourceConfig)
            : context.streams();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sourceDataSourceId", context.sourceDataSourceId().toString());
        payload.put("sourceType", ApiConnectorTypes.CONNECTOR_TYPE);
        payload.put("sourceConfig", sourceConfig);
        payload.put("syncMode", syncMode(context));
        payload.put("syncConfig", context.syncConfig() == null ? Map.of() : context.syncConfig());
        payload.put("streams", streams);
        payload.put("odsLanding", ApiSourceContracts.odsLandingDescriptor());
        payload.put(
            "odsMappings",
            ApiSourceConfigNormalizer.deriveOdsMappings(
                sourceConfig,
                context.sourceDataSourceId(),
                context.taskName(),
                apiProperties.getTablePrefix()
            )
        );

        ExecutionPlan.CheckpointPolicy checkpointPolicy = new ExecutionPlan.CheckpointPolicy(
            "incremental".equalsIgnoreCase(String.valueOf(payload.get("syncMode"))) ? "cursor" : "none",
            resolveCursorField(sourceConfig),
            "task_success"
        );
        return new ExecutionPlan(
            "api-http",
            ApiConnectorTypes.CONNECTOR_TYPE,
            ApiSourceContracts.CONTRACT_VERSION,
            null,
            payload,
            List.of(),
            checkpointPolicy,
            Map.of("connectorType", ApiConnectorTypes.CONNECTOR_TYPE, "engine", "api-http")
        );
    }

    private String syncMode(SourceConnectorContext context) {
        return StringUtils.hasText(context.syncMode())
            ? context.syncMode().trim().toLowerCase(Locale.ROOT) : "full_refresh";
    }

    private void requireIncrementalCursors(Map<String, Object> sourceConfig) {
        if (!(sourceConfig.get("resources") instanceof List<?> resources) || resources.isEmpty()) {
            throw new IllegalArgumentException("API 增量采集需要配置资源及响应游标字段");
        }
        for (Object value : resources) {
            Map<?, ?> resource = (Map<?, ?>) value;
            Object cursor = resource.get("cursor");
            if (!(cursor instanceof Map<?, ?> config) || config.get("field") == null
                || !StringUtils.hasText(config.get("field").toString())) {
                throw new IllegalArgumentException("API 增量采集需要配置响应游标字段：" + resource.get("resourceId"));
            }
        }
    }

    private String resolveCursorField(Map<String, Object> sourceConfig) {
        Object resource = sourceConfig == null ? null : sourceConfig.get("resource");
        if (!(resource instanceof Map<?, ?> resourceMap)) {
            return null;
        }
        Object cursor = resourceMap.get("cursor");
        if (!(cursor instanceof Map<?, ?> cursorMap)) {
            return null;
        }
        Object field = cursorMap.get("field");
        return field == null || !StringUtils.hasText(field.toString()) ? null : field.toString().trim();
    }
}
