package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.platform.repository.modeling.DbtImplementationDraftRepository;
import com.yuzhi.dts.platform.service.catalog.CatalogSourceReferenceReadPort.SourceField;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Runs against an isolated PostgreSQL, using the actual production migrations and repository. */
@EnabledIfEnvironmentVariable(named="DTS_JIRA51_PG_URL", matches=".+")
class ModelDefinitionInputsPostgresTest {
    static DriverManagerDataSource dataSource;
    static JdbcTemplate jdbc;
    static String schemaName;
    final ObjectMapper mapper = new ObjectMapper();
    final ModelSourceFieldsService fields = mock(ModelSourceFieldsService.class);
    final com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftAuditRecorder audits = mock(com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftAuditRecorder.class);
    final ModelFieldSourcePreviewService previews = mock(ModelFieldSourcePreviewService.class);
    ModelDefinitionInputsService service;
    ModelSpecView owner;
    UUID model;
    UUID binding;
    JsonNode inputs;
    @Test void logicalRelationshipDraftSurvivesReloadBeforeAnySourceIsChosen() {
        when(owner.modelType()).thenReturn(ModelType.FACT);when(owner.sourceRefs()).thenReturn(List.of());
        var value=mapper.createObjectNode();value.put("schemaVersion",2).putNull("inputMode");
        value.putArray("inputs");value.putArray("fieldMappings");
        value.set("processing",mapper.valueToTree(java.util.Map.of("relationshipIntents",List.of(relationshipDraft()))));
        var saved=service.save("tenant","alice",owner,value,null,false);
        assertThat(service.load("tenant","alice",owner).value()).isEqualTo(value);
        assertThat(new ModelDefinitionInputsService(jdbc,mapper,fields,audits,previews).load("tenant","alice",owner).etag()).isEqualTo(saved.etag());
        verifyNoInteractions(fields,previews);
    }
    @Test void pipelineAndRelationshipDraftsShareTheSameSaveWithoutMovingIntentIntoTransformSteps() {
        when(owner.modelType()).thenReturn(ModelType.FACT);
        var value=(com.fasterxml.jackson.databind.node.ObjectNode)inputs.deepCopy();
        value.put("schemaVersion",2);value.putArray("fieldMappings");
        var pipeline=java.util.Map.of("version",1,"output","unfinished","nodes",List.of(java.util.Map.of(
            "id","unfinished","kind","TARGET","inputs",List.of(),"config",java.util.Map.of())));
        value.set("processing",mapper.valueToTree(java.util.Map.of("pipeline",pipeline,"relationshipIntents",List.of(relationshipDraft()))));
        service.save("tenant","alice",owner,value,null,false);
        assertThat(service.load("tenant","alice",owner).value()).isEqualTo(value);
        verifyNoInteractions(fields,previews);
    }
    @Test void designOnlyModeCannotSmuggleAMappingOrADataTransformation() {
        var value=mapper.createObjectNode();value.put("schemaVersion",2).putNull("inputMode");
        value.putArray("inputs");value.putArray("fieldMappings");
        value.set("processing",mapper.valueToTree(java.util.Map.of("casts",java.util.Map.of("customer_id","text"))));
        assertThatThrownBy(()->service.save("tenant","alice",owner,value,null,false)).isInstanceOf(ModelSpecException.class);
        value.set("processing",mapper.createObjectNode());value.set("fieldMappings",inputs.path("fieldMappings"));
        assertThatThrownBy(()->service.save("tenant","alice",owner,value,null,false)).isInstanceOf(ModelSpecException.class);
    }
    private static java.util.Map<String,Object> relationshipDraft() {
        return java.util.Map.of("dimensionModelSpecId",UUID.randomUUID().toString(),"dimensionRevision",2,"dimensionChecksum","b".repeat(64),
            "cardinality","MANY_TO_ONE","keys",List.of(java.util.Map.of("factField","","dimensionField","id")),"referenceCheck",true,"nullPolicy","IGNORE");
    }
    @BeforeAll static void schema() throws Exception {
        schemaName = "jira51_" + UUID.randomUUID().toString().replace("-", "");
        dataSource = new DriverManagerDataSource(System.getenv("DTS_JIRA51_PG_URL") + "?currentSchema=" + schemaName, "jira51", "jira51-test-only");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("create schema " + schemaName);
        jdbc.execute("create table modeling_model_spec (id uuid primary key, revision integer not null default 1)");
        jdbc.execute("create table modeling_model_implementation (id uuid primary key)");
        for (String name : List.of("20260802_02_modeling_dbt_implementation_draft.xml", "20260819_02_model_authoring_draft_expand.xml", "20261009_01_model_definition_inputs.xml")) {
            try (var connection = dataSource.getConnection()) {
                var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
                try (var liquibase = new Liquibase("config/liquibase/changelog/" + name, new ClassLoaderResourceAccessor(), database)) {
                    liquibase.setChangeLogParameter("uuidType", "uuid");
                    liquibase.update(new liquibase.Contexts(), new liquibase.LabelExpression());
                }
            }
        }
    }
    @AfterAll static void cleanup() { jdbc.execute("drop schema " + schemaName + " cascade"); }
    @BeforeEach void setup() throws Exception {
        model = UUID.randomUUID(); binding = UUID.randomUUID();
        jdbc.update("insert into modeling_model_spec(id) values(?)", model);
        owner = mock(ModelSpecView.class);
        when(owner.modelType()).thenReturn(ModelType.DIMENSION); when(owner.id()).thenReturn(model); when(owner.planId()).thenReturn(UUID.randomUUID());
        when(owner.revision()).thenReturn(2); when(owner.checksum()).thenReturn("a".repeat(64));
        when(owner.fields()).thenReturn(List.of(new ModelField("customer_id", "BIGINT", false, null, FieldRole.ATTRIBUTE, "SECRET", null, false, null)));
        when(owner.sourceRefs()).thenReturn(List.of(new SourceRef(SourceKind.TABLE,"customers",Layer.ODS,SourceRole.PRIMARY,null,null,null,0,binding,"v1")));
        var input = new PhysicalAssetInput(binding,"v1");
        when(fields.directory(eq("tenant"),eq(owner),eq(InputMode.PHYSICAL_ASSET),any())).thenReturn(new ModelSourceFieldsService.Directory(
            List.of(new ModelSourceFieldsService.Source(0,input,"src_0","RESOLVED",List.of(new SourceField("source_id","int8",false)))),List.of()));
        inputs = mapper.readTree("{\"schemaVersion\":1,\"inputMode\":\"PHYSICAL_ASSET\",\"inputs\":[{\"sourceBindingId\":\"" + binding + "\",\"resolvedVersion\":\"v1\"}],\"fieldMappings\":[{\"targetField\":\"customer_id\",\"sourceField\":\"src_0.source_id\"}]}");
        when(previews.preview(eq("tenant"), any())).thenReturn(new ModelFieldSourcePreviewService.Preview("v1",InputMode.PHYSICAL_ASSET,new ModelFieldSourcePreviewService.PhysicalReference(binding,"v1"),true,null,
            List.of(new ModelFieldSourcePreviewService.Field("source_id","int8","BIGINT",false,"来源编号","SECRET",List.of()))));
        service = new ModelDefinitionInputsService(jdbc, mapper, fields, audits, previews);
    }
    @Test void persistsAcrossReloadAndRetentionWithoutAppearingAsAnExecutableDraft() {
        var saved = service.save("tenant","alice",owner,inputs,null,false);
        assertThat(new ModelDefinitionInputsService(jdbc,mapper,fields,audits,previews).load("tenant","alice",owner)).isEqualTo(saved);
        assertThat(service.load("tenant","bob",owner)).isNull();
        assertThat(service.load("other","alice",owner)).isNull();
        assertThat(jdbc.queryForObject("select expires_at is null and source_bundle_snapshot is null from modeling_dbt_implementation_draft where model_spec_id=?",Boolean.class,model)).isTrue();
        jdbc.update("delete from modeling_dbt_implementation_draft where expires_at < current_timestamp + interval '30 days'");
        assertThat(service.load("tenant","alice",owner)).isEqualTo(saved);
        assertThat(new DbtImplementationDraftRepository(jdbc).findOpenForActor("tenant",model,"alice",Instant.now())).isEmpty();
    }
    @Test void retriesAreIdempotentAndConcurrentUpdatesAreRejected() {
        var first = service.save("tenant","alice",owner,inputs,null,false);
        assertThat(service.save("tenant","alice",owner,inputs,null,true)).isEqualTo(first);
        assertThatThrownBy(() -> service.save("tenant","alice",owner,inputs,"stale",false)).isInstanceOf(ModelSpecException.class);
        var second = service.save("tenant","alice",owner,inputs,first.etag(),false);
        assertThat(second.etag()).isNotEqualTo(first.etag());
        assertThat(jdbc.queryForObject("select count(*) from modeling_dbt_implementation_draft where model_spec_id=?",Integer.class,model)).isEqualTo(1);
        assertThatThrownBy(() -> service.requireModernClient("tenant",model)).isInstanceOf(ModelSpecException.class);
    }
    @Test void invalidMappingsAndSourceRevocationRollbackTheWholeSave() throws Exception {
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var invalid = inputs.deepCopy(); ((com.fasterxml.jackson.databind.node.ObjectNode)invalid.path("fieldMappings").get(0)).put("sourceField","src_0.missing");
        assertThatThrownBy(() -> transaction.execute(status -> {
            jdbc.update("update modeling_model_spec set revision=2 where id=?",model);
            return service.save("tenant","alice",owner,invalid,null,false);
        })).isInstanceOf(ModelSpecException.class);
        assertThat(jdbc.queryForObject("select revision from modeling_model_spec where id=?",Integer.class,model)).isEqualTo(1);
        assertThat(service.load("tenant","alice",owner)).isNull();
        when(fields.directory(eq("tenant"),eq(owner),eq(InputMode.PHYSICAL_ASSET),any())).thenReturn(new ModelSourceFieldsService.Directory(List.of(),List.of(new ModelSourceFieldsService.FieldIssue(null,"SOURCE_SCHEMA_UNAVAILABLE",null,null,"inputs[0]",null,null,null))));
        assertThatThrownBy(() -> service.save("tenant","alice",owner,inputs,null,false)).isInstanceOf(ModelSpecException.class);
    }
    @Test void restoredMappingCompilesAndReadsTheSelectedColumnFromAnActualView() throws Exception {
        service.save("tenant","alice",owner,inputs,null,false);
        var restored = service.load("tenant","alice",owner).value();
        String suffix = model.toString().replace("-", "");
        String table = "source_" + suffix;
        String view = "view_" + suffix;
        jdbc.execute("create table " + table + " (source_id bigint, customer_id bigint)");
        jdbc.execute("insert into " + table + " values (42,999)");
        jdbc.execute("create view " + view + " as select * from " + table);
        var compilerModel = new ModelingCompilerContract.CompilerModel("customer", ModelingCompilerContract.Layer.DWD,
            ModelingCompilerContract.ModelType.DIMENSION, ModelingCompilerContract.ImplementationMode.DESIGNER_GENERATED,
            "dim_customer", new ModelingCompilerContract.Grain("one row per customer",List.of("customer_id")), List.of(),
            List.of(new ModelingCompilerContract.SourceRef("TABLE",view,ModelingCompilerContract.Layer.ODS)), List.of("customer_id"),List.of(),1);
        var mapping = restored.path("fieldMappings").get(0);
        var projection = new ModelSpecCompilerProjection.ImplementationProjection(compilerModel,"tenant","a".repeat(64),1,"b".repeat(64),
            "model.test.dim_customer",InputMode.PHYSICAL_ASSET,List.of(),List.of(new FieldMapping(mapping.path("sourceField").asText(),mapping.path("targetField").asText())),
            java.util.Map.of("targetPhysicalName","dim_customer","loadStrategy","FULL"),"table",List.of("customer_id"),"plan",
            List.of(new ModelSpecCompilerProjection.CompilerField("customer_id","bigint",false)));
        String sql = ModelingDbtCompiler.compile(projection).files().get("stg_dim_customer.sql");
        assertThat(sql).contains("src_0.source_id").contains("as customer_id");
        sql = sql.replace("{{ config(materialized='ephemeral') }}", "").replace("{{ source('ods', '" + view + "') }}", view);
        assertThat(jdbc.queryForObject(sql, Long.class)).isEqualTo(42L);
        var snapshot = mapper.createObjectNode();
        snapshot.set("visualImplementation", restored);
        service.promoteToImplementation("tenant","alice",model,snapshot);
        assertThat(service.load("tenant","alice",owner)).isNull();
    }

    @Test void databasePreventsDesignDraftFromEnteringTheExecutableLifecycle() {
        service.save("tenant","alice",owner,inputs,null,false);
        assertThatThrownBy(() -> jdbc.update("update modeling_dbt_implementation_draft set status='VALIDATED' where model_spec_id=?",model)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        when(owner.revision()).thenReturn(3);
        assertThat(service.load("tenant","alice",owner).value()).isNull();
    }
    @Test void classificationAndDeclaredSourcesAreValidatedBeforePersistence() {
        when(owner.fields()).thenReturn(List.of(new ModelField("customer_id", "BIGINT", false, null, FieldRole.ATTRIBUTE, "PUBLIC", null, false, null)));
        assertThatThrownBy(() -> service.save("tenant","alice",owner,inputs,null,false)).isInstanceOfSatisfying(ModelSpecException.class,
            error -> assertThat(error.code()).isEqualTo("MODEL_DEFINITION_CLASSIFICATION_CONFLICT"));
        when(owner.sourceRefs()).thenReturn(List.of());
        assertThatThrownBy(() -> service.save("tenant","alice",owner,inputs,null,false)).isInstanceOf(ModelSpecException.class);
        assertThat(service.load("tenant","alice",owner)).isNull();
        verifyNoInteractions(audits);
    }
    @Test void clearRequiresTheOwnersEtagAndAuditFailureRollsBackTheModelAndMapping() {
        assertThat(service.save("tenant","alice",owner,null,null,false)).isNull();
        var saved = service.save("tenant","alice",owner,inputs,null,false);
        assertThatThrownBy(() -> service.save("tenant","alice",owner,null,"stale",false)).isInstanceOf(ModelSpecException.class);
        assertThat(service.load("tenant","alice",owner)).isEqualTo(saved);
        assertThat(service.save("tenant","bob",owner,null,null,false)).isNull();
        service.save("tenant","alice",owner,null,saved.etag(),false);
        assertThat(service.load("tenant","alice",owner)).isNull();
        doThrow(new IllegalStateException("audit unavailable")).when(audits).recordSuccess(anyString(),anyString(),anyMap());
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        assertThatThrownBy(() -> transaction.execute(status -> {
            jdbc.update("update modeling_model_spec set revision=2 where id=?",model);
            return service.save("tenant","alice",owner,inputs,null,false);
        })).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("select revision from modeling_model_spec where id=?",Integer.class,model)).isEqualTo(1);
        assertThat(service.load("tenant","alice",owner)).isNull();
    }

    @Test void upgradeKeepsExistingProcessingDraftsAndRollbackProtectsSavedDesigns() throws Exception {
        String isolated = "jira51_migration_" + UUID.randomUUID().toString().replace("-", "");
        var ds = new DriverManagerDataSource(System.getenv("DTS_JIRA51_PG_URL") + "?currentSchema=" + isolated,"jira51","jira51-test-only");
        var db = new JdbcTemplate(ds);
        db.execute("create schema " + isolated);
        try {
            db.execute("create table modeling_model_spec (id uuid primary key)");
            db.execute("create table modeling_model_implementation (id uuid primary key)");
            for (String migration : List.of("20260802_02_modeling_dbt_implementation_draft.xml","20260819_02_model_authoring_draft_expand.xml")) migrate(ds,migration,false);
            UUID existing = UUID.randomUUID(); UUID oldModel = UUID.randomUUID();
            db.update("insert into modeling_model_spec values(?)",oldModel);
            db.update("""
                insert into modeling_dbt_implementation_draft
                (id,tenant_id,plan_id,model_spec_id,actor_id,base_model_revision,base_model_checksum,idempotency_key,request_hash,source_bundle_snapshot,status,etag,expires_at)
                values (?,'tenant',?,?,'alice',1,?,'old',?,'{}'::jsonb,'DRAFT','old',current_timestamp + interval '1 day')
                """,existing,UUID.randomUUID(),oldModel,"a".repeat(64),"b".repeat(64));
            migrate(ds,"20261009_01_model_definition_inputs.xml",false);
            assertThat(db.queryForObject("select draft_phase from modeling_dbt_implementation_draft where id=?",String.class,existing)).isEqualTo("IMPLEMENTATION");
            UUID design = UUID.randomUUID();
            db.update("""
                insert into modeling_dbt_implementation_draft
                (id,tenant_id,plan_id,model_spec_id,actor_id,base_model_revision,base_model_checksum,idempotency_key,request_hash,model_spec_snapshot,status,etag,draft_phase)
                values (?,'tenant',?,?,'alice',1,?,'design',?,'{"schemaVersion":2}'::jsonb,'DRAFT','design','DEFINITION')
                """,design,UUID.randomUUID(),oldModel,"a".repeat(64),"b".repeat(64));
            assertThatThrownBy(() -> migrate(ds,"20261009_01_model_definition_inputs.xml",true)).hasStackTraceContaining("Export and explicitly remove definition drafts");
            assertThat(db.queryForObject("select count(*) from modeling_dbt_implementation_draft",Integer.class)).isEqualTo(2);
            db.update("delete from modeling_dbt_implementation_draft where id=?",design);
            migrate(ds,"20261009_01_model_definition_inputs.xml",true);
            assertThat(db.queryForObject("select count(*) from modeling_dbt_implementation_draft where id=? and source_bundle_snapshot is not null and expires_at is not null",Integer.class,existing)).isEqualTo(1);
            assertThat(db.queryForObject("select count(*) from information_schema.columns where table_schema=? and table_name='modeling_dbt_implementation_draft' and column_name='draft_phase'",Integer.class,isolated)).isZero();
        } finally { db.execute("drop schema " + isolated + " cascade"); }
    }
    private static void migrate(DriverManagerDataSource ds,String migration,boolean rollback) throws Exception {
        try (var connection = ds.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var liquibase = new Liquibase("config/liquibase/changelog/" + migration,new ClassLoaderResourceAccessor(),database)) {
                liquibase.setChangeLogParameter("uuidType","uuid");
                if (rollback) liquibase.rollback(1,new liquibase.Contexts(),new liquibase.LabelExpression());
                else liquibase.update(new liquibase.Contexts(),new liquibase.LabelExpression());
            }
        }
    }

    private record LogicalFixture(ModelDefinitionInputsService service, JsonNode value, ModelSpecApplicationService models) {}
    private LogicalFixture logicalFixture() throws Exception {
        UUID upstreamId = UUID.randomUUID();
        var reference = new ModelRevisionRef(upstreamId, 3);
        when(owner.modelType()).thenReturn(ModelType.SUMMARY);
        when(owner.sourceRefs()).thenReturn(List.of());
        when(owner.dependsOn()).thenReturn(List.of(reference));
        var upstream = mock(ModelSpecView.class);
        when(upstream.id()).thenReturn(upstreamId);when(upstream.revision()).thenReturn(3);when(upstream.checksum()).thenReturn("c".repeat(64));
        when(upstream.modelType()).thenReturn(ModelType.FACT);when(upstream.layer()).thenReturn(Layer.DWD);
        when(upstream.contractVersion()).thenReturn(ModelSpecContract.CONTRACT_VERSION);when(upstream.compatibilityMode()).thenReturn(CompatibilityMode.CANONICAL);
        when(upstream.fields()).thenReturn(List.of(new ModelField("source_id", "BIGINT", false, null, FieldRole.KEY, "SECRET", null, false, null)));
        var models = mock(ModelSpecApplicationService.class);
        when(models.get("tenant", owner.id())).thenReturn(owner);
        when(models.revision("tenant", reference)).thenReturn(upstream);
        var actors = mock(com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.class);
        when(actors.currentActor()).thenReturn(new com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor("alice", "finance"));
        var preview = new ModelFieldSourcePreviewService(mock(com.yuzhi.dts.platform.service.catalog.CatalogSourceReferenceReadPort.class),
            mock(ModelSpecSourceValidationPort.class), models, actors, mock(com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository.class), mapper);
        var value = mapper.createObjectNode();value.put("schemaVersion", 1).put("inputMode", "UPSTREAM_MODEL");
        value.putArray("inputs").addObject().put("modelSpecId", upstreamId.toString()).put("revision", 3).put("checksum", "c".repeat(64));
        value.putArray("fieldMappings").addObject().put("targetField", "customer_id").put("sourceField", "src_0.source_id");
        return new LogicalFixture(new ModelDefinitionInputsService(jdbc, mapper, fields, audits, preview), value, models);
    }
    @Test void logicalUpstreamSavesAndReopensWithoutAnExecutableImplementation() throws Exception {
        var fixture = logicalFixture();
        var saved = fixture.service().save("tenant", "alice", owner, fixture.value(), null, false);
        assertThat(fixture.service().load("tenant", "alice", owner)).isEqualTo(saved);
        assertThat(saved.value().path("inputs").get(0).has("implementationRevision")).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_implementation", Integer.class)).isZero();
        verifyNoInteractions(fields);
    }
    @Test void logicalSourceRevocationRollsBackWithoutReplacingTheLastDefinition() throws Exception {
        var fixture = logicalFixture();
        var first = fixture.service().save("tenant", "alice", owner, fixture.value(), null, false);
        var denied = new ModelSpecException("MODEL_SPEC_NOT_FOUND", "not visible", ModelSpecException.Kind.NOT_FOUND);
        doThrow(denied).when(fixture.models()).revision(eq("tenant"), any());
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        assertThatThrownBy(() -> transaction.execute(status -> {
            jdbc.update("update modeling_model_spec set revision=99 where id=?", model);
            return fixture.service().save("tenant", "alice", owner, fixture.value(), first.etag(), false);
        })).isSameAs(denied);
        assertThat(jdbc.queryForObject("select revision from modeling_model_spec where id=?", Integer.class, model)).isEqualTo(1);
        assertThat(fixture.service().load("tenant", "alice", owner)).isEqualTo(first);
    }
    @Test void logicalMappingsStillRejectClassificationDowngradesAndChecksumMismatch() throws Exception {
        var fixture = logicalFixture();
        when(owner.fields()).thenReturn(List.of(new ModelField("customer_id", "BIGINT", false, null, FieldRole.ATTRIBUTE, "INTERNAL", null, false, null)));
        assertThatThrownBy(() -> fixture.service().save("tenant", "alice", owner, fixture.value(), null, false))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("密级");
        var changed = fixture.value().deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode)changed.path("inputs").get(0)).put("checksum", "d".repeat(64));
        assertThatThrownBy(() -> fixture.service().save("tenant", "alice", owner, changed, null, false))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("版本已变化");
        assertThat(fixture.service().load("tenant", "alice", owner)).isNull();
    }
    @Test void existingDefinitionPinsWithImplementationEvidenceRemainReadableAndReplayable() throws Exception {
        var fixture = logicalFixture();
        ((com.fasterxml.jackson.databind.node.ObjectNode)fixture.value().path("inputs").get(0))
            .put("implementationRevision", 7).put("implementationChecksum", "e".repeat(64)).put("dbtUniqueId", "model.test.upstream");
        var saved = fixture.service().save("tenant", "alice", owner, fixture.value(), null, false);
        assertThat(fixture.service().save("tenant", "alice", owner, fixture.value(), null, true)).isEqualTo(saved);
        assertThat(fixture.service().load("tenant", "alice", owner)).isEqualTo(saved);
        verifyNoInteractions(fields);
    }

}
