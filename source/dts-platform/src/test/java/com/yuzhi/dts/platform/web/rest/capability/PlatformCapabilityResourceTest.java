package com.yuzhi.dts.platform.web.rest.capability;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class PlatformCapabilityResourceTest {

    @Test
    void capabilitiesExposeCatalogPermissionAndPublishContracts() {
        PlatformCapabilityResource resource = new PlatformCapabilityResource("professional");

        Map<String, Object> capabilities = resource.capabilities();

        assertThat(capabilities).containsEntry("edition", "professional");
        assertThat(capabilities).containsKeys("goldenPath", "catalog", "permissions", "classification", "dbtPublish");
        assertThat(map(capabilities.get("goldenPath"))).containsEntry("contractVersion", "2026-05-sprint31");
        assertThat(map(capabilities.get("catalog"))).containsEntry("contractVersion", "2026-05-sprint31a");
        assertThat(map(capabilities.get("catalog")))
            .containsEntry("migrationDryRunEndpoint", "/api/catalog/assets-v2/migration/dry-run");
        assertThat(map(capabilities.get("catalog")).get("readEndpoints").toString())
            .contains("/api/catalog/assets-v2/resolution-failures");
        assertThat(map(capabilities.get("permissions"))).containsEntry("source", "platform-asset-grant");
        assertThat(map(capabilities.get("dbtPublish"))).containsEntry("mode", "platform-gated");
    }

    @Test
    void capabilitiesNoLongerAdvertiseTheRetiredMetricsService() {
        Map<String, Object> capabilities = new PlatformCapabilityResource("foundation").capabilities();

        assertThat(capabilities).doesNotContainKey("metrics");
        assertThat(map(capabilities.get("dbtPublish"))).doesNotContainKey("validationGateway");
        assertThat(capabilities.toString()).doesNotContain("/api/internal/metrics/");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }
}
