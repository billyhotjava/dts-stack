package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetType;
import com.yuzhi.dts.platform.service.catalog.CatalogSourceReferenceReadPort;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.sources.ModelImportSourceCandidateService;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** The catalog queries that bind String[] parameters, run through the PostgreSQL JDBC driver (see the job DB test). */
@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class ModelImportCatalogArraySqlDbTest {

    @Test
    void bindsArrayParametersForColumnAndConventionLookups() {
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
            System.getProperty("jobs.db.url"), System.getProperty("jobs.db.user", "postgres"), System.getProperty("jobs.db.password", "")
        ));
        jdbc.execute("DROP TABLE IF EXISTS catalog_column_schema");
        jdbc.execute("DROP TABLE IF EXISTS catalog_table_schema");
        jdbc.execute("DROP TABLE IF EXISTS catalog_dataset");
        jdbc.execute("CREATE TABLE catalog_dataset (id uuid PRIMARY KEY, name varchar(128), hive_database varchar(128), hive_table varchar(128), enabled boolean NOT NULL)");
        jdbc.execute("CREATE TABLE catalog_table_schema (id uuid PRIMARY KEY, dataset_id uuid, name varchar(128))");
        jdbc.execute("CREATE TABLE catalog_column_schema (id uuid PRIMARY KEY, table_id uuid, name varchar(128), data_type varchar(64))");
        UUID dataset = UUID.randomUUID();
        UUID table = UUID.randomUUID();
        jdbc.update("INSERT INTO catalog_dataset VALUES (?, '预算', 'ODS', 'ods_budget', true)", dataset);
        jdbc.update("INSERT INTO catalog_table_schema VALUES (?, ?, 'ods_budget')", table, dataset);
        jdbc.update("INSERT INTO catalog_column_schema VALUES (?, ?, 'id', 'bigint')", UUID.randomUUID(), table);
        jdbc.update("INSERT INTO catalog_column_schema VALUES (?, ?, 'amount', 'numeric')", UUID.randomUUID(), table);

        var repository = new ModelSpecImportPreviewRepository(jdbc, new ObjectMapper());
        assertThat(repository.findCatalogTableColumns(List.of(table, UUID.randomUUID())).get(table))
            .extracting(ModelImportSourceColumnCheck.PlatformColumn::name)
            .containsExactlyInAnyOrder("id", "amount");

        WarehousePlanActorProvider actors = mock(WarehousePlanActorProvider.class);
        when(actors.currentActor()).thenReturn(new WarehousePlanActorProvider.WarehousePlanActor("alice", "dept"));
        ModelSpecPlanWriteAccessPort access = mock(ModelSpecPlanWriteAccessPort.class);
        when(access.canMaintain(any(), any(), any())).thenReturn(true);
        ModelSpecImportPreviewRepository previews = mock(ModelSpecImportPreviewRepository.class);
        CatalogSourceReferenceReadPort catalog = mock(CatalogSourceReferenceReadPort.class);
        when(catalog.resolveTable(any(), any())).thenReturn(CatalogSourceReferenceReadPort.SourceSnapshot.available(CatalogAssetType.DATASET, "k", "t", "f"));
        var candidates = new ModelImportSourceCandidateService(previews, catalog, access, actors, jdbc, new ObjectMapper(), "t");
        var resolution = candidates.resolve(UUID.randomUUID(), List.of(
            new ModelImportSourceCandidateService.SourceQuery("source.pm.ods.ods_budget", "ods", "ods_budget", null),
            new ModelImportSourceCandidateService.SourceQuery("source.pm.ods.kit", "ods", "x", table.toString())
        ));
        assertThat(resolution.sources()).extracting(item -> item.status().name()).containsExactly("MATCHED", "MATCHED");
        assertThat(resolution.sources().getFirst().candidates().getFirst().tableId()).isEqualTo(table);
    }
}
