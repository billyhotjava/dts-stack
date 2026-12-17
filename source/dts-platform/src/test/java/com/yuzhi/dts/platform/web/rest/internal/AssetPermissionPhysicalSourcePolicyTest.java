package com.yuzhi.dts.platform.web.rest.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogMaskingRule;
import com.yuzhi.dts.platform.repository.catalog.*;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetKey;
import com.yuzhi.dts.platform.service.permission.AssetPermissionAuditService;
import com.yuzhi.dts.platform.service.permission.AssetPermissionService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AssetPermissionPhysicalSourcePolicyTest {
    private final UUID source = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private CatalogDatasetRepository datasets;
    private CatalogMaskingRuleRepository masking;
    private AssetPermissionService permissions;
    private AssetPermissionInternalResource resource;
    private CatalogDataset dataset;

    @BeforeEach
    void setUp() {
        datasets = mock(CatalogDatasetRepository.class);
        masking = mock(CatalogMaskingRuleRepository.class);
        permissions = mock(AssetPermissionService.class);
        var allowed = mock(AssetPermissionService.PermissionDecision.class);
        when(allowed.allowed()).thenReturn(true);
        when(permissions.checkAction(any())).thenReturn(allowed);
        resource = new AssetPermissionInternalResource(permissions, mock(AssetPermissionAuditService.class),
            datasets, mock(CatalogRowFilterRuleRepository.class), masking, new SimpleMeterRegistry());
        dataset = row(source, "public");
        when(datasets.findBySourceIdAndHiveTableIgnoreCaseAndEnabledTrue(source, "biz_dwd_project_node_v2")).thenReturn(List.of(dataset));
    }

    @Test
    void sourceKeysResolveToTheActualDatasetPermissionIdentity() {
        dataset.setClassification("INTERNAL");
        var response = resource.policyV1(request(CatalogAssetKey.dataset(dataset), null));
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        var command = ArgumentCaptor.forClass(AssetPermissionService.PermissionCheckCommand.class);
        verify(permissions).checkAction(command.capture());
        assertThat(command.getValue().assetId()).isEqualTo(dataset.getId().toString());
        assertThat(command.getValue().assetKey()).isEqualTo(CatalogAssetKey.dataset(dataset));
        assertThat(command.getValue().assetClassification()).isEqualTo("INTERNAL");
    }

    @Test
    void callerClassificationCannotLowerTheRegisteredClassification() {
        dataset.setClassification("SECRET");
        resource.policyV1(request(CatalogAssetKey.dataset(dataset), "PUBLIC"));
        var command = ArgumentCaptor.forClass(AssetPermissionService.PermissionCheckCommand.class);
        verify(permissions).checkAction(command.capture());
        assertThat(command.getValue().assetClassification()).isEqualTo("SECRET");
    }

    @Test
    void sameTableNamesInOtherSchemasDoNotSupplyTheSourcePolicy() {
        CatalogDataset other = row(source, "private");
        when(datasets.findBySourceIdAndHiveTableIgnoreCaseAndEnabledTrue(source, "biz_dwd_project_node_v2")).thenReturn(List.of(other, dataset));
        CatalogMaskingRule mask = new CatalogMaskingRule();
        mask.setColumn("owner");
        when(masking.findByDataset(dataset)).thenReturn(List.of(mask));
        var response = resource.policyV1(nonPrivilegedRequest(CatalogAssetKey.dataset(dataset)));
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().maskedColumns()).containsExactly("owner");
        verify(masking, never()).findByDataset(other);
    }

    @Test
    void unresolvedPhysicalKeysNeverFallBackToANameOnlyLookup() {
        when(datasets.findBySourceIdAndHiveTableIgnoreCaseAndEnabledTrue(source, "biz_dwd_project_node_v2")).thenReturn(List.of());
        assertThat(resource.policyV1(request(CatalogAssetKey.dataset(dataset))).getStatusCode().value()).isEqualTo(422);
        verify(datasets, never()).findFirstByHiveTableIgnoreCase(any());
        verify(datasets, never()).findFirstByNameIgnoreCase(any());
    }

    @Test
    void duplicatePhysicalIdentitiesAreRejectedRatherThanChoosingOne() {
        when(datasets.findBySourceIdAndHiveTableIgnoreCaseAndEnabledTrue(source, "biz_dwd_project_node_v2")).thenReturn(List.of(dataset, row(source, "public")));
        assertThat(resource.policyV1(request(CatalogAssetKey.dataset(dataset))).getStatusCode().value()).isEqualTo(422);
    }

    @Test
    void existingDatasetUuidRequestsKeepWorking() {
        when(datasets.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        assertThat(resource.policyV1(request(dataset.getId().toString())).getStatusCode().value()).isEqualTo(200);
    }

    private AssetPermissionInternalResource.CheckRequest request(String id) {
        return request(id, "SECRET");
    }

    private AssetPermissionInternalResource.CheckRequest request(String id, String classification) {
        return new AssetPermissionInternalResource.CheckRequest("xiezm", List.of("ROLE_INST_DATA_OWNER"),
            "INFO", "CONFIDENTIAL", classification, "READ",
            new AssetPermissionInternalResource.AssetRefDto("DATASET", id, id));
    }

    private AssetPermissionInternalResource.CheckRequest nonPrivilegedRequest(String id) {
        return new AssetPermissionInternalResource.CheckRequest("alice", List.of("ROLE_EMPLOYEE"),
            "INFO", "SECRET", "SECRET", "READ",
            new AssetPermissionInternalResource.AssetRefDto("DATASET", id, id));
    }

    private CatalogDataset row(UUID sourceId, String schema) {
        CatalogDataset row = new CatalogDataset();
        row.setId(UUID.randomUUID());
        row.setSourceId(sourceId);
        row.setHiveDatabase(schema);
        row.setHiveTable("biz_dwd_project_node_v2");
        row.setEnabled(true);
        return row;
    }
}
