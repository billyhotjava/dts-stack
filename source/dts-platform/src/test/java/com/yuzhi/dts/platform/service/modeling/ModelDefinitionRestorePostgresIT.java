package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelDefinitionRestoreRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionRestoreService.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import com.yuzhi.dts.platform.service.modeling.warehouse.CatalogDomainResolutionPort;
import com.yuzhi.dts.platform.service.modeling.warehouse.CatalogDomainResolutionPort.*;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehouseLayerApplicationService;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehouseLayerContract.ResolvedWarehouseLayer;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/** Canonical CAS/snapshot SQL and the checked-in provenance migration in an explicit disposable f3_ database. */
@EnabledIfEnvironmentVariable(named="DTS_F3_PG_URL",matches=".+")
class ModelDefinitionRestorePostgresIT {
    private static final String TENANT="restore",ACTOR="designer";
    private static final Instant NOW=Instant.parse("2026-11-16T00:00:00Z");
    private final UUID id=UUID.randomUUID(),plan=UUID.randomUUID(),domain=UUID.randomUUID(),binding=UUID.randomUUID();
    private final ModelSpecPlanWriteAccessPort access=mock(ModelSpecPlanWriteAccessPort.class);
    private final ModelSpecDomainWriteAccessPort domainWrites=mock(ModelSpecDomainWriteAccessPort.class);
    private final ModelSpecDomainReadAccessPort domainReads=mock(ModelSpecDomainReadAccessPort.class);
    private final ModelSpecSourceValidationPort sources=mock(ModelSpecSourceValidationPort.class);
    private final AuditService audit=mock(AuditService.class);
    private final ModelImplementationMaintenanceService maintenance=mock(ModelImplementationMaintenanceService.class);
    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private ModelSpecRepository models;
    private ModelSpecSnapshotCodec codec;
    private ModelSpecApplicationService app;
    private ModelDefinitionRestoreRepository history;
    private ModelDefinitionRestoreService service;
    private ModelSpecView original,current;
    private String url,user,password,schema;

    @BeforeEach
    void setup() throws Exception {
        url=System.getenv("DTS_F3_PG_URL");user=System.getenv("DTS_F3_PG_USER");password=System.getenv("DTS_F3_PG_PASSWORD");
        schema="qa_restore_"+UUID.randomUUID().toString().replace("-","");
        try(var c=DriverManager.getConnection(url,user,password);var s=c.createStatement()) {
            try(var result=s.executeQuery("select current_database()")) {result.next();assertThat(result.getString(1)).startsWith("f3_");}
            s.execute("create schema "+schema);
        }
        dataSource=new DriverManagerDataSource(url+(url.contains("?")?"&":"?")+"currentSchema="+schema,user,password);
        jdbc=new JdbcTemplate(dataSource);tx=new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        jdbc.execute("""
            create table modeling_warehouse_plan(id uuid primary key,tenant_id text,lifecycle_status text);
            create table modeling_model_spec (
                id uuid primary key,tenant_id text,plan_id uuid,domain_id uuid,status text,contract_version int,
                layer text,warehouse_layer_code text,model_type text,implementation_mode text,name text,
                grain_statement text,materialization text,business_activity_ref text,description text,
                consumption_scenario text,fact_shape text,grain_json jsonb,time_semantics jsonb,
                fields jsonb,source_refs jsonb,depends_on jsonb,dimension_refs jsonb,metric_refs jsonb,
                standard_bindings jsonb,generation_strategy jsonb,dimension_profile jsonb,
                data_mart_id uuid,variant_code text,business_process_id uuid,subject_domain_id uuid,
                dimension_definition_id uuid,dimension_definition_revision int,
                current_checksum text,revision int,version bigint,last_modified_date timestamptz,created_date timestamptz,
                idempotency_key text,idempotency_request_hash text,idempotency_response_snapshot jsonb
            );
            create table modeling_model_spec_revision (
                id uuid primary key,model_spec_id uuid not null references modeling_model_spec(id),
                tenant_id varchar(128) not null,contract_version int,revision int,status text,
                content_checksum varchar(64),snapshot_json jsonb,created_date timestamptz,last_modified_date timestamptz,created_by text,
                dimension_definition_id uuid,dimension_definition_revision int,data_mart_id uuid,variant_code text,
                business_process_id uuid,subject_domain_id uuid,
                unique(model_spec_id,revision),unique(tenant_id,model_spec_id,revision,content_checksum)
            )
            """);
        migrate(false);
        var mapper=new ObjectMapper().findAndRegisterModules();
        models=new ModelSpecRepository(jdbc,mapper);codec=new ModelSpecSnapshotCodec(mapper);
        original=view("old definition",1,ModelStatus.DRAFT);
        current=view("new definition",3,ModelStatus.DRAFT);
        jdbc.update("insert into modeling_warehouse_plan values (?,?,'DRAFT')",plan,TENANT);
        jdbc.update("""
            insert into modeling_model_spec
                (id,tenant_id,plan_id,domain_id,status,contract_version,current_checksum,revision,version,created_date,last_modified_date)
            values (?,?,?,?,'DRAFT',2,?,3,1,?,?)
            """,id,TENANT,plan,domain,current.checksum(),java.sql.Timestamp.from(NOW),java.sql.Timestamp.from(NOW));
        models.insertV2Revision(TENANT,ACTOR,original,codec.write(original));
        models.insertV2Revision(TENANT,ACTOR,current,codec.write(current));
        var domains=mock(CatalogDomainResolutionPort.class);
        when(domains.resolve(domain)).thenReturn(new DomainResolution(domain,ResolutionStatus.AVAILABLE,"业务域","BUSINESS","owner",null));
        when(domainWrites.canMaintain(domain)).thenReturn(true);when(domainReads.canRead(domain)).thenReturn(true);
        when(access.canReadPlan(TENANT,plan)).thenReturn(true);when(access.canReadPlan(plan)).thenReturn(true);
        when(access.canMaintain(TENANT,plan,ACTOR)).thenReturn(true);
        when(sources.isDefinitionBinding(eq(TENANT),eq(plan),eq(ACTOR),any())).thenReturn(true);
        var layers=mock(WarehouseLayerApplicationService.class);
        when(layers.resolveSelection(any(),any())).thenAnswer(call->{
            Layer layer=call.getArgument(1);return new ResolvedWarehouseLayer(layer.name(),layer,true);
        });
        app=new ModelSpecApplicationService(models,codec,domains,domainWrites,domainReads,access,sources,
            new ModelSpecReader(models,codec),audit,layers,Clock.fixed(NOW,ZoneOffset.UTC),UUID::randomUUID);
        when(maintenance.maintainedBy(TENANT,id)).thenReturn(ModelImplementationMaintenanceService.PLATFORM);
        history=new ModelDefinitionRestoreRepository(jdbc);
        service=new ModelDefinitionRestoreService(app,history,audit,maintenance);
    }

    @AfterEach
    void cleanup() throws Exception {
        if(schema!=null)try(var c=DriverManager.getConnection(url,user,password);var s=c.createStatement()) {s.execute("drop schema "+schema+" cascade");}
    }

    @Test
    void restoresHistoryIntoTheNextDraftAndKeepsBothOldSnapshots() {
        var before=jdbc.queryForList("select revision,status,snapshot_json::text from modeling_model_spec_revision order by revision");
        Result result=restore(command());
        assertThat(result.modelSpec().revision()).isEqualTo(4);
        assertThat(result.modelSpec().status()).isEqualTo(ModelStatus.DRAFT);
        assertThat(result.modelSpec().description()).isEqualTo("old definition");
        assertThat(result.modelSpec().checksum()).isEqualTo(original.checksum());
        assertThat(app.get(TENANT,id)).isEqualTo(result.modelSpec());
        assertThat(jdbc.queryForList("select revision,status,snapshot_json::text from modeling_model_spec_revision where revision<4 order by revision")).isEqualTo(before);
        assertThat(history.find(TENANT,id,4)).contains(result.restoredFrom());
        assertThat(result.restoredFrom().sourceRevision()).isEqualTo(1);
        assertThat(result.restoredFrom().sourceChecksum()).isEqualTo(original.checksum());
        assertThat(result.restoredFrom().actorId()).isEqualTo(ACTOR);
        assertThat(result.restoredFrom().comment()).isEqualTo("核对后恢复设计");
        verify(sources,never()).isCurrentBinding(any(),any(),any(),any());
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema=? and (table_name like '%lifecycle%' or table_name like '%quality%' or table_name like '%implementation%')",Integer.class,schema)).isZero();
    }

    @Test
    void sameDefinitionStillCreatesAnExplicitNewRevision() {
        replaceHead(view("old definition",3,ModelStatus.DRAFT));
        var result=restore(command());
        assertThat(result.modelSpec().revision()).isEqualTo(4);
        assertThat(result.modelSpec().checksum()).isEqualTo(original.checksum());
        assertThat(countRevisions()).isEqualTo(3);
    }

    @Test
    void staleCurrentPinsCannotAppendAnotherDraft() {
        expectCode(()->restore(new Command(1,original.checksum(),2,current.checksum(),"stale")),"MODEL_SPEC_REVISION_CONFLICT");
        assertUnchanged();
    }

    @Test
    void wrongHistoricalChecksumCannotRestoreAnotherSnapshot() {
        expectCode(()->restore(new Command(1,"a".repeat(64),3,current.checksum(),"wrong snapshot")),"MODEL_DEFINITION_RESTORE_SOURCE_CONFLICT");
        assertUnchanged();
    }

    @Test
    void strictAuditFailureRollsBackTheHeadSnapshotAndRestoreLink() {
        doThrow(new IllegalStateException("audit unavailable")).when(audit).auditActionStrict(anyString(),any(),anyString(),any());
        assertThatThrownBy(()->restore(command())).isInstanceOf(IllegalStateException.class).hasMessage("audit unavailable");
        assertUnchanged();
    }

    @Test
    void provenanceForeignKeysRejectWrongChecksumsAndTenant() {
        var invalid=new Provenance(id,3,current.checksum(),1,"a".repeat(64),ACTOR,"",NOW);
        assertThatThrownBy(()->tx.executeWithoutResult(status->history.append(TENANT,invalid)))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(()->tx.executeWithoutResult(status->history.append("foreign",new Provenance(id,3,current.checksum(),1,original.checksum(),ACTOR,"",NOW))))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertUnchanged();
    }

    @Test
    void publishedHeadBecomesADraftWithoutChangingItsPublishedRevisionOrDefinitionSelection() throws Exception {
        replaceHead(view("new definition",3,ModelStatus.PUBLISHED));
        try(var connection=dataSource.getConnection();var l=new Liquibase("config/liquibase/changelog/20261116_01_model_definition_publication.xml",
            new ClassLoaderResourceAccessor(),new JdbcConnection(connection))) {l.update(new Contexts(),new LabelExpression());}
        UUID publication=UUID.randomUUID();
        jdbc.update("""
            insert into modeling_model_definition_event
                (id,tenant_id,model_spec_id,model_revision,model_checksum,action,publication_id,head_after_id,idempotency_key,request_hash,actor_id,comment_text,created_at)
            values (?,?,?,?,?,'PUBLISH',?,?,'published-3',?,?,'',?)
            """,publication,TENANT,id,3,current.checksum(),publication,publication,"a".repeat(64),ACTOR,java.sql.Timestamp.from(NOW));
        var before=jdbc.queryForList("select * from modeling_model_definition_event");
        var result=restore(command());
        assertThat(result.modelSpec().status()).isEqualTo(ModelStatus.DRAFT);
        assertThat(result.modelSpec().revision()).isEqualTo(4);
        assertThat(app.revision(TENANT,new ModelRevisionRef(id,3)).status()).isEqualTo(ModelStatus.PUBLISHED);
        assertThat(jdbc.queryForList("select * from modeling_model_definition_event")).isEqualTo(before);
    }

    @Test
    void missingHistoricalRevisionIsNotReplacedWithTheNearestSnapshot() {
        expectCode(()->restore(new Command(2,original.checksum(),3,current.checksum(),"missing")),"MODEL_SPEC_NOT_FOUND");
        assertUnchanged();
    }

    @Test
    void invalidSourceMetadataCannotProduceAPartialDraft() {
        when(sources.isDefinitionBinding(eq(TENANT),eq(plan),eq(ACTOR),any())).thenReturn(false);
        expectCode(()->restore(command()),"MODEL_SPEC_SOURCE_BINDING_INVALID");
        assertUnchanged();
        verify(sources,never()).isCurrentBinding(any(),any(),any(),any());
    }

    @Test
    void deniedObjectMaintenanceCannotAppendHistory() {
        var denied=new ModelSpecException("MODEL_SPEC_PLAN_FORBIDDEN","无维护范围",ModelSpecException.Kind.FORBIDDEN);
        doThrow(denied).when(access).requireEdit(TENANT,id,ACTOR);
        assertThatThrownBy(()->restore(command())).isSameAs(denied);
        assertUnchanged();
    }

    @Test
    void restoringHistoryNeverTransfersImplementationOwnership() throws Exception {
        var mapper=new ObjectMapper().findAndRegisterModules();
        var tree=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.valueToTree(original);
        tree.put("implementationMode","DBT_MANAGED");
        original=codec.toLifecycleView(mapper.treeToValue(tree,ModelSpecView.class),ModelStatus.DRAFT,1,NOW);
        jdbc.update("update modeling_model_spec_revision set content_checksum=?,snapshot_json=?::jsonb where model_spec_id=? and revision=1",
            original.checksum(),codec.write(original),id);
        expectCode(()->restore(command()),"MODEL_DEFINITION_RESTORE_BOUNDARY_CHANGED");
        assertUnchanged();
    }

    @Test
    void restorationProvenanceRequiresAnAuthorizedExactTargetRevision() {
        assertThat(service.provenance(TENANT,id,3)).isNull();
        var restored=restore(command());
        assertThat(service.provenance(TENANT,id,4)).isEqualTo(restored.restoredFrom());
        assertThat(models.hasDefinitionRestoreHistory(TENANT,id)).isTrue();
        assertThat(models.hasDefinitionRestoreHistory("foreign",id)).isFalse();
        expectCode(()->service.provenance(TENANT,id,2),"MODEL_SPEC_NOT_FOUND");
        expectCode(()->service.provenance("foreign",id,4),"MODEL_SPEC_NOT_FOUND");
        when(domainReads.canRead(domain)).thenReturn(false);
        expectCode(()->service.provenance(TENANT,id,4),"MODEL_SPEC_NOT_FOUND");
    }

    @Test
    void restoreLinksKeepTheOriginalSnapshotFromBeingDeleted() {
        restore(command());
        assertThatThrownBy(()->tx.executeWithoutResult(status->jdbc.update(
            "delete from modeling_model_spec_revision where model_spec_id=? and revision=1",id)))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(app.revision(TENANT,new ModelRevisionRef(id,1)).checksum()).isEqualTo(original.checksum());
        assertThat(countRevisions()).isEqualTo(3);
    }

    @Test
    void concurrentRestoresCannotBothAdvanceTheSameExpectedHead() throws Exception {
        var barrier=new java.util.concurrent.CyclicBarrier(2);
        doAnswer(call->{barrier.await(10,java.util.concurrent.TimeUnit.SECONDS);return null;}).when(access).requireEdit(TENANT,id,ACTOR);
        var executor=java.util.concurrent.Executors.newFixedThreadPool(2);
        java.util.concurrent.Callable<String> operation=()->{
            try {restore(command());return "RESTORED";}
            catch(ModelSpecException conflict) {
                assertThat(conflict.code()).isEqualTo("MODEL_SPEC_REVISION_CONFLICT");
                return "CONFLICT";
            }
        };
        try {
            var first=executor.submit(operation);var second=executor.submit(operation);
            assertThat(List.of(first.get(20,java.util.concurrent.TimeUnit.SECONDS),second.get(20,java.util.concurrent.TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder("RESTORED","CONFLICT");
        } finally {executor.shutdownNow();}
        assertThat(countRevisions()).isEqualTo(3);
        assertThat(app.get(TENANT,id).revision()).isEqualTo(4);
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_definition_restore",Integer.class)).isEqualTo(1);
        verify(audit,times(1)).auditActionStrict(anyString(),any(),anyString(),any());
    }

    @Test
    void unusedRestoreSchemaCanBeRolledBackAndAppliedWithoutRemovingDesigns() throws Exception {
        migrate(true);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema=? and table_name='modeling_model_definition_restore'",Integer.class,schema)).isZero();
        assertThat(countRevisions()).isEqualTo(2);
        migrate(false);
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_definition_restore",Integer.class)).isZero();
    }

    @Test
    void usedRestoreSchemaRefusesARollbackThatWouldDiscardProvenance() {
        restore(command());
        assertThatThrownBy(()->migrate(true)).hasStackTraceContaining("Design restore history exists");
        assertThat(countRevisions()).isEqualTo(3);
        assertThat(service.provenance(TENANT,id,4).sourceRevision()).isEqualTo(1);
    }

    @Test
    void malformedRestoreCommandsAreRejectedBeforeWritingAnyRevision() {
        for(Command value:List.of(new Command(0,original.checksum(),3,current.checksum(),""),
            new Command(4,original.checksum(),3,current.checksum(),""),
            new Command(1,"invalid",3,current.checksum(),""),
            new Command(1,original.checksum(),Integer.MAX_VALUE,current.checksum(),""),
            new Command(1,original.checksum(),3,current.checksum(),"a".repeat(2001)))) {
            expectCode(()->restore(value),"MODEL_DEFINITION_RESTORE_REQUEST_INVALID");
        }
        assertUnchanged();
    }

    @Test
    void concurrentNameConflictsRemainBusinessErrorsAndRetainTheirDatabaseCause() {
        jdbc.execute("create unique index uk_model_spec_v2_plan_name on modeling_model_spec(tenant_id,plan_id,name) where contract_version=2");
        jdbc.update("""
            insert into modeling_model_spec (id,tenant_id,plan_id,status,contract_version,name)
            values (?,?,?,'DRAFT',2,'dwd_history_restore')
            """,UUID.randomUUID(),TENANT,plan);
        assertThatThrownBy(()->restore(command())).isInstanceOfSatisfying(ModelSpecException.class,error->{
            assertThat(error.code()).isEqualTo("MODEL_SPEC_NAME_CONFLICT");
            assertThat(error.getCause()).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        });
        assertUnchanged();
    }

    @Test
    void offlineMaintenanceKeepsPhysicalFieldChangesInTheImportedCode() throws Exception {
        setHistoricalType("text");
        when(maintenance.maintainedBy(TENANT,id)).thenReturn(ModelImplementationMaintenanceService.OFFLINE_DBT);
        expectCode(()->restore(command()),"MODEL_OFFLINE_FIELDS_MAINTAINED");
        assertUnchanged();
    }

    @Test
    void platformCodeModelsCannotRestoreAFieldContractWithoutTheirCode() throws Exception {
        changeBothShapes("FACT","DWD","DBT_MANAGED");
        setHistoricalType("text");
        expectCode(()->restore(command()),"MODEL_DEFINITION_RESTORE_CODE_FIELDS_MAINTAINED");
        assertUnchanged();
    }

    @Test
    void importedOdsStructureProtectionSurvivesTransferToPlatformMaintenance() throws Exception {
        changeBothShapes("SOURCE","ODS","DESIGNER_GENERATED");
        setHistoricalType("text");
        when(maintenance.importedOdsStructure(TENANT,id)).thenReturn(true);
        expectCode(()->restore(command()),"MODEL_ODS_STRUCTURE_FROM_PACKAGE");
        assertUnchanged();
    }

    @Test
    void maintenanceMetadataFailureDoesNotBecomeAPermissionToRestoreCodeFields() {
        when(maintenance.maintainedBy(TENANT,id)).thenThrow(new IllegalStateException("maintenance metadata unavailable"));
        assertThatThrownBy(()->restore(command())).isInstanceOf(IllegalStateException.class).hasMessage("maintenance metadata unavailable");
        assertUnchanged();
    }

    @Test
    void offlineMaintenanceStillAllowsRestoringCompatibleGovernanceMetadata() {
        when(maintenance.maintainedBy(TENANT,id)).thenReturn(ModelImplementationMaintenanceService.OFFLINE_DBT);
        var result=restore(command());
        assertThat(result.modelSpec().description()).isEqualTo("old definition");
        assertThat(result.modelSpec().revision()).isEqualTo(4);
    }

    @Test
    void platformCodeModelsCanRestoreMetadataWhenTheirPhysicalFieldContractMatches() throws Exception {
        changeBothShapes("FACT","DWD","DBT_MANAGED");
        var result=restore(command());
        assertThat(result.modelSpec().description()).isEqualTo("old definition");
        assertThat(result.modelSpec().implementationMode()).isEqualTo(ImplementationMode.DBT_MANAGED);
    }

    private void setHistoricalType(String type) throws Exception {
        var mapper=new ObjectMapper().findAndRegisterModules();
        var tree=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.valueToTree(original);
        ((com.fasterxml.jackson.databind.node.ObjectNode)tree.path("fields").get(0)).put("dataType",type);
        original=codec.toLifecycleView(mapper.treeToValue(tree,ModelSpecView.class),ModelStatus.DRAFT,1,NOW);
        jdbc.update("update modeling_model_spec_revision set content_checksum=?,snapshot_json=?::jsonb where model_spec_id=? and revision=1",
            original.checksum(),codec.write(original),id);
    }

    private void changeBothShapes(String kind,String layer,String mode) throws Exception {
        var mapper=new ObjectMapper().findAndRegisterModules();
        var old=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.valueToTree(original);
        old.put("modelType",kind);old.put("layer",layer);old.put("warehouseLayerCode",layer);old.put("implementationMode",mode);
        if("SOURCE".equals(kind)){old.putNull("grain");old.putArray("sourceRefs");}
        original=codec.toLifecycleView(mapper.treeToValue(old,ModelSpecView.class),ModelStatus.DRAFT,1,NOW);
        jdbc.update("update modeling_model_spec_revision set content_checksum=?,snapshot_json=?::jsonb where model_spec_id=? and revision=1",
            original.checksum(),codec.write(original),id);
        var head=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.valueToTree(current);
        head.put("modelType",kind);head.put("layer",layer);head.put("warehouseLayerCode",layer);head.put("implementationMode",mode);
        if("SOURCE".equals(kind)){head.putNull("grain");head.putArray("sourceRefs");}
        replaceHead(codec.toLifecycleView(mapper.treeToValue(head,ModelSpecView.class),ModelStatus.DRAFT,3,NOW));
    }

    private Result restore(Command command) { return tx.execute(status->service.restore(TENANT,ACTOR,id,command)); }
    private Command command() { return new Command(1,original.checksum(),3,current.checksum(),"核对后恢复设计"); }
    private int countRevisions() {return jdbc.queryForObject("select count(*) from modeling_model_spec_revision",Integer.class);}
    private void assertUnchanged() {
        assertThat(app.get(TENANT,id)).isEqualTo(current);
        assertThat(countRevisions()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_definition_restore",Integer.class)).isZero();
    }
    private void replaceHead(ModelSpecView value) {
        current=value;jdbc.update("update modeling_model_spec set current_checksum=?,status=? where id=?",value.checksum(),value.status().name(),id);
        jdbc.update("update modeling_model_spec_revision set content_checksum=?,status=?,snapshot_json=?::jsonb where model_spec_id=? and revision=3",
            value.checksum(),value.status().name(),codec.write(value),id);
    }
    private ModelSpecView view(String description,int revision,ModelStatus status) {
        var command=new CreateModelSpecCommand(plan,domain,ModelType.FACT,Layer.DWD,"dwd_history_restore",description,
            ImplementationMode.DESIGNER_GENERATED,"table",null,null,new Grain("one row per id",List.of("id")),null,null,
            List.of(new ModelField("id","bigint",false,null,FieldRole.KEY,null)),
            List.of(new SourceRef(SourceKind.TABLE,"ods.source",Layer.ODS,SourceRole.PRIMARY,null,null,null,0,binding,"v1")),
            List.of(),List.of(),List.of(),List.of(),null,"restore-fixture");
        return codec.toLifecycleView(codec.toCreatedView(id,command,NOW),status,revision,NOW);
    }
    private void migrate(boolean rollback) throws Exception {
        try(var c=dataSource.getConnection();var l=new Liquibase("config/liquibase/changelog/20261116_02_model_definition_restore.xml",
            new ClassLoaderResourceAccessor(),new JdbcConnection(c))) {
            if(rollback)l.rollback(1,new Contexts(),new LabelExpression());
            else l.update(new Contexts(),new LabelExpression());
        }
    }
    private static void expectCode(Runnable operation,String code) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(ModelSpecException.class,e->assertThat(e.code()).isEqualTo(code));
    }
}
