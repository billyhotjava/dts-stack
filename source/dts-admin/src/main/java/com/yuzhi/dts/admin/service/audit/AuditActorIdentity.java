package com.yuzhi.dts.admin.service.audit;

import java.util.Locale;

/** Presentation classification only; never grants permissions or rewrites the stored actor id. */
public final class AuditActorIdentity {
    public static final java.util.List<String> MACHINE_PREFIXES = java.util.List.of("_system:", "service:", "service-account-", "dts-");
    private AuditActorIdentity() {}

    public static boolean isSystem(String actor) {
        String normalized = actor == null ? "" : actor.trim().toLowerCase(Locale.ROOT);
        return normalized.equals("system") || normalized.equals("liquibase")
            || MACHINE_PREFIXES.stream().anyMatch(normalized::startsWith);
    }

    public static String displayName(String actor) {
        String normalized = actor == null ? "" : actor.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "_system:scheduler" -> "系统定时任务";
            case "_system:airflow" -> "工作流调度任务";
            case "_system:ingestion" -> "数据接入任务";
            case "_system:semantic-publish" -> "平台语义同步任务";
            case "_system:open-api" -> "外部应用调用";
            case "_system:liquibase", "liquibase" -> "系统迁移";
            default -> "系统服务任务";
        };
    }

    public static String normalizeFilter(String value) {
        if (value == null || value.isBlank()) return null;
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (!normalized.equals("HUMAN") && !normalized.equals("SYSTEM")) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "操作主体类型无效");
        }
        return normalized;
    }
}
