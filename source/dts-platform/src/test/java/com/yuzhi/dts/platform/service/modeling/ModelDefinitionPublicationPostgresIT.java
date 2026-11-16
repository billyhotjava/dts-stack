package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.repository.modeling.ModelDefinitionPublicationRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentity;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionPublicationContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecStageGateService.*;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.MockedStatic;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/** Uses an explicitly supplied disposable f3_ database and the committed production migration. */
@EnabledIfEnvironmentVariable(named = "DTS_F3_PG_URL", matches = ".+")
class ModelDefinitionPublicationPostgresIT {
    private static final String TENANT = "publication";
    private static final String ACTOR = "definition-author";
    private final UUID id = UUID.randomUUID(), plan = UUID.randomUUID(), domain = UUID.randomUUID();
    private final ModelSpecApplicationService models = mock(ModelSpecApplicationService.class);
    private final ModelSpecPlanWriteAccessPort access = mock(ModelSpecPlanWriteAccessPort.class);
    private final ModelSpecDomainWriteAccessPort domains = mock(ModelSpecDomainWriteAccessPort.class);
    private final ModelSpecStageGateService rules = mock(ModelSpecStageGateService.class);
    private final ModelDefinitionReferenceValidator references = mock(ModelDefinitionReferenceValidator.class);
    private final AuditService audit = mock(AuditService.class);
    private final AtomicReference<ModelSpecView> current = new AtomicReference<>();
    private final Map<Integer, ModelSpecView> snapshots = new ConcurrentHashMap<>();
    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private ModelDefinitionPublicationRepository events;
    private ModelDefinitionPublicationService service;
    private String url, user, password, schema;
    private MockedStatic<ModelingIdentity> identity;

    @BeforeEach
    void setup() throws Exception {
        url=System.getenv("DTS_F3_PG_URL");user=System.getenv("DTS_F3_PG_USER");password=System.getenv("DTS_F3_PG_PASSWORD");
        schema="qa_definition_"+UUID.randomUUID().toString().replace("-","");
        try(var connection=DriverManager.getConnection(url,user,password);var statement=connection.createStatement()) {
            try(var result=statement.executeQuery("select current_database()")) {
                result.next();assertThat(result.getString(1)).startsWith("f3_");
            }
            statement.execute("create schema "+schema);
        }
        dataSource=new DriverManagerDataSource(url+(url.contains("?")?"&":"?")+"currentSchema="+schema,user,password);
        jdbc=new JdbcTemplate(dataSource);tx=new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        jdbc.execute("""
            create table modeling_model_spec (
                id uuid primary key, tenant_id varchar(128) not null, contract_version int not null,
                revision int not null, current_checksum varchar(64) not null, status varchar(32) not null
            );
            create table modeling_model_spec_revision (
                tenant_id varchar(128) not null, model_spec_id uuid not null references modeling_model_spec(id),
                revision int not null, content_checksum varchar(64) not null,
                primary key(model_spec_id,revision), unique(tenant_id,model_spec_id,revision,content_checksum)
            )
            """);
        try(var connection=dataSource.getConnection();
            var liquibase=new Liquibase("config/liquibase/changelog/20261116_01_model_definition_publication.xml",
                new ClassLoaderResourceAccessor(),new JdbcConnection(connection))) {
            liquibase.update(new Contexts(),new LabelExpression());
        }
        jdbc.update("insert into modeling_model_spec values (?,?,2,3,?,'DRAFT')",id,TENANT,"3".repeat(64));
        seedRevision(3);
        identity=mockStatic(ModelingIdentity.class);
        identity.when(ModelingIdentity::current).thenAnswer(invocation -> actor());
        when(models.get(TENANT,id)).thenAnswer(invocation -> current.get());
        when(models.revision(eq(TENANT),any())).thenAnswer(invocation -> {
            ModelRevisionRef ref=invocation.getArgument(1);
            ModelSpecView view=snapshots.get(ref.revision());
            if(view==null || !id.equals(ref.modelSpecId()))throw new ModelSpecException("MODEL_SPEC_NOT_FOUND","Missing",ModelSpecException.Kind.NOT_FOUND);
            return view;
        });
        when(models.revisionsForRelationshipGraph(eq(TENANT),anyCollection(),anyInt())).thenAnswer(invocation -> {
            java.util.Collection<ModelRevisionRef> requested=invocation.getArgument(1);
            return requested.stream().map(ref -> snapshots.get(ref.revision())).filter(java.util.Objects::nonNull).toList();
        });
        when(access.canEdit(TENANT,id,ACTOR)).thenReturn(true);
        when(domains.canMaintain(domain)).thenReturn(true);
        when(rules.evaluateDefinitionRules(eq(TENANT),any())).thenAnswer(invocation -> {
            ModelSpecView model=invocation.getArgument(1);
            return new GateView(id,model.revision(),model.checksum(),Stage.DESIGNED,GateStatus.READY,List.of());
        });
        events=new ModelDefinitionPublicationRepository(jdbc);
        service=new ModelDefinitionPublicationService(models,access,domains,events,rules,references,audit);
    }

    @AfterEach
    void cleanup() throws Exception {
        if(identity!=null)identity.close();
        if(schema!=null)try(var connection=DriverManager.getConnection(url,user,password);var statement=connection.createStatement()) {
            statement.execute("drop schema "+schema+" cascade");
        }
    }

    @Test
    void publishesOnlyAReferenceAndLeavesDraftAndDataStateUntouched() {
        var result=publish(null,"publish-3");
        assertThat(result.currentFact().state()).isEqualTo(State.PUBLISHED);
        assertThat(result.currentFact().currentPublication().model()).isEqualTo(new ModelRef(id,3,"3".repeat(64)));
        assertThat(jdbc.queryForObject("select status from modeling_model_spec where id=?",String.class,id)).isEqualTo("DRAFT");
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_definition_event",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema=? and (table_name like '%quality%' or table_name like '%implementation%' or table_name like '%lifecycle%')",Integer.class,schema)).isZero();
        verify(references).requireValid(TENANT,current.get());
        verify(audit).auditActionStrict(eq("MODELING_DEFINITION_PUBLISH"),any(),eq(id.toString()),any());
    }

    @Test
    void newDraftsDoNotMoveThePublicationAndReplayDoesNotActivateAWithdrawnVersion() {
        var published=publish(null,"publish-3");
        var pub=published.currentFact().currentPublication().id();
        seedRevision(4);
        assertThat(service.read(TENANT,id).currentPublication().model().revision()).isEqualTo(3);
        var withdrawn=withdraw(pub,published.currentFact().lastEventId(),"withdraw-3");
        assertThat(withdrawn.currentFact().state()).isEqualTo(State.WITHDRAWN);
        var replay=tx.execute(status -> service.publish(TENANT,id,new PublishCommand(3,"3".repeat(64),null,"publish-3","reviewed")));
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.command().id()).isEqualTo(published.command().id());
        assertThat(replay.currentFact().currentPublication()).isNull();
        assertThat(replay.currentFact().savedDefinition().revision()).isEqualTo(4);
        assertThat(count()).isEqualTo(2);
    }

    @Test
    void withdrawingAnOldPublicationKeepsTheNewHeadAndWithdrawingTheHeadDoesNotFallBack() {
        var old=publish(null,"publish-3");
        seedRevision(4);
        var next=publish(old.currentFact().lastEventId(),"publish-4");
        var oldWithdrawal=withdraw(old.currentFact().currentPublication().id(),next.currentFact().lastEventId(),"withdraw-old");
        assertThat(oldWithdrawal.currentFact().currentPublication().model().revision()).isEqualTo(4);
        var headWithdrawal=withdraw(next.currentFact().currentPublication().id(),oldWithdrawal.currentFact().lastEventId(),"withdraw-head");
        assertThat(headWithdrawal.currentFact().currentPublication()).isNull();
        assertThat(headWithdrawal.currentFact().state()).isEqualTo(State.WITHDRAWN);
        assertThat(count()).isEqualTo(4);
    }

    @Test
    void staleModelOrPublicationPinsCannotWriteAnotherVersion() {
        var published=publish(null,"publish-3");
        seedRevision(4);
        expectCode(() -> tx.execute(status -> service.publish(TENANT,id,new PublishCommand(3,"3".repeat(64),published.currentFact().lastEventId(),"stale-model","reviewed"))),"MODEL_DEFINITION_REVISION_CONFLICT");
        expectCode(() -> publish(null,"stale-event"),"MODEL_DEFINITION_EVENT_CONFLICT");
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void reusedIdempotencyKeysRejectDifferentContentAndExactReplayAddsNoEvent() {
        var first=publish(null,"same");
        var replay=publish(null,"same");
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.command().id()).isEqualTo(first.command().id());
        expectCode(() -> tx.execute(status -> service.publish(TENANT,id,new PublishCommand(3,"3".repeat(64),null,"same","changed"))),"MODEL_DEFINITION_IDEMPOTENCY_CONFLICT");
        assertThat(count()).isEqualTo(1);
        verify(audit,times(1)).auditActionStrict(anyString(),any(),anyString(),any());
    }

    @Test
    void failedAuditRollsBackTheDefinitionEventAndKeepsThePreviousHead() {
        var first=publish(null,"publish-3");
        seedRevision(4);
        doThrow(new IllegalStateException("audit unavailable")).when(audit).auditActionStrict(anyString(),any(),anyString(),any());
        assertThatThrownBy(() -> publish(first.currentFact().lastEventId(),"publish-4")).isInstanceOf(IllegalStateException.class).hasMessage("audit unavailable");
        assertThat(count()).isEqualTo(1);
        assertThat(service.read(TENANT,id).currentPublication().model().revision()).isEqualTo(3);
    }

    @Test
    void invalidRulesAndDeniedDomainCannotLeavePartialEvents() {
        when(rules.evaluateDefinitionRules(eq(TENANT),any())).thenReturn(
            new GateView(id,3,"3".repeat(64),Stage.DESIGNED,GateStatus.BLOCKED,List.of(
                new GateBlocker("MODEL_SPEC_STANDARD_EVIDENCE_STALE","standardBindings","Invalid standard","/repair"))));
        expectCode(() -> publish(null,"invalid"),"MODEL_DEFINITION_RULES_BLOCKED");
        assertThat(count()).isZero();
        when(domains.canMaintain(domain)).thenReturn(false);
        expectCode(() -> publish(null,"denied"),"MODEL_DEFINITION_DOMAIN_FORBIDDEN");
        assertThat(count()).isZero();
    }

    @Test
    void theDatabaseRejectsAPublicationForTheWrongChecksumOrTenant() {
        var event=new Event(0,UUID.randomUUID(),TENANT,id,3,"a".repeat(64),Action.PUBLISH,null,null,"invalid","a".repeat(64),ACTOR,"",Instant.now());
        UUID eventId=event.id();
        var invalid=new Event(0,eventId,TENANT,id,3,"a".repeat(64),Action.PUBLISH,eventId,eventId,"invalid","a".repeat(64),ACTOR,"",Instant.now());
        assertThatThrownBy(() -> tx.execute(status -> events.append(invalid))).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(events.latest("other",id)).isEmpty();
        assertThat(events.lockModel("other",id)).isEmpty();
        assertThat(count()).isZero();
    }

    @Test
    void twoConcurrentCopiesOfOneRequestAppendOneEvent() throws Exception {
        var results=concurrent(() -> publish(null,"same-concurrent"),() -> publish(null,"same-concurrent"));
        assertThat(results).allMatch(CommandResult.class::isInstance);
        var left=(CommandResult)results.get(0);var right=(CommandResult)results.get(1);
        assertThat(left.command().id()).isEqualTo(right.command().id());
        assertThat(java.util.stream.Stream.of(left,right).filter(CommandResult::replayed)).hasSize(1);
        assertThat(count()).isEqualTo(1);
        verify(audit,times(1)).auditActionStrict(anyString(),any(),anyString(),any());
    }

    @Test
    void concurrentDifferentCommandsCannotBothUseAnOldSelectionPin() throws Exception {
        var results=concurrent(() -> publish(null,"left"),() -> publish(null,"right"));
        assertThat(results.stream().filter(CommandResult.class::isInstance)).hasSize(1);
        assertThat(results.stream().filter(ModelSpecException.class::isInstance)
            .map(error -> ((ModelSpecException)error).code())).containsExactly("MODEL_DEFINITION_EVENT_CONFLICT");
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void aConcurrentSavedRevisionCannotBePublishedThroughTheOldPins() throws Exception {
        var executor=Executors.newFixedThreadPool(2);
        var locked=new CountDownLatch(1);var release=new CountDownLatch(1);
        try {
            var writer=executor.submit(() -> tx.execute(status -> {
                seedRevision(4);locked.countDown();
                try { assertThat(release.await(10,TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt();throw new AssertionError(interrupted); }
                return null;
            }));
            assertThat(locked.await(10,TimeUnit.SECONDS)).isTrue();
            var publisher=executor.submit(() -> inIdentity(() -> tx.execute(status -> service.publish(TENANT,id,
                new PublishCommand(3,"3".repeat(64),null,"old-3","reviewed")))));
            release.countDown();writer.get(10,TimeUnit.SECONDS);
            Throwable failed=catchThrowable(() -> publisher.get(10,TimeUnit.SECONDS));
            assertThat(failed).isInstanceOf(ExecutionException.class).hasCauseInstanceOf(ModelSpecException.class);
            assertThat(((ModelSpecException)failed.getCause()).code()).isEqualTo("MODEL_DEFINITION_REVISION_CONFLICT");
            assertThat(count()).isZero();
            assertThat(jdbc.queryForObject("select revision from modeling_model_spec where id=?",Integer.class,id)).isEqualTo(4);
        } finally {
            release.countDown();executor.shutdownNow();assertThat(executor.awaitTermination(10,TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void publicationAndInputReferencesKeepCanonicalRevisionHistory() {
        UUID upstream=UUID.randomUUID();
        jdbc.update("insert into modeling_model_spec values (?,?,2,2,?,'DRAFT')",upstream,TENANT,"2".repeat(64));
        jdbc.update("insert into modeling_model_spec_revision values (?,?,2,?)",TENANT,upstream,"2".repeat(64));
        when(references.requireValid(TENANT,current.get())).thenReturn(List.of(new ModelRef(upstream,2,"2".repeat(64))));
        var published=publish(null,"with-input");
        assertThat(jdbc.queryForObject("select upstream_revision from modeling_model_definition_input where publication_id=?",
            Integer.class,published.command().id())).isEqualTo(2);
        assertThatThrownBy(() -> tx.execute(status -> jdbc.update(
            "delete from modeling_model_spec_revision where model_spec_id=?",upstream)))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(() -> tx.execute(status -> jdbc.update(
            "delete from modeling_model_spec_revision where model_spec_id=?",id)))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        withdraw(published.command().publicationId(),published.currentFact().lastEventId(),"withdraw-with-input");
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_definition_input",Integer.class)).isEqualTo(1);
    }

    @Test
    void archiveProbesKeepAllSelectablePublicationsSeparateFromTheCurrentHead() {
        var repository=new com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository(jdbc,new com.fasterxml.jackson.databind.ObjectMapper());
        assertThat(repository.hasDefinitionPublicationHistory(TENANT,id)).isFalse();
        var first=publish(null,"publish-3");
        seedRevision(4);var next=publish(first.currentFact().lastEventId(),"publish-4");
        var removed=withdraw(next.command().publicationId(),next.currentFact().lastEventId(),"withdraw-4");
        assertThat(removed.currentFact().currentPublication()).isNull();
        assertThat(repository.hasDefinitionPublicationHistory(TENANT,id)).isTrue();
        assertThat(repository.hasSelectableDefinitionPublications(TENANT,id)).isTrue();
        withdraw(first.command().publicationId(),removed.currentFact().lastEventId(),"withdraw-3");
        assertThat(repository.hasSelectableDefinitionPublications(TENANT,id)).isFalse();
        assertThat(repository.hasDefinitionPublicationHistory(TENANT,id)).isTrue();
        assertThat(repository.hasDefinitionPublicationHistory("other",id)).isFalse();
    }

    @Test
    void publicationSelectionUsesDatabaseOrderInsteadOfWallClockOrdering() {
        var first=publish(null,"publish-3");seedRevision(4);
        var next=publish(first.currentFact().lastEventId(),"publish-4");
        jdbc.update("update modeling_model_definition_event set created_at=current_timestamp+interval '1 year' where id=?",first.command().id());
        assertThat(service.read(TENANT,id).currentPublication().id()).isEqualTo(next.command().publicationId());
    }

    @Test
    void aMissingHistoricalPermissionIsAnErrorInsteadOfAnUnpublishedResult() {
        publish(null,"publish-3");
        when(models.revision(TENANT,new ModelRevisionRef(id,3))).thenThrow(
            new ModelSpecException("MODEL_SPEC_NOT_FOUND","Hidden history",ModelSpecException.Kind.NOT_FOUND));
        expectCode(() -> service.read(TENANT,id),"MODEL_SPEC_NOT_FOUND");
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void releaseDutiesAndCurrentObjectWritePermissionAreCheckedOnEveryCommand() {
        identity.when(ModelingIdentity::current).thenReturn(
            new ModelingUser(ACTOR,ACTOR,"Reader","dept","Department",List.of(AuthoritiesConstants.EMPLOYEE),true,"GENERAL"));
        expectCode(() -> publish(null,"reader"),"MODEL_DEFINITION_RELEASE_DUTY_REQUIRED");
        identity.when(ModelingIdentity::current).thenAnswer(invocation -> actor());
        doThrow(new ModelSpecException("MODEL_EDIT_GRANT_REQUIRED","Not writable",ModelSpecException.Kind.FORBIDDEN))
            .when(access).requireEdit(TENANT,id,ACTOR);
        expectCode(() -> publish(null,"denied-object"),"MODEL_EDIT_GRANT_REQUIRED");
        assertThat(count()).isZero();
    }

    private List<Object> concurrent(java.util.function.Supplier<CommandResult> first,
        java.util.function.Supplier<CommandResult> second) throws Exception {
        var executor=Executors.newFixedThreadPool(2);
        var ready=new CountDownLatch(2);var start=new CountDownLatch(1);
        try {
            var futures=List.of(first,second).stream().map(action -> executor.submit(() -> {
                ready.countDown();assertThat(start.await(10,TimeUnit.SECONDS)).isTrue();
                return inIdentity(action);
            })).toList();
            assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue();start.countDown();
            var results=new java.util.ArrayList<Object>();
            for (var future:futures) {
                try { results.add(future.get(10,TimeUnit.SECONDS)); }
                catch (ExecutionException failed) { results.add(failed.getCause()); }
            }
            return results;
        } finally {
            start.countDown();executor.shutdownNow();assertThat(executor.awaitTermination(10,TimeUnit.SECONDS)).isTrue();
        }
    }

    private CommandResult inIdentity(java.util.function.Supplier<CommandResult> action) {
        try(var local=mockStatic(ModelingIdentity.class)) {
            local.when(ModelingIdentity::current).thenAnswer(invocation -> actor());
            return action.get();
        }
    }

    @Test
    void publicationHistoryPreservesWithdrawalStateAndStrictCursor() {
        var first=publish(null,"publish-3");seedRevision(4);
        var next=publish(first.currentFact().lastEventId(),"publish-4");
        withdraw(first.command().publicationId(),next.currentFact().lastEventId(),"withdraw-old");
        var page=service.publications(TENANT,id,null,1);
        assertThat(page.content()).hasSize(1);
        assertThat(page.content().getFirst().publication().model().revision()).isEqualTo(4);
        assertThat(page.content().getFirst().withdrawn()).isFalse();
        assertThat(page.nextBeforePublicationId()).isEqualTo(next.command().publicationId());
        var older=service.publications(TENANT,id,page.nextBeforePublicationId(),1);
        assertThat(older.content()).hasSize(1);
        assertThat(older.content().getFirst().publication().model().revision()).isEqualTo(3);
        assertThat(older.content().getFirst().withdrawn()).isTrue();
        assertThat(older.content().getFirst().canWithdraw()).isFalse();
        assertThat(older.nextBeforePublicationId()).isNull();
    }

    @Test
    void hiddenHistoricalPublicationPagesKeepTheirCursorAndNeverRevealTheSnapshot() {
        var first=publish(null,"publish-3");seedRevision(4);
        publish(first.currentFact().lastEventId(),"publish-4");
        when(models.revisionsForRelationshipGraph(eq(TENANT),anyCollection(),anyInt())).thenReturn(List.of());
        var page=service.publications(TENANT,id,null,1);
        assertThat(page.content()).isEmpty();
        assertThat(page.nextBeforePublicationId()).isNotNull();
        assertThat(service.publications(TENANT,id,page.nextBeforePublicationId(),1).content()).isEmpty();
    }

    @Test
    void invalidCommandAndPageInputsFailBeforeAnyProtectedReads() {
        for (PublishCommand command:List.of(
            new PublishCommand(0,"3".repeat(64),null,"key",""),
            new PublishCommand(3,"bad",null,"key",""),
            new PublishCommand(3,"3".repeat(64),null," ",""),
            new PublishCommand(3,"3".repeat(64),null,"k".repeat(129),""),
            new PublishCommand(3,"3".repeat(64),null,"key","x".repeat(2001))
        )) expectCode(() -> tx.execute(status -> service.publish(TENANT,id,command)),"MODEL_DEFINITION_COMMAND_INVALID");
        expectCode(() -> service.publications(TENANT,id,null,0),"MODEL_DEFINITION_COMMAND_INVALID");
        expectCode(() -> service.publications(TENANT,id,null,101),"MODEL_DEFINITION_COMMAND_INVALID");
        verifyNoInteractions(models,access,audit,references);
        assertThat(count()).isZero();
    }

    @Test
    void duplicateSelectionsAndWithdrawalsDoNotCreateExtraEvents() {
        var first=publish(null,"publish");
        assertThat(first.currentFact().canPublish()).isFalse();
        expectCode(() -> publish(first.currentFact().lastEventId(),"different-key"),"MODEL_DEFINITION_ALREADY_PUBLISHED");
        var removed=withdraw(first.command().publicationId(),first.currentFact().lastEventId(),"withdraw");
        var replay=withdraw(first.command().publicationId(),first.currentFact().lastEventId(),"withdraw");
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.command().id()).isEqualTo(removed.command().id());
        expectCode(() -> withdraw(first.command().publicationId(),removed.currentFact().lastEventId(),"withdraw-again"),
            "MODEL_DEFINITION_ALREADY_WITHDRAWN");
        assertThat(count()).isEqualTo(2);
    }

    @Test
    void aChangedUpstreamBetweenValidationAndCommitRollsBackTheWholePublication() {
        when(references.requireValid(TENANT,current.get())).thenReturn(List.of(new ModelRef(UUID.randomUUID(),2,"2".repeat(64))));
        assertThatThrownBy(() -> publish(null,"missing-input")).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(count()).isZero();
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_definition_input",Integer.class)).isZero();
        verifyNoInteractions(audit);
    }

    @Test
    void migrationRollbackRetainsUsedPublicationHistory() throws Exception {
        publish(null,"published");
        try(var connection=dataSource.getConnection();
            var liquibase=new Liquibase("config/liquibase/changelog/20261116_01_model_definition_publication.xml",
                new ClassLoaderResourceAccessor(),new JdbcConnection(connection))) {
            assertThatThrownBy(() -> liquibase.rollback(1,new Contexts(),new LabelExpression()))
                .isInstanceOf(liquibase.exception.LiquibaseException.class)
                .hasStackTraceContaining("Definition publication history exists");
        }
        assertThat(count()).isEqualTo(1);
        assertThat(service.read(TENANT,id).state()).isEqualTo(State.PUBLISHED);
    }

    @Test
    void anUnusedMigrationCanBeRolledBackAndAppliedAgain() throws Exception {
        try(var connection=dataSource.getConnection();
            var liquibase=new Liquibase("config/liquibase/changelog/20261116_01_model_definition_publication.xml",
                new ClassLoaderResourceAccessor(),new JdbcConnection(connection))) {
            liquibase.rollback(1,new Contexts(),new LabelExpression());
            assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema=? and table_name like 'modeling_model_definition_%'",
                Integer.class,schema)).isZero();
            liquibase.update(new Contexts(),new LabelExpression());
        }
        assertThat(count()).isZero();
    }

    @Test
    void theAdminUpgradeAddsDefinitionActionsWithoutChangingExistingAuditCategories() throws Exception {
        jdbc.execute("""
            create table audit_module_catalog(source_system text,module_key text,module_name text,
                primary key(source_system,module_key));
            create table audit_action_catalog(source_system text,action_code text,module_key text,module_name text,
                operation_code text,operation_name text,operation_kind text,resource_type text,allow_empty_targets boolean,
                enabled boolean,version text,updated_at timestamptz,primary key(source_system,action_code))
            """);
        jdbc.update("insert into audit_module_catalog values ('platform','modeling.model-spec','模型定义')");
        jdbc.update("insert into audit_action_catalog(source_system,action_code,module_key,operation_name) values ('platform','EXISTING','existing','Existing action')");
        try(var connection=dataSource.getConnection();
            var resources=new liquibase.resource.DirectoryResourceAccessor(java.nio.file.Path.of("../dts-admin/src/main/resources").toAbsolutePath());
            var liquibase=new Liquibase("config/liquibase/changelog/20261116_01_model_definition_publication_audit_catalog.xml",
                resources,new JdbcConnection(connection))) {
            liquibase.update(new Contexts(),new LabelExpression());
            assertThat(jdbc.queryForList("select operation_name from audit_action_catalog where action_code like 'MODELING_DEFINITION_%' order by action_code",String.class))
                .containsExactly("发布模型定义","撤回模型定义发布");
            assertThat(jdbc.queryForObject("select operation_name from audit_action_catalog where action_code='EXISTING'",String.class)).isEqualTo("Existing action");
            liquibase.rollback(1,new Contexts(),new LabelExpression());
            assertThat(jdbc.queryForObject("select count(*) from audit_action_catalog where action_code like 'MODELING_DEFINITION_%'",Integer.class)).isEqualTo(2);
            liquibase.update(new Contexts(),new LabelExpression());
            assertThat(jdbc.queryForObject("select count(*) from audit_action_catalog",Integer.class)).isEqualTo(3);
        }
    }

    private CommandResult publish(UUID expectedEvent,String key) {
        ModelSpecView model=current.get();
        return tx.execute(status -> service.publish(TENANT,id,new PublishCommand(model.revision(),model.checksum(),expectedEvent,key,"reviewed")));
    }

    private CommandResult withdraw(UUID publicationId,UUID expectedEvent,String key) {
        return tx.execute(status -> service.withdraw(TENANT,id,publicationId,new WithdrawCommand(expectedEvent,key,"retired")));
    }

    private int count() { return jdbc.queryForObject("select count(*) from modeling_model_definition_event",Integer.class); }

    private void seedRevision(int revision) {
        ModelSpecView model=mock(ModelSpecView.class);
        when(model.id()).thenReturn(id);when(model.planId()).thenReturn(plan);when(model.domainId()).thenReturn(domain);
        when(model.revision()).thenReturn(revision);when(model.checksum()).thenReturn(Integer.toString(revision).repeat(64));
        when(model.status()).thenReturn(ModelStatus.DRAFT);when(model.contractVersion()).thenReturn(2);
        when(model.compatibilityMode()).thenReturn(CompatibilityMode.CANONICAL);
        snapshots.put(revision,model);current.set(model);
        jdbc.update("insert into modeling_model_spec_revision values (?,?,?,?)",TENANT,id,revision,model.checksum());
        jdbc.update("update modeling_model_spec set revision=?,current_checksum=? where id=?",revision,model.checksum(),id);
    }

    private ModelingUser actor() {
        return new ModelingUser(ACTOR,ACTOR,"Definition author","dept","Department",List.of(AuthoritiesConstants.DEPT_DATA_OWNER),true,"GENERAL");
    }

    private void expectCode(Runnable action,String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ModelSpecException.class,error -> assertThat(error.code()).isEqualTo(code));
    }
}
