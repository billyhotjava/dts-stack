package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.*;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpStatus;

class ModelFieldSourcesResourceTest {
    final ObjectMapper mapper = new ObjectMapper();
    final ModelDefinitionInputsService drafts = mock(ModelDefinitionInputsService.class);
    final ModelSpecApplicationService models = mock(ModelSpecApplicationService.class);
    final ModelSpecUpdateRequestDecoder decoder = mock(ModelSpecUpdateRequestDecoder.class);
    final WarehousePlanActorProvider actors = mock(WarehousePlanActorProvider.class);
    final ModelFieldSourcePreviewService previews = mock(ModelFieldSourcePreviewService.class);
    final ModelDefinitionInputsResource definitions = new ModelDefinitionInputsResource(drafts,models,decoder,actors,"tenant");
    final ModelFieldSourceResource source = new ModelFieldSourceResource(previews,"tenant");
    final UUID id = UUID.randomUUID();
    final ModelSpecContract.ModelSpecView model = mock(ModelSpecContract.ModelSpecView.class);
    @BeforeEach void setup() {
        when(model.id()).thenReturn(id); when(model.revision()).thenReturn(2); when(model.checksum()).thenReturn("abc");
        when(models.get("tenant",id)).thenReturn(model);
        when(actors.currentActor()).thenReturn(new WarehousePlanActorProvider.WarehousePlanActor("alice","department"));
    }
    @Test void readsOnlyTheAuthenticatedActorsDraftAndDisablesCaching() {
        var saved = new ModelDefinitionInputsService.Saved(mapper.createObjectNode().put("schemaVersion",1),"etag");
        when(drafts.load("tenant","alice",model)).thenReturn(saved);
        var response = definitions.get(id);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        verify(drafts).load("tenant","alice",model);
    }
    @Test void savesTheDefinitionAndInputsUsingServerTenantActorAndBothVersions() {
        var definition = mapper.createObjectNode(); var inputs = mapper.createObjectNode().put("schemaVersion",1);
        var command = mock(ModelSpecContract.UpdateModelSpecCommand.class);
        when(decoder.decodeDefinition(definition)).thenReturn(new ModelSpecUpdateRequestDecoder.DecodeResult(command,List.of()));
        when(models.updateDefinition(eq("tenant"),eq("alice"),eq(id),any(),eq(command))).thenReturn(model);
        var response = definitions.save(id,ModelSpecApplicationService.etag(model),new ModelDefinitionInputsResource.Request(definition,inputs,"input-etag"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getETag()).isEqualTo(ModelSpecApplicationService.etag(model));
        var order = inOrder(models,drafts);
        order.verify(models).get("tenant",id);
        order.verify(models).updateDefinition(eq("tenant"),eq("alice"),eq(id),eq(new ModelSpecApplicationService.ExpectedVersion(id,2,"abc")),eq(command));
        order.verify(drafts).save("tenant","alice",model,inputs,"input-etag",false);
    }
    @Test void staleModelVersionAndInvalidDefinitionNeverWrite() {
        assertThatThrownBy(() -> definitions.save(id,"stale",new ModelDefinitionInputsResource.Request(null,null,null))).isInstanceOfSatisfying(ModelSpecException.class,
            error -> assertThat(error.kind()).isEqualTo(ModelSpecException.Kind.CONFLICT));
        assertThatThrownBy(() -> definitions.save(id,ModelSpecApplicationService.etag(model),null)).isInstanceOf(ModelSpecException.class);
        when(decoder.decodeDefinition(null)).thenReturn(new ModelSpecUpdateRequestDecoder.DecodeResult(null,List.of()));
        assertThatThrownBy(() -> definitions.save(id,ModelSpecApplicationService.etag(model),new ModelDefinitionInputsResource.Request(null,null,null))).isInstanceOfSatisfying(ModelSpecException.class,
            error -> assertThat(error.kind()).isEqualTo(ModelSpecException.Kind.UNPROCESSABLE));
        verify(models,never()).updateDefinition(anyString(),anyString(),any(),any(),any());
        verifyNoInteractions(drafts);
    }
    @Test void missingActorCannotReadSavedInputs() {
        when(actors.currentActor()).thenReturn(null);
        assertThatThrownBy(() -> definitions.get(id)).isInstanceOfSatisfying(ModelSpecException.class,
            error -> assertThat(error.kind()).isEqualTo(ModelSpecException.Kind.FORBIDDEN));
        verifyNoInteractions(drafts);
    }
    @Test void previewDelegatesTheRequestWithoutWritingAnything() {
        var request = new ModelFieldSourcePreviewService.Request("CATALOG_TABLE",UUID.randomUUID(),null,null,null,null,null,null,null,null,null,null,ModelSpecContract.ModelType.DIMENSION);
        when(previews.preview("tenant",request)).thenReturn(new ModelFieldSourcePreviewService.Preview("version",null,null,false,"copy",List.of()));
        assertThat(source.preview(request)).isNotNull();
        verify(previews).preview("tenant",request); verifyNoInteractions(drafts,models);
    }
    @ParameterizedTest @EnumSource(ModelSpecException.Kind.class)
    void preservesApiErrorStatusForBothResources(ModelSpecException.Kind kind) {
        var exception = new ModelSpecException("TEST_CODE","message",kind);
        var expected = switch(kind) {
            case BAD_REQUEST -> HttpStatus.BAD_REQUEST; case UNPROCESSABLE -> HttpStatus.UNPROCESSABLE_ENTITY;
            case FORBIDDEN -> HttpStatus.FORBIDDEN; case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT; case PRECONDITION_REQUIRED -> HttpStatus.PRECONDITION_REQUIRED;
        };
        assertThat(definitions.error(exception).getStatusCode()).isEqualTo(expected);
        assertThat(source.error(exception).getStatusCode()).isEqualTo(expected);
    }
}
