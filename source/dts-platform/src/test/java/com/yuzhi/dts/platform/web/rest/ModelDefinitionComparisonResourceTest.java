package com.yuzhi.dts.platform.web.rest;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.yuzhi.dts.platform.service.modeling.ModelDefinitionDiff;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService.ComparisonVersion;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService.DefinitionComparison;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ModelDefinitionComparisonResourceTest {
    private final UUID model = UUID.randomUUID();
    private final ModelSpecApplicationService service = mock(ModelSpecApplicationService.class);
    private final org.springframework.test.web.servlet.MockMvc mvc = MockMvcBuilders.standaloneSetup(
        new ModelSpecResource(service, null, null, null, null, null, "server-tenant")
    ).build();

    @Test
    void comparesExplicitRevisionsInTheServerTenantAndDefaultsToBoundedPages() throws Exception {
        when(service.compareRevisions("server-tenant", model, 1, 3, 0, 20)).thenReturn(
            new DefinitionComparison(model, "DESIGN_DEFINITION", new ComparisonVersion(1, "a".repeat(64)),
                new ComparisonVersion(3, "b".repeat(64)), new ModelDefinitionDiff.Page(0, 0, false, 0, 20, null, List.of())));
        mvc.perform(get("/api/modeling/model-specs/{id}/revision-comparison", model)
            .param("fromRevision", "1").param("toRevision", "3").param("tenantId", "foreign"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.data.fromVersion.revision").value(1))
            .andExpect(jsonPath("$.data.toVersion.revision").value(3));
        verify(service).compareRevisions("server-tenant", model, 1, 3, 0, 20);
    }

    @Test
    void preservesAComparisonPageCursor() throws Exception {
        when(service.compareRevisions("server-tenant", model, 1, 3, 20, 10)).thenReturn(
            new DefinitionComparison(model, "DESIGN_DEFINITION", new ComparisonVersion(1, "a".repeat(64)),
                new ComparisonVersion(3, "b".repeat(64)), new ModelDefinitionDiff.Page(25, 5, true, 20, 10, null, List.of())));
        mvc.perform(get("/api/modeling/model-specs/{id}/revision-comparison", model)
            .param("fromRevision", "1").param("toRevision", "3").param("offset", "20").param("limit", "10"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.differences.totalAttentionChanges").value(5));
    }

    @Test
    void missingOrUnreadableRevisionsAreExplicitlyNotFound() throws Exception {
        when(service.compareRevisions(anyString(), any(), anyInt(), anyInt(), anyInt(), anyInt()))
            .thenThrow(new ModelSpecException("MODEL_SPEC_NOT_FOUND", "修订不可读取", ModelSpecException.Kind.NOT_FOUND));
        mvc.perform(get("/api/modeling/model-specs/{id}/revision-comparison", model)
            .param("fromRevision", "1").param("toRevision", "3"))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MODEL_SPEC_NOT_FOUND"));
    }

    @Test
    void missingRevisionParametersNeverReadAnySnapshots() throws Exception {
        mvc.perform(get("/api/modeling/model-specs/{id}/revision-comparison", model)).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
}
