package com.yuzhi.dts.ingestion.service.etl.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ApiPaginatedFullRefreshSnapshotTest {

    @Test
    void acceptsPaginatedFullRefreshOnlyWithVerifiableSuccessAndTotal() {
        Map<String, Object> resource = new LinkedHashMap<>(Map.of(
            "resourceId", "orders",
            "path", "/v1/orders",
            "method", "GET",
            "recordPath", "data.items",
            "targetTable", "public.ods_api_orders",
            "pagination", Map.of("type", "page", "pageParam", "page", "sizeParam", "pageSize", "pageSize", 2),
            "landing", Map.of("writeMode", "replace_snapshot", "allowEmptySnapshot", false)
        ));
        Map<String, Object> pagedSource = Map.of("baseUrl", "https://api.example.test", "resources", List.of(resource));
        assertThatThrownBy(() -> ApiSnapshotConfig.resolve(pagedSource, "full_refresh"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("业务成功条件");

        resource.put("responsePolicy", Map.of("successPath", "success", "successValue", true,
            "codePath", "code", "successCode", 0, "totalPath", "data.total"));
        ApiSnapshotConfig resolved = ApiSnapshotConfig.resolve(pagedSource, "full_refresh");
        assertThat(resolved).isNotNull();
        assertThat(resolved.resourceId()).isEqualTo("orders");
        assertThat(resolved.paginated()).isTrue();
        assertThat(resolved.allowEmpty()).isFalse();

        assertThatThrownBy(() -> ApiSnapshotConfig.resolve(pagedSource, "incremental"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("单资源的全量采集");
    }
}
