package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository;
import com.yuzhi.dts.platform.repository.modeling.OdsPreparationRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.ResolvedModel;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OdsPreparationServiceTest {
    private final UUID modelId=UUID.randomUUID(), sourceId=UUID.randomUUID(), planId=UUID.randomUUID();
    private final OdsTargetSchemaInspector schemas=mock(OdsTargetSchemaInspector.class);
    private final OdsPreparationRepository registry=mock(OdsPreparationRepository.class);
    private final DbtConfigService config=mock(DbtConfigService.class);
    private final ModelSpecReader models=mock(ModelSpecReader.class);
    private final ModelLifecycleRepository implementations=mock(ModelLifecycleRepository.class);
    private final ModelSpecPlanWriteAccessPort access=mock(ModelSpecPlanWriteAccessPort.class);
    private final AuditService audit=mock(AuditService.class);
    private OdsPreparationService service;
    private ResolvedModel node;
    private OdsTargetSchemaInspector.Observation observed;
    @BeforeEach void prepare() {
        var props=new ModelMaterializationProperties();props.setExecutionTargetKey("pg-main");
        service=new OdsPreparationService(schemas,registry,config,props,models,implementations,access,audit,new ObjectMapper());
        var target=mock(DbtConfigService.DbtWorkspaceConfig.class);
        when(config.loadRuntimeConfig()).thenReturn(target);
        when(target.targetDataSourceId()).thenReturn(sourceId);when(target.database()).thenReturn("warehouse");when(target.schema()).thenReturn("public");
        var model=mock(ModelSpecContract.ModelSpecView.class);
        when(model.id()).thenReturn(modelId);when(model.planId()).thenReturn(planId);when(model.name()).thenReturn("贴源表");
        when(model.revision()).thenReturn(1);when(model.checksum()).thenReturn("a".repeat(64));
        when(model.modelType()).thenReturn(ModelSpecContract.ModelType.SOURCE);when(model.layer()).thenReturn(ModelSpecContract.Layer.ODS);
        when(model.fields()).thenReturn(List.of(new ModelSpecContract.ModelField("name","STRING",true,null,ModelSpecContract.FieldRole.ATTRIBUTE,"INTERNAL")));
        var implementation=mock(ModelLifecycleContract.ImplementationView.class);
        when(implementation.settings()).thenReturn(Map.of("targetPhysicalName","ods_probe"));
        when(implementation.inputMode()).thenReturn(ModelLifecycleContract.InputMode.GENERATED);
        when(implementation.inputs()).thenReturn(List.of(new ModelLifecycleContract.GeneratedInput("SCHEMA_ONLY",Map.of())));
        when(implementation.implementationRevision()).thenReturn(1);when(implementation.implementationChecksum()).thenReturn("b".repeat(64));
        node=new ResolvedModel(model,implementation,null);
        observed=new OdsTargetSchemaInspector.Observation("warehouse","public","ods_probe","c".repeat(64),Instant.EPOCH,
            new OdsSchemaDiff.Table(false,null,null,List.of(),List.of()));
        when(schemas.inspect(List.of("ods_probe"))).thenAnswer(ignored->Map.of("ods_probe",observed));
        when(registry.targets(any(),anyString(),anyString(),anyList())).thenReturn(List.of());
    }
    @Test void nonOdsDoesNotReadTargetMetadataOrConfiguration() {
        assertThat(service.preview("tenant",List.of())).isEmpty();
        verifyNoInteractions(schemas,registry);
        verify(config,never()).loadRuntimeConfig();
    }
    @Test void newStructureIsNotShownAsReadyAndPreviewHasNoWriteSideEffects() {
        var preview=service.preview("tenant",List.of(node)).getFirst();
        assertThat(preview.action()).isEqualTo(OdsSchemaDiff.Action.CREATE);
        assertThat(preview.dataState()).isEqualTo("WAITING_INGESTION");
        assertThat(preview.targetRelation()).isEqualTo("warehouse.public.ods_probe");
        verify(registry,never()).claim(anyString(),any(),any(),anyString(),anyString(),anyString(),anyString(),any(),anyString(),anyString(),anyString());
        verify(schemas,never()).migrate(anyString(),anyList(),anyString());
    }
    @Test void existingUnknownTargetIsBlockedEvenWhenItMatches() {
        observed=new OdsTargetSchemaInspector.Observation("warehouse","public","ods_probe","c".repeat(64),Instant.EPOCH,
            new OdsSchemaDiff.Table(true,"TABLE",10L,List.of(new OdsSchemaDiff.Column("name","text",true,false,"NONE",null)),List.of()));
        var preview=service.preview("tenant",List.of(node)).getFirst();
        assertThat(preview.action()).isEqualTo(OdsSchemaDiff.Action.BLOCKED);
        assertThat(preview.blockers()).contains("ODS_TARGET_OWNERSHIP_REQUIRED");
    }
    @Test void lostOwnershipOfATableThePlatformCreatedForThisModelIsRecovered() {
        var approval=UUID.randomUUID();
        var creator=recovery();
        existing("text");
        when(creator.creationMarker(sourceId,"warehouse","public","ods_probe")).thenReturn("dts:ods:"+approval);
        when(registry.createdFor("tenant",modelId,approval)).thenReturn(true);
        when(registry.claim(anyString(),any(),any(),anyString(),anyString(),anyString(),anyString(),nullable(Long.class),anyString(),anyString(),anyString())).thenReturn(true);
        var owned=new OdsPreparationRepository.Target(UUID.randomUUID(),"tenant",modelId,sourceId,"pg-main","warehouse","public","ods_probe",10L,"c".repeat(64),UUID.randomUUID(),"WAITING_INGESTION","ODS_CREATION_RECOVERY");
        when(registry.targets(sourceId,"warehouse","public",List.of("ods_probe"))).thenReturn(List.of(),List.of(owned));
        var preview=service.preview("tenant",List.of(node)).getFirst();
        assertThat(preview.managed()).isTrue();
        assertThat(preview.blockers()).isEmpty();
        assertThat(preview.action()).isEqualTo(OdsSchemaDiff.Action.REUSE);
        assertThat(preview.dataState()).isEqualTo("WAITING_INGESTION");
        verify(registry).claim("tenant",modelId,sourceId,"pg-main","warehouse","public","ods_probe",10L,"c".repeat(64),"ODS_CREATION_RECOVERY","WAITING_INGESTION");
        verify(audit).recordAs(eq("system"),eq("ODS_TARGET_RECOVER"),eq("modeling"),eq("MODEL"),eq(modelId.toString()),eq("SUCCESS"),anyMap(),anyMap());
        verify(schemas,never()).migrate(anyString(),anyList(),anyString());
    }
    @Test void ownershipIsNotRecoveredWithoutThisModelsCreationMarkerOrAnExactStructure() {
        var approval=UUID.randomUUID();
        var creator=recovery();
        existing("text");
        when(creator.creationMarker(sourceId,"warehouse","public","ods_probe")).thenReturn("external table");
        assertThat(service.preview("tenant",List.of(node)).getFirst().blockers()).contains("ODS_TARGET_OWNERSHIP_REQUIRED");
        when(creator.creationMarker(sourceId,"warehouse","public","ods_probe")).thenReturn("dts:ods:"+approval);
        when(registry.createdFor("tenant",modelId,approval)).thenReturn(false);
        assertThat(service.preview("tenant",List.of(node)).getFirst().blockers()).contains("ODS_TARGET_OWNERSHIP_REQUIRED");
        when(registry.createdFor("tenant",modelId,approval)).thenReturn(true);
        existing("varchar(10)");
        assertThat(service.preview("tenant",List.of(node)).getFirst().blockers()).contains("ODS_TARGET_OWNERSHIP_REQUIRED");
        verify(registry,never()).claim(anyString(),any(),any(),anyString(),anyString(),anyString(),anyString(),nullable(Long.class),anyString(),anyString(),anyString());
        verifyNoInteractions(audit);
    }
    @Test void failedRecoveryKeepsTheOwnershipBlocker() {
        var approval=UUID.randomUUID();
        var creator=recovery();
        existing("text");
        when(creator.creationMarker(sourceId,"warehouse","public","ods_probe")).thenReturn("dts:ods:"+approval);
        when(registry.createdFor("tenant",modelId,approval)).thenReturn(true);
        when(registry.claim(anyString(),any(),any(),anyString(),anyString(),anyString(),anyString(),nullable(Long.class),anyString(),anyString(),anyString())).thenThrow(new IllegalStateException("db down"));
        assertThat(service.preview("tenant",List.of(node)).getFirst().blockers()).contains("ODS_TARGET_OWNERSHIP_REQUIRED");
        verifyNoInteractions(audit);
    }
    private OdsNativeStructureCreator recovery() {
        var creator=mock(OdsNativeStructureCreator.class);
        var transactions=mock(org.springframework.transaction.PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(new org.springframework.transaction.support.SimpleTransactionStatus());
        service.useCreationRecovery(creator,transactions);
        return creator;
    }
    @Test void knownTargetUsesItsOwnReadinessAndPhysicalGeneration() {
        var generation=UUID.randomUUID();
        when(registry.targets(any(),anyString(),anyString(),anyList())).thenReturn(List.of(new OdsPreparationRepository.Target(
            UUID.randomUUID(),"tenant",modelId,sourceId,"pg-main","warehouse","public","ods_probe",10L,"c".repeat(64),generation,"READY_EMPTY","actor")));
        observed=new OdsTargetSchemaInspector.Observation("warehouse","public","ods_probe","c".repeat(64),Instant.EPOCH,
            new OdsSchemaDiff.Table(true,"TABLE",10L,List.of(new OdsSchemaDiff.Column("name","text",true,false,"NONE",null)),List.of()));
        var preview=service.preview("tenant",List.of(node)).getFirst();
        assertThat(preview.action()).isEqualTo(OdsSchemaDiff.Action.REUSE);
        assertThat(preview.dataState()).isEqualTo("READY_EMPTY");
        assertThat(preview.physicalVersion()).isEqualTo(generation);
    }
    @Test void registryCannotSilentlyReclaimARecreatedPhysicalObject() {
        when(registry.targets(any(),anyString(),anyString(),anyList())).thenReturn(List.of(new OdsPreparationRepository.Target(
            UUID.randomUUID(),"tenant",modelId,sourceId,"pg-main","warehouse","public","ods_probe",9L,"d".repeat(64),UUID.randomUUID(),"READY_CONFIRMED","actor")));
        observed=new OdsTargetSchemaInspector.Observation("warehouse","public","ods_probe","c".repeat(64),Instant.EPOCH,
            new OdsSchemaDiff.Table(true,"TABLE",10L,List.of(new OdsSchemaDiff.Column("name","text",true,false,"NONE",null)),List.of()));
        assertThat(service.preview("tenant",List.of(node)).getFirst().blockers()).contains("ODS_PHYSICAL_OBJECT_CHANGED");
    }
    @Test void aDeletedModelWhoseTableIsGoneNoLongerHoldsTheName() {
        when(registry.targets(any(),anyString(),anyString(),anyList())).thenReturn(List.of(new OdsPreparationRepository.Target(
            UUID.randomUUID(),"tenant",UUID.randomUUID(),sourceId,"pg-main","warehouse","public","ods_probe",10L,"c".repeat(64),UUID.randomUUID(),"READY_INGESTED","actor",true)));
        var preview=service.preview("tenant",List.of(node)).getFirst();
        assertThat(preview.blockers()).isEmpty();
        assertThat(preview.action()).isEqualTo(OdsSchemaDiff.Action.CREATE);
        assertThat(preview.managed()).isFalse();
    }
    @Test void aDeletedModelsOldReceiptDoesNotConfirmDataForTheSuccessor() {
        var generation=UUID.randomUUID();
        when(registry.targets(any(),anyString(),anyString(),anyList())).thenReturn(List.of(new OdsPreparationRepository.Target(
            UUID.randomUUID(),"tenant",UUID.randomUUID(),sourceId,"pg-main","warehouse","public","ods_probe",10L,"c".repeat(64),generation,"READY_INGESTED","actor",true)));
        observed=new OdsTargetSchemaInspector.Observation("warehouse","public","ods_probe","c".repeat(64),Instant.EPOCH,
            new OdsSchemaDiff.Table(true,"TABLE",10L,List.of(new OdsSchemaDiff.Column("name","text",true,false,"NONE",null)),List.of()));
        var preview=asUser("ROLE_INST_DATA_OWNER",()->service.preview("tenant",List.of(node)).getFirst());
        assertThat(preview.managed()).isFalse();
        assertThat(preview.review().defaultDecision()).isEqualTo(OdsPreparationService.TableDecision.ADOPT);
        assertThat(preview.dataState()).isEqualTo("EXISTING_UNVERIFIED");
        assertThat(preview.physicalVersion()).isNull();
    }
    @Test void aDeletedModelsReplacedTableIsAnOrdinaryExistingTable() {
        when(registry.targets(any(),anyString(),anyString(),anyList())).thenReturn(List.of(new OdsPreparationRepository.Target(
            UUID.randomUUID(),"tenant",UUID.randomUUID(),sourceId,"pg-main","warehouse","public","ods_probe",9L,"c".repeat(64),UUID.randomUUID(),"READY_INGESTED","actor",true)));
        observed=new OdsTargetSchemaInspector.Observation("warehouse","public","ods_probe","c".repeat(64),Instant.EPOCH,
            new OdsSchemaDiff.Table(true,"TABLE",10L,List.of(new OdsSchemaDiff.Column("name","text",true,false,"NONE",null)),List.of()));
        var preview=service.preview("tenant",List.of(node)).getFirst();
        assertThat(preview.managed()).isFalse();
        assertThat(preview.blockers()).containsExactly("ODS_TARGET_OWNERSHIP_REQUIRED");
        assertThat(preview.reasons()).containsExactly("该表已存在但不属于任何模型，请由数仓管理员核对后接管");
    }
    @Test void aDifferentTenantOrModelDoesNotBecomeTheOwner() {
        when(registry.targets(any(),anyString(),anyString(),anyList())).thenReturn(List.of(new OdsPreparationRepository.Target(
            UUID.randomUUID(),"other",UUID.randomUUID(),sourceId,"pg-main","warehouse","public","ods_probe",10L,"c".repeat(64),UUID.randomUUID(),"READY_CONFIRMED","actor")));
        observed=new OdsTargetSchemaInspector.Observation("warehouse","public","ods_probe","c".repeat(64),Instant.EPOCH,
            new OdsSchemaDiff.Table(true,"TABLE",10L,List.of(new OdsSchemaDiff.Column("name","text",true,false,"NONE",null)),List.of()));
        var preview=service.preview("tenant",List.of(node)).getFirst();
        assertThat(preview.managed()).isFalse();
        assertThat(preview.action()).isEqualTo(OdsSchemaDiff.Action.BLOCKED);
    }
    @Test void inspectionTimestampDoesNotMakeAnUnchangedPlanStale() {
        String first=service.preview("tenant",List.of(node)).getFirst().fence();
        observed=new OdsTargetSchemaInspector.Observation("warehouse","public","ods_probe","c".repeat(64),Instant.now(),observed.structure());
        assertThat(service.preview("tenant",List.of(node)).getFirst().fence()).isEqualTo(first);
    }
    @Test void changedRuntimeDatabaseFailsClosed() {
        observed=new OdsTargetSchemaInspector.Observation("another","public","ods_probe","c".repeat(64),Instant.EPOCH,observed.structure());
        assertThatThrownBy(()->service.preview("tenant",List.of(node))).isInstanceOf(ModelReleaseCandidateException.class)
            .hasMessageContaining("数仓目标已变化");
    }
    @Test void deniedOperationCannotInspectAnotherModelsPhysicalColumns() {
        doThrow(new ModelReleaseCandidateException("HIDDEN","不可读取",ModelReleaseCandidateException.Kind.NOT_FOUND))
            .when(access).requireOperation(eq("tenant"),eq(List.of(modelId)),eq("actor"));
        assertThatThrownBy(()->asUser("ROLE_INST_DATA_OWNER",()->service.inspectForUser("tenant",modelId)))
            .isInstanceOf(ModelReleaseCandidateException.class);
        verifyNoInteractions(models,implementations,schemas);
    }
    @Test void releaseOffersDefaultAdoptionOnlyForAnAuthorizedCompatibleOrphan() {
        existing("text");
        var orphan=asUser("ROLE_INST_DATA_OWNER",()->service.preview("tenant",List.of(node)).getFirst());
        assertThat(orphan.review().defaultDecision()).isEqualTo(OdsPreparationService.TableDecision.ADOPT);
        var selected=orphan.select(new OdsPreparationService.Selection(modelId,orphan.review().baseline(),OdsPreparationService.TableDecision.ADOPT));
        assertThat(selected.blockers()).isEmpty();
        assertThat(selected.action()).isEqualTo(OdsSchemaDiff.Action.REUSE);
        when(registry.sourceMaintainers(sourceId,"public",List.of("ods_probe"))).thenReturn(List.of(
                new OdsIngestionEvidenceClient.TargetUsage("ods_probe","dept",1,"task-version",List.of("69"),true,"任务69",List.of("name"))));
        var shared=asUser("ROLE_INST_DATA_OWNER",()->service.preview("tenant",List.of(node)).getFirst());
        assertThat(shared.review().defaultDecision()).isEqualTo(OdsPreparationService.TableDecision.OBSERVE);
        assertThatThrownBy(()->shared.select(new OdsPreparationService.Selection(modelId,orphan.review().baseline(),OdsPreparationService.TableDecision.ADOPT)))
                .hasMessageContaining("维护方已变化");
        var local=asUser("ROLE_DEPT_DATA_OWNER",()->service.preview("tenant",List.of(node)).getFirst());
        assertThat(local.review().options()).containsExactly(OdsPreparationService.TableDecision.OBSERVE);
        when(registry.otherUsers(any(),any(),anyString(),anyString(),anyString())).thenReturn(List.of(
                new OdsPreparationRepository.ModelUse(UUID.randomUUID(),"other-dept","tenant","跨部门模型")));
        var foreign=asUser("ROLE_INST_DATA_OWNER",()->service.preview("tenant",List.of(node)).getFirst());
        assertThat(foreign.review().defaultDecision()).isNull();
        assertThat(foreign.review().departments()).containsEntry("other-dept",1L);
    }
    @Test void executingAnObservationKeepsTheSourceMaintainerAndRequiresTheReviewedTable() throws Exception {
        existing("text");
        when(registry.sourceMaintainers(sourceId,"public",List.of("ods_probe"))).thenReturn(List.of(
                new OdsIngestionEvidenceClient.TargetUsage("ods_probe","dept",1,"v1",List.of("69"),true,"导入任务",List.of("name"))));
        var preview = asUser("ROLE_DEPT_DATA_OWNER", () -> service.preview("tenant",List.of(node)).getFirst());
        var chosen = preview.select(new OdsPreparationService.Selection(modelId,preview.review().baseline(),
                OdsPreparationService.TableDecision.OBSERVE));
        var mapper = new ObjectMapper().findAndRegisterModules();
        var payload = mapper.valueToTree(chosen);
        assertThat(payload.path("review").has("sourceTaskIds")).isFalse();
        var approval = new OdsPreparationRepository.Approval(UUID.randomUUID(),UUID.randomUUID(),modelId,"tenant",
                chosen.fingerprint(),chosen.definitionChecksum(),"REUSE","APPROVED",null,10L,mapper.writeValueAsString(chosen));
        when(registry.begin(approval.id(),approval.fingerprint())).thenReturn(true);
        assertThat(service.executeReviewed("tenant",node,approval)).isTrue();
        verify(registry).complete(approval.id(),chosen.fingerprint());
        verify(registry,never()).claim(anyString(),any(),any(),anyString(),anyString(),anyString(),anyString(),any(),anyString(),anyString(),anyString());
        when(registry.sourceMaintainers(sourceId,"public",List.of("ods_probe"))).thenReturn(List.of());
        assertThatThrownBy(() -> service.executeReviewed("tenant",node,approval)).hasMessageContaining("维护方已变化");
    }

    @Test void departmentModelAuthorCannotClaimAnUnknownExistingTarget() {
        editableFixture();
        existing("text");
        assertThatThrownBy(()->asUser("ROLE_DEPT_DATA_OWNER",()->service.adopt("tenant",modelId,"c".repeat(64),"warehouse.public.ods_probe")))
            .isInstanceOf(ModelReleaseCandidateException.class).hasMessageContaining("数仓管理范围");
        verify(registry,never()).claim(anyString(),any(),any(),anyString(),anyString(),anyString(),anyString(),nullable(Long.class),anyString(),anyString(),anyString());
        verifyNoInteractions(audit);
    }
    @Test void explicitInstituteAdoptionChecksExactTargetAndRecordsCurrentActorWithoutAlteringTheTable() {
        editableFixture();existing("text");
        when(registry.claim(anyString(),any(),any(),anyString(),anyString(),anyString(),anyString(),nullable(Long.class),anyString(),anyString(),anyString())).thenReturn(true);
        assertThatThrownBy(()->asUser("ROLE_INST_DATA_OWNER",()->service.adopt("tenant",modelId,"c".repeat(64),"wrong.public.ods_probe")))
            .isInstanceOf(ModelReleaseCandidateException.class);
        asUser("ROLE_INST_DATA_OWNER",()->service.adopt("tenant",modelId,"c".repeat(64),"warehouse.public.ods_probe"));
        verify(registry).claim("tenant",modelId,sourceId,"pg-main","warehouse","public","ods_probe",10L,"c".repeat(64),"actor","EXISTING_UNVERIFIED");
        verify(audit).recordAs(eq("actor"),eq("ODS_TARGET_ADOPT"),eq("modeling"),eq("MODEL"),eq(modelId.toString()),eq("SUCCESS"),anyMap(),anyMap());
        verify(schemas,never()).migrate(anyString(),anyList(),anyString());
    }
    @Test void confirmationCannotHidePendingMigrationAndCrossDepartmentRightsAreRechecked() {
        editableFixture();existing("varchar(10)");
        when(registry.targets(any(),anyString(),anyString(),anyList())).thenReturn(List.of(new OdsPreparationRepository.Target(
            UUID.randomUUID(),"tenant",modelId,sourceId,"pg-main","warehouse","public","ods_probe",10L,"c".repeat(64),UUID.randomUUID(),"EXISTING_UNVERIFIED","actor")));
        assertThatThrownBy(()->asUser("ROLE_INST_DATA_OWNER",()->service.confirmData("tenant",modelId,"c".repeat(64))))
            .isInstanceOf(ModelReleaseCandidateException.class);
        verify(registry,never()).confirmData(any(),anyString(),anyString());
        when(access.canMaintain("tenant",planId,"actor")).thenReturn(false);
        assertThatThrownBy(()->asUser("ROLE_INST_DATA_OWNER",()->service.inspectForUser("tenant",modelId)))
            .isInstanceOf(ModelReleaseCandidateException.class).hasMessageContaining("无权维护");
    }
    @Test void anImportedStructureWithoutTheCopiedDeclarationUsesTheModelSqlDbtBuildsFrom() {
        importedWithoutCopiedColumns();
        when(implementations.compiledModelSql(node.implementation())).thenReturn(java.util.Optional.of(
            "{{ config(materialized='dts_schema_only', dts_columns=[{'name': 'id', 'data_type': 'bigint', 'nullable': False, 'identity': True},"
                + " {'name': 'name', 'data_type': 'varchar(500)', 'nullable': True},"
                + " {'name': '_dts_import_time', 'data_type': 'timestamp', 'nullable': True, 'default': 'CURRENT_TIMESTAMP'}],"
                + " dts_primary_keys=['id']) }}\nselect 1 where false"));

        var preview=service.preview("tenant",List.of(node)).getFirst();

        assertThat(preview.declaredColumns()).containsExactly(
            new OdsSchemaDiff.Column("id","bigint",false,true,"GENERATED",null),
            new OdsSchemaDiff.Column("name","varchar(500)",true,false,"NONE",null),
            new OdsSchemaDiff.Column("_dts_import_time","timestamp",true,false,"NONE","CURRENT_TIMESTAMP"));
    }
    @Test void anImportedStructureWhoseSqlCannotBeReadFailsInsteadOfGuessingFromLogicalTypes() {
        importedWithoutCopiedColumns();
        when(implementations.compiledModelSql(node.implementation())).thenReturn(java.util.Optional.empty());

        assertThatThrownBy(()->service.preview("tenant",List.of(node))).hasMessage("ODS_DECLARED_COLUMNS_INVALID");
    }
    private void importedWithoutCopiedColumns() {
        when(node.model().fields()).thenReturn(List.of(
            new ModelSpecContract.ModelField("id","BIGINT",false,null,ModelSpecContract.FieldRole.KEY,"INTERNAL"),
            new ModelSpecContract.ModelField("name","STRING",true,null,ModelSpecContract.FieldRole.ATTRIBUTE,"INTERNAL"),
            new ModelSpecContract.ModelField("_dts_import_time","TIMESTAMP",true,null,ModelSpecContract.FieldRole.ATTRIBUTE,"INTERNAL")));
        when(node.implementation().ownership()).thenReturn(ModelSpecContract.ImplementationMode.DBT_MANAGED);
        when(node.implementation().inputs()).thenReturn(List.of(
            new ModelLifecycleContract.GeneratedInput("DBT",Map.of("buildMode","SCHEMA_ONLY"))));
    }
    private void editableFixture() {
        when(models.get("tenant",modelId)).thenReturn(node.model());
        when(implementations.findImplementation("tenant",modelId)).thenReturn(java.util.Optional.of(node.implementation()));
        when(access.canEdit("tenant",modelId,"actor")).thenReturn(true);
        when(access.canMaintain("tenant",planId,"actor")).thenReturn(true);
    }
    private void existing(String type) {
        observed=new OdsTargetSchemaInspector.Observation("warehouse","public","ods_probe","c".repeat(64),Instant.EPOCH,
            new OdsSchemaDiff.Table(true,"TABLE",10L,List.of(new OdsSchemaDiff.Column("name",type,true,false,"NONE",null)),List.of()));
    }
    private <T> T asUser(String role,java.util.function.Supplier<T> task) {
        var identities=new com.yuzhi.dts.platform.security.modeling.ModelingIdentityService(
            mock(com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.class));
        return identities.withIdentity(new com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser(
            "actor","actor","Actor","dept","Dept",List.of(role),true,"GENERAL"),task);
    }

    @Test void anUnfinishedCreationClaimCannotAdoptAnExternalTable() {
        var creator = recovery();
        existing("text");
        var reservation = new OdsPreparationRepository.Target(
            UUID.randomUUID(), "tenant", modelId, sourceId, "pg-main", "warehouse", "public", "ods_probe",
            null, "c".repeat(64), UUID.randomUUID(), "WAITING_INGESTION", "actor");
        when(registry.targets(sourceId, "warehouse", "public", List.of("ods_probe"))).thenReturn(List.of(reservation));
        when(creator.creationMarker(sourceId, "warehouse", "public", "ods_probe")).thenReturn("external table");

        var preview = service.preview("tenant", List.of(node)).getFirst();

        assertThat(preview.managed()).isFalse();
        assertThat(preview.action()).isEqualTo(OdsSchemaDiff.Action.BLOCKED);
        assertThat(preview.blockers()).contains("ODS_TARGET_OWNERSHIP_REQUIRED");
        verify(registry, never()).claim(anyString(), any(), any(), anyString(), anyString(), anyString(),
            anyString(), nullable(Long.class), anyString(), anyString(), anyString());
    }

    @Test void anUnfinishedClaimRecoversOnlyItsVerifiedPlatformCreation() {
        var approval = UUID.randomUUID();
        var creator = recovery();
        existing("text");
        var reservation = new OdsPreparationRepository.Target(
            UUID.randomUUID(), "tenant", modelId, sourceId, "pg-main", "warehouse", "public", "ods_probe",
            null, "c".repeat(64), UUID.randomUUID(), "WAITING_INGESTION", "actor");
        var owned = new OdsPreparationRepository.Target(
            reservation.id(), "tenant", modelId, sourceId, "pg-main", "warehouse", "public", "ods_probe",
            10L, "c".repeat(64), UUID.randomUUID(), "WAITING_INGESTION", "ODS_CREATION_RECOVERY");
        when(registry.targets(sourceId, "warehouse", "public", List.of("ods_probe")))
            .thenReturn(List.of(reservation), List.of(owned));
        when(creator.creationMarker(sourceId, "warehouse", "public", "ods_probe")).thenReturn("dts:ods:" + approval);
        when(registry.createdFor("tenant", modelId, approval)).thenReturn(true);
        when(registry.claim(anyString(), any(), any(), anyString(), anyString(), anyString(),
            anyString(), nullable(Long.class), anyString(), anyString(), anyString())).thenReturn(true);

        var preview = service.preview("tenant", List.of(node)).getFirst();

        assertThat(preview.managed()).isTrue();
        assertThat(preview.action()).isEqualTo(OdsSchemaDiff.Action.REUSE);
        assertThat(preview.physicalVersion()).isEqualTo(owned.physicalVersion());
        verify(registry).claim("tenant", modelId, sourceId, "pg-main", "warehouse", "public", "ods_probe",
            10L, "c".repeat(64), "ODS_CREATION_RECOVERY", "WAITING_INGESTION");
    }

}
