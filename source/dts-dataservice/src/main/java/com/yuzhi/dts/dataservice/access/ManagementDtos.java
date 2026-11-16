package com.yuzhi.dts.dataservice.access;

import com.yuzhi.dts.dataservice.access.AccessModels.DailyStat;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Request/response bodies of the management API (F3 contract). */
public final class ManagementDtos {

    private ManagementDtos() {}

    public record AppCreateRequest(String appCode, String appName, String ownerUnit, String contact, Integer qpsLimit, String remark) {}

    public record AppUpdateRequest(String appName, String ownerUnit, String contact, String status, Integer qpsLimit, String remark) {}

    public record TokenIssueRequest(Integer ttlDays) {}

    public record GrantsRequest(List<String> apiCodes) {}

    public record IpsRequest(List<String> cidrs) {}

    public record AppListItem(
        UUID id,
        String appCode,
        String appName,
        String ownerUnit,
        String contact,
        String status,
        Integer qpsLimit,
        List<String> grants,
        int ipCount,
        int activeTokenCount,
        long todayCalls,
        Instant createdAt,
        Instant updatedAt
    ) {}

    public record PageResult<T>(List<T> items, long total, int page, int size) {}

    public record TokenView(
        UUID id,
        String tokenHint,
        Instant expiresAt,
        String state,
        Instant revokedAt,
        String revokedBy,
        String createdBy,
        Instant createdAt
    ) {}

    public record AppDetail(
        UUID id,
        String appCode,
        String appName,
        String ownerUnit,
        String contact,
        String status,
        Integer qpsLimit,
        String remark,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt,
        List<String> grants,
        List<String> cidrs,
        List<TokenView> tokens,
        Map<String, String> apiCatalog
    ) {}

    /** The token plaintext appears only in this response (D6). */
    public record IssuedToken(UUID id, String token, String tokenHint, Instant expiresAt) {}

    public record StatsView(int days, List<DailyStat> items) {}
}
