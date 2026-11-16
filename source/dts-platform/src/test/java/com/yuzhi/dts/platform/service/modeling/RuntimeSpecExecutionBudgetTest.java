package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationRuntimeSpecService.RuntimeSpecView;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RuntimeSpecExecutionBudgetTest {

    @Test
    void keepsBudgetWhenSelectingAnActionAndSerializesItForAirflow() throws Exception {
        var view = new RuntimeSpecView(UUID.randomUUID(), "OPERATIONAL_RUN", "a".repeat(64), "model_a", "dev",
            UUID.randomUUID(), Instant.parse("2026-11-16T12:00:00Z"), "version-1")
            .withExecutionBudget(new ModelExecutionBudget(120, 2)).withDbtCommand("run");

        assertThat(view.executionBudget()).isEqualTo(new ModelExecutionBudget(120, 2));
        assertThat(view.withExecutionBudget(new ModelExecutionBudget(60, 1)).dbtCommand()).isEqualTo("run");
        var json = new ObjectMapper().registerModule(new JavaTimeModule()).valueToTree(view);
        assertThat(json.path("executionBudget").path("timeoutSeconds").asInt()).isEqualTo(120);
        assertThat(json.path("executionBudget").path("threads").asInt()).isEqualTo(2);
    }
}
