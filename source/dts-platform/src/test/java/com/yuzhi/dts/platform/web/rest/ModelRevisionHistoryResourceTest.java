package com.yuzhi.dts.platform.web.rest;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService.RevisionPage;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService.RevisionSummary;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelStatus;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ModelRevisionHistoryResourceTest {
    private final UUID model = UUID.randomUUID();
    private final ModelSpecApplicationService service = mock(ModelSpecApplicationService.class);
    private final org.springframework.test.web.servlet.MockMvc mvc = MockMvcBuilders.standaloneSetup(
        new ModelSpecResource(service, null, null, null, null, null, "server-tenant")
    ).build();

    @Test
    void usesTheServerTenantAndDefaultsToTwentyDefinitions() throws Exception {
        when(service.revisions("server-tenant", model, null, 20)).thenReturn(
            new RevisionPage(3, List.of(new RevisionSummary(3, "a".repeat(64), ModelStatus.DRAFT, Instant.EPOCH)), null));
        mvc.perform(get("/api/modeling/model-specs/{id}/revisions", model).param("tenantId", "foreign"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.data.currentRevision").value(3))
            .andExpect(jsonPath("$.data.content[0].revision").value(3));
        verify(service).revisions("server-tenant", model, null, 20);
    }

    @Test
    void forwardsARevisionCursorInsteadOfAnOffset() throws Exception {
        when(service.revisions("server-tenant", model, 3, 10)).thenReturn(new RevisionPage(4, List.of(), null));
        mvc.perform(get("/api/modeling/model-specs/{id}/revisions", model).param("beforeRevision", "3").param("limit", "10"))
            .andExpect(status().isOk());
        verify(service).revisions("server-tenant", model, 3, 10);
    }

    @Test
    void deniedOrMissingModelsRemainNotFound() throws Exception {
        when(service.revisions(anyString(), any(), any(), anyInt())).thenThrow(
            new ModelSpecException("MODEL_SPEC_NOT_FOUND", "Model not found", ModelSpecException.Kind.NOT_FOUND));
        mvc.perform(get("/api/modeling/model-specs/{id}/revisions", model))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MODEL_SPEC_NOT_FOUND"));
    }

    @Test
    void invalidPageLimitsRemainClientErrors() throws Exception {
        when(service.revisions(anyString(), any(), any(), anyInt())).thenThrow(
            new ModelSpecException("MODEL_REVISION_PAGE_INVALID", "Invalid page size", ModelSpecException.Kind.BAD_REQUEST));
        mvc.perform(get("/api/modeling/model-specs/{id}/revisions", model).param("limit", "1000"))
            .andExpect(status().isBadRequest());
    }
}
