package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.catalog.CatalogOwnerDirectory;
import com.yuzhi.dts.platform.service.modeling.ModelExecutionTargetCatalogResolver.ResolvedCatalogTarget;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryAuditView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Layer;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationEvidenceRepository.PublicationEntryEvidence;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class CandidatePublicationOwnershipPostgresTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withCreateContainerCmdModifier(command -> {
            if ("true".equals(System.getenv("DTS_TESTCONTAINERS_LEGACY_SECCOMP"))) {
                command.getHostConfig().withSecurityOpts(java.util.List.of("seccomp=unconfined"));
            }
        });
    private JdbcTemplate jdbc;
    private CandidatePublicationRepository repository;
    private CatalogOwnerDirectory directory;
    private CandidateView candidate;
    private PublicationEntryEvidence observation;
    private ModelSpecView model;
    private final UUID sourceId = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-10-10T00:00:00Z");

    @BeforeEach void setup() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()));
        jdbc.execute("drop table if exists catalog_dataset");
        jdbc.execute("""
            create table catalog_dataset (
              id uuid primary key, name varchar(255), domain_id uuid, type varchar(32), source_id uuid,
              classification varchar(32), owner varchar(128), owner_dept varchar(64), hive_database varchar(255), hive_table varchar(255),
              tags text, description text, warehouse_layer varchar(32), enabled boolean, exposed_by varchar(32), lifecycle_status varchar(32),
              snapshot_time timestamp, created_by varchar(128), created_date timestamp, last_modified_by varchar(128), last_modified_date timestamp,
              version bigint not null default 0
            )
            """);
        directory = mock(CatalogOwnerDirectory.class);
        when(directory.creator("creator-id")).thenReturn(Optional.of(new CatalogOwnerDirectory.Assignment("gaoxin","1152")));
        repository = new CandidatePublicationRepository(jdbc, new ObjectMapper(), directory);
        candidate = mock(CandidateView.class);
        var audit = mock(DeliveryAuditView.class);
        when(audit.createdBy()).thenReturn("creator-id"); when(candidate.audit()).thenReturn(audit);
        when(candidate.tenantId()).thenReturn("test"); when(candidate.id()).thenReturn(UUID.randomUUID());
        model = mock(ModelSpecView.class);
        when(model.id()).thenReturn(UUID.randomUUID()); when(model.name()).thenReturn("owner regression");
        when(model.checksum()).thenReturn("a".repeat(64)); when(model.layer()).thenReturn(Layer.DWS);
        observation = mock(PublicationEntryEvidence.class);
        when(observation.implementationChecksum()).thenReturn("b".repeat(64));
        when(observation.dbtUniqueId()).thenReturn("model.test.owner_regression");
        when(observation.targetIdentifier()).thenReturn("owner_regression"); when(observation.identifier()).thenReturn("owner_regression");
        when(observation.adapter()).thenReturn("postgres"); when(observation.databaseName()).thenReturn("test");
        when(observation.schemaName()).thenReturn("public"); when(observation.dbtInvocationId()).thenReturn(UUID.randomUUID());
        when(observation.observedAt()).thenReturn(now);
    }
    private UUID register() {
        return repository.prepareQualityDataset(candidate,new ResolvedCatalogTarget("test",sourceId,"postgres"),observation,model,
            "INTERNAL","service:dts-platform-quality",now);
    }
    @Test void newPhysicalAssetsPersistHumanResponsibilityAndServiceAuditSeparately() {
        UUID id = register();
        assertThat(jdbc.queryForMap("select owner, owner_dept, created_by from catalog_dataset where id=?",id))
            .containsEntry("owner","gaoxin").containsEntry("owner_dept","1152").containsEntry("created_by","service:dts-platform-quality");
    }
    @Test void aLegacyNameAloneCannotTransferAnAssetToTheObservedSource() {
        UUID legacyId = UUID.randomUUID();
        jdbc.update("insert into catalog_dataset(id, hive_database, hive_table, owner) values (?, 'public', 'owner_regression', 'maintainer')", legacyId);
        assertThatThrownBy(this::register)
            .isInstanceOf(com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException.class)
            .hasMessageContaining("同名历史资产缺少数据源");
        assertThat(jdbc.queryForMap("select id, source_id, owner from catalog_dataset"))
            .containsEntry("id", legacyId).containsEntry("source_id", null).containsEntry("owner", "maintainer");
        jdbc.update("update catalog_dataset set source_id=? where id=?", sourceId, legacyId);
        assertThat(register()).isEqualTo(legacyId);
    }
    @Test void retriesPreserveMaintainedResponsibilityAndReuseOnePhysicalAsset() {
        UUID id = register();
        jdbc.update("update catalog_dataset set owner='xiezm',owner_dept='1153' where id=?",id);
        assertThat(register()).isEqualTo(id);
        assertThat(jdbc.queryForMap("select owner,owner_dept from catalog_dataset where id=?",id))
            .containsEntry("owner","xiezm").containsEntry("owner_dept","1153");
        assertThat(jdbc.queryForObject("select count(*) from catalog_dataset",Integer.class)).isEqualTo(1);
        verify(directory,times(1)).creator("creator-id");
    }
    @Test void anUnknownHumanCreatorDoesNotTurnTheServiceActorIntoAnOwner() {
        when(directory.creator("creator-id")).thenReturn(Optional.empty());
        UUID id = register();
        assertThat(jdbc.queryForMap("select owner,owner_dept,created_by from catalog_dataset where id=?",id))
            .containsEntry("owner",null).containsEntry("owner_dept",null).containsEntry("created_by","service:dts-platform-quality");
    }
    @Test void reconciliationPreservesBothExplicitClearsAndHistoricalServiceOwners() {
        UUID id = register();
        jdbc.update("update catalog_dataset set owner=null,owner_dept=null where id=?",id);
        register();
        assertThat(jdbc.queryForObject("select owner from catalog_dataset where id=?",String.class,id)).isNull();
        jdbc.update("update catalog_dataset set owner='service:dts-platform-quality' where id=?",id);
        register();
        assertThat(jdbc.queryForObject("select owner from catalog_dataset where id=?",String.class,id)).isEqualTo("service:dts-platform-quality");
    }
}
