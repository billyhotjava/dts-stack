package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationEvidenceRepository.PublicationEntryEvidence;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelAssetRegistrationTaskRepository;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.LifecycleEventView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import java.sql.DriverManager;
import java.time.*;
import java.util.UUID;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@Testcontainers
class ModelPublicationHandoffPostgresTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.4");
    private static final Instant NOW = Instant.parse("2026-11-16T06:00:00Z");
    private final UUID candidateId = UUID.randomUUID(), modelId = UUID.randomUUID(), releaseId = UUID.randomUUID(),
        planId = UUID.randomUUID();
    private JdbcTemplate jdbc;
    private ModelAssetRegistrationTaskRepository tasks;
    private CandidatePublicationRepository publications;
    private TransactionTemplate tx;
    private CandidateView candidate;
    private ModelSpecView model;
    private LifecycleEventView release;
    private PublicationEntryEvidence evidence;

    @BeforeEach void reset() throws Exception {
        var datasource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(datasource);
        tx = new TransactionTemplate(new DataSourceTransactionManager(datasource));
        jdbc.execute("drop table if exists modeling_model_asset_registration_task, modeling_model_lifecycle_event, databasechangelog, databasechangeloglock");
        for (String changelog : new String[] {
            "config/liquibase/changelog/20260925_01_model_asset_registration_task.xml",
            "config/liquibase/changelog/20261116_05_model_publication_asset_handoff.xml"
        }) {
            try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
                var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
                try (var liquibase = new Liquibase(changelog, new ClassLoaderResourceAccessor(), database)) {
                    liquibase.update(new Contexts(), new LabelExpression());
                }
            }
        }
        jdbc.execute("""
            create table modeling_model_lifecycle_event (id uuid primary key, tenant_id text, model_spec_id uuid,
                model_revision int, model_checksum text, event_type text, status text, external_ref text, details_json jsonb, created_date timestamptz default now());
            """);
        jdbc.update("insert into modeling_model_lifecycle_event (id, tenant_id, model_spec_id, model_revision, model_checksum, event_type, status, external_ref, details_json) values (?, 'tenant', ?, 2, ?, 'RELEASE', 'REGISTERING', null, ?::jsonb)",
            releaseId, modelId, "a".repeat(64), "{\"implementationRevision\":3,\"implementationChecksum\":\"" + "b".repeat(64) + "\"}");
        tasks = new ModelAssetRegistrationTaskRepository(jdbc);
        publications = new CandidatePublicationRepository(jdbc, new ObjectMapper());
        candidate = mock(CandidateView.class); model = mock(ModelSpecView.class);
        release = mock(LifecycleEventView.class); evidence = mock(PublicationEntryEvidence.class);
        when(candidate.id()).thenReturn(candidateId); when(candidate.tenantId()).thenReturn("tenant");
        when(candidate.version()).thenReturn(10); when(candidate.planId()).thenReturn(planId);
        when(candidate.environment()).thenReturn("prod"); when(candidate.executionTargetKey()).thenReturn("warehouse");
        when(model.id()).thenReturn(modelId); when(model.revision()).thenReturn(2); when(model.checksum()).thenReturn("a".repeat(64));
        when(release.id()).thenReturn(releaseId);
        when(evidence.dbtUniqueId()).thenReturn("model.project.budget"); when(evidence.targetIdentifier()).thenReturn("budget");
        when(evidence.artifactChecksum()).thenReturn("c".repeat(64)); when(evidence.dependencySnapshotChecksum()).thenReturn("d".repeat(64));
    }

    private void publishFactsAndEnqueue() {
        publications.recordPublication(candidate, evidence, model, release, NOW);
        tasks.enqueuePublication("tenant", candidateId, 10, planId, "prod", "{\"schemaVersion\":1}", NOW);
    }

    @Test void strictCommitFailureRollsBackPublicationAndItsHandoffTogether() {
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            publishFactsAndEnqueue();
            throw new IllegalStateException("strict audit unavailable");
        })).hasMessage("strict audit unavailable");
        assertThat(jdbc.queryForObject("select status from modeling_model_lifecycle_event", String.class)).isEqualTo("REGISTERING");
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_asset_registration_task", Integer.class)).isZero();
    }

    @Test void catalogFailureOnlyChangesTheRegistrationTask() {
        tx.executeWithoutResult(status -> publishFactsAndEnqueue());
        var task = tasks.findByCandidate("tenant", candidateId).orElseThrow();
        assertThat(tasks.claim(task, NOW, NOW.plusSeconds(300))).isTrue();
        var registration = mock(ModelAssetRegistrationAttemptService.class);
        doThrow(new ModelReleaseCandidateException("CATALOG_UNAVAILABLE", "目录暂不可用",
            ModelReleaseCandidateException.Kind.UNPROCESSABLE)).when(registration).register(task, 1);
        new ModelAssetRegistrationWorker(tasks, registration, Clock.fixed(NOW, ZoneOffset.UTC)).attempt(task, 1);
        assertThat(tasks.findByCandidate("tenant", candidateId).orElseThrow().state())
            .isEqualTo(ModelAssetRegistrationTaskRepository.State.FAILED);
        assertThat(jdbc.queryForObject("select status from modeling_model_lifecycle_event", String.class)).isEqualTo("PUBLISHED");
        assertThat(jdbc.queryForObject("select details_json ->> 'implementationRevision' from modeling_model_lifecycle_event", String.class)).isEqualTo("3");
        assertThat(jdbc.queryForObject("select external_ref from modeling_model_lifecycle_event", String.class)).isNull();
    }

    @Test void aWithdrawnNewerReleaseDoesNotPreventRegistrationOfTheStillPublishedVersion() {
        tx.executeWithoutResult(status -> publishFactsAndEnqueue());
        assertThat(publications.isLatestPublication(candidate, java.util.List.of(releaseId))).isTrue();
        UUID newerRelease = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_model_lifecycle_event (id, tenant_id, model_spec_id, model_revision,
                model_checksum, event_type, status, details_json, created_date)
            select ?, tenant_id, model_spec_id, 3, ?, 'RELEASE', 'PUBLISHED', details_json,
                created_date + interval '1 second' from modeling_model_lifecycle_event where id=?
            """, newerRelease, "9".repeat(64), releaseId);
        assertThat(publications.isLatestPublication(candidate, java.util.List.of(releaseId))).isFalse();
        assertThat(publications.isLatestPublication(candidate, java.util.List.of(newerRelease))).isTrue();
        assertThat(publications.isLatestPublication(candidate, java.util.List.of(releaseId, newerRelease))).isFalse();
        jdbc.update("update modeling_model_lifecycle_event set status='ROLLED_BACK' where id=?", newerRelease);
        assertThat(publications.isLatestPublication(candidate, java.util.List.of(releaseId))).isTrue();
        assertThat(publications.isLatestPublication(candidate, java.util.List.of(newerRelease))).isFalse();
    }

    @Test void rollbackCannotDiscardAnUnconsumedPublication() throws Exception {
        tx.executeWithoutResult(status -> publishFactsAndEnqueue());
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var liquibase = new Liquibase("config/liquibase/changelog/20261116_05_model_publication_asset_handoff.xml",
                new ClassLoaderResourceAccessor(), database)) {
                assertThatThrownBy(() -> liquibase.rollback(1, new Contexts(), new LabelExpression()))
                    .hasMessageContaining("Complete publication registration tasks");
            }
        }
        assertThat(tasks.findByCandidate("tenant", candidateId)).isPresent();
    }
}
