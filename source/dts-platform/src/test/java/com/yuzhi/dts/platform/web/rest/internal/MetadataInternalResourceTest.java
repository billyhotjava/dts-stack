package com.yuzhi.dts.platform.web.rest.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.catalog.CatalogColumnSchema;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogTableSchema;
import com.yuzhi.dts.platform.repository.catalog.CatalogColumnSchemaRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MetadataInternalResourceTest {

    private CatalogDatasetRepository datasetRepo;
    private CatalogTableSchemaRepository tableSchemaRepo;
    private CatalogColumnSchemaRepository columnSchemaRepo;
    private MetadataInternalResource resource;

    @BeforeEach
    void setUp() {
        datasetRepo = mock(CatalogDatasetRepository.class);
        tableSchemaRepo = mock(CatalogTableSchemaRepository.class);
        columnSchemaRepo = mock(CatalogColumnSchemaRepository.class);
        resource = new MetadataInternalResource(datasetRepo, tableSchemaRepo, columnSchemaRepo);
    }

    @Test
    void columnsSeparatesActualClassificationFromSensitiveTags() {
        UUID datasetId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(datasetId);
        dataset.setName("customers");
        dataset.setEnabled(Boolean.TRUE);
        dataset.setClassification("INTERNAL");

        CatalogTableSchema tableWithOverride = new CatalogTableSchema();
        tableWithOverride.setDataset(dataset);
        tableWithOverride.setName("customers_detail");
        tableWithOverride.setClassification("SECRET");

        CatalogTableSchema tableInheritingDataset = new CatalogTableSchema();
        tableInheritingDataset.setDataset(dataset);
        tableInheritingDataset.setName("customers_base");
        tableInheritingDataset.setClassification(null);

        CatalogColumnSchema phoneCol = new CatalogColumnSchema();
        phoneCol.setTable(tableWithOverride);
        phoneCol.setName("phone");
        phoneCol.setDataType("varchar");
        phoneCol.setNullable(Boolean.TRUE);
        phoneCol.setComment("手机号");
        phoneCol.setSensitiveTags("PII:phone");

        CatalogColumnSchema cityCol = new CatalogColumnSchema();
        cityCol.setTable(tableInheritingDataset);
        cityCol.setName("city");
        cityCol.setDataType("varchar");
        cityCol.setNullable(Boolean.TRUE);
        cityCol.setSensitiveTags(null);

        when(datasetRepo.findById(datasetId)).thenReturn(Optional.of(dataset));
        when(tableSchemaRepo.findByDataset(dataset)).thenReturn(List.of(tableWithOverride, tableInheritingDataset));
        when(columnSchemaRepo.findByTableIn(List.of(tableWithOverride, tableInheritingDataset)))
            .thenReturn(List.of(phoneCol, cityCol));

        Map<String, Object> resp = resource.columns(datasetId, "oa", "SECRET", null);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) resp.get("items");
        assertThat(items).hasSize(2);
        assertThat(items.get(0).get("name")).isEqualTo("phone");
        assertThat(items.get(0).get("classification")).isEqualTo("SECRET");
        assertThat(items.get(0).get("sensitiveTags")).isEqualTo("PII:phone");
        assertThat(items.get(1).get("name")).isEqualTo("city");
        assertThat(items.get(1).get("classification")).isEqualTo("INTERNAL");
        assertThat(items.get(1).get("sensitiveTags")).isNull();
    }

    @Test
    void assetsCapsPageSizeAt200() {
        when(datasetRepo.findAll()).thenReturn(List.of());

        Map<String, Object> resp = resource.assets("oa", "INTERNAL", null, null, null, null, 0, 500);

        assertThat(resp.get("size")).isEqualTo(200);
    }
}
