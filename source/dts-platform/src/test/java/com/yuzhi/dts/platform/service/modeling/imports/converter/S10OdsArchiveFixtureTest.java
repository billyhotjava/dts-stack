package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationChecksumCodec;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.GeneratedInput;
import com.yuzhi.dts.platform.service.modeling.ModelOdsStructureSupport;
import com.yuzhi.dts.platform.service.modeling.ModelPackageCanonicalProjector;
import com.yuzhi.dts.platform.service.modeling.ModelSpecSnapshotCodec;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ConversionMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockMultipartFile;

/** Checks the delivered ZIPs through the actual archive inspector and canonical model projector. */
class S10OdsArchiveFixtureTest {
    @ParameterizedTest
    @CsvSource({"pjm,14", "finance,4"})
    void importsEveryOdsFromTheFormalPackage(String domain, int expected) throws Exception {
        Path relative = Path.of("worklog/v2.2.3/s10/_tools/datagovernance/legacy-inputs", domain, "models/ods", domain + "-ods-model.zip");
        Path archive = Files.isRegularFile(relative) ? relative : Path.of("../..").resolve(relative);
        ObjectMapper mapper = new ObjectMapper();
        var service = new DbtModelArchiveInspectService(mapper, new SafeZipExtractor());
        var modelPackage = service.inspect(new MockMultipartFile("file", domain + "-ods-model.zip", "application/zip", Files.readAllBytes(archive)));
        assertThat(modelPackage.sources()).isEmpty();
        assertThat(modelPackage.models()).hasSize(expected);
        assertThat(modelPackage.issues()).noneSatisfy(issue -> assertThat(issue.severity()).isEqualTo("ERROR"));
        assertThat(modelPackage.technicalNodes()).extracting(node -> node.dbtUniqueId())
            .contains("macro.s10_" + domain + "_ods.materialization_dts_schema_only_postgres",
                "macro.s10_" + domain + "_ods.dts_schema_physical_type");
        var projector = new ModelPackageCanonicalProjector(mapper, new ModelSpecSnapshotCodec(mapper), new ModelImplementationChecksumCodec(mapper));
        for (var model : modelPackage.models()) {
            assertThat(model.conversion().mode()).isEqualTo(ConversionMode.DBT_BACKED);
            assertThat(ModelOdsStructureSupport.isStructure(model)).isTrue();
            assertThat(model.semantics().sourceRefs()).isEmpty();
            assertThat(model.semantics().grain().keys()).containsExactly("id");
            var projection = projector.project(new ModelPackageCanonicalProjector.ProjectRequest(
                UUID.randomUUID(), UUID.randomUUID(), modelPackage.packageId(), model, true,
                List.of(), List.of(), null, List.of(), null, null, null));
            assertThat(projection.issues()).isEmpty();
            assertThat(((GeneratedInput) projection.implementationCommand().inputs().getFirst()).config())
                .containsEntry("buildMode", "SCHEMA_ONLY");
        }
    }
}
