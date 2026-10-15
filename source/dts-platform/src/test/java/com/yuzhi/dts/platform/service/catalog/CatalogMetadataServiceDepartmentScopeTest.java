package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogColumnSchemaRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.service.openmetadata.OpenMetadataService;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class CatalogMetadataServiceDepartmentScopeTest {

    private static final UUID DATASET_ID = UUID.fromString("10000000-0000-0000-0000-000000000001");

    @Mock
    private CatalogDatasetRepository datasetRepository;

    @Mock
    private CatalogTableSchemaRepository tableRepository;

    @Mock
    private CatalogColumnSchemaRepository columnRepository;

    @Mock
    private AccessChecker accessChecker;

    private CatalogMetadataService service;

    @BeforeEach
    void setUp() {
        service = new CatalogMetadataService(datasetRepository, tableRepository, columnRepository, accessChecker);
    }

    @Test
    void listUsesExactDepartmentGateSoSuffixCollisionsRemainHidden() {
        CatalogDataset dataset = dataset("dept-ba");
        when(datasetRepository.findAll()).thenReturn(List.of(dataset));
        when(accessChecker.canRead(dataset)).thenReturn(true);
        when(accessChecker.departmentAllowedExact(dataset, "dept-a")).thenReturn(false);

        OpenMetadataService.OpenMetadataTablePage page = service.listLocalTables(null, 50, "dept-a", null);

        assertThat(page.items()).isEmpty();
        verify(accessChecker).departmentAllowedExact(dataset, "dept-a");
        verify(accessChecker, never()).departmentAllowed(dataset, "dept-a");
    }

    @Test
    void detailUsesExactDepartmentGateSoNumericSuffixCollisionsReturnNotFound() {
        CatalogDataset dataset = dataset("10010");
        when(tableRepository.findById(DATASET_ID)).thenReturn(Optional.empty());
        when(datasetRepository.findById(DATASET_ID)).thenReturn(Optional.of(dataset));
        when(accessChecker.canRead(dataset)).thenReturn(true);
        when(accessChecker.departmentAllowedExact(dataset, "10")).thenReturn(false);

        assertThatThrownBy(() -> service.fetchLocalTableDetail("catalog:" + DATASET_ID, "10"))
            .isInstanceOfSatisfying(ResponseStatusException.class, error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));

        verify(accessChecker).departmentAllowedExact(dataset, "10");
        verify(accessChecker, never()).departmentAllowed(dataset, "10");
    }

    @org.junit.jupiter.api.AfterEach
    void clearSecurityContext() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    @Test
    void harvestedButUnclassifiedTablesAreListedForCatalogMaintainersWithoutColumnDetails() {
        authenticate(com.yuzhi.dts.platform.security.AuthoritiesConstants.INST_DATA_OWNER);
        UUID sourceId = UUID.fromString("a0000000-0000-0000-0000-000000000001");
        CatalogDataset dataset = dataset(null);
        dataset.setSourceId(sourceId);
        dataset.setHiveDatabase("public");
        dataset.setHiveTable("ods_pjm_node_plan_import");
        com.yuzhi.dts.platform.domain.catalog.CatalogTableSchema table = new com.yuzhi.dts.platform.domain.catalog.CatalogTableSchema();
        table.setId(UUID.fromString("20000000-0000-0000-0000-000000000002"));
        table.setName("ods_pjm_node_plan_import");
        table.setDataset(dataset);
        com.yuzhi.dts.platform.domain.catalog.CatalogColumnSchema column = new com.yuzhi.dts.platform.domain.catalog.CatalogColumnSchema();
        column.setName("plan_code");
        column.setTable(table);
        when(datasetRepository.findAll()).thenReturn(List.of(dataset));
        when(accessChecker.canRead(dataset)).thenReturn(false);
        when(tableRepository.findByDatasetIn(List.of(dataset))).thenReturn(List.of(table));
        when(columnRepository.findByTableIn(List.of(table))).thenReturn(List.of(column));

        OpenMetadataService.OpenMetadataTablePage page = service.listLocalTables(null, 50, "D-INFO", sourceId);

        assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).name()).isEqualTo("ods_pjm_node_plan_import");
        assertThat(page.items().get(0).columnCount()).isEqualTo(1);
        assertThat(page.message()).contains("尚未定级");

        when(tableRepository.findById(table.getId())).thenReturn(Optional.of(table));
        OpenMetadataService.OpenMetadataResult detail = service.fetchLocalTableDetail("catalog:" + table.getId(), "D-INFO");

        assertThat(detail.found()).isTrue();
        assertThat((List<?>) detail.entity().get("columns")).isEmpty();
        assertThat(detail.fallbackReason()).isEqualTo(CatalogMetadataService.PENDING_CLASSIFICATION_DETAIL);
        verify(columnRepository, never()).findByTable(table);
    }

    @Test
    void unclassifiedTablesStayHiddenFromConsumers() {
        authenticate(com.yuzhi.dts.platform.security.AuthoritiesConstants.EMPLOYEE);
        CatalogDataset dataset = dataset(null);
        when(datasetRepository.findAll()).thenReturn(List.of(dataset));
        when(accessChecker.canRead(dataset)).thenReturn(false);

        OpenMetadataService.OpenMetadataTablePage page = service.listLocalTables(null, 50, "D-INFO", null);

        assertThat(page.items()).isEmpty();
    }

    private static void authenticate(String authority) {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                "xiezm",
                "n/a",
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority(authority))
            )
        );
    }

    private static CatalogDataset dataset(String ownerDept) {
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(DATASET_ID);
        dataset.setName("orders");
        dataset.setEnabled(true);
        dataset.setOwnerDept(ownerDept);
        return dataset;
    }
}
