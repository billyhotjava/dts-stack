package com.yuzhi.dts.platform.web.rest;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelSpecStageGateService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecStageGateService.*;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ModelDefinitionRulesResourceTest {
    private final UUID id = UUID.randomUUID();
    private final ModelSpecApplicationService models = mock(ModelSpecApplicationService.class);
    private final ModelSpecStageGateService gates = mock(ModelSpecStageGateService.class);
    private final org.springframework.test.web.servlet.MockMvc mvc = MockMvcBuilders.standaloneSetup(
        new ModelSpecResource(models, null, null, gates, null, null, "server-tenant")
    ).build();

    @Test
    void evaluatesOnlyTheAuthorizedDefinitionInTheServerTenant() throws Exception {
        ModelSpecView model = mock(ModelSpecView.class);
        when(models.get("server-tenant", id)).thenReturn(model);
        when(gates.evaluateDefinitionRules("server-tenant", model)).thenReturn(
            new GateView(id, 3, "a".repeat(64), Stage.DESIGNED, GateStatus.READY, List.of()));
        mvc.perform(get("/api/modeling/model-specs/{id}/definition-rules", id).param("tenantId", "foreign"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.data.scope").value("DEFINITION_RULES"))
            .andExpect(jsonPath("$.data.rules.revision").value(3))
            .andExpect(jsonPath("$.data.rules.checksum").value("a".repeat(64)))
            .andExpect(jsonPath("$.data.rules.status").value("READY"));
        verify(gates).evaluateDefinitionRules("server-tenant", model);
        verifyNoMoreInteractions(gates);
    }

    @Test
    void aDefinitionBlockerIsReturnedWithoutClaimingAnExecutionFailure() throws Exception {
        ModelSpecView model = mock(ModelSpecView.class);
        when(models.get("server-tenant", id)).thenReturn(model);
        when(gates.evaluateDefinitionRules("server-tenant", model)).thenReturn(
            new GateView(id, 3, "a".repeat(64), Stage.DESIGNED, GateStatus.BLOCKED, List.of(
                new GateBlocker("MODEL_SPEC_STANDARD_EVIDENCE_STALE", "standardBindings", "标准引用失效", "/repair"))));
        mvc.perform(get("/api/modeling/model-specs/{id}/definition-rules", id))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.rules.status").value("BLOCKED"))
            .andExpect(jsonPath("$.data.rules.blockers[0].code").value("MODEL_SPEC_STANDARD_EVIDENCE_STALE"));
        verify(models).get("server-tenant", id);
        verifyNoMoreInteractions(models);
    }

    @Test
    void unreadableDefinitionsAreRejectedBeforeAnyRuleReads() throws Exception {
        when(models.get("server-tenant", id)).thenThrow(
            new ModelSpecException("MODEL_SPEC_NOT_FOUND", "不可读取", ModelSpecException.Kind.NOT_FOUND));
        mvc.perform(get("/api/modeling/model-specs/{id}/definition-rules", id))
            .andExpect(status().isNotFound());
        verifyNoInteractions(gates);
    }
}
