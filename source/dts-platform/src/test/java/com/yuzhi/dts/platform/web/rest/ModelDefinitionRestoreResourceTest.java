package com.yuzhi.dts.platform.web.rest;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionRestoreService;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionRestoreService.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelSpecSnapshotCodec;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ModelDefinitionRestoreResourceTest {
    private final UUID id=UUID.randomUUID(),plan=UUID.randomUUID(),domain=UUID.randomUUID();
    private final ModelDefinitionRestoreService service=mock(ModelDefinitionRestoreService.class);
    private final WarehousePlanActorProvider actors=mock(WarehousePlanActorProvider.class);
    private final org.springframework.test.web.servlet.MockMvc mvc=MockMvcBuilders.standaloneSetup(
        new ModelDefinitionRestoreResource(service,actors,"server-tenant")).build();

    @Test
    void restoresExplicitSourceAndCurrentPinsUsingTheServerActorAndTenant() throws Exception {
        var result=result();when(actors.currentActor()).thenReturn(new WarehousePlanActorProvider.WarehousePlanActor("designer","dept"));
        var command=new Command(1,"a".repeat(64),3,"b".repeat(64),"核对后恢复");
        when(service.restore("server-tenant","designer",id,command)).thenReturn(result);
        mvc.perform(post("/api/modeling/model-specs/{id}/revisions/1/restore",id).param("tenantId","foreign")
            .contentType(MediaType.APPLICATION_JSON).content(body("核对后恢复")))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
            .andExpect(header().string("ETag",ModelSpecApplicationService.etag(result.modelSpec())))
            .andExpect(jsonPath("$.data.modelSpec.revision").value(4))
            .andExpect(jsonPath("$.data.restoredFrom.sourceRevision").value(1));
        verify(service).restore("server-tenant","designer",id,command);
    }

    @Test
    void rejectsUnknownFieldsAndWrongJsonTypesBeforeCallingTheCommandBoundary() throws Exception {
        List<String> invalid=List.of("[]","{}",body("").replace("\"expectedRevision\":3","\"expectedRevision\":3.5"),
            body("").replace("\"expectedRevision\":3","\"expectedRevision\":2147483648"),
            body("").replace("\"comment\":\"\"","\"comment\":true"),
            body("").replace("\"comment\":\"\"","\"runImmediately\":true"),
            body("").replace("\"comment\":\"\"","\"sourceRevision\":2"));
        for(String text:invalid)mvc.perform(post("/api/modeling/model-specs/{id}/revisions/1/restore",id)
            .contentType(MediaType.APPLICATION_JSON).content(text)).andExpect(status().isBadRequest());
        verifyNoInteractions(service,actors);
    }

    @Test
    void invalidPathIdentitiesCannotReachTheService() throws Exception {
        mvc.perform(post("/api/modeling/model-specs/not-a-uuid/revisions/1/restore")
            .contentType(MediaType.APPLICATION_JSON).content(body(""))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/modeling/model-specs/{id}/revisions/not-an-integer/restore",id)
            .contentType(MediaType.APPLICATION_JSON).content(body(""))).andExpect(status().isBadRequest());
        verifyNoInteractions(service,actors);
    }

    @Test
    void conflictsAndPermissionFailuresKeepTheirExplicitStatusAndReason() throws Exception {
        when(actors.currentActor()).thenReturn(new WarehousePlanActorProvider.WarehousePlanActor("designer","dept"));
        when(service.restore(anyString(),anyString(),any(),any())).thenThrow(new ModelSpecException(
            "MODEL_SPEC_REVISION_CONFLICT","当前设计已变化",ModelSpecException.Kind.CONFLICT));
        mvc.perform(post("/api/modeling/model-specs/{id}/revisions/1/restore",id)
            .contentType(MediaType.APPLICATION_JSON).content(body(""))).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("MODEL_SPEC_REVISION_CONFLICT"));
        doThrow(new ModelSpecException("MODEL_SPEC_PLAN_FORBIDDEN","无维护权限",ModelSpecException.Kind.FORBIDDEN))
            .when(service).restore(anyString(),anyString(),any(),any());
        mvc.perform(post("/api/modeling/model-specs/{id}/revisions/1/restore",id)
            .contentType(MediaType.APPLICATION_JSON).content(body(""))).andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("MODEL_SPEC_PLAN_FORBIDDEN"));
    }

    @Test
    void readsOnlyTheRequestedProvenanceInTheServerTenant() throws Exception {
        when(service.provenance("server-tenant",id,4)).thenReturn(result().restoredFrom());
        mvc.perform(get("/api/modeling/model-specs/{id}/revisions/4/restore-source",id).param("tenantId","foreign"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
            .andExpect(jsonPath("$.data.sourceRevision").value(1));
        verify(service).provenance("server-tenant",id,4);
        verifyNoInteractions(actors);
    }

    @Test
    void normalSavesCanHaveNoRestoreLinkButUnavailableHistoryRemainsNotFound() throws Exception {
        mvc.perform(get("/api/modeling/model-specs/{id}/revisions/3/restore-source",id)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data").doesNotExist());
        when(service.provenance("server-tenant",id,99)).thenThrow(new ModelSpecException(
            "MODEL_SPEC_NOT_FOUND","该设计修订不可读取",ModelSpecException.Kind.NOT_FOUND));
        mvc.perform(get("/api/modeling/model-specs/{id}/revisions/99/restore-source",id)).andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("MODEL_SPEC_NOT_FOUND"));
    }

    private String body(String comment) throws Exception {
        return new ObjectMapper().writeValueAsString(Map.of("sourceChecksum","a".repeat(64),"expectedRevision",3,
            "expectedChecksum","b".repeat(64),"comment",comment));
    }

    private Result result() {
        Instant now=Instant.parse("2026-11-16T00:00:00Z");
        var codec=new ModelSpecSnapshotCodec(new ObjectMapper().findAndRegisterModules());
        var created=codec.toCreatedView(id,new CreateModelSpecCommand(plan,domain,ModelType.FACT,Layer.DWD,"dwd_restore",null,
            ImplementationMode.DESIGNER_GENERATED,"table",null,null,new Grain("one row per id",List.of("id")),null,null,
            List.of(new ModelField("id","bigint",false,null,FieldRole.KEY,null)),List.of(),List.of(),List.of(),List.of(),List.of(),null,"http-fixture"),now);
        var draft=codec.toLifecycleView(created,ModelStatus.DRAFT,4,now);
        return new Result(draft,new Provenance(id,4,draft.checksum(),1,"a".repeat(64),"designer","核对后恢复",now));
    }
}
