package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogColumnSchema;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogTableSchema;
import com.yuzhi.dts.platform.repository.catalog.CatalogColumnSchemaRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.service.catalog.JpaCatalogSourceReferenceReadAdapter;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelType;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A design copy reads authorized local schema even when data delivery is unavailable. */
class ModelDefinitionSchemaPreviewTest {
    private final UUID tableId = UUID.randomUUID();
    private final CatalogTableSchemaRepository tables = mock(CatalogTableSchemaRepository.class);
    private final CatalogColumnSchemaRepository columns = mock(CatalogColumnSchemaRepository.class);
    private final CatalogDatasetRepository datasets = mock(CatalogDatasetRepository.class);
    private final AccessChecker access = mock(AccessChecker.class);
    private final ModelSpecSourceValidationPort physical = mock(ModelSpecSourceValidationPort.class);
    private final ModelSpecApplicationService models = mock(ModelSpecApplicationService.class);
    private final WarehousePlanActorProvider actors = mock(WarehousePlanActorProvider.class);
    private final ModelSpecRepository repository = mock(ModelSpecRepository.class);
    private final CatalogDataset dataset = new CatalogDataset();
    private final CatalogTableSchema table = new CatalogTableSchema();
    private final CatalogColumnSchema column = new CatalogColumnSchema();
    private final JpaCatalogSourceReferenceReadAdapter catalog =
        new JpaCatalogSourceReferenceReadAdapter(tables, columns, datasets, access);
    private final ModelFieldSourcePreviewService service =
        new ModelFieldSourcePreviewService(catalog, physical, models, actors, repository, new ObjectMapper());

    @BeforeEach
    void setup() {
        dataset.setId(UUID.randomUUID());
        dataset.setName("订单");
        dataset.setHiveDatabase("ods");
        dataset.setHiveTable("orders");
        dataset.setSourceId(UUID.randomUUID());
        dataset.setEnabled(true);
        dataset.setClassification("SECRET");
        dataset.setHarvestStatus("STALE");
        table.setId(tableId); table.setName("orders"); table.setDataset(dataset);
        column.setName("order_id"); column.setDataType("int8"); column.setNullable(false);
        column.setComment("订单编号"); column.setStatus("ACTIVE");
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "finance"));
        when(tables.findById(tableId)).thenReturn(Optional.of(table));
        when(columns.findByTable(table)).thenReturn(List.of(column));
        when(access.canRead(dataset)).thenReturn(true);
        when(access.departmentAllowedExact(dataset, "finance")).thenReturn(true);
    }

    private ModelFieldSourcePreviewService.Request request(String expected) {
        return new ModelFieldSourcePreviewService.Request("CATALOG_TABLE", tableId, null, null, null,
            null, null, null, null, null, null, expected, ModelType.FACT);
    }

    @Test
    void staleHarvestDoesNotPreventAuthorizedDefinitionCopy() {
        assertThat(catalog.resolveTable(tableId, "finance").status().name()).isEqualTo("MISSING");
        var result = service.preview("tenant", request(null));
        assertThat(result.canAssociate()).isFalse();
        assertThat(result.input()).isNull();
        assertThat(result.fields()).singleElement().satisfies(field -> {
            assertThat(field.name()).isEqualTo("order_id");
            assertThat(field.modelType()).isEqualTo("BIGINT");
            assertThat(field.comment()).isEqualTo("订单编号");
            assertThat(field.securityLevel()).isEqualTo("SECRET");
        });
        verifyNoInteractions(physical, models, repository, datasets);
    }

    @Test
    void failedApiLandingDoesNotPreventCopyingItsKnownSchema() {
        dataset.setHarvestStatus("SYNCED");
        dataset.setTags("origin=API;executionStatus=FAILED;landingStatus=FAILED");
        table.setTags("origin=API");
        assertThatThrownBy(() -> catalog.resolveTable(tableId, "finance"))
            .isInstanceOf(IllegalStateException.class);
        assertThat(service.preview("tenant", request(null)).fields()).hasSize(1);
        verifyNoInteractions(physical, models, repository);
    }

    @Test
    void runtimeEvidenceChangesDoNotAlterTheDefinitionPreviewVersion() {
        var first = service.preview("tenant", request(null));
        dataset.setHarvestStatus("SYNCED");
        dataset.setTags("origin=API;executionStatus=FAILED");
        assertThat(service.preview("tenant", request(first.version())).version()).isEqualTo(first.version());
    }

    @Test
    void aFieldOrClassificationChangeStillRejectsTheOldPreview() {
        String original = service.preview("tenant", request(null)).version();
        column.setDataType("text");
        assertThatThrownBy(() -> service.preview("tenant", request(original)))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("版本已变化");
        column.setDataType("int8");
        dataset.setClassification("CONFIDENTIAL");
        assertThatThrownBy(() -> service.preview("tenant", request(original)))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("版本已变化");
    }

    @Test
    void deniedAssetReadDoesNotExposeColumnMetadata() {
        when(access.canRead(dataset)).thenReturn(false);
        assertThatThrownBy(() -> service.preview("tenant", request(null))).isInstanceOf(ModelSpecException.class);
        verifyNoInteractions(columns);
    }

    @Test
    void deniedDepartmentScopeDoesNotExposeColumnMetadata() {
        when(access.departmentAllowedExact(dataset, "finance")).thenReturn(false);
        assertThatThrownBy(() -> service.preview("tenant", request(null))).isInstanceOf(ModelSpecException.class);
        verifyNoInteractions(columns);
    }

    @Test
    void metadataReadFailurePropagatesInsteadOfBecomingAnEmptySchema() {
        RuntimeException unavailable = new IllegalStateException("catalog storage unavailable");
        when(columns.findByTable(table)).thenThrow(unavailable);
        assertThatThrownBy(() -> service.preview("tenant", request(null))).isSameAs(unavailable);
    }

    @Test
    void genuinelyMissingColumnMetadataIsExplicitlyUnavailable() {
        when(columns.findByTable(table)).thenReturn(List.of());
        assertThatThrownBy(() -> service.preview("tenant", request(null)))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("缺少字段元数据");
    }

    @Test
    void unconfirmedClassificationIsNotReportedAsPublic() {
        dataset.setClassification(null);
        assertThat(service.preview("tenant", request(null)).fields().getFirst().securityLevel()).isNull();
    }

    @Test
    void columnStatusAndTableIdentityChangesInvalidateTheOldPreview() {
        String original = service.preview("tenant", request(null)).version();
        column.setStatus("DISABLED");
        assertThatThrownBy(() -> service.preview("tenant", request(original)))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("版本已变化");
        column.setStatus("ACTIVE");
        table.setName("orders_renamed");
        assertThatThrownBy(() -> service.preview("tenant", request(original)))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("版本已变化");
    }

    @Test
    void originalExecutionSchemaFingerprintRemainsByteCompatible() {
        dataset.setHarvestStatus("SYNCED");
        assertThat(catalog.resolveTable(tableId, "finance").schemaFingerprint())
            .isEqualTo("6560bde9f5e47261ef5d598c6f1f49d0e9cdec396468325c3260f85b29631951");
    }


    @Test
    void runtimeApiEvidenceKeepsItsOldFingerprintWithoutVersioningTheDefinitionCopy() {
        dataset.setSourceId(UUID.fromString("43000000-0000-0000-0000-000000000001"));
        dataset.setHarvestStatus("SYNCED");
        String tags = "origin=API;connectionId=" + dataset.getSourceId()
            + ";taskId=task-1;taskRevision=2026-11-16T00:00:00Z;resourceId=orders"
            + ";executionSequence=7;executionId=execution-7;executionStatus=SUCCESS"
            + ";landingTruth=VERIFIED;landingStatus=SUCCESS;configChecksum=" + "a".repeat(64)
            + ";fieldSnapshotChecksum=" + "b".repeat(64);
        dataset.setTags(tags);
        String runtimeFingerprint = catalog.resolveTable(tableId, "finance").schemaFingerprint();
        assertThat(runtimeFingerprint).isEqualTo("f983b47f6efeb2daee83b8be2f4ad3efe9670771fcd58f4a1e4c59ce0eeeb114");
        String definitionVersion = service.preview("tenant", request(null)).version();
        dataset.setTags(tags.replace("executionSequence=7", "executionSequence=8")
            .replace("executionId=execution-7", "executionId=execution-8"));
        assertThat(catalog.resolveTable(tableId, "finance").schemaFingerprint()).isNotEqualTo(runtimeFingerprint);
        assertThat(service.preview("tenant", request(definitionVersion)).version()).isEqualTo(definitionVersion);
    }

}
