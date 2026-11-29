package com.yuzhi.dts.ingestion.service.etl.api;

import java.util.List;
import java.util.Map;
import org.springframework.util.StringUtils;

public record ApiSnapshotConfig(String resourceId, boolean allowEmpty, Map<?, ?> resource) {
    public static ApiSnapshotConfig resolve(Map<String, Object> sourceConfig, String syncMode) {
        List<?> resources = sourceConfig.get("resources") instanceof List<?> all && !all.isEmpty()
            ? all
            : sourceConfig.get("resource") instanceof Map<?, ?> single ? List.of(single) : List.of();
        for (Object item : resources) {
            if (!(item instanceof Map<?, ?> resource) || !(resource.get("landing") instanceof Map<?, ?> landing)) {
                continue;
            }
            if (!"replace_snapshot".equals(landing.get("writeMode"))) {
                if (landing.get("writeMode") != null && !"append_dedup".equals(landing.get("writeMode"))) {
                    throw new IllegalArgumentException("API 不支持指定的落库写入模式");
                }
                continue;
            }
            if (!"full_refresh".equals(syncMode) || resources.size() != 1
                || resource.get("pagination") instanceof Map<?, ?> pagination && !pagination.isEmpty()) {
                throw new IllegalArgumentException("API 快照替换仅支持单资源、无分页的全量采集");
            }
            if (followsRedirects(sourceConfig.get("requestPolicy")) || followsRedirects(resource.get("requestPolicy"))) {
                throw new IllegalArgumentException("API 快照替换不允许跟随重定向");
            }
            if (!(resource.get("responsePolicy") instanceof Map<?, ?> policy)
                || !hasText(policy.get("successPath")) || policy.get("successValue") == null
                || !hasText(policy.get("codePath")) || policy.get("successCode") == null
                || !hasText(policy.get("totalPath")) || !hasText(resource.get("recordPath"))) {
                throw new IllegalArgumentException("API 快照替换必须配置业务成功条件、记录路径和总条数路径");
            }
            Object id = resource.get("resourceId");
            if (!hasText(id)) {
                throw new IllegalArgumentException("API 快照替换必须配置资源标识");
            }
            Object allowEmpty = landing.get("allowEmptySnapshot");
            if (allowEmpty != null && !(allowEmpty instanceof Boolean)) {
                throw new IllegalArgumentException("API 空快照选项必须是布尔值");
            }
            return new ApiSnapshotConfig((String) id, Boolean.TRUE.equals(allowEmpty), resource);
        }
        return null;
    }

    private static boolean followsRedirects(Object value) {
        return value instanceof Map<?, ?> policy && Boolean.parseBoolean(String.valueOf(policy.get("followRedirects")).trim());
    }

    private static boolean hasText(Object value) {
        return value instanceof String text && StringUtils.hasText(text);
    }
}
