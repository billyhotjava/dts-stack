package com.yuzhi.dts.platform.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.CatalogFeatureProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogColumnSchema;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogTableSchema;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.catalog.*;
import com.yuzhi.dts.platform.repository.infra.InfraSchemaDiscoverCacheRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.catalog.*;
import com.yuzhi.dts.platform.service.modeling.GovernedStandardReadPort;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** S10DC-401: harvest the same physical table twice, then check publication identity. */
@Testcontainers
class CatalogPhysicalIdentityRegressionIT {
    private static final UUID SOURCE = UUID.fromString("a0000000-0000-0000-0000-000000000001");
    private static final String TABLE = "pjm_identity_probe";
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = postgres();

    private final List<CatalogDataset> assets = new ArrayList<>();
    private final List<CatalogTableSchema> tables = new ArrayList<>();
    private final List<CatalogColumnSchema> columns = new ArrayList<>();
    private CatalogDatasetRepository datasets;
    private CatalogTableSchemaRepository tableRepository;
    private CatalogColumnSchemaRepository columnRepository;
    private InfraDataSourceRepository sources;
    private InfraDataSource source;
    private DriverManagerDataSource dataSource;
    private final ObjectMapper mapper = new ObjectMapper();

    private static PostgreSQLContainer<?> postgres() {
        PostgreSQLContainer<?> fixture = new PostgreSQLContainer<>(System.getProperty("dts.test.postgres.image", "postgres:17.6"))
            .withDatabaseName("catalog_identity_it").withUsername("identity_test").withPassword("identity_test");
        if (Boolean.getBoolean("dts.test.postgres.unrestricted")) {
            fixture.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withSecurityOpts(List.of("seccomp=unconfined")));
        }
        return fixture;
    }

    @BeforeEach
    void setUp() {
        dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("drop table if exists public." + TABLE);
        jdbc.execute("create table public." + TABLE + " (id integer, remark varchar(128))");
        source = new InfraDataSource();
        source.setId(SOURCE); source.setType("POSTGRES"); source.setStatus("ACTIVE");
        source.setJdbcUrl(POSTGRES.getJdbcUrl()); source.setUsername(POSTGRES.getUsername());
        source.setProps("{\"schemas\":[\"public\"],\"tablePattern\":\"" + TABLE + "\",\"catalogCleanupStale\":false}");
        sources = mock(InfraDataSourceRepository.class);
        when(sources.findFirstByTypeIgnoreCaseAndStatusIgnoreCase("POSTGRES", "ACTIVE")).thenReturn(Optional.of(source));
        datasets = mock(CatalogDatasetRepository.class, CALLS_REAL_METHODS);
        when(datasets.findByHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase("public", TABLE)).thenAnswer(call -> List.copyOf(assets));
        when(datasets.findFirstBySourceIdAndHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(SOURCE, "public", TABLE))
            .thenAnswer(call -> assets.stream().filter(asset -> SOURCE.equals(asset.getSourceId())).findFirst());
        when(datasets.save(any(CatalogDataset.class))).thenAnswer(call -> {
            CatalogDataset asset = call.getArgument(0);
            if (asset.getId() == null) asset.setId(UUID.randomUUID());
            if (assets.stream().noneMatch(current -> current.getId().equals(asset.getId()))) assets.add(asset);
            return asset;
        });
        tableRepository = mock(CatalogTableSchemaRepository.class);
        when(tableRepository.findFirstByDatasetAndNameIgnoreCase(any(), eq(TABLE))).thenAnswer(call -> {
            CatalogDataset asset = call.getArgument(0);
            return tables.stream().filter(table -> table.getDataset().getId().equals(asset.getId())).findFirst();
        });
        when(tableRepository.save(any(CatalogTableSchema.class))).thenAnswer(call -> {
            CatalogTableSchema table = call.getArgument(0);
            if (table.getId() == null) { table.setId(UUID.randomUUID()); tables.add(table); }
            return table;
        });
        columnRepository = mock(CatalogColumnSchemaRepository.class);
        when(columnRepository.findByTable(any())).thenAnswer(call -> {
            CatalogTableSchema table = call.getArgument(0);
            return columns.stream().filter(column -> column.getTable().getId().equals(table.getId())).toList();
        });
        when(columnRepository.save(any(CatalogColumnSchema.class))).thenAnswer(call -> {
            CatalogColumnSchema column = call.getArgument(0);
            if (column.getId() == null) { column.setId(UUID.randomUUID()); columns.add(column); }
            return column;
        });
    }

    @Test
    void postgresHarvestReusesTheLegacyIdentityAndPublicationRemainsUnambiguous() {
        CatalogDataset legacy = asset(null);
        assets.add(legacy);
        var service = postgresService();
        assertThat(service.synchronize().datasetsCreated()).isZero();
        assertThat(service.synchronize().datasetsCreated()).isZero();
        assertIdentityPreserved(legacy);
    }

    @Test
    void jdbcHarvestReusesTheLegacyIdentityAndPublicationRemainsUnambiguous() {
        CatalogDataset legacy = asset(null);
        assets.add(legacy);
        var service = jdbcService();
        var first = service.synchronize(source, null, false);
        assertThat(first.status()).isEqualTo("SUCCESS");
        assertThat(first.datasetsCreated()).isZero();
        assertThat(service.synchronize(source, null, false).datasetsCreated()).isZero();
        assertIdentityPreserved(legacy);
    }

    @Test
    void postgresHarvestRejectsTwoClaimsBeforeWritingEitherAsset() {
        CatalogDataset bound = asset(SOURCE);
        CatalogDataset legacy = asset(null);
        assets.addAll(List.of(bound, legacy));
        assertThatThrownBy(() -> postgresService().synchronize())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("CATALOG_DATASET_PHYSICAL_LOCATOR_AMBIGUOUS")
            .hasMessageContaining(bound.getId().toString(), legacy.getId().toString());
        assertThat(tables).isEmpty();
        assertThat(legacy.getSourceId()).isNull();
    }

    @Test
    void jdbcHarvestReportsDuplicateClaimsWithoutWritingAnAsset() {
        CatalogDataset bound = asset(SOURCE);
        CatalogDataset legacy = asset(null);
        assets.addAll(List.of(bound, legacy));
        var result = jdbcService().synchronize(source, null, false);
        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(tables).isEmpty();
        assertThat(legacy.getSourceId()).isNull();
    }

    @Test
    void postgresStrictHarvestPublishesCapturedColumnsOnlyAfterApproval() throws Exception {
        CatalogDataset legacy = asset(null);
        assets.add(legacy);
        var service = postgresService();
        var approvals = mock(MetadataStagingApprovalService.class);
        service.configureMetadataApproval(approvals, mapper);
        when(approvals.isApprovalRequired()).thenReturn(true);

        var result = service.synchronize();

        assertThat(result.tablesDiscovered()).isEqualTo(1);
        assertThat(tables).isEmpty();
        assertThat(columns).isEmpty();
        assertThat(legacy.getSourceId()).isNull();
        var captured = org.mockito.ArgumentCaptor.forClass(Object.class);
        org.mockito.Mockito.verify(approvals).stageSnapshot(
            eq("POSTGRES_SNAPSHOT"), eq(SOURCE.toString()), eq("PostgreSQL public"), any(), captured.capture(), eq("system")
        );

        // A source change after collection must not be published by approving the previous snapshot.
        new JdbcTemplate(dataSource).execute("alter table public." + TABLE + " add column changed_after_collection integer");
        Object snapshot = mapper.readValue(mapper.writeValueAsString(captured.getValue()), Object.class);
        service.publishMetadataSnapshot(new com.yuzhi.dts.platform.domain.catalog.CatalogMetadataStaging(), snapshot);

        assertIdentityPreserved(legacy);
        assertThat(columns).extracting(CatalogColumnSchema::getName).containsExactlyInAnyOrder("id", "remark");
    }

    @Test
    void explicitlyDifferentSourcesRemainSeparate() {
        CatalogDataset other = asset(UUID.fromString("b0000000-0000-0000-0000-000000000001"));
        assets.add(other);
        assertThat(postgresService().synchronize().datasetsCreated()).isEqualTo(1);
        assertThat(assets).hasSize(2);
        assertThat(other.getSourceId()).isEqualTo(UUID.fromString("b0000000-0000-0000-0000-000000000001"));
    }

    @Test
    void strictJdbcHarvestPublishesOnlyTheSelectedSnapshot() {
        JdbcCatalogSyncService service = jdbcService();
        var approvals = jdbcApprovals(service);
        UUID firstRun = UUID.randomUUID();

        assertThat(service.synchronize(source, firstRun, false).status()).isEqualTo("SUCCESS");
        var first = service.consumeStagedBatch(firstRun);
        assertThat(first.getStatus()).isEqualTo("PENDING");
        assertThat(assets).isEmpty();
        assertThat(tables).isEmpty();
        assertThat(columns).isEmpty();

        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("alter table public." + TABLE + " add column late_after_scan numeric");
        approvals.approve(first.getId(), null, "reviewer");
        assertThat(assets).singleElement().satisfies(asset -> assertThat(asset.getEnabled()).isTrue());
        assertThat(columns).extracting(CatalogColumnSchema::getName).containsExactlyInAnyOrder("id", "remark");

        UUID nextRun = UUID.randomUUID();
        service.synchronize(source, nextRun, false);
        var next = service.consumeStagedBatch(nextRun);
        assertThat(next.getStatus()).isEqualTo("PENDING");
        assertThat(columns).extracting(CatalogColumnSchema::getName).doesNotContain("late_after_scan");

        UUID duplicateRun = UUID.randomUUID();
        service.synchronize(source, duplicateRun, false);
        assertThat(service.consumeStagedBatch(duplicateRun).getId()).isEqualTo(next.getId());

        approvals.reject(next.getId(), null, "reviewer");
        assertThat(columns).extracting(CatalogColumnSchema::getName).doesNotContain("late_after_scan");

        UUID approvedRun = UUID.randomUUID();
        service.synchronize(source, approvedRun, false);
        approvals.approve(service.consumeStagedBatch(approvedRun).getId(), null, "reviewer");
        assertThat(columns).extracting(CatalogColumnSchema::getName).containsExactlyInAnyOrder("id", "remark", "late_after_scan");

        UUID unchangedRun = UUID.randomUUID();
        service.synchronize(source, unchangedRun, false);
        assertThat(service.consumeStagedBatch(unchangedRun)).isNull();
    }

    @Test
    void strictJdbcHarvestKeepsFailedAndSupersededBatchesPending() {
        JdbcCatalogSyncService service = jdbcService();
        var approvals = jdbcApprovals(service);
        UUID oldRun = UUID.randomUUID();
        service.synchronize(source, oldRun, false);
        var older = service.consumeStagedBatch(oldRun);

        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("alter table public." + TABLE + " add column new_col integer");
        UUID newerRun = UUID.randomUUID();
        service.synchronize(source, newerRun, false);
        var newer = service.consumeStagedBatch(newerRun);
        org.mockito.Mockito.doThrow(new IllegalStateException("catalog unavailable")).when(tableRepository)
            .save(any(CatalogTableSchema.class));
        assertThatThrownBy(() -> approvals.approve(newer.getId(), null, "reviewer"))
            .hasMessage("catalog unavailable");
        assertThat(newer.getStatus()).isEqualTo("PENDING");

        // Persistence in this fixture is mocked; clear the first failed write to
        // represent the enclosing production transaction's rollback.
        assets.clear();
        org.mockito.Mockito.doAnswer(call -> {
            CatalogTableSchema table = call.getArgument(0);
            if (table.getId() == null) { table.setId(UUID.randomUUID()); tables.add(table); }
            return table;
        }).when(tableRepository).save(any(CatalogTableSchema.class));
        approvals.approve(newer.getId(), null, "reviewer");
        assertThatThrownBy(() -> approvals.approve(older.getId(), null, "reviewer"))
            .hasMessageContaining("重新采集");
        assertThat(older.getStatus()).isEqualTo("PENDING");
        assertThat(columns).extracting(CatalogColumnSchema::getName).contains("new_col");
    }

    private MetadataStagingApprovalService jdbcApprovals(JdbcCatalogSyncService jdbc) {
        var stagedBatches = new java.util.HashMap<UUID, com.yuzhi.dts.platform.domain.catalog.CatalogMetadataStaging>();
        CatalogMetadataStagingRepository staging = mock(CatalogMetadataStagingRepository.class);
        when(staging.save(any())).thenAnswer(call -> {
            var batch = call.getArgument(0, com.yuzhi.dts.platform.domain.catalog.CatalogMetadataStaging.class);
            stagedBatches.put(batch.getId(), batch);
            return batch;
        });
        when(staging.findForDecisionById(any())).thenAnswer(call -> Optional.ofNullable(stagedBatches.get(call.getArgument(0))));
        when(staging.findFirstBySourceTypeAndSourceIdAndStatusAndPayloadJson(any(), any(), any(), any()))
            .thenAnswer(call -> stagedBatches.values().stream()
                .filter(batch -> batch.getStatus().equals(call.getArgument(2)) && batch.getPayloadJson().equals(call.getArgument(3)))
                .findFirst());
        var approvals = new MetadataStagingApprovalService(
            staging,
            datasets,
            new com.yuzhi.dts.platform.config.GovernanceProperties(),
            mock(com.yuzhi.dts.platform.service.audit.AuditService.class),
            mapper
        );
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<CatalogMetadataSnapshotPublisher> publishers =
            mock(org.springframework.beans.factory.ObjectProvider.class);
        when(publishers.stream()).thenAnswer(call -> java.util.stream.Stream.of(jdbc));
        org.springframework.test.util.ReflectionTestUtils.setField(approvals, "snapshotPublishers", publishers);
        jdbc.setMetadataStagingApprovalService(approvals);
        return approvals;
    }

    private void assertIdentityPreserved(CatalogDataset legacy) {
        assertThat(assets).containsExactly(legacy);
        assertThat(legacy.getSourceId()).isEqualTo(SOURCE);
        assertThat(legacy.getOwner()).isEqualTo("legacy-owner");
        assertThat(legacy.getOwnerDept()).isEqualTo("D-LEGACY");
        assertThat(legacy.getClassification()).isEqualTo("INTERNAL");
        assertThat(tables).hasSize(1);
        AccessChecker access = mock(AccessChecker.class);
        when(access.canPerform(any(CatalogDataset.class), any())).thenReturn(true);
        assertThat(new CatalogPublicationPolicyAdapter(datasets, access).authorizeUpsert(SOURCE, "public", TABLE).allowed()).isTrue();
    }

    private CatalogDataset asset(UUID sourceId) {
        CatalogDataset asset = new CatalogDataset(); asset.setId(UUID.randomUUID());
        asset.setSourceId(sourceId); asset.setHiveDatabase("public"); asset.setHiveTable(TABLE);
        asset.setType("POSTGRES"); asset.setName(TABLE); asset.setOwner("legacy-owner");
        asset.setOwnerDept("D-LEGACY"); asset.setClassification("INTERNAL");
        asset.setEnabled(true); asset.setLifecycleStatus("ACTIVE");
        return asset;
    }

    private PostgresCatalogSyncService postgresService() {
        CatalogFeatureProperties properties = new CatalogFeatureProperties(); properties.setPostgresSchema("public");
        return new PostgresCatalogSyncService(sources, datasets, tableRepository, columnRepository, properties, dataSource,
            mock(CatalogAutoLineageService.class), mock(CatalogSchemaDriftEventRepository.class), new SchemaDriftDetector(mapper),
            new CatalogColumnSyncService(columnRepository, mock(GovernedStandardReadPort.class)), (a,b,c,d) -> Optional.of(Set.of()));
    }

    private JdbcCatalogSyncService jdbcService() {
        InfraSecretService secrets = mock(InfraSecretService.class);
        when(secrets.readSecrets(source)).thenReturn(Map.of("password", POSTGRES.getPassword()));
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any(TransactionDefinition.class))).thenReturn(new SimpleTransactionStatus());
        CatalogClassificationService classifications = mock(CatalogClassificationService.class);
        when(classifications.sealOrRaise(any(CatalogClassificationService.SealCommand.class))).thenAnswer(call -> {
            CatalogClassificationService.SealCommand command = call.getArgument(0);
            var snapshot = new com.yuzhi.dts.platform.domain.catalog.CatalogClassificationSnapshot();
            snapshot.setEffectiveLevel(com.yuzhi.dts.common.security.SecurityLevelCatalog.maxDataCode(command.declaredLevel(), command.detectedLevel(), command.manualFloor(), com.yuzhi.dts.common.security.SecurityLevelCatalog.maxDataCode(command.upstreamLevels())));
            return snapshot;
        });
        return new JdbcCatalogSyncService(sources, secrets, mock(HiveConnectionService.class), mapper, datasets,
            tableRepository, columnRepository, mock(CatalogAutoLineageService.class), mock(CatalogSchemaDriftEventRepository.class),
            new SchemaDriftDetector(mapper), mock(InfraSchemaDiscoverCacheRepository.class), classifications,
            new CatalogColumnSyncService(columnRepository, mock(GovernedStandardReadPort.class)), (a,b,c,d) -> Optional.of(Set.of()),
            mock(CatalogPhysicalDatasetObservationAdapter.class), transactions);
    }
}
