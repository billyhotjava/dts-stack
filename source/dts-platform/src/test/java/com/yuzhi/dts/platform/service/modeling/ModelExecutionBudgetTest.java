package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ModelExecutionBudgetTest {

    @ParameterizedTest
    @CsvSource({"0,4", "-1,4", "86401,4", "60,0", "60,-1", "60,33"})
    void rejectsUnboundedOrInvalidLimits(int seconds, int threads) {
        assertThatThrownBy(() -> new ModelExecutionBudget(seconds, threads))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void serializesOnlyExecutorLimits() throws Exception {
        assertThat(new ObjectMapper().readTree(new ObjectMapper().writeValueAsString(new ModelExecutionBudget(45, 2))))
            .isEqualTo(new ObjectMapper().readTree("{\"timeoutSeconds\":45,\"threads\":2}"));
    }

    @Test
    void configurationProducesAValidatedBudget() {
        var properties = new ModelMaterializationProperties();
        assertThat(properties.executionBudget()).isEqualTo(ModelExecutionBudget.defaults());
        properties.setExecutionTimeoutSeconds(90);
        properties.setExecutionThreads(2);
        assertThat(properties.executionBudget()).isEqualTo(new ModelExecutionBudget(90, 2));
        properties.setExecutionTimeoutSeconds(0);
        assertThatThrownBy(properties::executionBudget).isInstanceOf(IllegalArgumentException.class);
    }
}
