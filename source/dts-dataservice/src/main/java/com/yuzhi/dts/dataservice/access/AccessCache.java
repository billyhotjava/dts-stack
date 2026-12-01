package com.yuzhi.dts.dataservice.access;

import java.util.HashMap;
import java.util.Map;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient;
import com.yuzhi.dts.dataservice.access.AccessModels.TokenAccess;
import com.yuzhi.dts.dataservice.config.DataserviceProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Per-process cache of token → access settings (F3/T02). Entries live for the configured TTL
 * (default 60 s, the documented upper bound for a revocation to take effect); every management
 * change clears the cache so changes made on this instance apply immediately.
 */
@Component
public class AccessCache {

    private static final Logger log = LoggerFactory.getLogger(AccessCache.class);
    private static final int MAX_ENTRIES = 10_000;

    private final ExternalAppRepository repository;
    private final DataserviceProperties properties;
    private final Clock clock;
    private final ConcurrentMap<String, Entry> entries = new ConcurrentHashMap<>();

    private final PlatformDataApiClient platform;
    private Map<String, UUID> owners = Map.of();
    private Instant refreshAt = Instant.MIN;

    public AccessCache(ExternalAppRepository repository, DataserviceProperties properties, Clock clock, PlatformDataApiClient platform) {
        this.repository = repository;
        this.properties = properties;
        this.clock = clock;
        this.platform = platform;
    }

    /** Resolves a token digest; an empty result means the token is unknown. */
    public Optional<AppAccess> resolve(String tokenSha256) {
        Instant now = clock.instant();
        Entry cached = entries.get(tokenSha256);
        if (cached != null && cached.loadedAt().plus(properties.getOpenapi().getTokenCacheTtl()).isAfter(now)) {
            return Optional.ofNullable(cached.access());
        }
        AppAccess loaded = load(tokenSha256);
        if (entries.size() >= MAX_ENTRIES) {
            log.warn("event=access_cache_reset reason=size_limit size={}", entries.size());
            entries.clear();
        }
        entries.put(tokenSha256, new Entry(loaded, now));
        return Optional.ofNullable(loaded);
    }

    public void invalidateAll() {
        entries.clear();
    }

    private AppAccess load(String tokenSha256) {
        TokenAccess token = repository.findTokenAccess(tokenSha256).orElse(null);
        if (token == null) {
            return null;
        }
        List<Cidr> cidrs = repository
            .findCidrs(token.appId())
            .stream()
            .map(raw -> {
                try {
                    return Cidr.parse(raw);
                } catch (IllegalArgumentException ex) {
                    log.warn("event=stored_cidr_invalid app={}", token.appCode());
                    return null;
                }
            })
            .filter(java.util.Objects::nonNull)
            .toList();
        Set<String> grants = Set.copyOf(repository.findGrants(token.appId()));
        Set<String> writeGrants = Set.copyOf(repository.findWriteGrants(token.appId()));
        return new AppAccess(token, cidrs, grants, repository.productGrants(token.appId()), writeGrants);
    }

    public boolean allowsProduct(AppAccess access, String code, Instant now) {
        if (!ApiCodes.isData(code) || access.products().stream().noneMatch(g -> g.active(now))) return false;
        UUID owner = ownerOf(code, now);
        return owner != null && access.products().stream().anyMatch(g -> owner.equals(g.productId()) && g.active(now));
    }

    public synchronized void rememberProducts(java.util.Collection<com.yuzhi.dts.dataservice.data.PlatformDataApiClient.CatalogEntry> entries) {
        var fresh = new HashMap<String, UUID>();
        for (var entry : entries) {
            if (entry.productId() != null) fresh.put(ApiCodes.dataCode(entry.code()), entry.productId());
        }
        owners = Map.copyOf(fresh);
        refreshAt = clock.instant().plus(properties.getOpenapi().getTokenCacheTtl());
    }

    private synchronized UUID ownerOf(String code, Instant now) {
        if (!now.isBefore(refreshAt)) {
            try {
                rememberProducts(platform.catalog());
            } catch (PlatformDataApiClient.PlatformUnavailable ex) {
                log.warn("event=product_catalog_refresh_failed cause={}", ex.code());
            }
            refreshAt = now.plus(properties.getOpenapi().getTokenCacheTtl());
        }
        return owners.get(code);
    }

    private record Entry(AppAccess access, Instant loadedAt) {}

    /** Everything the open API needs to decide on one request. */
    public record AppAccess(
        TokenAccess token,
        List<Cidr> cidrs,
        Set<String> grants,
        List<ManagementDtos.ProductGrant> products,
        Set<String> writeGrants
    ) {
        public AppAccess(TokenAccess token, List<Cidr> cidrs, Set<String> grants, List<ManagementDtos.ProductGrant> products) {
            this(token, cidrs, grants, products, Set.of());
        }

        public UUID appId() {
            return token.appId();
        }

        public boolean usableAt(Instant now) {
            return (
                !token.revoked() &&
                token.expiresAt() != null &&
                token.expiresAt().isAfter(now) &&
                AccessModels.STATUS_ACTIVE.equals(token.appStatus())
            );
        }

        public boolean allowsIp(String ip) {
            return cidrs.stream().anyMatch(cidr -> cidr.matches(ip));
        }

        public boolean allowsWrite(String apiCode) {
            return writeGrants != null && writeGrants.contains(apiCode);
        }
    }
}
