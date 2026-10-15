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
    private static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:18.4")
            .withDatabaseName("landing_provenance_it")
            .withUsername("biadmin")
            .withPassword("landing_provenance_test");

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
        when(datasetRepository.findFirstBySourceIdAndHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(lake.getId(), "public", tableName))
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
        when(datasetRepository.findFirstBySourceIdAndHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(lake.getId(), "public", tableName))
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
