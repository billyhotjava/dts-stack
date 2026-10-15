package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelSpecReader;
import com.yuzhi.dts.platform.service.modeling.ModelSpecSnapshotCodec;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ModelSpecHistoricalDomainIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = postgres();

    private ModelSpecRepository repository;
    private ModelSpecReader reader;
    private JdbcTemplate jdbc;
    private ObjectMapper mapper;

    private static PostgreSQLContainer<?> postgres() {
        var container = new PostgreSQLContainer<>(System.getProperty("dts.test.postgres.image", "postgres:17.6"));
        if (Boolean.getBoolean("dts.test.postgres.unrestricted")) {
            container.withCreateContainerCmdModifier(command -> command.getHostConfig().withSecurityOpts(List.of("seccomp=unconfined")));
        }
        return container;
    }

    @BeforeEach
    void prepareReadLedger() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        mapper = new ObjectMapper().findAndRegisterModules();
        repository = new ModelSpecRepository(jdbc, mapper);
        reader = new ModelSpecReader(repository, new ModelSpecSnapshotCodec(mapper));
        jdbc.execute("drop schema public cascade; create schema public");
        // The current head owns its mutable domain; immutable revisions already carry theirs in snapshot_json.
        jdbc.execute("""
            create table modeling_model_spec (
                id uuid primary key, tenant_id text not null, plan_id uuid not null, domain_id uuid not null,
                contract_version integer not null, status text not null, revision integer not null,
                current_checksum text not null, idempotency_key text, idempotency_request_hash text,
                idempotency_response_snapshot jsonb, created_date timestamptz, last_modified_date timestamptz, name text
            );
            create table modeling_model_spec_revision (
                id uuid primary key, model_spec_id uuid not null, tenant_id text not null,
                contract_version integer not null, status text not null, revision integer not null,
                content_checksum text not null, snapshot_json jsonb not null,
                created_date timestamptz, last_modified_date timestamptz,
                unique (tenant_id, model_spec_id, revision)
            );
            create table modeling_data_mart (id uuid primary key, tenant_id text not null, status text not null);
            create table modeling_subject_domain (id uuid primary key, tenant_id text not null, mart_id uuid, status text not null);
            create table sprint64_business_process (id uuid primary key, domain_id uuid, confirmed boolean not null);
            """);
    }

    @Test
    void historicalRevisionsKeepTheirOwnDomainAfterTheDraftHeadMoves() {
        Fixture fixture = reassignedDraft();
        var first = new ModelRevisionRef(fixture.modelId(), 1);
        var second = new ModelRevisionRef(fixture.modelId(), 2);

        assertThat(reader.get(fixture.tenant(), fixture.modelId()).domainId()).isEqualTo(fixture.newDomain());
        assertThat(reader.revision(fixture.tenant(), first).domainId()).isEqualTo(fixture.oldDomain());
        assertThat(reader.revision(fixture.tenant(), second).domainId()).isEqualTo(fixture.newDomain());
        assertThat(repository.findRevision(fixture.tenant(), fixture.modelId(), 1).orElseThrow().currentSnapshot())
            .isEqualTo(fixture.originalSnapshot());
        assertThat(repository.findRevision(fixture.tenant(), fixture.modelId(), 1).orElseThrow().revisionChecksum())
            .isEqualTo(fixture.originalChecksum());

        var closure = repository.findInputClosure(fixture.tenant(), List.of(first));
        assertThat(closure).singleElement().extracting(ModelSpecRepository.StoredModelSpec::domainId)
            .isEqualTo(fixture.oldDomain());
        assertThat(reader.readForRelationshipGraph(closure)).singleElement().extracting(ModelSpecView::domainId)
            .isEqualTo(fixture.oldDomain());
        assertThat(repository.findRevision("another-tenant", fixture.modelId(), 1)).isEmpty();
        assertThat(repository.findInputClosure("another-tenant", List.of(first))).isEmpty();
    }

    @Test
    void revisionGraphVisibilityUsesThePinnedDomainRatherThanTheCurrentHeadDomain() {
        Fixture fixture = reassignedDraft();
        var first = new ModelRevisionRef(fixture.modelId(), 1);
        var second = new ModelRevisionRef(fixture.modelId(), 2);
        var references = List.of(first, second);

        var oldVisible = repository.listRevisionsForRelationshipGraph(fixture.tenant(), references, Set.of(fixture.oldDomain()), 10);
        assertThat(oldVisible).singleElement().satisfies(row -> {
            assertThat(row.revision()).isEqualTo(1);
            assertThat(row.domainId()).isEqualTo(fixture.oldDomain());
        });
        var newVisible = repository.listRevisionsForRelationshipGraph(fixture.tenant(), references, Set.of(fixture.newDomain()), 10);
        assertThat(newVisible).singleElement().satisfies(row -> {
            assertThat(row.revision()).isEqualTo(2);
            assertThat(row.domainId()).isEqualTo(fixture.newDomain());
        });
        assertThat(repository.listRevisionsForRelationshipGraph(fixture.tenant(), List.of(first), Set.of(fixture.newDomain()), 10)).isEmpty();
        assertThat(repository.listRevisionsForRelationshipGraph("another-tenant", references, Set.of(fixture.oldDomain(), fixture.newDomain()), 10)).isEmpty();
        assertThat(repository.listRevisionsForRelationshipGraph(fixture.tenant(), references, Set.of(), 10)).isEmpty();
        assertThat(repository.listCurrentForRelationshipGraph(fixture.tenant(), fixture.planId(), Set.of(fixture.oldDomain()), 10)).isEmpty();
        assertThat(repository.listCurrentForRelationshipGraph(fixture.tenant(), fixture.planId(), Set.of(fixture.newDomain()), 10))
            .singleElement().extracting(ModelSpecRepository.StoredModelSpec::revision).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"name", "domainId", "planId", "id", "revision"})
    void movingTheHeadDoesNotMakeTamperedHistoricalSnapshotsTrustworthy(String field) {
        Fixture fixture = reassignedDraft();
        String value = switch (field) {
            case "name" -> "\"tampered\"";
            case "revision" -> "99";
            default -> "\"" + UUID.randomUUID() + "\"";
        };
        jdbc.update("update modeling_model_spec_revision set snapshot_json = jsonb_set(snapshot_json, array[?]::text[], cast(? as jsonb)) where tenant_id = ? and model_spec_id = ? and revision = 1",
            field, value, fixture.tenant(), fixture.modelId());
        assertThatThrownBy(() -> reader.revision(fixture.tenant(), new ModelRevisionRef(fixture.modelId(), 1)))
            .isInstanceOf(ModelSpecException.class)
            .extracting(error -> ((ModelSpecException) error).code()).isEqualTo("MODEL_SPEC_SNAPSHOT_INVALID");
    }

    @Test
    void draftReferenceExistenceStillRejectsForeignTenantsMissingAndUnavailableObjects() {
        UUID mart = UUID.randomUUID();
        UUID foreignMart = UUID.randomUUID();
        UUID retiredMart = UUID.randomUUID();
        UUID subject = UUID.randomUUID();
        UUID foreignSubject = UUID.randomUUID();
        UUID retiredSubject = UUID.randomUUID();
        UUID process = UUID.randomUUID();
        UUID unconfirmedProcess = UUID.randomUUID();
        UUID domain = UUID.randomUUID();
        jdbc.update("insert into modeling_data_mart values (?, 'tenant-a', 'CURRENT'), (?, 'tenant-b', 'CURRENT'), (?, 'tenant-a', 'RETIRED')",
            mart, foreignMart, retiredMart);
        jdbc.update("insert into modeling_subject_domain values (?, 'tenant-a', ?, 'CURRENT'), (?, 'tenant-b', ?, 'CURRENT'), (?, 'tenant-a', ?, 'RETIRED')",
            subject, mart, foreignSubject, foreignMart, retiredSubject, mart);
        jdbc.update("insert into sprint64_business_process values (?, ?, true), (?, ?, false)", process, domain, unconfirmedProcess, domain);

        assertThat(repository.hasCurrentDataMartReference("tenant-a", mart)).isTrue();
        assertThat(repository.hasCurrentDataMartReference("tenant-a", foreignMart)).isFalse();
        assertThat(repository.hasCurrentDataMartReference("tenant-a", retiredMart)).isFalse();
        assertThat(repository.hasCurrentDataMartReference("tenant-a", UUID.randomUUID())).isFalse();
        assertThat(repository.hasCurrentSubjectDomainReference("tenant-a", subject)).isTrue();
        assertThat(repository.hasCurrentSubjectDomainReference("tenant-a", foreignSubject)).isFalse();
        assertThat(repository.hasCurrentSubjectDomainReference("tenant-a", retiredSubject)).isFalse();
        assertThat(repository.hasCurrentSubjectDomainReference("tenant-a", UUID.randomUUID())).isFalse();
        assertThat(repository.findConfirmedBusinessProcessDomain(process)).contains(domain);
        assertThat(repository.findConfirmedBusinessProcessDomain(unconfirmedProcess)).isEmpty();
        assertThat(repository.findConfirmedBusinessProcessDomain(UUID.randomUUID())).isEmpty();
    }

    private Fixture reassignedDraft() {
        String tenant = "historical-domain-it-" + UUID.randomUUID();
        UUID plan = UUID.randomUUID();
        UUID oldDomain = UUID.randomUUID();
        UUID newDomain = UUID.randomUUID();
        var codec = new ModelSpecSnapshotCodec(mapper);
        var create = new CreateModelSpecCommand(
            plan, oldDomain, ModelType.FACT, Layer.DWD, "historical_domain_model", null,
            ImplementationMode.DESIGNER_GENERATED, "table", null, null,
            new Grain("one row per id", List.of("id")), null, null,
            List.of(new ModelField("id", "varchar", false, null, FieldRole.KEY, null)),
            List.of(), List.of(), List.of(), List.of(), List.of(), null, "historical-domain-create"
        );
        Instant now = Instant.parse("2026-10-15T00:00:00Z");
        ModelSpecView first = codec.toCreatedView(UUID.randomUUID(), create, now);
        String firstJson = codec.write(first);
        jdbc.update("""
            insert into modeling_model_spec (id, tenant_id, plan_id, domain_id, contract_version, status, revision,
                current_checksum, idempotency_key, idempotency_request_hash, idempotency_response_snapshot,
                created_date, last_modified_date, name)
            values (?, ?, ?, ?, 2, 'DRAFT', 1, ?, ?, ?, cast(? as jsonb), current_timestamp, current_timestamp, ?)
            """, first.id(), tenant, plan, oldDomain, first.checksum(), create.idempotencyKey(), codec.requestHash(create), firstJson, first.name());
        persistRevision(tenant, first, firstJson);
        String originalSnapshot = repository.findRevision(tenant, first.id(), 1).orElseThrow().currentSnapshot();
        var update = new UpdateModelSpecCommand(
            plan, newDomain, create.modelType(), create.layer(), create.name(), create.description(),
            create.implementationMode(), create.materialization(), create.businessActivityRef(), create.consumptionScenario(),
            create.grain(), create.factShape(), create.timeSemantics(), create.fields(), create.sourceRefs(),
            create.dependsOn(), create.dimensionRefs(), create.metricRefs(), create.standardBindings(), create.generationStrategy()
        );
        ModelSpecView second = codec.toUpdatedView(first, update, 2, now.plusSeconds(60));
        String secondJson = codec.write(second);
        assertThat(jdbc.update("update modeling_model_spec set domain_id = ?, revision = 2, current_checksum = ? where tenant_id = ? and id = ? and revision = 1 and current_checksum = ?",
            newDomain, second.checksum(), tenant, first.id(), first.checksum())).isEqualTo(1);
        persistRevision(tenant, second, secondJson);
        return new Fixture(tenant, plan, first.id(), oldDomain, newDomain, originalSnapshot, first.checksum());
    }

    private void persistRevision(String tenant, ModelSpecView model, String snapshot) {
        jdbc.update("""
            insert into modeling_model_spec_revision (id, model_spec_id, tenant_id, contract_version, status,
                revision, content_checksum, snapshot_json, created_date, last_modified_date)
            values (?, ?, ?, 2, ?, ?, ?, cast(? as jsonb), current_timestamp, current_timestamp)
            """, UUID.randomUUID(), model.id(), tenant, model.status().name(), model.revision(), model.checksum(), snapshot);
    }

    private record Fixture(String tenant, UUID planId, UUID modelId, UUID oldDomain, UUID newDomain, String originalSnapshot, String originalChecksum) {}
}
