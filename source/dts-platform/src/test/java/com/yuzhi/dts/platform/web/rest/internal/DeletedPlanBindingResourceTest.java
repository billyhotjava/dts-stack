package com.yuzhi.dts.platform.web.rest.internal;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.yuzhi.dts.platform.service.modeling.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class DeletedPlanBindingResourceTest {
    @Test void deletedScheduledBindingReturnsTheTerminalMissingCode() throws Exception {
        var runs=mock(PlanOperationalRunService.class);
        var specs=mock(PlanOperationalRuntimeSpecService.class);
        var artifacts=mock(PlanOperationalRunArtifactService.class);
        when(runs.openScheduled(any(),anyString(),any(),anyString())).thenThrow(new PlanExecutionException(
            "MODEL_PLAN_BINDING_NOT_FOUND","Plan task was deleted",PlanExecutionException.Kind.NOT_FOUND));
        var mvc=MockMvcBuilders.standaloneSetup(new PlanExecutionInternalResource(runs,specs,artifacts)).build();
        mvc.perform(post("/api/internal/modeling/execution-bindings/30000000-0000-0000-0000-000000000001/scheduled-runs/open")
            .contentType(MediaType.APPLICATION_JSON).content("{\"dagRunId\":\"scheduled__deleted\",\"logicalDate\":\"2026-11-17T00:00:00Z\",\"deploymentChecksum\":\"aaa\"}"))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MODEL_PLAN_BINDING_NOT_FOUND"));
        verifyNoInteractions(specs,artifacts);
    }
}
