package com.yuzhi.dts.platform.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.platform.domain.catalog.CatalogClassificationSnapshot;
import com.yuzhi.dts.platform.domain.catalog.CatalogColumnSchema;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogTableSchema;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.catalog.CatalogColumnSchemaRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogSchemaDriftEventRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.repository.infra.InfraSchemaDiscoverCacheRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.catalog.CatalogAutoLineageService;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationService;
import com.yuzhi.dts.platform.service.catalog.CatalogColumnSyncService;
import com.yuzhi.dts.platform.service.catalog.CatalogPhysicalDatasetObservationAdapter;
import com.yuzhi.dts.platform.service.catalog.SchemaDriftDetector;
import com.yuzhi.dts.platform.service.etl.IngestionLandingProvenanceResolver;
import com.yuzhi.dts.platform.service.etl.IngestionLandingProvenanceResolver.IngestionLandingProvenance;
import com.yuzhi.dts.platform.service.modeling.GovernedStandardReadPort;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * S10DC-169: a table landed by file ingestion and harvested afterwards by "立即采集" inherits the sealed
 * classification and the task creator/department instead of becoming an unclassified asset owned by the
 * lake connection account.
 */
@Testcontainers
@ExtendWith(MockitoExtension.class)
class JdbcCatalogSyncLandingProvenanceIT {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = postgresFixture();

    private static PostgreSQLContainer<?> postgresFixture() {
        PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(System.getProperty("dts.test.postgres.image", "postgres:18.4"))
            .withDatabaseName("landing_provenance_it")
            .withUsername("biadmin")
            .withPassword("landing_provenance_test");
        // Opt in only on a test host whose execution policy otherwise blocks the PostgreSQL fixture.
        if (Boolean.getBoolean("dts.test.postgres.unrestricted")) {
            postgres.withCreateContainerCmdModifier(command ->
                command.getHostConfig().withSecurityOpts(List.of("seccomp=unconfined")));
        }
        return postgres;
    }

    @Mock
    private InfraDataSourceRepository sourceRepository;

    @Mock
    private InfraSecretService secretService;

    @Mock
    private HiveConnectionService hiveConnectionService;

    @Mock
    private CatalogDatasetRepository datasetRepository;

    @Mock
    private CatalogTableSchemaRepository tableRepository;

    @Mock
    private CatalogColumnSchemaRepository columnRepository;

    @Mock
    private CatalogAutoLineageService autoLineageService;

    @Mock
    private CatalogSchemaDriftEventRepository driftEventRepository;

    @Mock
    private InfraSchemaDiscoverCacheRepository discoverCacheRepository;

    @Mock
    private CatalogClassificationService classificationService;

    @Mock
    private CatalogPhysicalDatasetObservationAdapter assetObservation;

    @Mock
    private IngestionLandingProvenanceResolver landingProvenance;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String tableName = "ods_pjm_node_plan_import";

    @BeforeEach
    void createLandedTable() throws Exception {
        try (
            Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
            Statement statement = connection.createStatement()
        ) {
            statement.execute("create table public." + tableName + " (plan_code varchar(32), remark varchar(128))");
        }
    }

    @AfterEach
    void dropLandedTable() throws Exception {
        try (
            Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
            Statement statement = connection.createStatement()
        ) {
            statement.execute("drop table if exists public." + tableName);
        }
    }

    @Test
    void harvestedLandingTableInheritsSealedClassificationCreatorAndDepartment() {
        InfraDataSource lake = lake();
        when(secretService.readSecrets(lake)).thenReturn(Map.of("password", POSTGRES.getPassword()));
        when(landingProvenance.resolve(lake.getId(), "public", tableName)).thenReturn(
            Optional.of(new IngestionLandingProvenance("INTERNAL", Map.of("plan_code", "SECRET"), "xiezm", "D-INFO"))
        );
        when(datasetRepository.findUniqueByPhysicalLocator(lake.getId(), "public", tableName))
            .thenReturn(Optional.empty());
        when(datasetRepository.save(any(CatalogDataset.class))).thenAnswer(invocation -> {
            CatalogDataset dataset = invocation.getArgument(0);
            if (dataset.getId() == null) {
                dataset.setId(UUID.randomUUID());
            }
            return dataset;
        });
        when(tableRepository.findFirstByDatasetAndNameIgnoreCase(any(CatalogDataset.class), eq(tableName))).thenReturn(Optional.empty());
        when(tableRepository.save(any(CatalogTableSchema.class))).thenAnswer(invocation -> {
            CatalogTableSchema table = invocation.getArgument(0);
            if (table.getId() == null) {
                table.setId(UUID.randomUUID());
            }
            return table;
        });
        List<CatalogColumnSchema> columns = new ArrayList<>();
        when(columnRepository.findByTable(any(CatalogTableSchema.class))).thenAnswer(invocation -> List.copyOf(columns));
        when(columnRepository.save(any(CatalogColumnSchema.class))).thenAnswer(invocation -> {
            CatalogColumnSchema column = invocation.getArgument(0);
            if (column.getId() == null) {
                column.setId(UUID.randomUUID());
                columns.add(column);
            }
            return column;
        });
        when(classificationService.sealOrRaise(any(CatalogClassificationService.SealCommand.class)))
            .thenAnswer(invocation -> snapshot(invocation.getArgument(0)));

        JdbcCatalogSyncService service = service();
        service.setLandingProvenance(landingProvenance);
        JdbcCatalogSyncService.JdbcSyncResult result = service.synchronize(lake, null, Boolean.FALSE);

        assertThat(result.status()).isEqualTo("SUCCESS");
        assertThat(result.datasetsCreated()).isEqualTo(1);
        assertThat(result.columnsImported()).isEqualTo(2);

        ArgumentCaptor<CatalogDataset> saved = ArgumentCaptor.forClass(CatalogDataset.class);
        org.mockito.Mockito.verify(datasetRepository, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        CatalogDataset dataset = saved.getAllValues().get(saved.getAllValues().size() - 1);
        assertThat(dataset.getOwner()).isEqualTo("xiezm");
        assertThat(dataset.getOwnerDept()).isEqualTo("D-INFO");
        assertThat(dataset.getClassification()).isEqualTo("SECRET");
        assertThat(dataset.getTags()).contains("dts-managed-copy");

        ArgumentCaptor<CatalogClassificationService.SealCommand> commands =
            ArgumentCaptor.forClass(CatalogClassificationService.SealCommand.class);
        org.mockito.Mockito.verify(classificationService, org.mockito.Mockito.atLeast(3)).sealOrRaise(commands.capture());
        CatalogClassificationService.SealCommand asset = commands
            .getAllValues()
            .stream()
            .filter(command -> "ASSET".equals(command.subjectType()))
            .findFirst()
            .orElseThrow();
        assertThat(asset.declaredLevel()).isEqualTo("INTERNAL");
        assertThat(columnLevel(commands.getAllValues(), "plan_code")).isEqualTo("SECRET");
        assertThat(columnLevel(commands.getAllValues(), "remark")).isEqualTo("INTERNAL");
    }

    @Test
    void tablesWithoutLandingProvenanceKeepTheConnectionAccountPlaceholder() {
        InfraDataSource lake = lake();
        when(secretService.readSecrets(lake)).thenReturn(Map.of("password", POSTGRES.getPassword()));
        when(landingProvenance.resolve(lake.getId(), "public", tableName)).thenReturn(Optional.empty());
        when(datasetRepository.findUniqueByPhysicalLocator(lake.getId(), "public", tableName))
            .thenReturn(Optional.empty());
        when(datasetRepository.save(any(CatalogDataset.class))).thenAnswer(invocation -> {
            CatalogDataset dataset = invocation.getArgument(0);
            if (dataset.getId() == null) {
                dataset.setId(UUID.randomUUID());
            }
            return dataset;
        });
        when(tableRepository.findFirstByDatasetAndNameIgnoreCase(any(CatalogDataset.class), eq(tableName))).thenReturn(Optional.empty());
        when(tableRepository.save(any(CatalogTableSchema.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(columnRepository.findByTable(any())).thenReturn(List.of());
        when(columnRepository.save(any(CatalogColumnSchema.class))).thenAnswer(invocation -> invocation.getArgument(0));

        JdbcCatalogSyncService service = service();
        service.setLandingProvenance(landingProvenance);
        service.synchronize(lake, null, Boolean.FALSE);

        ArgumentCaptor<CatalogDataset> saved = ArgumentCaptor.forClass(CatalogDataset.class);
        org.mockito.Mockito.verify(datasetRepository, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        CatalogDataset dataset = saved.getAllValues().get(saved.getAllValues().size() - 1);
        assertThat(dataset.getOwner()).isEqualTo("biadmin");
        assertThat(dataset.getOwnerDept()).isNull();
        assertThat(dataset.getClassification()).isNull();
        assertThat(dataset.getTags()).satisfiesAnyOf(
            tags -> assertThat(tags).isNull(),
            tags -> assertThat(tags).doesNotContain("dts-managed-copy")
        );
    }

    @Test
    void successfulFileLandingPublishesOnlyItsPhysicalTableAndSealsSecretColumns() throws Exception {
        InfraDataSource lake = lake();
        lake.setProps("{\"schemas\":[\"other_schema\"],\"tablePattern\":\"%\",\"catalogCleanupStale\":true}");
        prepareLandingPersistence(lake, false);
        String neighbor = tableName.replace('_', 'x');
        try (Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("create table public." + neighbor + " (unrelated integer)");
            try {
                var result = service().synchronizeLandingTable(lake, "public", tableName,
                    new IngestionLandingProvenance("SECRET", Map.of("plan_code", "SECRET"), "xiezm", "D-INFO"), List.of("plan_code", "remark"));
                assertThat(result.status()).isEqualTo("SUCCESS");
                assertThat(result.tablesDiscovered()).isEqualTo(1);
                assertThat(result.datasetsRemoved()).isZero();
                ArgumentCaptor<CatalogDataset> datasets = ArgumentCaptor.forClass(CatalogDataset.class);
                org.mockito.Mockito.verify(datasetRepository, org.mockito.Mockito.atLeastOnce()).save(datasets.capture());
                assertThat(datasets.getAllValues()).allSatisfy(dataset -> {
                    assertThat(dataset.getSourceId()).isEqualTo(lake.getId());
                    assertThat(dataset.getHiveTable()).isEqualTo(tableName);
                    assertThat(dataset.getClassification()).isEqualTo("SECRET");
                    assertThat(dataset.getTags()).contains("dts-managed-copy");
                });
                ArgumentCaptor<CatalogTableSchema> tables = ArgumentCaptor.forClass(CatalogTableSchema.class);
                org.mockito.Mockito.verify(tableRepository, org.mockito.Mockito.atLeastOnce()).save(tables.capture());
                assertThat(tables.getAllValues()).allSatisfy(table -> assertThat(table.getClassification()).isEqualTo("SECRET"));
                ArgumentCaptor<CatalogClassificationService.SealCommand> commands = ArgumentCaptor.forClass(CatalogClassificationService.SealCommand.class);
                org.mockito.Mockito.verify(classificationService, org.mockito.Mockito.atLeast(3)).sealOrRaise(commands.capture());
                assertThat(columnLevel(commands.getAllValues(), "plan_code")).isEqualTo("SECRET");
                assertThat(columnLevel(commands.getAllValues(), "remark")).isEqualTo("SECRET");
                assertThat(commands.getAllValues()).anySatisfy(command -> {
                    assertThat(command.subjectType()).isEqualTo("ASSET");
                    assertThat(command.declaredLevel()).isEqualTo("SECRET");
                    assertThat(command.subjectKey()).contains("source:" + lake.getId(), "/schema:public/table:" + tableName);
                });
                org.mockito.Mockito.verify(datasetRepository, org.mockito.Mockito.never()).findFirstByHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(any(), any());
                org.mockito.Mockito.verify(datasetRepository, org.mockito.Mockito.never()).findBySourceIdAndHiveDatabaseIgnoreCase(any(), any());
                org.mockito.Mockito.verifyNoInteractions(landingProvenance);
            } finally {
                statement.execute("drop table public." + neighbor);
            }
        }
    }

    @Test
    void existingHigherColumnSealRaisesTheAssetAndIsNeverDowngradedByAFileLanding() {
        InfraDataSource lake = lake();
        prepareLandingPersistence(lake, true);
        var result = service().synchronizeLandingTable(lake, "public", tableName,
            new IngestionLandingProvenance("SECRET", Map.of(), null, null), List.of("plan_code", "remark"));
        assertThat(result.status()).isEqualTo("SUCCESS");
        ArgumentCaptor<CatalogDataset> saved = ArgumentCaptor.forClass(CatalogDataset.class);
        org.mockito.Mockito.verify(datasetRepository, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        assertThat(saved.getAllValues().get(saved.getAllValues().size() - 1).getClassification()).isEqualTo("CONFIDENTIAL");
        ArgumentCaptor<CatalogClassificationService.SealCommand> commands = ArgumentCaptor.forClass(CatalogClassificationService.SealCommand.class);
        org.mockito.Mockito.verify(classificationService, org.mockito.Mockito.atLeast(3)).sealOrRaise(commands.capture());
        assertThat(commands.getAllValues()).anySatisfy(command -> {
            assertThat(command.subjectType()).isEqualTo("ASSET");
            assertThat(command.upstreamLevels()).anyMatch("CONFIDENTIAL"::equals);
        });
    }

    @Test
    void missingPhysicalTableOrMismatchedFieldCannotCreateCatalogAssets() {
        InfraDataSource lake = lake();
        when(secretService.readSecrets(lake)).thenReturn(Map.of("password", POSTGRES.getPassword()));
        JdbcCatalogSyncService service = service();
        var declaration = new IngestionLandingProvenance("SECRET", Map.of(), null, null);
        assertThat(service.synchronizeLandingTable(lake, "public", "missing_physical_table", declaration, List.of("plan_code")).status()).isEqualTo("FAILED");
        assertThat(service.synchronizeLandingTable(lake, "public", tableName, declaration, List.of("not_a_real_column")).status()).isEqualTo("FAILED");
        org.mockito.Mockito.verifyNoInteractions(datasetRepository, tableRepository, columnRepository, classificationService, assetObservation);
    }

    @Test
    void filteredHarvestLeavesOtherTablesAloneAndCompleteHarvestMarksMissingOnesStale() {
        InfraDataSource lake = lake();
        prepareLandingPersistence(lake, false);
        CatalogDataset missing = new CatalogDataset();
        missing.setId(UUID.randomUUID());
        missing.setSourceId(lake.getId());
        missing.setHiveTable("no_longer_present");
        missing.setHarvestStatus("SYNCED");
        JdbcCatalogSyncService service = service();

        var filtered = service.synchronize(lake, null, true);
        assertThat(filtered.status()).isEqualTo("SUCCESS");
        assertThat(filtered.datasetsMarkedStale()).isZero();
        org.mockito.Mockito.verify(datasetRepository, org.mockito.Mockito.never())
            .findBySourceIdAndHiveDatabaseIgnoreCase(any(), any());

        when(datasetRepository.findBySourceIdAndHiveDatabaseIgnoreCase(lake.getId(), "public")).thenReturn(List.of(missing));
        lake.setProps("{\"schemas\":[\"public\"],\"tablePattern\":\"%\",\"classification\":\"SECRET\"}");
        var complete = service.synchronize(lake, null, true);
        assertThat(complete.status()).isEqualTo("SUCCESS");
        assertThat(complete.datasetsMarkedStale()).isOne();
        assertThat(missing.getHarvestStatus()).isEqualTo("STALE");
    }

    private void prepareLandingPersistence(InfraDataSource lake, boolean preserveHigherField) {
        when(secretService.readSecrets(lake)).thenReturn(Map.of("password", POSTGRES.getPassword()));
        when(datasetRepository.save(any(CatalogDataset.class))).thenAnswer(invocation -> {
            CatalogDataset dataset = invocation.getArgument(0);
            if (dataset.getId() == null) dataset.setId(UUID.randomUUID());
            return dataset;
        });
        when(tableRepository.save(any(CatalogTableSchema.class))).thenAnswer(invocation -> {
            CatalogTableSchema table = invocation.getArgument(0);
            if (table.getId() == null) table.setId(UUID.randomUUID());
            return table;
        });
        List<CatalogColumnSchema> columns = new ArrayList<>();
        when(columnRepository.findByTable(any())).thenAnswer(invocation -> List.copyOf(columns));
        when(columnRepository.save(any(CatalogColumnSchema.class))).thenAnswer(invocation -> {
            CatalogColumnSchema column = invocation.getArgument(0);
            if (column.getId() == null) { column.setId(UUID.randomUUID()); columns.add(column); }
            return column;
        });
        when(classificationService.sealOrRaise(any(CatalogClassificationService.SealCommand.class))).thenAnswer(invocation -> {
            CatalogClassificationService.SealCommand command = invocation.getArgument(0);
            CatalogClassificationSnapshot result = snapshot(command);
            if (preserveHigherField && "COLUMN".equals(command.subjectType()) && command.subjectKey().endsWith("/column:plan_code")) {
                result.setEffectiveLevel("CONFIDENTIAL");
            }
            return result;
        });
    }

    private static String columnLevel(List<CatalogClassificationService.SealCommand> commands, String column) {
        return commands
            .stream()
            .filter(command -> "COLUMN".equals(command.subjectType()))
            .filter(command -> command.subjectKey().endsWith("/column:" + column))
            .map(command -> String.valueOf(command.declaredLevel()))
            .findFirst()
            .orElseThrow();
    }

    private JdbcCatalogSyncService service() {
        PlatformTransactionManager transactionManager = org.mockito.Mockito.mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any(TransactionDefinition.class))).thenReturn(new SimpleTransactionStatus());
        return new JdbcCatalogSyncService(
            sourceRepository,
            secretService,
            hiveConnectionService,
            objectMapper,
            datasetRepository,
            tableRepository,
            columnRepository,
            autoLineageService,
            driftEventRepository,
            new SchemaDriftDetector(objectMapper),
            discoverCacheRepository,
            classificationService,
            new CatalogColumnSyncService(columnRepository, org.mockito.Mockito.mock(GovernedStandardReadPort.class)),
            (catalogTableId, connectionId, namespace, objectName) -> Optional.of(java.util.Set.of()),
            assetObservation,
            transactionManager
        );
    }

    private InfraDataSource lake() {
        InfraDataSource source = new InfraDataSource();
        source.setId(UUID.fromString("a0000000-0000-0000-0000-000000000001"));
        source.setName("数仓 (biadmin)");
        source.setType("POSTGRESQL");
        source.setJdbcUrl(POSTGRES.getJdbcUrl());
        source.setUsername(POSTGRES.getUsername());
        source.setStatus("ACTIVE");
        source.setProps(
            """
            {"schemas":["public"],"tablePattern":"%s","catalogCleanupStale":false}
            """.formatted(tableName)
        );
        return source;
    }

    private CatalogClassificationSnapshot snapshot(CatalogClassificationService.SealCommand command) {
        String effective = SecurityLevelCatalog.maxDataCode(
            command.declaredLevel(),
            command.detectedLevel(),
            command.manualFloor(),
            SecurityLevelCatalog.maxDataCode(command.upstreamLevels())
        );
        CatalogClassificationSnapshot snapshot = new CatalogClassificationSnapshot();
        snapshot.setId(UUID.randomUUID());
        snapshot.setSubjectType(command.subjectType());
        snapshot.setSubjectKey(command.subjectKey());
        snapshot.setAssetType(command.assetType());
        snapshot.setEffectiveLevel(effective);
        snapshot.setEvidenceChecksum(command.evidenceChecksum());
        snapshot.setRecordVersion(0L);
        snapshot.setPropagationStatus("SEALED");
        return snapshot;
    }
}
