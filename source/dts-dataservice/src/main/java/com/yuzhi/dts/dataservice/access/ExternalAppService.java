package com.yuzhi.dts.dataservice.access;

import java.util.HashMap;
import com.yuzhi.dts.common.security.SharingApproval;
import org.springframework.context.annotation.Import;
import com.yuzhi.dts.dataservice.access.AccessModels.AppSummary;
import com.yuzhi.dts.dataservice.access.AccessModels.AppToken;
import com.yuzhi.dts.dataservice.access.AccessModels.DailyStat;
import com.yuzhi.dts.dataservice.access.AccessModels.ExternalApp;
import com.yuzhi.dts.dataservice.access.ManagementDtos.AppCreateRequest;
import com.yuzhi.dts.dataservice.access.ManagementDtos.AppDetail;
import com.yuzhi.dts.dataservice.access.ManagementDtos.AppListItem;
import com.yuzhi.dts.dataservice.access.ManagementDtos.ApiOption;
import com.yuzhi.dts.dataservice.access.ManagementDtos.ApiUsage;
import com.yuzhi.dts.dataservice.access.ManagementDtos.ApiUsageView;
import com.yuzhi.dts.dataservice.access.ManagementDtos.AppUpdateRequest;
import com.yuzhi.dts.dataservice.access.ManagementDtos.GrantItem;
import com.yuzhi.dts.dataservice.access.ManagementDtos.GrantsRequest;
import com.yuzhi.dts.dataservice.access.ManagementDtos.IssuedToken;
import com.yuzhi.dts.dataservice.access.ManagementDtos.PageResult;
import com.yuzhi.dts.dataservice.access.ManagementDtos.StatsView;
import com.yuzhi.dts.dataservice.access.ManagementDtos.TokenView;
import com.yuzhi.dts.dataservice.access.ManagementDtos.UsageApp;
import com.yuzhi.dts.dataservice.audit.AuditActions;
import com.yuzhi.dts.dataservice.audit.AuditEventWriter;
import com.yuzhi.dts.dataservice.audit.AuditEventWriter.AuditEvent;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient.CatalogEntry;
import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.dataservice.web.ManagementException;
import com.yuzhi.dts.dataservice.web.Operator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** F3/T01: external apps, tokens, grants and IP allowlists. Every change is audited. */
@Service
@Import(SharingApproval.class)
public class ExternalAppService {

    private static final Logger log = LoggerFactory.getLogger(ExternalAppService.class);

    static final Pattern APP_CODE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{1,63}$");
    static final int MAX_CIDRS = 64;
    static final int MAX_QPS = 10_000;
    static final int DEFAULT_TTL_DAYS = 365;
    static final int MAX_TTL_DAYS = 3650;
    static final int MAX_PAGE_SIZE = 100;
    static final int MAX_STAT_DAYS = 90;

    private final ExternalAppRepository repository;
    private final AccessCache accessCache;
    private final AppRateLimiter rateLimiter;
    private final CallCounter callCounter;
    private final AuditEventWriter auditWriter;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final PlatformDataApiClient platform;

    private final SharingApproval approval;

    public ExternalAppService(
        ExternalAppRepository repository,
        AccessCache accessCache,
        AppRateLimiter rateLimiter,
        CallCounter callCounter,
        AuditEventWriter auditWriter,
        TransactionTemplate tx,
        Clock clock,
        PlatformDataApiClient platform, SharingApproval approval
    ) {
        this.repository = repository;
        this.accessCache = accessCache;
        this.rateLimiter = rateLimiter;
        this.callCounter = callCounter;
        this.auditWriter = auditWriter;
        this.tx = tx;
        this.clock = clock;
        this.platform = platform;
        this.approval = approval;
    }

    public PageResult<AppListItem> list(String keyword, String status, Integer page, Integer size) {
        int p = page == null || page < 0 ? 0 : page;
        int s = size == null || size <= 0 ? 20 : Math.min(size, MAX_PAGE_SIZE);
        String normalizedStatus = status == null || status.isBlank() ? null : normalizeStatus(status);
        String kw = keyword == null ? null : bounded(keyword.trim(), 64);
        long total = repository.count(kw, normalizedStatus);
        List<AppListItem> items = repository
            .list(kw, normalizedStatus, s, p * s, callCounter.today())
            .stream()
            .map(ExternalAppService::toListItem)
            .toList();
        return new PageResult<>(items, total, p, s);
    }

    public AppDetail detail(UUID id) {
        ExternalApp app = requireApp(id);
        Instant now = clock.instant();
        List<TokenView> tokens = repository.findTokens(id).stream().map(token -> toTokenView(token, now)).toList();
        List<String> grants = repository.findGrants(id);
        List<String> writeGrants = repository.findWriteGrants(id);
        Map<String, CatalogEntry> catalog = dataCatalogOrNull();
        List<ApiOption> options = apiOptions(catalog, grants);
        Map<String, String> labels = new LinkedHashMap<>();
        options.forEach(option -> labels.put(option.code(), option.name()));
        Map<UUID, String> productOptions = new LinkedHashMap<>();
        if (catalog != null) catalog.values().stream().filter(e -> e.productId() != null)
            .forEach(e -> productOptions.put(e.productId(), e.productCode()));
        return new AppDetail(
            app.id(),
            app.appCode(),
            app.appName(),
            app.ownerUnit(),
            app.contact(),
            app.status(),
            app.qpsLimit(),
            app.maxLevel(),
            app.remark(),
            app.createdBy(),
            app.createdAt(),
            app.updatedBy(),
            app.updatedAt(),
            grants,
            repository.findCidrs(id),
            tokens,
            labels,
            options,
            catalog != null,
            productOptions,
            repository.productGrants(id),
            writeGrants == null ? List.of() : writeGrants
        );
    }

    public AppDetail create(AppCreateRequest request, Operator operator) {
        if (request == null) {
            throw ManagementException.badRequest("PARAM_INVALID", "请求内容不能为空");
        }
        String appCode = request.appCode() == null ? "" : request.appCode().trim();
        if (!APP_CODE.matcher(appCode).matches()) {
            throw ManagementException.badRequest("APP_CODE_INVALID", "应用编码只能使用字母、数字、- 和 _，长度 2～64，且以字母或数字开头");
        }
        String appName = requireName(request.appName());
        Integer qps = validateQps(request.qpsLimit());
        String maxLevel = normalizeLevel(request.maxLevel());
        if (repository.existsByCode(appCode)) {
            throw ManagementException.conflict("APP_CODE_EXISTS", "应用编码已存在");
        }
        Instant now = clock.instant();
        ExternalApp app = new ExternalApp(
            UUID.randomUUID(),
            appCode,
            appName,
            optional(request.ownerUnit(), 128),
            optional(request.contact(), 128),
            AccessModels.STATUS_ACTIVE,
            qps,
            maxLevel,
            optional(request.remark(), 512),
            operator.username(),
            now,
            operator.username(),
            now
        );
        try {
            tx.executeWithoutResult(status -> repository.insertApp(app));
        } catch (DuplicateKeyException ex) {
            throw ManagementException.conflict("APP_CODE_EXISTS", "应用编码已存在");
        }
        audit(
            AuditActions.DATASERVICE_APP_CREATE,
            operator,
            app,
            "新建外部应用 " + app.appName(),
            Map.of("qpsLimit", String.valueOf(qps), "maxLevel", String.valueOf(maxLevel))
        );
        return detail(app.id());
    }

    public AppDetail update(UUID id, AppUpdateRequest request, Operator operator) {
        if (request == null) {
            throw ManagementException.badRequest("PARAM_INVALID", "请求内容不能为空");
        }
        ExternalApp current = requireApp(id);
        String status = request.status() == null || request.status().isBlank() ? current.status() : normalizeStatus(request.status());
        ExternalApp updated = new ExternalApp(
            current.id(),
            current.appCode(),
            requireName(request.appName()),
            optional(request.ownerUnit(), 128),
            optional(request.contact(), 128),
            status,
            validateQps(request.qpsLimit()),
            normalizeLevel(request.maxLevel()),
            optional(request.remark(), 512),
            current.createdBy(),
            current.createdAt(),
            operator.username(),
            clock.instant()
        );
        tx.executeWithoutResult(s -> repository.updateApp(updated));
        accessCache.invalidateAll();
        rateLimiter.reset(id);
        boolean disabled = AccessModels.STATUS_ACTIVE.equals(current.status()) && AccessModels.STATUS_DISABLED.equals(status);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("statusBefore", current.status());
        details.put("statusAfter", status);
        details.put("qpsLimitBefore", String.valueOf(current.qpsLimit()));
        details.put("qpsLimitAfter", String.valueOf(updated.qpsLimit()));
        details.put("maxLevelBefore", String.valueOf(current.maxLevel()));
        details.put("maxLevelAfter", String.valueOf(updated.maxLevel()));
        audit(
            disabled ? AuditActions.DATASERVICE_APP_DISABLE : AuditActions.DATASERVICE_APP_UPDATE,
            operator,
            updated,
            (disabled ? "停用外部应用 " : "修改外部应用 ") + updated.appName(),
            details
        );
        return detail(id);
    }

    public IssuedToken issueToken(UUID id, Integer ttlDays, Operator operator) {
        ExternalApp app = requireApp(id);
        int days = ttlDays == null ? DEFAULT_TTL_DAYS : ttlDays;
        if (days < 1 || days > MAX_TTL_DAYS) {
            throw ManagementException.badRequest("TTL_INVALID", "有效期应为 1～" + MAX_TTL_DAYS + " 天");
        }
        String token = TokenCodec.newToken();
        UUID tokenId = UUID.randomUUID();
        Instant now = clock.instant();
        Instant expiresAt = now.plus(Duration.ofDays(days));
        String hint = TokenCodec.hint(token);
        tx.executeWithoutResult(s ->
            repository.insertToken(tokenId, id, TokenCodec.sha256Hex(token), hint, expiresAt, operator.username(), now)
        );
        audit(
            AuditActions.DATASERVICE_TOKEN_ISSUE,
            operator,
            app,
            "为 " + app.appName() + " 发放令牌（尾号 " + hint + "）",
            Map.of("tokenId", tokenId.toString(), "tokenHint", hint, "ttlDays", days)
        );
        return new IssuedToken(tokenId, token, hint, expiresAt);
    }

    public AppDetail revokeToken(UUID id, UUID tokenId, Operator operator) {
        ExternalApp app = requireApp(id);
        AppToken token = repository.findToken(id, tokenId).orElseThrow(() -> ManagementException.notFound("令牌不存在"));
        boolean changed = Boolean.TRUE.equals(tx.execute(s -> repository.revokeToken(tokenId, operator.username(), clock.instant())));
        accessCache.invalidateAll();
        if (changed) {
            audit(
                AuditActions.DATASERVICE_TOKEN_REVOKE,
                operator,
                app,
                "作废 " + app.appName() + " 的令牌（尾号 " + token.tokenHint() + "）",
                Map.of("tokenId", tokenId.toString(), "tokenHint", token.tokenHint())
            );
        }
        return detail(id);
    }

    public AppDetail replaceGrants(UUID id, GrantsRequest request, Operator operator) {
        if (request == null) {
            return replaceGrants(id, null, null, operator);
        }
        if (request.items() != null) {
            List<String> apiCodes = new ArrayList<>();
            List<String> writeApiCodes = new ArrayList<>();
            for (GrantItem item : request.items()) {
                if (item == null) {
                    continue;
                }
                apiCodes.add(item.apiCode());
                if (item.allowWrite()) {
                    writeApiCodes.add(item.apiCode());
                }
            }
            return replaceGrants(id, apiCodes, writeApiCodes, operator);
        }
        return replaceGrants(id, request.apiCodes(), request.writeApiCodes(), operator);
    }

    public AppDetail replaceGrants(UUID id, List<String> apiCodes, Operator operator) {
        return replaceGrants(id, apiCodes, null, operator);
    }

    public AppDetail replaceGrants(UUID id, List<String> apiCodes, List<String> writeApiCodes, Operator operator) {
        ExternalApp app = requireApp(id);
        List<String> before = repository.findGrants(id);
        List<String> writeBefore = repository.findWriteGrants(id);
        Set<String> wanted = new LinkedHashSet<>();
        List<String> addedData = new ArrayList<>();
        for (String raw : apiCodes == null ? List.<String>of() : apiCodes) {
            String code = raw == null ? "" : raw.trim();
            if (!ApiCodes.isWellFormed(code)) {
                throw ManagementException.badRequest("API_CODE_INVALID", "未知接口：" + bounded(code, 64));
            }
            if (wanted.add(code) && ApiCodes.isData(code) && !before.contains(code)) {
                addedData.add(code);
            }
        }
        Set<String> wantedWrite = new LinkedHashSet<>();
        for (String raw : writeApiCodes == null ? List.<String>of() : writeApiCodes) {
            String code = raw == null ? "" : raw.trim();
            if (!ApiCodes.isData(code) || !wanted.contains(code)) {
                throw ManagementException.badRequest("WRITE_GRANT_INVALID", "仅支持为已授权的数据 API 开启写入权限：" + bounded(code, 64));
            }
            wantedWrite.add(code);
        }
        requireGrantableDataApis(app, addedData);
        tx.executeWithoutResult(s -> {
            if (wantedWrite.isEmpty()) {
                repository.replaceGrants(id, wanted);
            } else {
                repository.replaceGrants(id, wanted, wantedWrite);
            }
        });
        accessCache.invalidateAll();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("before", before);
        details.put("after", List.copyOf(wanted));
        if ((writeBefore != null && !writeBefore.isEmpty()) || !wantedWrite.isEmpty()) {
            details.put("writeBefore", writeBefore == null ? List.of() : writeBefore);
            details.put("writeAfter", List.copyOf(wantedWrite));
        }
        audit(
            AuditActions.DATASERVICE_GRANT_CHANGE,
            operator,
            app,
            "变更 " + app.appName() + " 的接口授权",
            details
        );
        return detail(id);
    }

    public AppDetail replaceCidrs(UUID id, List<String> rawCidrs, Operator operator) {
        ExternalApp app = requireApp(id);
        List<String> input = rawCidrs == null ? List.of() : rawCidrs;
        if (input.size() > MAX_CIDRS) {
            throw ManagementException.badRequest("CIDR_TOO_MANY", "IP 白名单最多 " + MAX_CIDRS + " 条");
        }
        Set<String> normalized = new LinkedHashSet<>();
        List<String> invalid = new ArrayList<>();
        for (String raw : input) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            try {
                normalized.add(Cidr.parse(raw).canonical());
            } catch (IllegalArgumentException ex) {
                invalid.add(bounded(raw.trim(), 64));
            }
        }
        if (!invalid.isEmpty()) {
            throw ManagementException.badRequest("CIDR_INVALID", "IP 或网段格式不正确（不允许 0.0.0.0/0）：" + String.join("、", invalid));
        }
        List<String> before = repository.findCidrs(id);
        tx.executeWithoutResult(s -> repository.replaceCidrs(id, normalized));
        accessCache.invalidateAll();
        audit(
            AuditActions.DATASERVICE_IP_CHANGE,
            operator,
            app,
            "变更 " + app.appName() + " 的 IP 白名单",
            Map.of("before", before, "after", List.copyOf(normalized))
        );
        return detail(id);
    }

    public StatsView stats(UUID id, Integer days) {
        requireApp(id);
        int d = days == null ? 7 : Math.max(1, Math.min(MAX_STAT_DAYS, days));
        callCounter.flush();
        return new StatsView(d, repository.stats(id, callCounter.today().minusDays(d - 1L)));
    }

    /**
     * Which apps hold a grant on each API and how often it was called in the last {@code days} days (Sprint110 F7,
     * shown on the data product page). Unknown codes simply have no apps and no calls.
     */
    public ApiUsageView apiUsage(List<String> apiCodes, Integer days) {
        List<String> codes = apiCodes == null
            ? List.of()
            : apiCodes.stream().filter(code -> code != null && !code.isBlank()).map(String::trim).distinct().toList();
        if (codes.size() > MAX_PAGE_SIZE) {
            throw ManagementException.badRequest("API_CODE_INVALID", "一次最多查询 " + MAX_PAGE_SIZE + " 个接口");
        }
        for (String code : codes) {
            if (!ApiCodes.isWellFormed(code)) {
                throw ManagementException.badRequest("API_CODE_INVALID", "接口编码格式不正确：" + bounded(code, 64));
            }
        }
        int d = days == null ? 7 : Math.max(1, Math.min(MAX_STAT_DAYS, days));
        callCounter.flush();
        Map<String, List<UsageApp>> apps = new LinkedHashMap<>();
        for (ExternalAppRepository.GrantedApp row : repository.grantedApps(codes)) {
            apps.computeIfAbsent(row.apiCode(), ignored -> new ArrayList<>()).add(new UsageApp(row.id(), row.appCode(), row.appName(), row.status()));
        }
        if (codes.stream().anyMatch(ApiCodes::isData)) {
            var catalog = dataCatalogOrNull();
            if (catalog != null) {
                var byProduct = new HashMap<UUID, List<ExternalAppRepository.GrantedApp>>();
                for (String code : codes) {
                    var entry = catalog.get(code);
                    if (entry == null || entry.productId() == null) continue;
                    var granted = apps.computeIfAbsent(code, ignored -> new ArrayList<>());
                    for (var row : byProduct.computeIfAbsent(entry.productId(), id -> repository.productApps(id, clock.instant()))) {
                        if (granted.stream().noneMatch(a -> a.id().equals(row.id())))
                            granted.add(new UsageApp(row.id(), row.appCode(), row.appName(), row.status()));
                    }
                }
            }
        }
        Map<String, DailyStat> totals = new LinkedHashMap<>();
        for (DailyStat row : repository.callTotals(codes, callCounter.today().minusDays(d - 1L))) {
            totals.put(row.apiCode(), row);
        }
        List<ApiUsage> items = codes
            .stream()
            .map(code -> {
                DailyStat total = totals.get(code);
                return new ApiUsage(code, apps.getOrDefault(code, List.of()), total == null ? 0 : total.calls(), total == null ? 0 : total.denied());
            })
            .toList();
        return new ApiUsageView(d, items);
    }

    /**
     * Newly granted data APIs must be published and, when the app has a highest level, not above it (D1). Existing
     * grants are kept without asking platform, so grants can still be removed while dts-platform is down.
     */
    private void requireGrantableDataApis(ExternalApp app, List<String> addedData) {
        if (addedData.isEmpty()) {
            return;
        }
        Map<String, CatalogEntry> catalog = dataCatalogOrNull();
        if (catalog == null) {
            throw ManagementException.unavailable("DATA_CATALOG_UNAVAILABLE", "数据 API 目录暂不可用，暂时不能新增数据接口授权");
        }
        DataSecurityLevel max = app.maxLevel() == null ? null : DataSecurityLevel.parse(app.maxLevel());
        for (String code : addedData) {
            CatalogEntry entry = catalog.get(code);
            if (entry == null) {
                throw ManagementException.badRequest("API_CODE_INVALID", "数据接口不存在或未发布：" + bounded(ApiCodes.platformCode(code), 64));
            }
            DataSecurityLevel level = entry.classification() == null ? null : DataSecurityLevel.parse(entry.classification());
            if (max != null && level != null && level.number() > max.number()) {
                throw ManagementException.badRequest(
                    "LEVEL_ABOVE_APP_MAX",
                    "接口「" + entry.name() + "」密级为" + level.labelZh() + "，高于应用的最高密级" + max.labelZh() + "，不能授权"
                );
            }
        }
    }

    /** Published data APIs keyed by grant code ({@code data.<code>}), or null when dts-platform cannot be reached. */
    private Map<String, CatalogEntry> dataCatalogOrNull() {
        try {
            Map<String, CatalogEntry> byCode = new LinkedHashMap<>();
            for (CatalogEntry entry : platform.catalog()) {
                byCode.put(ApiCodes.dataCode(entry.code()), entry);
            }
            accessCache.rememberProducts(byCode.values());
            return byCode;
        } catch (PlatformDataApiClient.PlatformUnavailable ex) {
            log.warn("event=data_api_catalog_unavailable cause={}", ex.code());
            return null;
        }
    }

    private static List<ApiOption> apiOptions(Map<String, CatalogEntry> catalog, List<String> grants) {
        List<ApiOption> options = new ArrayList<>();
        ApiCodes.mdmLabels().forEach((code, label) -> options.add(new ApiOption(code, label, "MDM", null, true)));
        ApiCodes.metadataLabels().forEach((code, label) -> options.add(new ApiOption(code, label, "METADATA", null, true)));
        ApiCodes.dictLabels().forEach((code, label) -> options.add(new ApiOption(code, label, "DICT", null, true)));
        if (catalog != null) {
            catalog.forEach((code, entry) ->
                options.add(
                    new ApiOption(
                        code,
                        entry.name(),
                        "DATA",
                        entry.classification(),
                        true,
                        Boolean.TRUE.equals(entry.allowWrite())
                    )
                )
            );
        }
        for (String granted : grants) {
            if (ApiCodes.isData(granted) && (catalog == null || !catalog.containsKey(granted))) {
                options.add(new ApiOption(granted, ApiCodes.platformCode(granted), "DATA", null, catalog == null));
            }
        }
        return options;
    }

    private static String normalizeLevel(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        DataSecurityLevel level = DataSecurityLevel.parse(raw.trim());
        if (level == null) {
            throw ManagementException.badRequest("LEVEL_INVALID", "最高密级只能是公开、内部、秘密或机密，留空表示不限制");
        }
        return level.code();
    }

    private ExternalApp requireApp(UUID id) {
        return repository.findById(id).orElseThrow(() -> ManagementException.notFound("外部应用不存在"));
    }

    private void audit(AuditActions action, Operator operator, ExternalApp app, String summary, Map<String, ?> details) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appCode", app.appCode());
        body.put("appName", app.appName());
        details.forEach(body::put);
        AuditEvent event = new AuditEvent(
                action,
                operator.username(),
                operator.displayName(),
                operator.roles(),
                true,
                summary,
                operator.clientIp(),
                operator.userAgent(),
                operator.requestUri(),
                operator.httpMethod(),
                app.appCode(),
                body,
                operator.targetIp(),
                AuditActions.MODULE_NAME + " / " + action.displayName(),
                null
        );
        if (action == AuditActions.PRODUCT_SHARING_GRANT) auditWriter.recordStrict(event);
        else auditWriter.record(event);
    }

    private static AppListItem toListItem(AppSummary summary) {
        ExternalApp app = summary.app();
        return new AppListItem(
            app.id(),
            app.appCode(),
            app.appName(),
            app.ownerUnit(),
            app.contact(),
            app.status(),
            app.qpsLimit(),
            app.maxLevel(),
            summary.grants(),
            summary.ipCount(),
            summary.activeTokenCount(),
            summary.todayCalls(),
            app.createdAt(),
            app.updatedAt()
        );
    }

    private static TokenView toTokenView(AppToken token, Instant now) {
        String state = token.revoked() ? "REVOKED" : (token.expiresAt() != null && token.expiresAt().isAfter(now) ? "ACTIVE" : "EXPIRED");
        return new TokenView(
            token.id(),
            token.tokenHint(),
            token.expiresAt(),
            state,
            token.revokedAt(),
            token.revokedBy(),
            token.createdBy(),
            token.createdAt()
        );
    }

    private static String normalizeStatus(String raw) {
        String status = raw.trim().toUpperCase(Locale.ROOT);
        if (!AccessModels.STATUS_ACTIVE.equals(status) && !AccessModels.STATUS_DISABLED.equals(status)) {
            throw ManagementException.badRequest("STATUS_INVALID", "状态只能是 ACTIVE 或 DISABLED");
        }
        return status;
    }

    private static String requireName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty() || name.length() > 128) {
            throw ManagementException.badRequest("APP_NAME_INVALID", "应用名称不能为空，且不超过 128 个字");
        }
        return name;
    }

    private static Integer validateQps(Integer qps) {
        if (qps == null) {
            return null;
        }
        if (qps < 1 || qps > MAX_QPS) {
            throw ManagementException.badRequest("QPS_INVALID", "每秒上限应为 1～" + MAX_QPS + "，留空表示不限制");
        }
        return qps;
    }

    private static String optional(String raw, int max) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        if (value.length() > max) {
            throw ManagementException.badRequest("FIELD_TOO_LONG", "内容过长（最多 " + max + " 个字）");
        }
        return value;
    }

    private static String bounded(String value, int max) {
        Objects.requireNonNull(value);
        return value.length() > max ? value.substring(0, max) : value;
    }

    public AppDetail grantProduct(UUID appId, UUID productId, Instant expiresAt, Operator operator) {
        var app = requireApp(appId);
        var now = clock.instant();
        if (expiresAt != null && !expiresAt.isAfter(now)) throw ManagementException.badRequest("EXPIRY_INVALID", "到期时间必须晚于当前时间");
        var catalog = dataCatalogOrNull();
        if (catalog == null) throw ManagementException.unavailable("DATA_CATALOG_UNAVAILABLE", "数据产品目录暂不可用");
        var entries = catalog.values().stream().filter(e -> productId.equals(e.productId())).toList();
        if (entries.isEmpty()) throw ManagementException.badRequest("PRODUCT_UNAVAILABLE", "产品未发布");
        var max = DataSecurityLevel.parse(app.maxLevel());
        for (var entry : entries) {
            var level = DataSecurityLevel.parse(entry.classification());
            if (max != null && level != null && level.number() > max.number())
                throw ManagementException.badRequest("LEVEL_ABOVE_APP_MAX", "产品包含高于应用最高密级的接口：" + entry.code());
        }
        var grant = new ManagementDtos.ProductGrant(productId, entries.getFirst().productCode(), expiresAt);
        tx.executeWithoutResult(status -> {
            var request = new SharingApproval.Request(
                SharingApproval.Action.GRANT, productId, operator.username(), Map.of("appId", appId, "appCode", app.appCode(), "grant", grant));
            approval.authorize(request, decision -> audit(AuditActions.PRODUCT_SHARING_GRANT, operator, app, "授予数据产品", Map.of("decision", decision)));
            repository.grantProduct(appId, grant, operator.username(), now);
        });
        accessCache.invalidateAll();
        return detail(appId);
    }

    public AppDetail revokeProduct(UUID appId, UUID productId, Operator operator) {
        var app = requireApp(appId);
        tx.executeWithoutResult(status -> {
            repository.revokeProduct(appId, productId);
            audit(AuditActions.PRODUCT_SHARING_GRANT, operator, app, "取消数据产品授权", Map.of("productId", productId));
        });
        accessCache.invalidateAll();
        return detail(appId);
    }

}
