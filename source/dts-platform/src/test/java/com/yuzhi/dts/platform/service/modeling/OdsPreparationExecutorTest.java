package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationBuildRepository.CandidateBuildScope;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationBuildRepository.CandidateBuildEntry;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.repository.modeling.OdsPreparationRepository;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OdsPreparationExecutorTest {
    private final UUID model=UUID.randomUUID(),candidateId=UUID.randomUUID(),planId=UUID.randomUUID(),source=UUID.randomUUID(),approvalId=UUID.randomUUID();
    private final ModelReleaseCandidateRepository candidates=mock(ModelReleaseCandidateRepository.class);
    private final ModelImplementationDependencyService dependencies=mock(ModelImplementationDependencyService.class);
    private final OdsPreparationService preparation=mock(OdsPreparationService.class);
    private final OdsPreparationRepository registry=mock(OdsPreparationRepository.class);
    private final OdsTargetSchemaInspector schemas=mock(OdsTargetSchemaInspector.class);
    private final OdsNativeStructureCreator creator=mock(OdsNativeStructureCreator.class);
    private final Runnable heartbeat=mock(Runnable.class);
    private final CandidateBuildScope scope=mock(CandidateBuildScope.class);
    private final ModelImplementationDependencyService.PlanResolution resolution=mock(ModelImplementationDependencyService.PlanResolution.class);
    private final ModelImplementationDependencyService.ResolvedModel node=mock(ModelImplementationDependencyService.ResolvedModel.class);
    private OdsPreparationExecutor executor;
    private OdsPreparationService.Preparation current;
    private final List<OdsSchemaDiff.Column> columns=List.of(new OdsSchemaDiff.Column("name","text",true,false,"NONE",null));
    @BeforeEach void setup() {
        executor=new OdsPreparationExecutor(candidates,dependencies,preparation,registry,schemas,creator);
        var candidate=mock(ModelReleaseCandidateContract.CandidateView.class);
        when(candidate.planId()).thenReturn(planId);when(candidates.find("tenant",candidateId)).thenReturn(Optional.of(candidate));
        when(scope.tenantId()).thenReturn("tenant");when(scope.candidateId()).thenReturn(candidateId);
        var entry=mock(CandidateBuildEntry.class);when(entry.modelSpecId()).thenReturn(model);
        when(entry.modelRevision()).thenReturn(1);when(entry.modelChecksum()).thenReturn("model-v1");
        when(entry.implementationRevision()).thenReturn(1);when(entry.implementationChecksum()).thenReturn("impl-v1");
        when(scope.entries()).thenReturn(List.of(entry));
        when(dependencies.resolvePlan("tenant",planId,List.of(model))).thenReturn(resolution);
        when(resolution.models()).thenReturn(Map.of(model,node));
        var head=mock(ModelSpecContract.ModelSpecView.class);when(node.model()).thenReturn(head);
        when(head.id()).thenReturn(model);when(head.revision()).thenReturn(1);when(head.checksum()).thenReturn("model-v1");
        var implementation=mock(ModelLifecycleContract.ImplementationView.class);when(node.implementation()).thenReturn(implementation);
        when(implementation.implementationRevision()).thenReturn(1);when(implementation.implementationChecksum()).thenReturn("impl-v1");
        var snapshot=mock(ModelImplementationDependencySnapshotResolver.Snapshot.class);
        when(node.dependencySnapshot()).thenReturn(snapshot);when(snapshot.modelInputs()).thenReturn(List.of());
        current=plan(OdsSchemaDiff.Action.CREATE,"f1","WAITING_INGESTION",false,null);
        when(preparation.preview(eq("tenant"),anyList())).thenAnswer(ignored->List.of(current));
        when(registry.approvals("tenant",candidateId)).thenReturn(List.of(approval("CREATE","APPROVED","f1",null,null)));
        when(registry.begin(approvalId,"f1")).thenReturn(true);
        when(registry.claim(anyString(),any(),any(),anyString(),anyString(),anyString(),anyString(),nullable(Long.class),anyString(),anyString(),anyString())).thenReturn(true);
    }
    @Test void sourceFreeScopeHasNoPreparationWrites() {
        when(preparation.preview(eq("tenant"),anyList())).thenReturn(List.of());
        executor.prepare(scope,heartbeat);
        verifyNoInteractions(registry,creator,schemas);
    }
    @Test void migrationRequiresExplicitApprovalEvenForLegacyCandidate() {
        current=plan(OdsSchemaDiff.Action.MIGRATE,"f1","READY_CONFIRMED",true,10L);
        when(registry.approvals("tenant",candidateId)).thenReturn(List.of());
        assertThatThrownBy(()->executor.prepare(scope,heartbeat)).isInstanceOf(ModelReleaseCandidateException.class)
            .extracting(e->((ModelReleaseCandidateException)e).code()).isEqualTo("ODS_MIGRATION_PREVIEW_REQUIRED");
        verifyNoInteractions(creator,schemas);verify(registry,never()).begin(any(),anyString());
    }
    @Test void approvedCreateRecordsOwnershipBeforeDdlAndCheckpointsTheActualPhysicalObject() {
        var result=observed("f2",11L);when(creator.create(current,approvalId)).thenReturn(result);
        withIdentity(()->executor.prepare(scope,heartbeat));
        var order=inOrder(registry,creator);
        order.verify(registry).begin(approvalId,"f1");
        order.verify(registry).claim("tenant",model,source,"pg","db","public","ods_probe",null,"f1","owner","WAITING_INGESTION");
        order.verify(creator).create(current,approvalId);
        order.verify(registry).claim("tenant",model,source,"pg","db","public","ods_probe",11L,"f2","CANDIDATE_PREPARATION","WAITING_INGESTION");
        order.verify(registry).complete(approvalId,"f2");
        verify(heartbeat,times(4)).run();
    }
    @Test void reuseRegistersTheWriteFingerprintAndCompletesTheFullApproval() {
        current = plan(OdsSchemaDiff.Action.REUSE, "with-view", "READY_INGESTED", true, 11L);
        when(registry.approvals("tenant", candidateId)).thenReturn(List.of(
            approval("REUSE", "APPROVED", "with-view", null, 11L)));
        when(registry.begin(approvalId, "with-view")).thenReturn(true);
        var table = new OdsSchemaDiff.Table(true, "TABLE", 11L, columns, List.of("VIEW:public.stg_probe"));
        var actual = new OdsTargetSchemaInspector.Observation("db", "public", "ods_probe", "with-view",
            Instant.EPOCH, table, source, "write-schema");
        when(schemas.inspect(List.of("ods_probe"))).thenReturn(Map.of("ods_probe", actual));

        executor.prepare(scope, heartbeat);

        verify(registry).claim("tenant", model, source, "pg", "db", "public", "ods_probe", 11L,
            "write-schema", "CANDIDATE_PREPARATION", "READY_INGESTED");
        verify(registry).complete(approvalId, "with-view");
    }

    @Test void completedApprovalWithSameResultDoesNotRepeatDdl() {
        current=plan(OdsSchemaDiff.Action.REUSE,"f2","WAITING_INGESTION",true,11L);
        when(registry.approvals("tenant",candidateId)).thenReturn(List.of(approval("CREATE","SUCCEEDED","f1","f2",null)));
        executor.prepare(scope,heartbeat);
        verify(registry,never()).begin(any(),anyString());verifyNoInteractions(creator,schemas);
    }
    @Test void crashRecoveryRequiresAtomicCreationProvenanceAndMatchingDefinition() {
        current=plan(OdsSchemaDiff.Action.REUSE,"f2","WAITING_INGESTION",true,11L);
        when(registry.approvals("tenant",candidateId)).thenReturn(List.of(approval("CREATE","FAILED","f1",null,null)));
        when(creator.createdBy(current,approvalId)).thenReturn(true);
        when(schemas.inspect(List.of("ods_probe"))).thenReturn(Map.of("ods_probe",observed("f2",11L)));
        executor.prepare(scope,heartbeat);
        verify(creator,never()).create(any(),any());verify(registry).complete(approvalId,"f2");
    }
    @Test void recoveryRechecksTheFinalObservationBeforeRecordingSuccess() {
        current=plan(OdsSchemaDiff.Action.REUSE,"f2","WAITING_INGESTION",true,11L);
        when(registry.approvals("tenant",candidateId)).thenReturn(List.of(approval("CREATE","FAILED","f1",null,null)));
        when(creator.createdBy(current,approvalId)).thenReturn(true);
        var changed=new OdsTargetSchemaInspector.Observation("db","public","ods_probe","f3",Instant.EPOCH,
            new OdsSchemaDiff.Table(true,"TABLE",11L,List.of(new OdsSchemaDiff.Column("name","jsonb",true,false,"NONE",null)),List.of()));
        when(schemas.inspect(List.of("ods_probe"))).thenReturn(Map.of("ods_probe",changed));
        assertThatThrownBy(()->executor.prepare(scope,heartbeat)).isInstanceOf(ModelReleaseCandidateException.class)
            .extracting(e->((ModelReleaseCandidateException)e).code()).isEqualTo("ODS_PREPARATION_RESULT_STALE");
        verify(registry,never()).complete(any(),anyString());
    }
    @Test void sameNameExternalCreationCannotBeAcceptedAsCrashRecovery() {
        current=plan(OdsSchemaDiff.Action.REUSE,"f2","WAITING_INGESTION",true,11L);
        when(registry.approvals("tenant",candidateId)).thenReturn(List.of(approval("CREATE","FAILED","f1",null,null)));
        assertThatThrownBy(()->executor.prepare(scope,heartbeat)).isInstanceOf(ModelReleaseCandidateException.class)
            .extracting(e->((ModelReleaseCandidateException)e).code()).isEqualTo("ODS_SCHEMA_PREVIEW_STALE");
        verify(registry,never()).complete(any(),anyString());verifyNoInteractions(schemas);
    }
    @Test void creationFailureIsDurableAndCannotBeReportedAsSucceeded() {
        when(creator.create(current,approvalId)).thenThrow(new IllegalStateException("TEST_CREATION_FAILED"));
        assertThatThrownBy(()->withIdentity(()->executor.prepare(scope,heartbeat))).hasMessageContaining("ODS_PREPARATION_FAILED").hasRootCauseMessage("TEST_CREATION_FAILED");
        verify(registry).fail(approvalId,"ODS_PREPARATION_FAILED");verify(registry,never()).complete(any(),anyString());
    }
    @Test void changedModelPinsAndLostDispatchClaimStopBeforeAnyTargetSideEffect() {
        when(node.model().checksum()).thenReturn("changed");
        assertThatThrownBy(()->executor.prepare(scope,heartbeat)).isInstanceOf(ModelReleaseCandidateException.class);
        verifyNoInteractions(preparation,registry,creator,schemas);
        when(node.model().checksum()).thenReturn("model-v1");
        doThrow(new IllegalStateException("CLAIM_LOST")).when(heartbeat).run();
        assertThatThrownBy(()->executor.prepare(scope,heartbeat)).hasMessageContaining("CLAIM_LOST");
        verify(registry,never()).begin(any(),anyString());verify(registry,never()).complete(any(),anyString());
        verifyNoInteractions(creator,schemas);
    }
    private void withIdentity(Runnable task) {
        var identity=new ModelingIdentityService(mock(AdminDirectoryGateway.class));
        identity.withIdentity(new ModelingUser("owner","owner","Owner","dept","Dept",List.of("ROLE_DEPT_DATA_OWNER"),true,"GENERAL"),()->{task.run();return null;});
    }
    private OdsPreparationService.Preparation plan(OdsSchemaDiff.Action action,String fingerprint,String data,boolean managed,Long oid) {
        return new OdsPreparationService.Preparation(model,"贴源表",source,"pg","db","public","ods_probe",oid,fingerprint,fingerprint,"definition",managed,
            UUID.randomUUID(),data,action,columns,List.of(),List.of(),List.of(),Instant.EPOCH);
    }
    private OdsPreparationRepository.Approval approval(String action,String state,String fingerprint,String result,Long oid) {
        return new OdsPreparationRepository.Approval(approvalId,candidateId,model,"tenant",fingerprint,"definition",action,state,result,oid,"{}");
    }
    private OdsTargetSchemaInspector.Observation observed(String fingerprint,Long oid) {
        return new OdsTargetSchemaInspector.Observation("db","public","ods_probe",fingerprint,Instant.EPOCH,
            new OdsSchemaDiff.Table(true,"TABLE",oid,columns,List.of()));
    }
}
