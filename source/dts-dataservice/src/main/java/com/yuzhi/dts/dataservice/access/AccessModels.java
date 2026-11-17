package com.yuzhi.dts.dataservice.access;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Rows of the access-control tables (F3 contract). */
public final class AccessModels {

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_DISABLED = "DISABLED";

    private AccessModels() {}

    public record ExternalApp(
        UUID id,
        String appCode,
        String appName,
        String ownerUnit,
        String contact,
        String status,
        Integer qpsLimit,
        String maxLevel,
        String remark,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt
    ) {}

    public record AppToken(
        UUID id,
        UUID appId,
        String tokenHint,
        Instant expiresAt,
        boolean revoked,
        Instant revokedAt,
        String revokedBy,
        String createdBy,
        Instant createdAt
    ) {}

    /** List row: the app plus aggregates read in the same statement (no N+1, E3). */
    public record AppSummary(
        ExternalApp app,
        List<String> grants,
        int ipCount,
        int activeTokenCount,
        long todayCalls
    ) {}

    /** What the open API needs to know about a presented token; {@code maxLevel} is the app's optional highest data level. */
    public record TokenAccess(
        UUID tokenId,
        UUID appId,
        String appCode,
        String appName,
        String appStatus,
        Integer qpsLimit,
        String maxLevel,
        Instant expiresAt,
        boolean revoked
    ) {}

    public record DailyStat(LocalDate day, String apiCode, long calls, long denied) {}

    public record CounterDelta(UUID appId, String apiCode, LocalDate day, long calls, long denied) {}
}
