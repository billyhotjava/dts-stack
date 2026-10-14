package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelExecutionTargetSourceFenceTest {

    private static final UUID TARGET = UUID.fromString("a0000000-0000-0000-0000-000000000001");
    private static final UUID OTHER = UUID.fromString("a0000000-0000-0000-0000-000000000002");
    private static final UUID BINDING = UUID.fromString("d7ef4713-4743-4614-966d-4f780ab0921d");

    @Test
    void rejectsOnlyTablesKnownToLiveInAnotherDataSource() {
        ModelExecutionTargetSourceFence fence = fence(TARGET);

        assertThat(fence.isOutsideTarget(OTHER)).isTrue();
        assertThat(fence.isOutsideTarget(TARGET)).isFalse();
        assertThat(fence.isOutsideTarget(null)).isFalse();
        assertThatCode(() -> fence.requireInsideTarget(BINDING, TARGET)).doesNotThrowAnyException();
        assertThatThrownBy(() -> fence.requireInsideTarget(BINDING, OTHER))
            .isInstanceOfSatisfying(ModelSpecException.class, failure ->
                assertThat(failure.code()).isEqualTo(ModelExecutionTargetSourceFence.OUTSIDE_TARGET)
            );
    }

    @Test
    void unknownExecutionTargetDoesNotFence() {
        DbtConfigService config = mock(DbtConfigService.class);
        when(config.loadRuntimeConfig()).thenThrow(new IllegalStateException("dbt target is not ready"));

        assertThat(new ModelExecutionTargetSourceFence(config).isOutsideTarget(OTHER)).isFalse();
        assertThat(fence(null).isOutsideTarget(OTHER)).isFalse();
    }

    private static ModelExecutionTargetSourceFence fence(UUID target) {
        DbtConfigService config = mock(DbtConfigService.class);
        when(config.loadRuntimeConfig()).thenReturn(
            new DbtConfigService.DbtWorkspaceConfig(true, "/opt/dts/dbt", "/opt/dts/dbt-profiles", "dts", "dev", target, "biadmin", "public", Map.of())
        );
        return new ModelExecutionTargetSourceFence(config);
    }
}
