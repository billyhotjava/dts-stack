package com.yuzhi.dts.dataservice.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.dataservice.access.AccessCache.AppAccess;
import com.yuzhi.dts.dataservice.access.ManagementDtos.ProductGrant;
import com.yuzhi.dts.dataservice.config.DataserviceProperties;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient.CatalogEntry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ProductGrantCacheTest {
    @Test void refreshesMembershipRetainsLastSnapshotOnOutageAndChecksExpiryOnEveryCall() {
        Instant now = Instant.parse("2026-11-19T01:00:00Z");
        UUID product = UUID.randomUUID();
        var client = mock(PlatformDataApiClient.class);
        var config = new DataserviceProperties();
        var cache = new AccessCache(mock(ExternalAppRepository.class), config, Clock.fixed(now, ZoneOffset.UTC), client);
        var member = new CatalogEntry("pack.one", "成员一", null, null, product, "pack");
        var added = new CatalogEntry("pack.two", "成员二", null, null, product, "pack");
        cache.rememberProducts(List.of(member));
        var refresh = now.plus(config.getOpenapi().getTokenCacheTtl());
        Instant expiry = refresh.plusSeconds(1);
        var access = new AppAccess(null, List.of(), Set.of(), List.of(new ProductGrant(product, "pack", expiry)));
        assertThat(cache.allowsProduct(access, "data.pack.two", now)).isFalse();
        when(client.catalog()).thenReturn(List.of(added));
        assertThat(cache.allowsProduct(access, "data.pack.two", refresh)).isTrue();
        assertThat(cache.allowsProduct(access, "data.pack.one", refresh)).isFalse();
        assertThat(cache.allowsProduct(access, "data.pack.two", expiry)).isFalse();
        var longLived = new AppAccess(null, List.of(), Set.of(), List.of(new ProductGrant(product, "pack", null)));
        when(client.catalog()).thenThrow(new PlatformDataApiClient.PlatformUnavailable("TRANSPORT"));
        assertThat(cache.allowsProduct(longLived, "data.pack.two", refresh.plus(config.getOpenapi().getTokenCacheTtl()))).isTrue();
        assertThat(cache.allowsProduct(longLived, "mdm.users", now)).isFalse();
    }
}
