package com.yuzhi.dts.platform.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.infra.InfraOdsTableMapping;
import com.yuzhi.dts.platform.repository.infra.InfraOdsTableMappingRepository;
import com.yuzhi.dts.platform.service.etl.IngestionLandingProvenanceResolver.IngestionLandingProvenance;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** S10DC-169: landed tables inherit the ingestion declaration of their landing target only. */
class IngestionLandingProvenanceResolverTest {

    private static final UUID LAKE_ID = UUID.fromString("a0000000-0000-0000-0000-000000000001");
    private static final UUID OTHER_SOURCE = UUID.fromString("b0000000-0000-0000-0000-000000000002");

    private final InfraOdsTableMappingRepository repository = mock(InfraOdsTableMappingRepository.class);
    private final IngestionLandingProvenanceResolver resolver = new IngestionLandingProvenanceResolver(repository, new ObjectMapper());

    @Test
    void resolvesHighestClassificationFieldsAndFirstRegisteredCreator() {
        InfraOdsTableMapping newest = mapping(LAKE_ID, "public", "INTERNAL", "{\"plan_code\":\"SECRET\"}", "lisi", "D-OPS");
        InfraOdsTableMapping first = mapping(LAKE_ID, "public", "INTERNAL", "{\"PLAN_CODE\":\"INTERNAL\",\"cost\":\"CONFIDENTIAL\"}", "xiezm", "D-INFO");
        InfraOdsTableMapping otherSource = mapping(OTHER_SOURCE, "public", "TOP_SECRET", null, "attacker", "D-X");
        InfraOdsTableMapping otherSchema = mapping(LAKE_ID, "ods", "TOP_SECRET", null, "someone", "D-Y");
        when(repository.findByEnabledTrueAndOdsTableIgnoreCaseOrderByCreatedDateDesc("ods_pjm_node_plan_import"))
            .thenReturn(List.of(newest, otherSource, otherSchema, first));

        IngestionLandingProvenance provenance = resolver.resolve(LAKE_ID, "public", "ods_pjm_node_plan_import").orElseThrow();

        assertThat(provenance.classification()).isEqualTo("INTERNAL");
        assertThat(provenance.fieldClassifications()).containsEntry("plan_code", "SECRET").containsEntry("cost", "CONFIDENTIAL");
        assertThat(provenance.columnClassification("PLAN_CODE")).isEqualTo("SECRET");
        assertThat(provenance.columnClassification("remark")).isEqualTo("INTERNAL");
        assertThat(provenance.owner()).isEqualTo("xiezm");
        assertThat(provenance.ownerDept()).isEqualTo("D-INFO");
    }

    @Test
    void mappingsWithoutDeclaredLandingTargetAreIgnored() {
        InfraOdsTableMapping legacy = mapping(null, "public", "SECRET", null, "xiezm", "D-INFO");
        when(repository.findByEnabledTrueAndOdsTableIgnoreCaseOrderByCreatedDateDesc("orders")).thenReturn(List.of(legacy));

        assertThat(resolver.resolve(LAKE_ID, "public", "orders")).isEmpty();
    }

    @Test
    void creatorReplacesOnlyPlaceholderOwnership() {
        IngestionLandingProvenance provenance = new IngestionLandingProvenance("INTERNAL", Map.of(), "xiezm", "D-INFO");

        CatalogDataset harvested = dataset("biadmin", null);
        assertThat(provenance.applyOwnershipTo(harvested, "biadmin")).isTrue();
        assertThat(harvested.getOwner()).isEqualTo("xiezm");
        assertThat(harvested.getOwnerDept()).isEqualTo("D-INFO");

        CatalogDataset unowned = dataset(null, null);
        assertThat(provenance.applyOwnershipTo(unowned, "biadmin")).isTrue();
        assertThat(unowned.getOwner()).isEqualTo("xiezm");

        CatalogDataset assignedByMaintainer = dataset("wangwu", null);
        assertThat(provenance.applyOwnershipTo(assignedByMaintainer, "biadmin")).isFalse();
        assertThat(assignedByMaintainer.getOwner()).isEqualTo("wangwu");

        CatalogDataset departmentAssigned = dataset("biadmin", "D-OPS");
        assertThat(provenance.applyOwnershipTo(departmentAssigned, "biadmin")).isFalse();
        assertThat(departmentAssigned.getOwner()).isEqualTo("biadmin");
        assertThat(departmentAssigned.getOwnerDept()).isEqualTo("D-OPS");
    }


    @Test
    void recordedCreatorDepartmentDoesNotFreezeTheTechnicalAccountPlaceholder() {
        IngestionLandingProvenance provenance = new IngestionLandingProvenance("INTERNAL", Map.of(), "xiezm", "1152");
        CatalogDataset landed = dataset("biadmin", "1152");

        assertThat(provenance.applyOwnershipTo(landed, "biadmin")).isTrue();
        assertThat(landed.getOwner()).isEqualTo("xiezm");
        assertThat(landed.getOwnerDept()).isEqualTo("1152");
        assertThat(provenance.applyOwnershipTo(landed, "biadmin")).isFalse();
    }

    private CatalogDataset dataset(String owner, String ownerDept) {
        CatalogDataset dataset = new CatalogDataset();
        dataset.setOwner(owner);
        dataset.setOwnerDept(ownerDept);
        return dataset;
    }

    private InfraOdsTableMapping mapping(UUID target, String schema, String level, String fields, String owner, String ownerDept) {
        InfraOdsTableMapping mapping = new InfraOdsTableMapping();
        mapping.setTargetDataSourceId(target);
        mapping.setOdsSchema(schema);
        mapping.setOdsTable("ods_pjm_node_plan_import");
        mapping.setLandingClassification(level);
        mapping.setLandingFieldClassifications(fields);
        mapping.setOwner(owner);
        mapping.setOwnerDept(ownerDept);
        mapping.setEnabled(Boolean.TRUE);
        return mapping;
    }
}
