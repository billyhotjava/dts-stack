package com.yuzhi.dts.ingestion.service.etl.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ApiSnapshotConfigTest {

    @ParameterizedTest
    @ValueSource(strings = { "upsert", "incremental_update", "incremental_update_bounded_replay", "business_key_upsert" })
    void resolveAcceptsAllUpsertWriteModeAliasesWhenBusinessKeysAreConfigured(String writeMode) {
        Map<String, Object> sourceConfig = Map.of(
            "resource",
            Map.of(
                "resourceId", "orders",
                "landing", Map.of(
                    "writeMode", writeMode,
                    "businessKeyFields", List.of("order_id")
                )
            )
        );

        assertThat(ApiSnapshotConfig.resolve(sourceConfig, "incremental")).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = { "upsert", "incremental_update", "incremental_update_bounded_replay", "business_key_upsert" })
    void resolveRejectsUpsertWriteModeAliasesWithoutBusinessKeys(String writeMode) {
        Map<String, Object> sourceConfig = Map.of(
            "resource",
            Map.of(
                "resourceId", "orders",
                "landing", Map.of("writeMode", writeMode)
            )
        );

        assertThatThrownBy(() -> ApiSnapshotConfig.resolve(sourceConfig, "incremental"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("业务主键字段");
    }

    @Test
    void resolveRejectsUnknownWriteMode() {
        Map<String, Object> sourceConfig = Map.of(
            "resource",
            Map.of(
                "resourceId", "orders",
                "landing", Map.of("writeMode", "unknown_mode")
            )
        );

        assertThatThrownBy(() -> ApiSnapshotConfig.resolve(sourceConfig, "incremental"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不支持指定的落库写入模式");
    }
}
