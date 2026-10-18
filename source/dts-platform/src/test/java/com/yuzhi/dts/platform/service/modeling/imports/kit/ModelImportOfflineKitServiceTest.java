package com.yuzhi.dts.platform.service.modeling.imports.kit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.catalog.CatalogColumnSchema;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogTableSchema;
import com.yuzhi.dts.platform.repository.catalog.CatalogColumnSchemaRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.SourceBindingSnapshot;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

class ModelImportOfflineKitServiceTest {

    private static final UUID PLAN = UUID.randomUUID();
    private static final UUID ASSET = UUID.randomUUID();

    private final ModelSpecImportPreviewRepository previews = mock(ModelSpecImportPreviewRepository.class);
    private final CatalogDatasetRepository datasets = mock(CatalogDatasetRepository.class);
    private final CatalogTableSchemaRepository tables = mock(CatalogTableSchemaRepository.class);
    private final CatalogColumnSchemaRepository columns = mock(CatalogColumnSchemaRepository.class);
    private final ModelSpecPlanWriteAccessPort access = mock(ModelSpecPlanWriteAccessPort.class);
    private final WarehousePlanActorProvider actors = mock(WarehousePlanActorProvider.class);
    private final AuditService audit = mock(AuditService.class);
    private final ModelImportOfflineKitService service = new ModelImportOfflineKitService(
        previews, datasets, tables, columns, access, actors, audit, new ObjectMapper(), "t",
        Clock.fixed(Instant.parse("2026-10-18T08:00:00Z"), ZoneOffset.UTC)
    );

    @Test
    void exportsConfirmedTableSourcesInLandedStructureWithSafeDdl() throws Exception {
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
        when(access.canMaintain("t", PLAN, "alice")).thenReturn(true);
        when(previews.findSourceBindings("t", PLAN)).thenReturn(List.of(
            binding("CATALOG_TABLE", "CONFIRMED", "{\"assetId\":\"" + ASSET + "\",\"namespace\":\"public\",\"objectName\":\"ods_budget\"}"),
            binding("CATALOG_TABLE", "DRAFT", "{\"namespace\":\"public\",\"objectName\":\"ods_draft\"}"),
            binding("DBT_MODEL", "CONFIRMED", "{\"uniqueId\":\"model.x.y\"}"),
            binding("CONNECTION_TABLE", "CONFIRMED", "{\"connectionId\":\"" + UUID.randomUUID() + "\",\"namespace\":\"public\",\"objectName\":\"ods_direct\"}")
        ));
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(ASSET);
        dataset.setClassification("INTERNAL");
        CatalogTableSchema table = new CatalogTableSchema();
        table.setDataset(dataset);
        when(tables.findById(ASSET)).thenReturn(Optional.of(table));
        when(columns.findByTable(table)).thenReturn(List.of(
            column("id", "bigint", "主键"),
            column("snapshot_date", "varchar", null),
            column("_dts_import_time", "timestamp", null),
            column("evil", "text); drop table x; --", null)
        ));

        var kit = service.export(PLAN);
        Map<String, String> files = unzip(kit.content());

        // Stored source types are the enum names; the catalog table is found by its own id (catalog_table_schema.id).
        assertThat(kit.sources()).isEqualTo(2);
        assertThat(files).containsKeys("dbt_project.yml", "dts_project.yml", "models/sources/dts_sources.yml", "ods_ddl/create_ods_tables.sql",
            "kit-manifest.json", "schemas/dts-meta-v1.schema.json", "schemas/dts-project-v1.schema.json", "schemas/dts-retire-v1.schema.json");
        Map<String, Object> sources = new Yaml().load(files.get("models/sources/dts_sources.yml"));
        assertThat(sources.toString()).contains("name=public", "name=ods_budget", "asset_key=" + ASSET, "classification=INTERNAL", "data_type=bigint", "dts_technical=true");
        assertThat(sources.toString()).doesNotContain("ods_draft", "model.x.y");
        assertThat(sources.toString()).contains("name=ods_direct");
        String ddl = files.get("ods_ddl/create_ods_tables.sql");
        assertThat(ddl).contains("CREATE TABLE IF NOT EXISTS \"public\".\"ods_budget\"", "\"id\" bigint", "\"snapshot_date\" varchar", "\"evil\" text")
            .doesNotContain("drop table");
        assertThat(files.get("kit-manifest.json")).contains("\"planId\" : \"" + PLAN + "\"", "\"sourceCount\" : 2");
        verify(audit).auditAction(eq(ModelImportOfflineKitService.EXPORT_ACTION), eq(AuditStage.SUCCESS), eq(PLAN.toString()), any());
    }

    @Test
    void stillReadsLocatorsThatCarriedTheDatasetId() throws Exception {
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
        when(access.canMaintain("t", PLAN, "alice")).thenReturn(true);
        when(previews.findSourceBindings("t", PLAN)).thenReturn(List.of(
            binding("CATALOG_TABLE", "CONFIRMED", "{\"assetId\":\"" + ASSET + "\",\"namespace\":\"public\",\"objectName\":\"ods_budget\"}")
        ));
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(ASSET);
        CatalogTableSchema table = new CatalogTableSchema();
        when(datasets.findById(ASSET)).thenReturn(Optional.of(dataset));
        when(tables.findFirstByDatasetAndNameIgnoreCase(dataset, "ods_budget")).thenReturn(Optional.of(table));
        when(columns.findByTable(table)).thenReturn(List.of(column("id", "bigint", null)));

        Map<String, String> files = unzip(service.export(PLAN).content());

        assertThat(files.get("models/sources/dts_sources.yml")).contains("name: id");
    }

    @Test
    void refusesActorsWhoCannotMaintainThePlanAsIfItDidNotExist() {
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("mallory", "dept"));
        when(access.canMaintain("t", PLAN, "mallory")).thenReturn(false);

        assertThatThrownBy(() -> service.export(PLAN))
            .isInstanceOfSatisfying(ModelSpecException.class, error -> assertThat(error.kind()).isEqualTo(ModelSpecException.Kind.NOT_FOUND));
        verify(previews, never()).findSourceBindings(any(), any());
        verify(audit, never()).auditAction(any(), any(), any(), any());
    }

    @Test
    void reportsKitSourcesThatAreNoLongerConfirmedOrWhoseColumnsChanged() {
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
        when(access.canMaintain("t", PLAN, "alice")).thenReturn(true);
        when(previews.findSourceBindings("t", PLAN)).thenReturn(List.of(
            binding("CATALOG_TABLE", "CONFIRMED", "{\"assetId\":\"" + ASSET + "\",\"namespace\":\"public\",\"objectName\":\"ods_budget\"}")
        ));
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(ASSET);
        CatalogTableSchema table = new CatalogTableSchema();
        table.setDataset(dataset);
        when(tables.findById(ASSET)).thenReturn(Optional.of(table));
        when(columns.findByTable(table)).thenReturn(List.of(
            column("id", "bigint", null),
            column("amount_cny", "numeric", null),
            column("_dts_import_time", "timestamp", null)
        ));
        UUID gone = UUID.randomUUID();

        var freshness = service.freshness(PLAN, List.of(
            new ModelImportOfflineKitService.KitSourceRef(ASSET.toString(), "public.ods_budget", List.of("ID", "amount", "_dts_import_time")),
            new ModelImportOfflineKitService.KitSourceRef(gone.toString(), "public.ods_gone", List.of("id")),
            new ModelImportOfflineKitService.KitSourceRef(null, "public.hand_written", List.of("x"))
        ));

        assertThat(freshness.checkedSources()).isEqualTo(2);
        assertThat(freshness.findings())
            .extracting(ModelImportOfflineKitService.FreshnessFinding::code, ModelImportOfflineKitService.FreshnessFinding::source, ModelImportOfflineKitService.FreshnessFinding::columns)
            .containsExactly(
                org.assertj.core.groups.Tuple.tuple("MODEL_OFFLINE_KIT_COLUMNS_REMOVED", "public.ods_budget", List.of("amount")),
                org.assertj.core.groups.Tuple.tuple("MODEL_OFFLINE_KIT_COLUMNS_ADDED", "public.ods_budget", List.of("amount_cny")),
                org.assertj.core.groups.Tuple.tuple("MODEL_OFFLINE_KIT_SOURCE_NOT_CONFIRMED", "public.ods_gone", List.of())
            );
        verify(audit, never()).auditAction(any(), any(), any(), any());
    }

    @Test
    void freshnessDoesNotReportUncheckableColumnsAsRemovedAndHidesOtherPlans() {
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
        when(access.canMaintain("t", PLAN, "alice")).thenReturn(true);
        when(previews.findSourceBindings("t", PLAN)).thenReturn(List.of(
            binding("CATALOG_TABLE", "CONFIRMED", "{\"assetId\":\"" + ASSET + "\",\"namespace\":\"public\",\"objectName\":\"ods_budget\"}")
        ));
        when(datasets.findById(ASSET)).thenReturn(Optional.empty());

        assertThat(service.freshness(PLAN, List.of(new ModelImportOfflineKitService.KitSourceRef(ASSET.toString(), "b", List.of("id")))).findings()).isEmpty();

        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(ASSET);
        CatalogTableSchema table = new CatalogTableSchema();
        table.setDataset(dataset);
        when(tables.findById(ASSET)).thenReturn(Optional.of(table));
        when(columns.findByTable(table)).thenReturn(List.of(column("_dts_raw_record", "jsonb", null), column("_dts_import_time", "timestamp", null)));
        assertThat(service.freshness(PLAN, List.of(new ModelImportOfflineKitService.KitSourceRef(ASSET.toString(), "b", List.of("id", "amount")))).findings())
            .extracting(ModelImportOfflineKitService.FreshnessFinding::code, ModelImportOfflineKitService.FreshnessFinding::severity)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("MODEL_OFFLINE_KIT_COLUMNS_UNVERIFIABLE", "INFO"));

        when(access.canMaintain("t", PLAN, "alice")).thenReturn(false);
        assertThatThrownBy(() -> service.freshness(PLAN, List.of()))
            .isInstanceOfSatisfying(ModelSpecException.class, error -> assertThat(error.kind()).isEqualTo(ModelSpecException.Kind.NOT_FOUND));
    }

    private static SourceBindingSnapshot binding(String type, String status, String locator) {
        return new SourceBindingSnapshot(UUID.randomUUID(), type, "s", "v1", locator, status, "AVAILABLE", null);
    }

    private static CatalogColumnSchema column(String name, String type, String comment) {
        CatalogColumnSchema column = new CatalogColumnSchema();
        column.setName(name);
        column.setDataType(type);
        column.setComment(comment);
        return column;
    }

    private static Map<String, String> unzip(byte[] bytes) throws Exception {
        Map<String, String> files = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                files.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return files;
    }
}
