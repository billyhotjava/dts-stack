package com.yuzhi.dts.ingestion.service.etl.api;

import java.util.List;
import java.util.Map;
import org.springframework.util.StringUtils;

public record ApiSnapshotConfig(String resourceId, boolean allowEmpty, Map<?, ?> resource, boolean paginated) {
    public ApiSnapshotConfig(String resourceId, boolean allowEmpty, Map<?, ?> resource) {
        this(resourceId, allowEmpty, resource, false);
    }

    public static ApiSnapshotConfig resolve(Map<String, Object> sourceConfig, String syncMode) {
        List<?> resources = sourceConfig.get("resources") instanceof List<?> all && !all.isEmpty()
            ? all
            : sourceConfig.get("resource") instanceof Map<?, ?> single ? List.of(single) : List.of();
        for (Object item : resources) {
            if (!(item instanceof Map<?, ?> resource) || !(resource.get("landing") instanceof Map<?, ?> landing)) {
                continue;
            }
            Object rawWriteMode = landing.get("writeMode");
            boolean isSnapshotMode = "replace_snapshot".equals(rawWriteMode) || "full_refresh_snapshot".equals(rawWriteMode);
            if (!isSnapshotMode) {
                if (rawWriteMode != null) {
                    String modeNorm = String.valueOf(rawWriteMode).trim().toLowerCase(java.util.Locale.ROOT);
                    boolean isUpsertMode = "upsert".equals(modeNorm)
                        || "incremental_update".equals(modeNorm)
                        || "incremental_update_bounded_replay".equals(modeNorm)
                        || "business_key_upsert".equals(modeNorm);
                    if (!"append_dedup".equals(modeNorm) && !isUpsertMode) {
                        throw new IllegalArgumentException("API 不支持指定的落库写入模式");
                    }
                    if (isUpsertMode && !hasBusinessKeys(landing, resource)) {
                        throw new IllegalArgumentException("API 增量更新 (Upsert) 必须配置业务主键字段");
                    }
                }
                continue;
            }
            if (!"full_refresh".equals(syncMode) || resources.size() != 1) {
                throw new IllegalArgumentException("API 快照替换仅支持单资源的全量采集");
            }
            boolean paginated = resource.get("pagination") instanceof Map<?, ?> pagination && !pagination.isEmpty();
            if (followsRedirects(sourceConfig.get("requestPolicy")) || followsRedirects(resource.get("requestPolicy"))) {
                throw new IllegalArgumentException("API 快照替换不允许跟随重定向");
            }
            if (!paginated) {
                if (!(resource.get("responsePolicy") instanceof Map<?, ?> policy)
                    || !hasText(policy.get("successPath")) || policy.get("successValue") == null
                    || !hasText(policy.get("codePath")) || policy.get("successCode") == null
                    || !hasText(policy.get("totalPath")) || !hasText(resource.get("recordPath"))) {
                    throw new IllegalArgumentException("API 快照替换必须配置业务成功条件、记录路径和总条数路径");
                }
            } else if (!hasText(resource.get("recordPath"))) {
                throw new IllegalArgumentException("API 分页快照替换必须配置记录路径");
            }
            Object id = resource.get("resourceId");
            if (!hasText(id)) {
                throw new IllegalArgumentException("API 快照替换必须配置资源标识");
            }
            Object allowEmpty = landing.get("allowEmptySnapshot");
            if (allowEmpty != null && !(allowEmpty instanceof Boolean)) {
                throw new IllegalArgumentException("API 空快照选项必须是布尔值");
            }
            return new ApiSnapshotConfig((String) id, Boolean.TRUE.equals(allowEmpty), resource, paginated);
        }
        return null;
    }

    private static boolean followsRedirects(Object value) {
        return value instanceof Map<?, ?> policy && Boolean.parseBoolean(String.valueOf(policy.get("followRedirects")).trim());
    }

    private static boolean hasText(Object value) {
        return value instanceof String text && StringUtils.hasText(text);
    }

    private static boolean hasBusinessKeys(Map<?, ?> landing, Map<?, ?> resource) {
        return hasKeyEntries(landing.get("businessKeyFields"))
            || hasKeyEntries(landing.get("primaryKeyFields"))
            || hasKeyEntries(resource.get("businessKeyFields"))
            || hasKeyEntries(resource.get("primaryKeyFields"));
    }

    private static boolean hasKeyEntries(Object raw) {
        if (raw instanceof String text) {
            for (String part : text.split("[,;]")) {
                if (StringUtils.hasText(part)) {
                    return true;
                }
            }
            return false;
        }
        if (raw instanceof java.util.Collection<?> list) {
            for (Object item : list) {
                if (item != null && StringUtils.hasText(String.valueOf(item))) {
                    return true;
                }
            }
        }
        return false;
    }
}
