package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.service.modeling.*;
import com.yuzhi.dts.platform.service.modeling.imports.classifier.ModelConversionClassifier;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.Defaults;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OdsStructurePackageImportTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final DbtModelPackageConverter converter = new DbtModelPackageConverter(mapper, new ModelConversionClassifier());

    @Test
    void importsSourceFreeOdsStructureAndKeepsItsMaterializationMacro() {
        var result = convert(manifest("SOURCE", true));
        assertThat(result.sources()).isEmpty();
        assertThat(result.models()).singleElement().satisfies(model -> {
            assertThat(model.conversion().mode()).isEqualTo(
                com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ConversionMode.DBT_BACKED);
            assertThat(model.materialization()).isEqualTo("table");
            assertThat(model.config().get("materialized")).isEqualTo("dts_schema_only");
            assertThat(model.dependencies()).contains("macro.ods_fixture.materialization_dts_schema_only_postgres");
            var projector = new ModelPackageCanonicalProjector(mapper, new ModelSpecSnapshotCodec(mapper), new ModelImplementationChecksumCodec(mapper));
            var projection = projector.project(new ModelPackageCanonicalProjector.ProjectRequest(
                UUID.randomUUID(), UUID.randomUUID(), "ods_fixture", model, true, List.of(), List.of(), null, List.of(), null, null, null));
            assertThat(projection.issues()).isEmpty();
            var input = (ModelLifecycleContract.GeneratedInput) projection.implementationCommand().inputs().getFirst();
            assertThat(input.config()).containsEntry("buildMode", "SCHEMA_ONLY");
            assertThat(projection.modelSpecCommand().sourceRefs()).isEmpty();
        });
        assertThat(result.technicalNodes()).extracting(n -> n.dbtUniqueId())
            .contains("macro.ods_fixture.materialization_dts_schema_only_postgres");
    }

    @Test
    void rejectsUsingTheStructureMarkerOnADataProcessingModel() {
        assertThatThrownBy(() -> convert(manifest("FACT", true)))
            .hasMessageContaining("MODEL_ODS_STRUCTURE_PACKAGE_INVALID");
    }

    @Test
    void refusesAnOdsPackageWhoseRequiredOfflineMaterializationIsMissing() {
        ObjectNode manifest = manifest("SOURCE", true);
        manifest.remove("macros");
        assertThatThrownBy(() -> convert(manifest))
            .hasMessageContaining("MODEL_ODS_STRUCTURE_MACRO_MISSING");
    }

    @Test
    void rejectsDeclaredTypesThatDifferFromTheCreationConfiguration() {
        ObjectNode manifest = manifest("SOURCE", true);
        ((ObjectNode) manifest.path("nodes").path("model.ods_fixture.ods_orders").path("config").path("dts_columns").get(0))
            .put("data_type", "integer");
        assertThatThrownBy(() -> convert(manifest)).hasMessageContaining("MODEL_ODS_STRUCTURE_PACKAGE_INVALID");
    }

    @Test
    void rejectsTimestampDefaultsOnTextColumns() {
        ObjectNode manifest = manifest("SOURCE", true);
        ((ObjectNode) manifest.path("nodes").path("model.ods_fixture.ods_orders").path("config").path("dts_columns").get(1))
            .put("default", "CURRENT_TIMESTAMP");
        assertThatThrownBy(() -> convert(manifest)).hasMessageContaining("MODEL_ODS_STRUCTURE_PACKAGE_INVALID");
    }

    @Test
    void rejectsDefaultsOnIdentityColumns() {
        ObjectNode manifest = manifest("SOURCE", true);
        ((ObjectNode) manifest.path("nodes").path("model.ods_fixture.ods_orders").path("config").path("dts_columns").get(0))
            .put("default", "EXCEL_SOURCE");
        assertThatThrownBy(() -> convert(manifest)).hasMessageContaining("MODEL_ODS_STRUCTURE_PACKAGE_INVALID");
    }

    @Test
    void rejectsArbitrarySqlDefaultExpressions() {
        ObjectNode manifest = manifest("SOURCE", true);
        ((ObjectNode) manifest.path("nodes").path("model.ods_fixture.ods_orders").path("config").path("dts_columns").get(1))
            .put("default", "current_user");
        assertThatThrownBy(() -> convert(manifest)).hasMessageContaining("MODEL_ODS_STRUCTURE_PACKAGE_INVALID");
    }

    @Test
    void doesNotTurnAnOrdinarySourceModelIntoAStructureOnlyBuild() {
        var model = convert(manifest("SOURCE", false)).models().getFirst();
        assertThat(model.materialization()).isEqualTo("table");
        assertThat(model.dependencies()).doesNotContain("macro.ods_fixture.materialization_dts_schema_only_postgres");
        assertThat(model.conversion().reasonCodes()).contains("MISSING_SOURCE");
    }

    @Test
    void doesNotBypassMissingGrainForAnOdsStructure() {
        ObjectNode manifest = manifest("SOURCE", true);
        ((ObjectNode) manifest.path("nodes").path("model.ods_fixture.ods_orders").path("meta").path("dts"))
            .remove("grain");
        var model = convert(manifest).models().getFirst();
        assertThat(model.conversion().mode()).isEqualTo(
            com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ConversionMode.BLOCKED);
        assertThat(model.conversion().reasonCodes()).contains("MISSING_GRAIN");
    }

    private com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage convert(ObjectNode manifest) {
        return converter.convert(new DbtModelPackageConverter.ConversionRequest("ods-fixture", manifest, null, null, Map.of(), Set.of(), new Defaults(null, null)));
    }

    private ObjectNode manifest(String modelType, boolean structure) {
        ObjectNode manifest = mapper.createObjectNode();
        manifest.putObject("metadata").put("dbt_schema_version", "https://schemas.getdbt.com/dbt/manifest/v12.json");
        manifest.putObject("sources");
        ObjectNode model = manifest.putObject("nodes").putObject("model.ods_fixture.ods_orders");
        model.put("unique_id", "model.ods_fixture.ods_orders").put("name", "ods_orders").put("package_name", "ods_fixture")
            .put("resource_type", "model").put("original_file_path", "models/ods_orders.sql")
            .put("raw_code", "{{ config(materialized='" + (structure ? "dts_schema_only" : "table") + "') }} select cast(null as bigint) as id, cast(null as text) as payload where false");
        model.putObject("depends_on").putArray("nodes");
        ObjectNode config = model.putObject("config");
        config.put("materialized", structure ? "dts_schema_only" : "table").put("alias", "ods_orders").put("dts_ods_landing", structure).put("dts_reuse_existing", true);
        var columns = config.putArray("dts_columns");
        columns.addObject().put("name", "id").put("data_type", "bigint").put("nullable", false).put("identity", true);
        columns.addObject().put("name", "payload").put("data_type", "text").put("nullable", true);
        config.putArray("dts_primary_keys").add("id");
        ObjectNode dts = model.putObject("meta").putObject("dts");
        dts.put("modelType", modelType).put("layer", "SOURCE".equals(modelType) ? "ODS" : "DWD").put("domainCode", "Domain_Prj");
        dts.putObject("grain").put("statement", "每行一条原始记录").putArray("keys").add("id");
        dts.putObject("fieldRoles").put("id", "KEY").put("payload", "ATTRIBUTE");
        ObjectNode declared = model.putObject("columns");
        declared.putObject("id").put("name", "id").put("data_type", "bigint").putArray("tests").add("not_null");
        declared.putObject("payload").put("name", "payload").put("data_type", "text");
        ObjectNode macro = manifest.putObject("macros").putObject("macro.ods_fixture.materialization_dts_schema_only_postgres");
        macro.put("unique_id", "macro.ods_fixture.materialization_dts_schema_only_postgres").put("name", "materialization_dts_schema_only_postgres")
            .put("resource_type", "macro").put("original_file_path", "macros/dts_schema_only.sql")
            .put("macro_sql", "{% materialization dts_schema_only, adapter='postgres' %}{{ return({'relations': []}) }}{% endmaterialization %}");
        return manifest;
    }
}
