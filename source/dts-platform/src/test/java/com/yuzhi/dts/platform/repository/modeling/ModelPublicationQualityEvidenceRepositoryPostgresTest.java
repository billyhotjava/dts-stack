package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.repository.modeling.ModelPublicationQualityEvidenceRepository.QualityWorkItem;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Paging of the quality reconciler's work query; only the columns the query reads are modelled. */
@Testcontainers
class ModelPublicationQualityEvidenceRepositoryPostgresTest {

    private static final String TENANT = "tenant-a";
    private static final UUID FIRST = UUID.fromString("33000000-0000-0000-0000-000000000001");
    private static final UUID SECOND = UUID.fromString("33000000-0000-0000-0000-000000000002");
    private static final UUID THIRD = UUID.fromString("33000000-0000-0000-0000-000000000003");
    private static final UUID PUBLISHED = UUID.fromString("33000000-0000-0000-0000-000000000004");

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withDatabaseName("model_publication_quality_evidence_test")
        .withUsername("quality_evidence")
        .withPassword("quality_evidence");

    private JdbcTemplate jdbc;
    private ModelPublicationQualityEvidenceRepository evidence;

    @BeforeEach
    void resetDatabase() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        jdbc.execute(
            "drop table if exists modeling_model_release_candidate, modeling_model_release_candidate_command, " +
            "modeling_materialization_dispatch, modeling_model_release_candidate_entry, modeling_pipeline_run"
        );
        jdbc.execute(
            "create table modeling_model_release_candidate (tenant_id varchar(64), id uuid primary key, plan_id uuid, " +
            "version int, status varchar(32), last_modified_date timestamptz)"
        );
        jdbc.execute(
            "create table modeling_model_release_candidate_command (id uuid, tenant_id varchar(64), candidate_id uuid, " +
            "event_type varchar(64), to_status varchar(32), from_status varchar(32), candidate_version int, occurred_at timestamptz)"
        );
        jdbc.execute(
            "create table modeling_materialization_dispatch (id uuid, tenant_id varchar(64), candidate_id uuid, " +
            "status varchar(32), last_error_code varchar(128), attempt int, created_at timestamptz, last_modified_at timestamptz)"
        );
        jdbc.execute(
            "create table modeling_model_release_candidate_entry (id uuid, tenant_id varchar(64), candidate_id uuid, " +
            "revision int, checksum varchar(128), implementation_revision int, implementation_checksum varchar(128))"
        );
        jdbc.execute(
            "create table modeling_pipeline_run (id uuid, tenant_id varchar(64), pipeline_run_group_id uuid, " +
            "release_candidate_id uuid, release_candidate_entry_id uuid, run_purpose varchar(32), status varchar(32), " +
            "finished_date timestamptz, dbt_invocation_id varchar(128), model_revision int, model_checksum varchar(128), " +
            "implementation_revision int, implementation_checksum varchar(128))"
        );
        // Oldest-first by modification time is the reverse of id order, so the old fixed page would start at THIRD.
        candidate(THIRD, "QUALITY_RUNNING", "2026-10-01T00:00:00Z");
        candidate(SECOND, "QUALITY_RUNNING", "2026-10-02T00:00:00Z");
        candidate(FIRST, "QUALITY_RUNNING", "2026-10-03T00:00:00Z");
        candidate(PUBLISHED, "PUBLISHED", "2026-09-01T00:00:00Z");
        evidence = new ModelPublicationQualityEvidenceRepository(jdbc);
    }

    @Test
    void pagesThroughQualityRunningCandidatesAfterTheCursor() {
        assertThat(ids(evidence.findQualityRunning(2, null))).containsExactly(FIRST, SECOND);
        assertThat(ids(evidence.findQualityRunning(2, SECOND))).containsExactly(THIRD);
        assertThat(evidence.findQualityRunning(2, THIRD)).isEmpty();
        assertThat(ids(evidence.findQualityRunning(20))).containsExactly(FIRST, SECOND, THIRD);
    }

    private void candidate(UUID id, String status, String lastModified) {
        jdbc.update(
            "insert into modeling_model_release_candidate values (?, ?, ?, 3, ?, cast(? as timestamptz))",
            TENANT, id, UUID.randomUUID(), status, lastModified
        );
    }

    private static List<UUID> ids(List<QualityWorkItem> work) {
        return work.stream().map(QualityWorkItem::candidateId).toList();
    }
}
