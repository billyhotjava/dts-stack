package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.config.IngestionProperties;
import com.yuzhi.dts.ingestion.config.IngestionProperties.ModelBinding.Removal;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient.ModelTargetRejectedException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** S10DC-237: when an edit may switch a bound task to "新建目标表", configurable so it can be tightened later. */
class ModelBindingRemovalPolicyTest {
    private final PlatformInfraClient platform = mock(PlatformInfraClient.class);
    private final IngestionProperties properties = new IngestionProperties();
    private final ModelBindingRemovalPolicy policy = new ModelBindingRemovalPolicy(properties, platform);

    private static IngestionTask bound() {
        var task = new IngestionTask();
        task.setId(7L);
        var destination = new ObjectMapper().createObjectNode();
        destination.putObject("modelTarget").put("modelId", "m-1");
        task.setDestinationConfig(destination);
        return task;
    }

    @Test
    void byDefaultAnArchivedModelLetsTheTaskSwitchToANewTable() {
        doThrow(new ModelTargetRejectedException("MODEL_INGESTION_TARGET_ARCHIVED", "绑定的模型已归档")).when(platform).validateModelIngestionTarget(any());

        assertThatCode(() -> policy.requireRemovable(bound())).doesNotThrowAnyException();
    }

    @Test
    void byDefaultAModelStillInUseKeepsTheBindingWithAPlainReason() {
        assertThatThrownBy(() -> policy.requireRemovable(bound()))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
                org.assertj.core.api.Assertions.assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                org.assertj.core.api.Assertions.assertThat(ex.getReason())
                    .startsWith("MODEL_INGESTION_TARGET_BINDING_REQUIRED：").contains("模型归档后才可以解除关联");
            });
    }

    @Test
    void byDefaultAnotherRefusalIsNamedButDoesNotReleaseTheBinding() {
        doThrow(new ModelTargetRejectedException("MODEL_INGESTION_TARGET_STALE", "模型目标已变化，请重新绑定")).when(platform).validateModelIngestionTarget(any());

        assertThatThrownBy(() -> policy.requireRemovable(bound()))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("模型目标已变化");
    }

    @Test
    void whenThePlatformCannotBeAskedTheBindingStays() {
        doThrow(new IllegalStateException("MODEL_INGESTION_TARGET_VALIDATOR_UNAVAILABLE")).when(platform).validateModelIngestionTarget(any());

        assertThatThrownBy(() -> policy.requireRemovable(bound()))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("暂时无法向平台核对");
    }

    @Test
    void moreRetiredStatesCanBeAllowedByConfiguration() {
        properties.getModelBinding().setRemovableCodes(List.of("MODEL_INGESTION_TARGET_ARCHIVED", "model_ingestion_target_stale"));
        doThrow(new ModelTargetRejectedException("MODEL_INGESTION_TARGET_STALE", "模型目标已变化")).when(platform).validateModelIngestionTarget(any());

        assertThatCode(() -> policy.requireRemovable(bound())).doesNotThrowAnyException();
    }

    @Test
    void alwaysSkipsThePlatformAndNeverRefusesWithoutAsking() {
        properties.getModelBinding().setRemoval(Removal.ALWAYS);
        assertThatCode(() -> policy.requireRemovable(bound())).doesNotThrowAnyException();

        properties.getModelBinding().setRemoval(Removal.NEVER);
        doThrow(new ModelTargetRejectedException("MODEL_INGESTION_TARGET_ARCHIVED", "已归档")).when(platform).validateModelIngestionTarget(any());
        assertThatThrownBy(() -> policy.requireRemovable(bound()))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("请改选其他模型表");
        verifyNoInteractions(platform);
    }
}
