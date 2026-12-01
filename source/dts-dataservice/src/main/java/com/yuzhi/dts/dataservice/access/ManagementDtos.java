package com.yuzhi.dts.dataservice.access;

import com.yuzhi.dts.dataservice.access.AccessModels.DailyStat;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Request/response bodies of the management API (F3 contract). */
public final class ManagementDtos {

    private ManagementDtos() {}

    /** {@code maxLevel}: optional highest data level (PUBLIC/INTERNAL/SECRET/CONFIDENTIAL); empty = not restricted (D1). */
    public record AppCreateRequest(
        String appCode,
        String appName,
        String ownerUnit,
        String contact,
        Integer qpsLimit,
        String maxLevel,
        String remark
    ) {}

    /** Full replacement of the editable fields; an empty {@code maxLevel} clears it. */
    public record AppUpdateRequest(
        String appName,
        String ownerUnit,
        String contact,
        String status,
        Integer qpsLimit,
        String maxLevel,
        String remark
    ) {}

    public record TokenIssueRequest(Integer ttlDays) {}

    public record ProductGrant(UUID productId, String productCode, Instant expiresAt) {
        public boolean active(Instant now) { return expiresAt == null || expiresAt.isAfter(now); }
    }
    public record ProductGrantRequest(Instant expiresAt) {}

    public record GrantItem(String apiCode, boolean allowWrite) {}

    public record GrantsRequest(List<String> apiCodes, List<String> writeApiCodes, List<GrantItem> items) {
        public GrantsRequest(List<String> apiCodes) {
            this(apiCodes, null, null);
        }
    }

    public record IpsRequest(List<String> cidrs) {}

    public record AppListItem(
        UUID id,
        String appCode,
        String appName,
        String ownerUnit,
        String contact,
        String status,
        Integer qpsLimit,
        String maxLevel,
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
        String maxLevel,
        String remark,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt,
        List<String> grants,
        List<String> cidrs,
        List<TokenView> tokens,
        Map<String, String> apiCatalog,
        List<ApiOption> apiOptions,
        boolean dataCatalogAvailable,
        Map<UUID, String> productOptions,
        List<ProductGrant> productGrants,
        List<String> writeGrants
    ) {}

    /**
     * One grantable API. {@code group} is MDM, METADATA, DICT or DATA; {@code level} is the data API's level
     * (null = none); {@code available} is false for a granted data API that is no longer published;
     * {@code allowWrite} indicates whether the underlying data API supports controlled write operations.
     */
    public record ApiOption(String code, String name, String group, String level, boolean available, boolean allowWrite) {
        public ApiOption(String code, String name, String group, String level, boolean available) {
            this(code, name, group, level, available, false);
        }
    }

    /** The token plaintext appears only in this response (D6). */
    public record IssuedToken(UUID id, String token, String tokenHint, Instant expiresAt) {}

    public record StatsView(int days, List<DailyStat> items) {}

    /** An external application holding a grant, shown on the data product page (Sprint110 F7). */
    public record UsageApp(UUID id, String appCode, String appName, String status) {}

    /** Grants and call totals of one API over the last {@code days} days. */
    public record ApiUsage(String apiCode, List<UsageApp> apps, long calls, long denied) {}

    public record ApiUsageView(int days, List<ApiUsage> items) {}
}
