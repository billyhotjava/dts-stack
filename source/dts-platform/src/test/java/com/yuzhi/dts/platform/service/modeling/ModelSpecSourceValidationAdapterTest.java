package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository.PhysicalSourceProjection;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository.SourceBindingState;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Layer;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.SourceKind;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.SourceRef;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.SourceRole;
import com.yuzhi.dts.platform.service.modeling.warehouse.SourceReferenceResolver;
import com.yuzhi.dts.platform.service.modeling.warehouse.SourceReferenceResolver.AccessContext;
import com.yuzhi.dts.platform.service.modeling.warehouse.SourceReferenceResolver.ResolvedSource;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.SourceLocator;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.SourceType;
import java.util.Optional;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

@ExtendWith(MockitoExtension.class)
class ModelSpecSourceValidationAdapterTest {

    private static final String TENANT = "tenant-a";
    private static final String ACTOR = "alice";
    private static final String DEPARTMENT = "dept-a";
    private static final UUID PLAN_ID = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID BINDING_ID = UUID.fromString("50000000-0000-0000-0000-000000000001");
    private static final UUID ASSET_ID = UUID.fromString("60000000-0000-0000-0000-000000000001");
    private static final String LOCATOR_JSON = "{\"assetId\":\"" + ASSET_ID + "\"}";

    @Mock
    private ModelSpecRepository repository;

    @Mock
    private SourceReferenceResolver resolver;

    @Mock
    private WarehousePlanActorProvider actorProvider;

    @Mock
    private ModelSpecPlanWriteAccessPort planWriteAccess;

    private ModelSpecSourceValidationAdapter validation;
    private com.yuzhi.dts.platform.security.modeling.ModelingIdentityService.Scope identityScope;

    @org.junit.jupiter.api.AfterEach
    void clearIdentity() { if (identityScope != null) identityScope.close(); }


    @BeforeEach
    void setUp() {
        validation = new ModelSpecSourceValidationAdapter(repository, resolver, actorProvider, new ObjectMapper().findAndRegisterModules(), planWriteAccess);
        JdbcTemplate jdbc = org.mockito.Mockito.mock(JdbcTemplate.class);
        lenient().when(jdbc.queryForObject(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(UUID.class), org.mockito.ArgumentMatchers.eq(TENANT), org.mockito.ArgumentMatchers.eq(BINDING_ID))).thenReturn(PLAN_ID);
        org.springframework.test.util.ReflectionTestUtils.setField(validation, "jdbc", jdbc);
        org.springframework.test.util.ReflectionTestUtils.setField(validation, "sourceScope", org.mockito.Mockito.mock(ModelingSourceScopeGuard.class));
        var directory = org.mockito.Mockito.mock(com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.class);
        when(directory.currentModelingUser(ACTOR)).thenReturn(new com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser(ACTOR, "alice-name", "Alice", DEPARTMENT, "甲", List.of("ROLE_DEPT_DATA_OWNER"), true, "GENERAL"));
        identityScope = new com.yuzhi.dts.platform.security.modeling.ModelingIdentityService(directory).openCurrentUser(ACTOR);
        lenient().when(actorProvider.currentActor()).thenReturn(new WarehousePlanActor(ACTOR, DEPARTMENT));
        lenient().when(planWriteAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
    }

    @Test
    void resolvesTheLockedServerBindingWithAuthenticatedActorContext() {
        SourceBindingState binding = confirmedBinding("v1", LOCATOR_JSON);
        when(repository.lockSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.of(binding));
        when(resolver.resolve(SourceType.CATALOG_TABLE, new SourceLocator(ASSET_ID, null, null, null, null, null, null), new AccessContext(TENANT, ACTOR, DEPARTMENT)))
            .thenReturn(ResolvedSource.available("客户表", "v1"));

        assertThat(validation.isCurrentBinding(TENANT, PLAN_ID, ACTOR, source(ASSET_ID.toString(), "v1"))).isTrue();

        ArgumentCaptor<SourceLocator> locator = ArgumentCaptor.forClass(SourceLocator.class);
        verify(resolver).resolve(
            org.mockito.ArgumentMatchers.eq(SourceType.CATALOG_TABLE),
            locator.capture(),
            org.mockito.ArgumentMatchers.eq(new AccessContext(TENANT, ACTOR, DEPARTMENT))
        );
        assertThat(locator.getValue().assetId()).isEqualTo(ASSET_ID);
    }

    @Test
    void resolvesGateEvidenceWithCurrentIdentityWithoutTakingAWriteLock() {
        SourceBindingState binding = confirmedBinding("v1", LOCATOR_JSON);
        when(repository.findSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.of(binding));
        when(resolver.resolve(SourceType.CATALOG_TABLE, new SourceLocator(ASSET_ID, null, null, null, null, null, null), new AccessContext(TENANT, ACTOR, DEPARTMENT)))
            .thenReturn(ResolvedSource.available("客户表", "v1"));

        assertThat(validation.isCurrentBindingForGate(TENANT, PLAN_ID, source(ASSET_ID.toString(), "v1"))).isTrue();

        verify(repository, never()).lockSourceBinding(TENANT, PLAN_ID, BINDING_ID);
    }

    @Test
    void resolvesMaterializationEvidenceThroughCurrentUserExecutionPath() {
        SourceBindingState binding = confirmedBinding("v1", LOCATOR_JSON);
        SourceLocator locator = new SourceLocator(ASSET_ID, null, null, null, null, null, null);
        AccessContext context = new AccessContext(TENANT, ACTOR, DEPARTMENT);
        when(repository.findSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.of(binding));
        when(resolver.resolve(SourceType.CATALOG_TABLE, locator, context))
            .thenReturn(ResolvedSource.available("客户表", "v1"));

        assertThat(validation.isCurrentBindingForExecution(TENANT, PLAN_ID, BINDING_ID, "v1")).isTrue();

        verify(resolver).resolve(SourceType.CATALOG_TABLE, locator, context);
        verify(resolver, never()).resolveForExecution(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void rejectsExecutionSourceHeldByAnotherDataSource() {
        UUID target = UUID.fromString("a0000000-0000-0000-0000-000000000001");
        UUID other = UUID.fromString("a0000000-0000-0000-0000-000000000002");
        var dbtConfig = org.mockito.Mockito.mock(com.yuzhi.dts.platform.service.etl.DbtConfigService.class);
        when(dbtConfig.loadRuntimeConfig()).thenReturn(
            new com.yuzhi.dts.platform.service.etl.DbtConfigService.DbtWorkspaceConfig(
                true,
                "/opt/dts/dbt",
                "/opt/dts/dbt-profiles",
                "dts",
                "dev",
                target,
                "biadmin",
                "public",
                java.util.Map.of()
            )
        );
        ModelExecutionTargetSourceFence fence = new ModelExecutionTargetSourceFence(dbtConfig);
        org.springframework.test.util.ReflectionTestUtils.setField(validation, "executionTargetFence", fence);
        SourceBindingState binding = confirmedBinding("v1", LOCATOR_JSON);
        SourceLocator locator = new SourceLocator(ASSET_ID, null, null, null, null, null, null);
        when(repository.findSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.of(binding));
        when(resolver.resolve(SourceType.CATALOG_TABLE, locator, new AccessContext(TENANT, ACTOR, DEPARTMENT)))
            .thenReturn(ResolvedSource.available("客户表", "v1"));
        when(repository.findCurrentPhysicalSource(TENANT, PLAN_ID, BINDING_ID, "v1"))
            .thenReturn(Optional.of(new PhysicalSourceProjection(SourceKind.TABLE, "public.orders", Layer.ODS, "v1", target)))
            .thenReturn(Optional.of(new PhysicalSourceProjection(SourceKind.TABLE, "public.orders", Layer.ODS, "v1", other)))
            .thenReturn(Optional.of(new PhysicalSourceProjection(SourceKind.TABLE, "erp_ods.sales_orders", Layer.ODS, "v1", other)));

        assertThat(validation.resolveCurrentBindingForExecutionCompiler(TENANT, PLAN_ID, BINDING_ID, "v1"))
            .contains(source("public.orders", "v1"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                validation.resolveCurrentBindingForExecutionCompiler(TENANT, PLAN_ID, BINDING_ID, "v1")
            )
            .isInstanceOfSatisfying(ModelSpecException.class, failure -> {
                assertThat(failure.code()).isEqualTo(ModelExecutionTargetSourceFence.OUTSIDE_TARGET);
                assertThat(failure.details()).isInstanceOf(java.util.Map.class);
                @SuppressWarnings("unchecked")
                java.util.Map<String, Object> details = (java.util.Map<String, Object>) failure.details();
                assertThat(details)
                    .containsEntry("sourceBindingId", BINDING_ID.toString())
                    .containsEntry("sourceDataSourceId", other.toString())
                    .containsEntry("targetDataSourceId", target.toString())
                    .containsEntry("schemaName", "public")
                    .containsEntry("tableName", "orders")
                    .containsEntry(
                        "recommendedRoute",
                        "/foundation/data-sources/access?prefillSourceId=" + other + "&prefillTable=public.orders"
                    );
                assertThat(details.get("suggestedIngestionAction")).isInstanceOf(java.util.Map.class);
                @SuppressWarnings("unchecked")
                java.util.Map<String, Object> action = (java.util.Map<String, Object>) details.get("suggestedIngestionAction");
                assertThat(action)
                    .containsEntry("actionType", ModelExecutionTargetSourceFence.REMEDIATION_ACTION_INGEST)
                    .containsEntry("sourceDataSourceId", other.toString())
                    .containsEntry("schemaName", "public")
                    .containsEntry("tableName", "orders")
                    .containsEntry(
                        "recommendedRoute",
                        "/foundation/data-sources/access?prefillSourceId=" + other + "&prefillTable=public.orders"
                    );
            });
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                validation.resolveCurrentBindingForCompiler(TENANT, PLAN_ID, BINDING_ID, "v1")
            )
            .isInstanceOfSatisfying(ModelSpecException.class, failure -> {
                assertThat(failure.code()).isEqualTo(ModelExecutionTargetSourceFence.OUTSIDE_TARGET);
                @SuppressWarnings("unchecked")
                java.util.Map<String, Object> details = (java.util.Map<String, Object>) failure.details();
                assertThat(details)
                    .containsEntry("schemaName", "erp_ods")
                    .containsEntry("tableName", "sales_orders")
                    .containsEntry(
                        "recommendedRoute",
                        "/foundation/data-sources/access?prefillSourceId=" + other + "&prefillTable=erp_ods.sales_orders"
                    );
            });
    }

    @Test
    void resolvesMaterializationCompilerRelationThroughCurrentUserExecutionPath() {
        SourceBindingState binding = confirmedBinding("v1", LOCATOR_JSON);
        SourceLocator locator = new SourceLocator(ASSET_ID, null, null, null, null, null, null);
        AccessContext context = new AccessContext(TENANT, ACTOR, DEPARTMENT);
        when(repository.findSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.of(binding));
        when(resolver.resolve(SourceType.CATALOG_TABLE, locator, context))
            .thenReturn(ResolvedSource.available("客户表", "v1"));
        when(repository.findCurrentPhysicalSource(TENANT, PLAN_ID, BINDING_ID, "v1"))
            .thenReturn(Optional.of(new PhysicalSourceProjection(SourceKind.TABLE, "public.orders", Layer.ODS, "v1")));

        assertThat(validation.resolveCurrentBindingForExecutionCompiler(TENANT, PLAN_ID, BINDING_ID, "v1"))
            .contains(source("public.orders", "v1"));

        verify(resolver).resolve(SourceType.CATALOG_TABLE, locator, context);
        verify(resolver, never()).resolveForExecution(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void gateEvidenceFailsClosedForMissingForbiddenProviderErrorsAndVersionDrift() {
        when(repository.findSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.of(confirmedBinding("v1", LOCATOR_JSON)));
        SourceLocator locator = new SourceLocator(ASSET_ID, null, null, null, null, null, null);
        AccessContext context = new AccessContext(TENANT, ACTOR, DEPARTMENT);
        when(resolver.resolve(SourceType.CATALOG_TABLE, locator, context))
            .thenReturn(ResolvedSource.missing(), ResolvedSource.forbidden(), ResolvedSource.providerError(), ResolvedSource.available("客户表", "v2"));

        SourceRef source = source(ASSET_ID.toString(), "v1");
        assertThat(validation.isCurrentBindingForGate(TENANT, PLAN_ID, source)).isFalse();
        assertThat(validation.isCurrentBindingForGate(TENANT, PLAN_ID, source)).isFalse();
        assertThat(validation.isCurrentBindingForGate(TENANT, PLAN_ID, source)).isFalse();
        assertThat(validation.isCurrentBindingForGate(TENANT, PLAN_ID, source)).isFalse();
    }

    @Test
    void treatsClientKindReferenceAndVersionOnlyAsConsistencyTokens() {
        when(repository.lockSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.of(confirmedBinding("v1", LOCATOR_JSON)));

        assertThat(validation.isCurrentBinding(TENANT, PLAN_ID, ACTOR, source("forged.ref", "v1"))).isFalse();
        assertThat(validation.isCurrentBinding(TENANT, PLAN_ID, ACTOR, source(ASSET_ID.toString(), "forged-version"))).isFalse();
        assertThat(
            validation.isCurrentBinding(
                TENANT,
                PLAN_ID,
                ACTOR,
                new SourceRef(SourceKind.DATASET, ASSET_ID.toString(), Layer.ODS, SourceRole.PRIMARY, null, null, null, 0, BINDING_ID, "v1")
            )
        )
            .isFalse();

        verify(resolver, never()).resolve(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void failsClosedForMissingForbiddenProviderErrorsAndVersionDrift() {
        when(repository.lockSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.of(confirmedBinding("v1", LOCATOR_JSON)));
        SourceLocator locator = new SourceLocator(ASSET_ID, null, null, null, null, null, null);
        AccessContext context = new AccessContext(TENANT, ACTOR, DEPARTMENT);
        when(resolver.resolve(SourceType.CATALOG_TABLE, locator, context))
            .thenReturn(ResolvedSource.missing(), ResolvedSource.forbidden(), ResolvedSource.providerError(), ResolvedSource.available("客户表", "v2"));

        SourceRef source = source(ASSET_ID.toString(), "v1");
        assertThat(validation.isCurrentBinding(TENANT, PLAN_ID, ACTOR, source)).isFalse();
        assertThat(validation.isCurrentBinding(TENANT, PLAN_ID, ACTOR, source)).isFalse();
        assertThat(validation.isCurrentBinding(TENANT, PLAN_ID, ACTOR, source)).isFalse();
        assertThat(validation.isCurrentBinding(TENANT, PLAN_ID, ACTOR, source)).isFalse();
    }

    @Test
    void failsClosedForCrossPlanMissingLocatorActorMismatchAndResolverFailure() {
        SourceRef source = source(ASSET_ID.toString(), "v1");
        when(repository.lockSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.empty());
        assertThat(validation.isCurrentBinding(TENANT, PLAN_ID, ACTOR, source)).isFalse();

        when(repository.lockSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.of(confirmedBinding("v1", "{broken")));
        assertThat(validation.isCurrentBinding(TENANT, PLAN_ID, ACTOR, source)).isFalse();

        when(actorProvider.currentActor()).thenReturn(new WarehousePlanActor("mallory", DEPARTMENT));
        assertThat(validation.isCurrentBinding(TENANT, PLAN_ID, ACTOR, source)).isFalse();

        when(actorProvider.currentActor()).thenReturn(new WarehousePlanActor(ACTOR, DEPARTMENT));
        when(repository.lockSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.of(confirmedBinding("v1", LOCATOR_JSON)));
        when(resolver.resolve(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
            .thenThrow(new IllegalStateException("provider unavailable"));
        assertThat(validation.isCurrentBinding(TENANT, PLAN_ID, ACTOR, source)).isFalse();
    }

    @Test
    void failsClosedWhenStoredSourceIdAndLocatorDisagree() {
        SourceBindingState inconsistent = new SourceBindingState(
            BINDING_ID,
            "CATALOG_TABLE",
            "forged-source-id",
            "v1",
            "CONFIRMED",
            LOCATOR_JSON,
            ACTOR,
            DEPARTMENT
        );
        when(repository.lockSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.of(inconsistent));

        assertThat(validation.isCurrentBinding(TENANT, PLAN_ID, ACTOR, source("forged-source-id", "v1"))).isFalse();
        verify(resolver, never()).resolve(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void rejectsLocatorsThatMixMultipleSourceIdentities() {
        String mixedLocator = "{\"assetId\":\"" + ASSET_ID + "\",\"fileId\":\"70000000-0000-0000-0000-000000000001\"}";
        when(repository.lockSourceBinding(TENANT, PLAN_ID, BINDING_ID))
            .thenReturn(Optional.of(confirmedBinding("v1", mixedLocator)));

        assertThat(validation.isCurrentBinding(TENANT, PLAN_ID, ACTOR, source(ASSET_ID.toString(), "v1"))).isFalse();
        verify(resolver, never()).resolve(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void rejectsAPlanOwnerWhoseAuthenticatedDepartmentHasChanged() {
        when(actorProvider.currentActor()).thenReturn(new WarehousePlanActor(ACTOR, "dept-b"));
        when(planWriteAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(false);

        assertThat(validation.isCurrentBinding(TENANT, PLAN_ID, ACTOR, source(ASSET_ID.toString(), "v1"))).isFalse();
        verify(resolver, never()).resolve(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void usesCurrentDirectoryDepartmentEvenWhenStoredOwnerDepartmentIsMissing() {
        when(actorProvider.currentActor()).thenReturn(new WarehousePlanActor(ACTOR, null));
        SourceBindingState binding = new SourceBindingState(
            BINDING_ID,
            "CATALOG_TABLE",
            ASSET_ID.toString(),
            "v1",
            "CONFIRMED",
            LOCATOR_JSON,
            ACTOR,
            null
        );
        when(repository.lockSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.of(binding));
        when(
            resolver.resolve(
                SourceType.CATALOG_TABLE,
                new SourceLocator(ASSET_ID, null, null, null, null, null, null),
                new AccessContext(TENANT, ACTOR, DEPARTMENT)
            )
        )
            .thenReturn(ResolvedSource.available("客户表", "v1"));

        assertThat(validation.isCurrentBinding(TENANT, PLAN_ID, ACTOR, source(ASSET_ID.toString(), "v1"))).isTrue();
    }

    @Test
    void definitionWritesUseConfirmedMetadataWithoutResolvingLiveData() {
        when(repository.lockSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.of(confirmedBinding("v1", LOCATOR_JSON)));
        assertThat(validation.isDefinitionBinding(TENANT, PLAN_ID, ACTOR, source(ASSET_ID.toString(), "v1"))).isTrue();
        var scope = (ModelingSourceScopeGuard) org.springframework.test.util.ReflectionTestUtils.getField(validation, "sourceScope");
        verify(scope).requireSource(TENANT, PLAN_ID, SourceType.CATALOG_TABLE, new SourceLocator(ASSET_ID, null, null, null, null, null, null));
        org.mockito.Mockito.verifyNoInteractions(resolver);
    }

    @Test
    void definitionWritesRejectChangedOrForgedMetadataTokens() {
        when(repository.lockSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.of(confirmedBinding("v1", LOCATOR_JSON)));
        assertThat(validation.isDefinitionBinding(TENANT, PLAN_ID, ACTOR, source("forged", "v1"))).isFalse();
        assertThat(validation.isDefinitionBinding(TENANT, PLAN_ID, ACTOR, source(ASSET_ID.toString(), "v2"))).isFalse();
        assertThat(validation.isDefinitionBinding(TENANT, PLAN_ID, ACTOR,
            new SourceRef(SourceKind.DATASET, ASSET_ID.toString(), Layer.ODS, SourceRole.PRIMARY, null, null, null, 0, BINDING_ID, "v1"))).isFalse();
        org.mockito.Mockito.verifyNoInteractions(resolver);
    }

    @Test
    void definitionWritesPropagateSourceScopeDenial() {
        when(repository.lockSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.of(confirmedBinding("v1", LOCATOR_JSON)));
        var scope = (ModelingSourceScopeGuard) org.springframework.test.util.ReflectionTestUtils.getField(validation, "sourceScope");
        var denied = new ModelSpecException("SOURCE_SCOPE_DENIED", "来源不在当前授权范围", ModelSpecException.Kind.FORBIDDEN);
        org.mockito.Mockito.doThrow(denied).when(scope).requireSource(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            validation.isDefinitionBinding(TENANT, PLAN_ID, ACTOR, source(ASSET_ID.toString(), "v1"))).isSameAs(denied);
        org.mockito.Mockito.verifyNoInteractions(resolver);
    }

    @Test
    void definitionWritesPropagateIdentityLookupFailure() {
        var unavailable = new IllegalStateException("身份目录不可用");
        when(actorProvider.currentActor()).thenThrow(unavailable);
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            validation.isDefinitionBinding(TENANT, PLAN_ID, ACTOR, source(ASSET_ID.toString(), "v1"))).isSameAs(unavailable);
        org.mockito.Mockito.verifyNoInteractions(repository, resolver);
    }

    @Test
    void definitionWritesPropagateMetadataReadFailure() {
        var unavailable = new IllegalStateException("元数据事务失败");
        when(repository.lockSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenThrow(unavailable);
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            validation.isDefinitionBinding(TENANT, PLAN_ID, ACTOR, source(ASSET_ID.toString(), "v1"))).isSameAs(unavailable);
        org.mockito.Mockito.verifyNoInteractions(resolver);
    }

    @Test
    void definitionWritesRejectMalformedLocatorMetadata() {
        when(repository.lockSourceBinding(TENANT, PLAN_ID, BINDING_ID)).thenReturn(Optional.of(confirmedBinding("v1", "{")));
        assertThat(validation.isDefinitionBinding(TENANT, PLAN_ID, ACTOR, source(ASSET_ID.toString(), "v1"))).isFalse();
        org.mockito.Mockito.verifyNoInteractions(resolver);
    }

    @Test
    void definitionWritesRequireAnExistingConfirmedBinding() {
        when(repository.lockSourceBinding(TENANT, PLAN_ID, BINDING_ID))
            .thenReturn(Optional.empty(), Optional.of(new SourceBindingState(BINDING_ID, "CATALOG_TABLE",
                ASSET_ID.toString(), "v1", "DRAFT", LOCATOR_JSON, ACTOR, DEPARTMENT)));
        assertThat(validation.isDefinitionBinding(TENANT, PLAN_ID, ACTOR, source(ASSET_ID.toString(), "v1"))).isFalse();
        assertThat(validation.isDefinitionBinding(TENANT, PLAN_ID, ACTOR, source(ASSET_ID.toString(), "v1"))).isFalse();
        org.mockito.Mockito.verifyNoInteractions(resolver);
    }

    @Test
    void definitionWritesRejectImpersonationBeforeMetadataAccess() {
        when(actorProvider.currentActor()).thenReturn(new WarehousePlanActor("another-actor", DEPARTMENT));
        assertThat(validation.isDefinitionBinding(TENANT, PLAN_ID, ACTOR, source(ASSET_ID.toString(), "v1"))).isFalse();
        org.mockito.Mockito.verifyNoInteractions(repository, resolver);
    }

    private static SourceBindingState confirmedBinding(String version, String locatorJson) {
        return new SourceBindingState(
            BINDING_ID,
            "CATALOG_TABLE",
            ASSET_ID.toString(),
            version,
            "CONFIRMED",
            locatorJson,
            ACTOR,
            DEPARTMENT
        );
    }

    private static SourceRef source(String ref, String version) {
        return new SourceRef(SourceKind.TABLE, ref, Layer.ODS, SourceRole.PRIMARY, null, null, null, 0, BINDING_ID, version);
    }
}
