package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ModelPublicationReconciliationRepositoryPostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = postgres();

    private JdbcTemplate jdbc;
    private ModelPublicationReconciliationRepository repository;

    private static PostgreSQLContainer<?> postgres() {
        var container = new PostgreSQLContainer<>(System.getProperty("dts.test.postgres.image", "postgres:17.6"));
        if (Boolean.getBoolean("dts.test.postgres.unrestricted")) {
            container.withCreateContainerCmdModifier(command ->
                command.getHostConfig().withSecurityOpts(List.of("seccomp=unconfined"))
            );
        }
        return container;
    }

    @BeforeEach
    void prepareQueue() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        jdbc.execute("drop schema public cascade; create schema public");
        jdbc.execute("""
            create table modeling_model_release_candidate (
                tenant_id text, id uuid, plan_id uuid, version integer, status text,
                last_modified_date timestamptz, primary key (tenant_id, id)
            );
            create table modeling_model_release_candidate_command (
                tenant_id text, id uuid, candidate_id uuid, candidate_version integer,
                event_type text, actor_id text, occurred_at timestamptz
            );
            """);
        repository = new ModelPublicationReconciliationRepository(jdbc);
    }

    @Test
    void candidatesWithoutPublicationRequestsDoNotOccupyTheReviewBatch() {
        for (int i = 0; i < 80; i++) candidate("QUALITY_PASSED", "2026-10-14T00:00:00Z");
        UUID requested = candidate("QUALITY_PASSED", "2026-10-15T00:00:00Z");
        request("tenant-a", requested, "alice", 4, "PUBLICATION_REQUESTED");

        assertThat(repository.findPendingReviewSubmissions(1))
            .singleElement().satisfies(item -> {
                assertThat(item.candidateId()).isEqualTo(requested);
                assertThat(item.requesterActorId()).isEqualTo("alice");
                assertThat(item.publicationEventId()).isNotNull();
            });
    }

    @Test
    void requestedCandidatesWithMissingActorsRemainVisibleForDiagnosis() {
        UUID missing = candidate("QUALITY_PASSED", "2026-10-15T00:00:00Z");
        UUID blank = candidate("QUALITY_PASSED", "2026-10-15T00:00:00Z");
        request("tenant-a", missing, null, 4, "PUBLICATION_REQUESTED");
        request("tenant-a", blank, " ", 4, "PUBLICATION_REQUESTED");

        assertThat(repository.findPendingReviewSubmissions(10))
            .extracting(ModelPublicationReconciliationRepository.PendingReviewSubmission::candidateId)
            .containsExactlyInAnyOrder(missing, blank);
        assertThat(repository.findPendingReviewSubmissions(10))
            .extracting(ModelPublicationReconciliationRepository.PendingReviewSubmission::requesterActorId)
            .containsExactlyInAnyOrder(null, " ");
    }

    @Test
    void unrelatedEventsAndCompletedCandidatesAreNotPendingReviews() {
        UUID waiting = candidate("QUALITY_PASSED", "2026-10-15T00:00:00Z");
        UUID completed = candidate("PUBLISHED", "2026-10-15T00:00:00Z");
        request("tenant-a", waiting, "alice", 4, "QUALITY_PASSED");
        request("tenant-a", completed, "alice", 4, "PUBLICATION_REQUESTED");

        assertThat(repository.findPendingReviewSubmissions(10)).isEmpty();
    }

    @Test
    void anEventFromAnotherTenantCannotTurnACandidateIntoARequestedReview() {
        UUID waiting = candidate("QUALITY_PASSED", "2026-10-15T00:00:00Z");
        request("tenant-b", waiting, "mallory", 4, "PUBLICATION_REQUESTED");

        assertThat(repository.findPendingReviewSubmissions(10)).isEmpty();
    }

    @Test
    void returnsTheLatestPublicationRequestReceiptForEachCandidate() {
        UUID requested = candidate("QUALITY_PASSED", "2026-10-15T00:00:00Z");
        request("tenant-a", requested, "old-actor", 2, "PUBLICATION_REQUESTED");
        UUID latest = request("tenant-a", requested, "alice", 4, "PUBLICATION_REQUESTED");

        assertThat(repository.findPendingReviewSubmissions(10)).singleElement().satisfies(item -> {
            assertThat(item.publicationEventId()).isEqualTo(latest);
            assertThat(item.requesterActorId()).isEqualTo("alice");
        });
    }

    @Test
    void refusesUnboundedReviewBatches() {
        assertThatThrownBy(() -> repository.findPendingReviewSubmissions(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repository.findPendingReviewSubmissions(101)).isInstanceOf(IllegalArgumentException.class);
    }

    private UUID candidate(String status, String modified) {
        UUID id = UUID.randomUUID();
        jdbc.update(
            "insert into modeling_model_release_candidate values (?, ?, ?, ?, ?, ?)",
            "tenant-a", id, UUID.randomUUID(), 5, status, java.sql.Timestamp.from(Instant.parse(modified))
        );
        return id;
    }

    private UUID request(String tenant, UUID candidate, String actor, int version, String event) {
        UUID id = UUID.randomUUID();
        jdbc.update(
            "insert into modeling_model_release_candidate_command values (?, ?, ?, ?, ?, ?, ?)",
            tenant, id, candidate, version, event, actor, java.sql.Timestamp.from(Instant.parse("2026-10-15T00:00:00Z"))
        );
        return id;
    }
}
