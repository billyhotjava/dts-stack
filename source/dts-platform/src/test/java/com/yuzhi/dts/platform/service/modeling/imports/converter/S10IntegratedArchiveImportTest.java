package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationChecksumCodec;
import com.yuzhi.dts.platform.service.modeling.ModelPackageCanonicalProjector;
import com.yuzhi.dts.platform.service.modeling.ModelSpecSnapshotCodec;
import com.yuzhi.dts.platform.service.modeling.imports.classifier.ModelConversionClassifier;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ConversionMode;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.Defaults;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArchiveInspectionContract.CandidateEligibility;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehouseLayerApplicationService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/** Regression coverage for the source-free PJM integrated delivery archive. */
class S10IntegratedArchiveImportTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void recognizesInternalOdsSourcesForEveryCanonicalModel() throws Exception {
        ModelPackage modelPackage = inspectIntegratedArchive();

        assertThat(modelPackage.sources()).isEmpty();
        assertThat(modelPackage.models()).hasSize(67);
        assertThat(modelPackage.models())
            .filteredOn(model -> Set.of("SUMMARY", "APPLICATION").contains(model.semantics().modelType()))
            .hasSize(31)
            .allSatisfy(model -> {
                assertThat(model.conversion().mode()).as(model.dbtUniqueId()).isEqualTo(ConversionMode.DBT_BACKED);
                assertThat(model.semantics().sourceRefs()).as(model.dbtUniqueId()).isNotEmpty()
                    .allSatisfy(source -> {
                        assertThat(source.kind()).isEqualTo("DBT_MODEL");
                        assertThat(modelPackage.models()).anySatisfy(upstream -> {
                            assertThat(upstream.dbtUniqueId()).isEqualTo(source.ref());
                            assertThat(upstream.semantics().modelType()).isEqualTo("SOURCE");
                        });
                    });
            });
        var compatibility = new DbtCompatibilityEvaluator().evaluate(modelPackage);
        var report = new DbtArchiveInspectionReportProjector().project(modelPackage, compatibility);
        assertThat(report.candidates()).hasSize(67)
            .allSatisfy(candidate -> assertThat(candidate.eligibility()).isEqualTo(CandidateEligibility.ELIGIBLE));
    }

    @Test
    void keepsEveryOdsPreviewChecksumStableThroughTheActualLayerResolver() throws Exception {
        ModelPackage modelPackage = inspectIntegratedArchive();
        var codec = new ModelSpecSnapshotCodec(mapper);
        var projector = new ModelPackageCanonicalProjector(mapper, codec, new ModelImplementationChecksumCodec(mapper));
        var layerResolver = new WarehouseLayerApplicationService(null, null, null);
        var odsModels = modelPackage.models().stream()
            .filter(model -> "SOURCE".equals(model.semantics().modelType())).toList();
        assertThat(odsModels).hasSize(13);
        SoftAssertions softly = new SoftAssertions();
        for (var model : odsModels) {
            var projection = projector.project(new ModelPackageCanonicalProjector.ProjectRequest(
                UUID.randomUUID(), UUID.randomUUID(), modelPackage.dbt().projectName(), model, true,
                List.of(), List.of(), null, List.of(), null, null, null));
            assertThat(projection.issues()).as(model.dbtUniqueId()).isEmpty();
            var previewCommand = projection.modelSpecCommand();
            var resolved = layerResolver.resolveSelection(previewCommand.warehouseLayerCode(), previewCommand.layer());
            var appliedCommand = previewCommand.withLayerSelection(resolved.canonicalLayer(), resolved.code());
            softly.assertThat(previewCommand.warehouseLayerCode()).as(model.dbtUniqueId()).isEqualTo(resolved.code());
            softly.assertThat(projection.modelSpecChecksum()).as(model.dbtUniqueId())
                .isEqualTo(codec.contentChecksum(appliedCommand));
            assertThat(model.semantics().sourceRefs()).as(model.dbtUniqueId()).isEmpty();
        }
        softly.assertAll();
    }

    @Test
    void doesNotInventASourceFromAnUnclassifiedTechnicalDependency() throws Exception {
        var manifest = mapper.readTree("""
            {
              "metadata": {"dbt_schema_version": "https://schemas.getdbt.com/dbt/manifest/v12.json"},
              "sources": {},
              "nodes": {
                "model.pjm.stg_unknown": {
                  "unique_id": "model.pjm.stg_unknown", "name": "stg_unknown", "resource_type": "model",
                  "original_file_path": "models/stg_unknown.sql", "raw_code": "select 1 as id",
                  "config": {"materialized": "ephemeral"}, "depends_on": {"nodes": []},
                  "columns": {"id": {"name": "id", "data_type": "integer"}}
                },
                "model.pjm.summary": {
                  "unique_id": "model.pjm.summary", "name": "summary", "resource_type": "model",
                  "original_file_path": "models/summary.sql", "raw_code": "select id from {{ ref('stg_unknown') }}",
                  "config": {"materialized": "table"}, "depends_on": {"nodes": ["model.pjm.stg_unknown"]},
                  "columns": {"id": {"name": "id", "data_type": "integer"}},
                  "meta": {"dts": {"modelType": "SUMMARY", "layer": "DWS", "domainCode": "PJM",
                    "grain": {"statement": "One row per id", "keys": ["id"]}, "fieldRoles": {"id": "KEY"}}}
                }
              }
            }
            """);
        var modelPackage = new DbtModelPackageConverter(mapper, new ModelConversionClassifier()).convert(
            new DbtModelPackageConverter.ConversionRequest("unclassified-upstream", manifest, null, null,
                Map.of(), Set.of("model.pjm.summary"), new Defaults(null, null)));

        assertThat(modelPackage.models()).singleElement().satisfies(model -> {
            assertThat(model.conversion().mode()).isEqualTo(ConversionMode.BLOCKED);
            assertThat(model.conversion().reasonCodes()).contains("MISSING_SOURCE");
            assertThat(model.semantics().sourceRefs()).isEmpty();
        });
    }

    private ModelPackage inspectIntegratedArchive() throws Exception {
        Path relative = Path.of("worklog/v2.2.3/s10/_tools/datagovernance/legacy-inputs/pjm/models/pjm-dbt-model-20261015-integrated.zip");
        Path archive = Files.isRegularFile(relative) ? relative : Path.of("../..").resolve(relative);
        return new DbtModelArchiveInspectService(mapper, new SafeZipExtractor()).inspect(
            new MockMultipartFile("archive", archive.getFileName().toString(), "application/zip", Files.readAllBytes(archive)));
    }
}
