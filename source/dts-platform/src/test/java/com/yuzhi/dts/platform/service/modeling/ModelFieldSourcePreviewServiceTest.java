package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.platform.service.catalog.*;
import com.yuzhi.dts.platform.service.catalog.CatalogSourceReferenceReadPort.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelType;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelFieldSourcePreviewServiceTest {
    final UUID table = UUID.randomUUID();
    final CatalogSourceReferenceReadPort catalog = mock(CatalogSourceReferenceReadPort.class);
    final ModelSpecSourceValidationPort physical = mock(ModelSpecSourceValidationPort.class);
    final ModelSpecApplicationService models = mock(ModelSpecApplicationService.class);
    final ModelLifecycleService lifecycle = mock(ModelLifecycleService.class);
    final WarehousePlanActorProvider actors = mock(WarehousePlanActorProvider.class);
    final com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository repository = mock(com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository.class);
    final ModelFieldSourcePreviewService service = new ModelFieldSourcePreviewService(catalog, physical, models, lifecycle, actors, repository, new com.fasterxml.jackson.databind.ObjectMapper());
    ModelFieldSourcePreviewService.Request request(String expected) {
        return new ModelFieldSourcePreviewService.Request("CATALOG_TABLE", table, null, null, null,
            null, null, null, null, null, null, expected, ModelType.FACT);
    }
    @Test void unsavedModelCanPreviewAuthorizedViewWithoutWritingOrInventingOwner() {
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "finance"));
        var snapshot = SourceSnapshot.available(CatalogAssetType.DATASET, "dataset:one", "v_orders", "v1");
        when(catalog.resolveTable(table, "finance")).thenReturn(snapshot);
        when(catalog.readFieldDetails(table, "finance")).thenReturn(List.of(new SourceFieldDetails("order_id", "int8", false, "订单编号", "秘密")));
        var result = service.preview("tenant", request(null));
        assertThat(result.canAssociate()).isFalse();
        assertThat(result.fields().getFirst().modelType()).isEqualTo("BIGINT");
        assertThat(result.fields().getFirst().securityLevel()).isEqualTo("SECRET");
        assertThat(result.fields().getFirst().comment()).isEqualTo("订单编号");
        verifyNoInteractions(models, lifecycle, physical);
    }
    @Test void forbiddenSourceDoesNotExposeAnyFields() {
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "finance"));
        when(catalog.resolveTable(table, "finance")).thenReturn(SourceSnapshot.forbidden());
        assertThatThrownBy(() -> service.preview("tenant", request(null))).isInstanceOf(ModelSpecException.class);
        verify(catalog, never()).readFieldDetails(any(), any());
    }
    @Test void rejectsChangedSchemaAndExpectedVersionBeforeApplying() {
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "finance"));
        when(catalog.resolveTable(table, "finance")).thenReturn(SourceSnapshot.available(CatalogAssetType.DATASET,"dataset:one","orders","v2"));
        when(catalog.readFieldDetails(table,"finance")).thenReturn(List.of(new SourceFieldDetails("id","integer",true,null,null)));
        assertThatThrownBy(() -> service.preview("tenant", request("v1"))).isInstanceOf(ModelSpecException.class).hasMessageContaining("版本已变化");
    }
    @Test void requiresAuthenticatedActor() {
        assertThatThrownBy(() -> service.preview("tenant", request(null))).isInstanceOf(ModelSpecException.class);
        verifyNoInteractions(catalog, models, lifecycle, physical);
    }
    @Test void registeredSourcesRetainBindingVersionsAndRespectModelType() {
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "finance"));
        UUID plan=UUID.randomUUID(), binding=UUID.randomUUID();
        when(physical.readFields("tenant",plan,binding,"v1")).thenReturn(List.of(new SourceField("id","int8",false)));
        var request=new ModelFieldSourcePreviewService.Request("PHYSICAL_ASSET",null,plan,binding,"v1",null,null,null,null,null,null,null,ModelType.DIMENSION);
        var result=service.preview("tenant",request);
        assertThat(result.canAssociate()).isTrue();
        assertThat(result.input()).isEqualTo(new ModelLifecycleContract.PhysicalAssetInput(binding,"v1"));
        var unsupported=new ModelFieldSourcePreviewService.Request("PHYSICAL_ASSET",null,plan,binding,"v1",null,null,null,null,null,null,null,ModelType.SUMMARY);
        assertThat(service.preview("tenant",unsupported).canAssociate()).isFalse();
    }
    @Test void pinsUpstreamImplementationAndOnlyAllowsCompatibleModelKinds() {
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice","finance"));
        UUID id=UUID.randomUUID();
        var model=mock(ModelSpecContract.ModelSpecView.class);
        when(model.id()).thenReturn(id);when(model.revision()).thenReturn(3);when(model.checksum()).thenReturn("c".repeat(64));
        when(model.contractVersion()).thenReturn(2);when(model.compatibilityMode()).thenReturn(ModelSpecContract.CompatibilityMode.CANONICAL);
        when(model.modelType()).thenReturn(ModelType.FACT);when(model.layer()).thenReturn(ModelSpecContract.Layer.DWD);
        when(model.fields()).thenReturn(List.of(new ModelSpecContract.ModelField("id","BIGINT",false,null,ModelSpecContract.FieldRole.KEY,"SECRET",null,false,null)));
        when(models.get("tenant",id)).thenReturn(model);
        var implementation=mock(ModelLifecycleContract.ImplementationView.class);
        when(implementation.status()).thenReturn("ACTIVE");when(implementation.revision()).thenReturn(3);when(implementation.modelChecksum()).thenReturn("c".repeat(64));
        when(implementation.implementationRevision()).thenReturn(2);when(implementation.implementationChecksum()).thenReturn("d".repeat(64));when(implementation.dbtUniqueId()).thenReturn("model.test.orders");
        when(lifecycle.timeline("tenant",id)).thenReturn(new ModelLifecycleContract.TimelineView(implementation,List.of(),List.of()));
        var request=new ModelFieldSourcePreviewService.Request("UPSTREAM_MODEL",null,null,null,null,id,3,"c".repeat(64),null,null,null,null,ModelType.SUMMARY);
        var result=service.preview("tenant",request);
        assertThat(result.canAssociate()).isTrue();
        assertThat(((ModelLifecycleContract.UpstreamModelInput)result.input()).implementationRevision()).isEqualTo(2);
        var dimension=new ModelFieldSourcePreviewService.Request("UPSTREAM_MODEL",null,null,null,null,id,3,"c".repeat(64),null,null,null,null,ModelType.DIMENSION);
        assertThat(service.preview("tenant",dimension).canAssociate()).isFalse();
        when(implementation.status()).thenReturn("PENDING");
        assertThat(service.preview("tenant",request).canAssociate()).isFalse();
    }
    @Test void savedOwnerAndMetadataChangesInvalidateThePreview() {
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice","finance"));
        var snapshot=SourceSnapshot.available(CatalogAssetType.DATASET,"dataset:one","v_orders","v1");
        when(catalog.resolveTable(table,"finance")).thenReturn(snapshot);
        when(catalog.readFieldDetails(table,"finance")).thenReturn(List.of(new SourceFieldDetails("id","int8",false,"编号","SECRET")));
        String version=service.preview("tenant",request(null)).version();
        assertThat(service.preview("tenant",request(version)).version()).isEqualTo(version);
        when(catalog.readFieldDetails(table,"finance")).thenReturn(List.of(new SourceFieldDetails("id","int8",false,"编号","CONFIDENTIAL")));
        assertThatThrownBy(() -> service.preview("tenant",request(version))).isInstanceOf(ModelSpecException.class);
        UUID ownerId=UUID.randomUUID();var owner=mock(ModelSpecContract.ModelSpecView.class);
        when(owner.revision()).thenReturn(2);when(owner.checksum()).thenReturn("new");when(models.get("tenant",ownerId)).thenReturn(owner);
        var staleOwner=new ModelFieldSourcePreviewService.Request("CATALOG_TABLE",table,null,null,null,null,null,null,ownerId,1,"old",null,ModelType.FACT);
        assertThatThrownBy(() -> service.preview("tenant",staleOwner)).isInstanceOf(ModelSpecException.class);
    }
    @Test void rejectsOversizedAndMalformedPreviews() {
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice","finance"));
        when(catalog.resolveTable(table,"finance")).thenReturn(SourceSnapshot.available(CatalogAssetType.DATASET,"dataset:one","orders","v1"));
        when(catalog.readFieldDetails(table,"finance")).thenReturn(java.util.stream.IntStream.range(0,501).mapToObj(i -> new SourceFieldDetails("f"+i,"int8",true,null,null)).toList());
        assertThatThrownBy(() -> service.preview("tenant",request(null))).isInstanceOf(ModelSpecException.class).hasMessageContaining("500");
        assertThatThrownBy(() -> service.preview("tenant",null)).isInstanceOf(ModelSpecException.class);
    }

}
