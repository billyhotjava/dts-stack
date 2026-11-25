package com.yuzhi.dts.common.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class ManagedApiLandingPlanTest {
    private static final String SOURCE = "11111111-2222-3333-4444-555555555555";
    private static final String TARGET = "a0000000-0000-0000-0000-000000000001";

    @Test
    void acceptsConcreteManagedApiTargetsForFullRefreshAndIncremental() {
        assertThat(configured("full_refresh", List.of("fin_cost_center"), List.of("ods_api_fin_cost_center"))).isTrue();
        assertThat(configured("incremental", List.of("orders", "items"), List.of("ods_api_orders", "ods_api_items"))).isTrue();
        assertThat(ManagedApiLandingPlan.isConfigured("api", SOURCE, "postgresqlwriter", TARGET,
            "full_refresh", List.of("orders"), List.of("public.ods_api_orders"))).isTrue();
    }

    @Test
    void rejectsIncompleteCollidingOrNonApiPlans() {
        assertThat(configured("full_refresh", List.of(), List.of())).isFalse();
        assertThat(configured("full_refresh", List.of("a", "b"), List.of("target"))).isFalse();
        assertThat(configured("full_refresh", List.of("a", "b"), List.of("target", "TARGET"))).isFalse();
        assertThat(configured("full_refresh", List.of("${resource}"), List.of("ods_api_orders"))).isFalse();
        assertThat(configured("full_refresh", List.of("orders"), List.of(""))).isFalse();
        assertThat(ManagedApiLandingPlan.isConfigured("httpreader", "invalid", "postgresqlwriter", TARGET,
            "full_refresh", List.of("orders"), List.of("ods_api_orders"))).isFalse();
        assertThat(ManagedApiLandingPlan.isConfigured("httpreader", SOURCE, "postgresqlwriter", "invalid",
            "full_refresh", List.of("orders"), List.of("ods_api_orders"))).isFalse();
        assertThat(ManagedApiLandingPlan.isConfigured("mysqlreader", SOURCE, "postgresqlwriter", TARGET,
            "full_refresh", List.of("orders"), List.of("ods_api_orders"))).isFalse();
        assertThat(ManagedApiLandingPlan.isConfigured("httpreader", SOURCE, "mysqlwriter", TARGET,
            "full_refresh", List.of("orders"), List.of("ods_api_orders"))).isFalse();
        assertThat(ManagedApiLandingPlan.isConfigured("httpreader", SOURCE, "postgresqlwriter", TARGET,
            "cdc", List.of("orders"), List.of("ods_api_orders"))).isFalse();
    }

    private boolean configured(String syncMode, List<String> sources, List<String> targets) {
        return ManagedApiLandingPlan.isConfigured("httpreader", SOURCE, "postgresqlwriter", TARGET,
            syncMode, sources, targets);
    }
}
