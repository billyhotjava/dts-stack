package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository.SourceBindingState;
import com.yuzhi.dts.platform.service.governance.IndicatorService;
import com.yuzhi.dts.platform.service.governance.dto.IndicatorDto;
import com.yuzhi.dts.platform.service.governance.dto.IndicatorVersionDto;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelDefinitionReferenceValidatorTest {
    private final String tenant="reference";
    private final UUID ownerId=UUID.randomUUID(), plan=UUID.randomUUID(), bindingId=UUID.randomUUID(), connection=UUID.randomUUID();
    private final ModelSpecApplicationService models=mock(ModelSpecApplicationService.class);
    private final ModelSpecRepository repository=mock(ModelSpecRepository.class);
    private final ModelingSourceScopeGuard scope=mock(ModelingSourceScopeGuard.class);
    private final IndicatorService indicators=mock(IndicatorService.class);
    private final ModelDefinitionReferenceValidator validator=new ModelDefinitionReferenceValidator(
        models,repository,scope,new ObjectMapper().findAndRegisterModules(),indicators);

    @Test
    void confirmedPhysicalMetadataNeedsNoLiveResolverOrDataAvailability() {
        var owner=owner();
        when(owner.sourceRefs()).thenReturn(List.of(source()));
        when(repository.findSourceBinding(tenant,plan,bindingId)).thenReturn(Optional.of(binding("v1","CONFIRMED",locator())));
        assertThat(validator.requireValid(tenant,owner)).isEmpty();
        verify(scope).requireSource(eq(tenant),eq(plan),
            eq(com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.SourceType.CONNECTION_TABLE),any());
        verifyNoInteractions(indicators,models);
    }

    @Test
    void changedOrUnconfirmedSourceMetadataCannotBePublishedAsTheOldVersion() {
        var owner=owner();when(owner.sourceRefs()).thenReturn(List.of(source()));
        for (SourceBindingState binding:List.of(binding("v2","CONFIRMED",locator()),binding("v1","PENDING",locator()))) {
            when(repository.findSourceBinding(tenant,plan,bindingId)).thenReturn(Optional.of(binding));
            assertCode(() -> validator.requireValid(tenant,owner),"MODEL_DEFINITION_SOURCE_REFERENCE_INVALID");
        }
        verify(scope,never()).requireSource(any(),any(),any(),any());
    }

    @Test
    void malformedLocatorsPreserveTheCauseAndCannotBypassProvenanceChecks() {
        var owner=owner();when(owner.sourceRefs()).thenReturn(List.of(source()));
        when(repository.findSourceBinding(tenant,plan,bindingId)).thenReturn(Optional.of(binding("v1","CONFIRMED","{invalid")));
        assertThatThrownBy(() -> validator.requireValid(tenant,owner))
            .isInstanceOfSatisfying(ModelSpecException.class,error -> {
                assertThat(error.code()).isEqualTo("MODEL_DEFINITION_SOURCE_REFERENCE_INVALID");
                assertThat(error.getCause()).isInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
            });
        verify(scope,never()).requireSource(any(),any(),any(),any());
    }

    @Test
    void anUnresolvedProvenanceFailureRemainsAFailure() {
        var owner=owner();when(owner.sourceRefs()).thenReturn(List.of(source()));
        when(repository.findSourceBinding(tenant,plan,bindingId)).thenReturn(Optional.of(binding("v1","CONFIRMED",locator())));
        doThrow(new ModelSpecException("MODELING_SOURCE_PROVENANCE_UNVERIFIABLE","Unknown provenance",ModelSpecException.Kind.UNPROCESSABLE))
            .when(scope).requireSource(any(),any(),any(),any());
        assertCode(() -> validator.requireValid(tenant,owner),"MODELING_SOURCE_PROVENANCE_UNVERIFIABLE");
    }

    @Test
    void anUpstreamDraftAdvancingDoesNotChangeThePinnedSnapshot() {
        var owner=owner();UUID upstreamId=UUID.randomUUID();
        var ref=new ModelRevisionRef(upstreamId,2);when(owner.dependsOn()).thenReturn(List.of(ref));
        ModelSpecView pinned=canonical(upstreamId,2,ModelType.SOURCE,Layer.ODS);
        ModelSpecView current=canonical(upstreamId,4,ModelType.SOURCE,Layer.ODS);
        when(models.revision(tenant,ref)).thenReturn(pinned);when(models.get(tenant,upstreamId)).thenReturn(current);
        var evidence=validator.requireValid(tenant,owner);
        assertThat(evidence).containsExactly(new ModelDefinitionPublicationContract.ModelRef(upstreamId,2,"2".repeat(64)));
        verify(models).revision(tenant,ref);
        verify(models,never()).revision(tenant,new ModelRevisionRef(upstreamId,4));
    }

    @Test
    void unreadableHistoricalOrRetiredUpstreamsAreNotReplacedWithCurrentData() {
        var owner=owner();UUID upstreamId=UUID.randomUUID();var ref=new ModelRevisionRef(upstreamId,2);
        when(owner.dependsOn()).thenReturn(List.of(ref));
        when(models.revision(tenant,ref)).thenThrow(new ModelSpecException("MODEL_SPEC_NOT_FOUND","Hidden history",ModelSpecException.Kind.NOT_FOUND));
        assertCode(() -> validator.requireValid(tenant,owner),"MODEL_SPEC_NOT_FOUND");
        var pinned=canonical(upstreamId,2,ModelType.SOURCE,Layer.ODS);
        var retired=canonical(upstreamId,4,ModelType.SOURCE,Layer.ODS);when(retired.status()).thenReturn(ModelStatus.ARCHIVED);
        doReturn(pinned).when(models).revision(tenant,ref);when(models.get(tenant,upstreamId)).thenReturn(retired);
        assertCode(() -> validator.requireValid(tenant,owner),"MODEL_DEFINITION_MODEL_REFERENCE_INVALID");
    }

    @Test
    void aPublishedMetricVersionCanRemainPinnedWhileItsOwnerHasANewDraft() {
        var owner=owner();UUID metric=UUID.randomUUID();when(owner.metricRefs()).thenReturn(List.of(new MetricRef(metric.toString(),1)));
        IndicatorDto current=new IndicatorDto();current.setStatus("DRAFT");current.setVersion("v2");
        IndicatorVersionDto pinned=new IndicatorVersionDto();pinned.setIndicatorId(metric);pinned.setVersion("v1");pinned.setStatus("PUBLISHED");
        when(indicators.get(metric,null)).thenReturn(current);when(indicators.getVersion(metric,"v1",null)).thenReturn(pinned);
        assertThat(validator.requireValid(tenant,owner)).isEmpty();
        verify(indicators).getVersion(metric,"v1",null);
        pinned.setStatus("DRAFT");
        assertCode(() -> validator.requireValid(tenant,owner),"MODEL_DEFINITION_METRIC_REFERENCE_INVALID");
    }

    @Test
    void excessiveReferencesFailBeforeAnyOwnerReads() {
        var owner=owner();when(owner.dependsOn()).thenReturn(java.util.Collections.nCopies(201,new ModelRevisionRef(UUID.randomUUID(),1)));
        assertCode(() -> validator.requireValid(tenant,owner),"MODEL_DEFINITION_REFERENCE_LIMIT");
        verifyNoInteractions(models,repository,scope,indicators);
    }

    @Test
    void aFactCannotMasqueradeAsADimensionReference() {
        var owner=owner();UUID target=UUID.randomUUID();var ref=new ModelRevisionRef(target,2);
        when(owner.dimensionRefs()).thenReturn(List.of(ref));
        var fact=canonical(target,2,ModelType.FACT,Layer.DWD);
        when(models.revision(tenant,ref)).thenReturn(fact);when(models.get(tenant,target)).thenReturn(fact);
        assertCode(() -> validator.requireValid(tenant,owner),"MODEL_DEFINITION_DIMENSION_REFERENCE_INVALID");
    }

    @Test
    void aHigherLayerApplicationCannotBeAnUpstreamOfADetailModel() {
        var owner=owner();UUID target=UUID.randomUUID();var ref=new ModelRevisionRef(target,2);
        when(owner.dependsOn()).thenReturn(List.of(ref));
        var application=canonical(target,2,ModelType.APPLICATION,Layer.ADS);
        when(models.revision(tenant,ref)).thenReturn(application);when(models.get(tenant,target)).thenReturn(application);
        assertCode(() -> validator.requireValid(tenant,owner),"MODEL_DEFINITION_MODEL_REFERENCE_INVALID");
    }

    @Test
    void aValidLocatorCannotConcealAnotherPhysicalSourceIdentity() {
        var owner=owner();when(owner.sourceRefs()).thenReturn(List.of(source()));
        String another=locator().replace("records","different");
        when(repository.findSourceBinding(tenant,plan,bindingId)).thenReturn(Optional.of(binding("v1","CONFIRMED",another)));
        assertCode(() -> validator.requireValid(tenant,owner),"MODEL_DEFINITION_SOURCE_REFERENCE_INVALID");
        verify(scope,never()).requireSource(any(),any(),any(),any());
    }

    @Test
    void malformedMetricIdentityKeepsItsCauseWithoutReadingTheOwner() {
        var owner=owner();when(owner.metricRefs()).thenReturn(List.of(new MetricRef("invalid-metric-id",1)));
        assertThatThrownBy(() -> validator.requireValid(tenant,owner)).isInstanceOfSatisfying(ModelSpecException.class,error -> {
            assertThat(error.code()).isEqualTo("MODEL_DEFINITION_METRIC_REFERENCE_INVALID");
            assertThat(error.getCause()).isInstanceOf(IllegalArgumentException.class);
        });
        verifyNoInteractions(indicators);
    }

    @Test
    void retiringAMetricStopsNewReferencesToItsPublishedHistory() {
        var owner=owner();UUID metric=UUID.randomUUID();when(owner.metricRefs()).thenReturn(List.of(new MetricRef(metric.toString(),1)));
        IndicatorDto current=new IndicatorDto();current.setStatus("ARCHIVED");
        IndicatorVersionDto pinned=new IndicatorVersionDto();pinned.setIndicatorId(metric);pinned.setVersion("v1");pinned.setStatus("PUBLISHED");
        when(indicators.get(metric,null)).thenReturn(current);when(indicators.getVersion(metric,"v1",null)).thenReturn(pinned);
        assertCode(() -> validator.requireValid(tenant,owner),"MODEL_DEFINITION_METRIC_REFERENCE_INVALID");
    }

    @Test
    void aCrossDepartmentScopeFailureNeverFallsBackToAnUnpinnedModel() {
        var owner=owner();UUID target=UUID.randomUUID();var ref=new ModelRevisionRef(target,2);
        when(owner.dependsOn()).thenReturn(List.of(ref));
        var pinned=canonical(target,2,ModelType.SOURCE,Layer.ODS);
        when(models.revision(tenant,ref)).thenReturn(pinned);
        doThrow(new ModelSpecException("MODELING_CROSS_DEPARTMENT_REFERENCE_PENDING_APPROVAL","Out of scope",
            ModelSpecException.Kind.UNPROCESSABLE)).when(scope).requireModels(eq(tenant),eq(plan),anyCollection());
        assertCode(() -> validator.requireValid(tenant,owner),"MODELING_CROSS_DEPARTMENT_REFERENCE_PENDING_APPROVAL");
        verify(models,never()).get(anyString(),any());
    }

    private ModelSpecView owner() {
        var model=canonical(ownerId,3,ModelType.FACT,Layer.DWD);when(model.planId()).thenReturn(plan);
        when(model.sourceRefs()).thenReturn(List.of());when(model.dependsOn()).thenReturn(List.of());
        when(model.dimensionRefs()).thenReturn(List.of());when(model.metricRefs()).thenReturn(List.of());return model;
    }
    private ModelSpecView canonical(UUID id,int revision,ModelType type,Layer layer) {
        var model=mock(ModelSpecView.class);when(model.id()).thenReturn(id);when(model.revision()).thenReturn(revision);
        when(model.checksum()).thenReturn(Integer.toString(revision).repeat(64));when(model.modelType()).thenReturn(type);
        when(model.layer()).thenReturn(layer);when(model.warehouseLayerCode()).thenReturn(layer.name());
        when(model.contractVersion()).thenReturn(2);when(model.compatibilityMode()).thenReturn(CompatibilityMode.CANONICAL);
        when(model.status()).thenReturn(ModelStatus.DRAFT);return model;
    }
    private SourceRef source() {
        return new SourceRef(SourceKind.TABLE,connection+":public.records",Layer.ODS,SourceRole.PRIMARY,
            null,null,null,0,bindingId,"v1");
    }
    private SourceBindingState binding(String version,String status,String locator) {
        return new SourceBindingState(bindingId,"CONNECTION_TABLE",connection+":public.records",version,status,locator,"owner","dept");
    }
    private String locator() { return "{\"connectionId\":\""+connection+"\",\"namespace\":\"public\",\"objectName\":\"records\"}"; }
    private void assertCode(Runnable action,String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ModelSpecException.class,error -> assertThat(error.code()).isEqualTo(code));
    }
}
