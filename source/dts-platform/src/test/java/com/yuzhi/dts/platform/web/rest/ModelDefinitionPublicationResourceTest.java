package com.yuzhi.dts.platform.web.rest;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionPublicationService;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionPublicationContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ModelDefinitionPublicationResourceTest {
    private final UUID model=UUID.randomUUID(),event=UUID.randomUUID();
    private final ModelDefinitionPublicationService service=mock(ModelDefinitionPublicationService.class);
    private final org.springframework.test.web.servlet.MockMvc mvc=MockMvcBuilders.standaloneSetup(
        new ModelDefinitionPublicationResource(service,new ObjectMapper().findAndRegisterModules(),"server-tenant")
    ).build();

    @Test
    void returnsServerOwnedDefinitionFactsWithoutCaching() throws Exception {
        when(service.read("server-tenant",model)).thenReturn(new Fact(1,"MODELING_DEFINITION",model,State.UNPUBLISHED,
            new ModelRef(model,3,"3".repeat(64)),null,null,true,false,Instant.EPOCH));
        mvc.perform(get("/api/modeling/model-specs/{id}/definition-publication",model).param("tenantId","foreign"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
            .andExpect(jsonPath("$.data.owner").value("MODELING_DEFINITION"))
            .andExpect(jsonPath("$.data.savedDefinition.revision").value(3));
        verify(service).read("server-tenant",model);
    }

    @Test
    void forwardsOnlyTheExplicitModelAndDefinitionEventPins() throws Exception {
        mvc.perform(post("/api/modeling/model-specs/{id}/definition-publications",model)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"revision\":3,\"checksum\":\""+ "3".repeat(64)+"\",\"expectedEventId\":\""+event+"\",\"idempotencyKey\":\"publish-3\",\"comment\":\"reviewed\"}"))
            .andExpect(status().isOk());
        verify(service).publish("server-tenant",model,new PublishCommand(3,"3".repeat(64),event,"publish-3","reviewed"));
    }

    @Test
    void withdrawalUsesItsPublicationIdentityWithoutAFabricatedCurrentModelRevision() throws Exception {
        mvc.perform(post("/api/modeling/model-specs/{id}/definition-publications/{publicationId}/withdraw",model,event)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"expectedEventId\":null,\"idempotencyKey\":\"withdraw\",\"comment\":\"retired\"}"))
            .andExpect(status().isOk());
        verify(service).withdraw("server-tenant",model,event,new WithdrawCommand(null,"withdraw","retired"));
    }

    @Test
    void boundsHistoryAndPreservesTheOpaquePublicationCursor() throws Exception {
        when(service.publications("server-tenant",model,event,20)).thenReturn(new PublicationPage(model,List.of(),null,Instant.EPOCH));
        mvc.perform(get("/api/modeling/model-specs/{id}/definition-publications",model).param("beforePublicationId",event.toString()))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));
        verify(service).publications("server-tenant",model,event,20);
    }

    @Test
    void rejectsUnknownFieldsWrongTypesAndMalformedUuidsBeforeCallingTheService() throws Exception {
        for (String payload:List.of(
            "{\"revision\":3,\"checksum\":\"x\",\"idempotencyKey\":\"k\",\"tenantId\":\"foreign\"}",
            "{\"revision\":3.5,\"checksum\":\"x\",\"idempotencyKey\":\"k\"}",
            "{\"revision\":\"3\",\"checksum\":\"x\",\"idempotencyKey\":\"k\"}",
            "{\"revision\":3,\"checksum\":\"x\",\"idempotencyKey\":\"k\",\"expectedEventId\":\"wrong\"}",
            "{\"revision\":3,\"checksum\":\"x\",\"idempotencyKey\":\"k\",\"comment\":{}}"
        )) mvc.perform(post("/api/modeling/model-specs/{id}/definition-publications",model)
            .contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void conflictsAndDefinitionBlockersKeepTheirStructuredFailureReasons() throws Exception {
        when(service.publish(anyString(),any(),any())).thenThrow(
            new ModelSpecException("MODEL_DEFINITION_EVENT_CONFLICT","Changed",ModelSpecException.Kind.CONFLICT));
        mvc.perform(post("/api/modeling/model-specs/{id}/definition-publications",model)
            .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":3,\"checksum\":\"x\",\"idempotencyKey\":\"k\"}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MODEL_DEFINITION_EVENT_CONFLICT"));
        doThrow(new ModelSpecException(
            "MODEL_DEFINITION_RULES_BLOCKED","Invalid",ModelSpecException.Kind.UNPROCESSABLE,java.util.Map.of("rules","blocked")))
            .when(service).publish(anyString(),any(),any());
        mvc.perform(post("/api/modeling/model-specs/{id}/definition-publications",model)
            .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":3,\"checksum\":\"x\",\"idempotencyKey\":\"k\"}"))
            .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.data.rules").value("blocked"));
    }
}
