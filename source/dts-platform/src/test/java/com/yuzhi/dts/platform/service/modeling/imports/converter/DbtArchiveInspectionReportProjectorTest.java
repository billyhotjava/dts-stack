package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.ModelPackageFixtures;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ConversionMode;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ConversionResult;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArchiveInspectionContract.CandidateEligibility;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArchiveInspectionContract.PackageProfile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class DbtArchiveInspectionReportProjectorTest {

    private final DbtModelArchiveInspectService inspector = new DbtModelArchiveInspectService(
        new ObjectMapper(),
        new SafeZipExtractor()
    );
    private final DbtArchiveInspectionReportProjector projector = new DbtArchiveInspectionReportProjector();

    @Test
    void identifiesMissingFieldRolesInThePjmBudgetArchiveBeforePreview() throws Exception {
        Path module = Path.of("").toAbsolutePath().normalize();
        Path repository = module.endsWith(Path.of("source", "dts-platform")) ? module.getParent().getParent() : module;
        Path fixture = repository.resolve("worklog/v2.2.4/s10/datagovernance/06-delivery/packages/pjm/"
            + "pjm-dbt-model-20261113-r7-integrated.zip");
        String budgetId = "model.pm_analytics_v3.biz_dwd_budget_v2";
        ModelPackage modelPackage = inspector.inspect(
            new MockMultipartFile("archive", fixture.getFileName().toString(), "application/zip", Files.readAllBytes(fixture))
        );

        var report = projector.project(modelPackage, new DbtCompatibilityEvaluator().evaluate(modelPackage));

        assertThat(report.summary().blocked()).isEqualTo(1);
        assertThat(report.candidates()).filteredOn(candidate -> budgetId.equals(candidate.dbtUniqueId()))
            .singleElement().satisfies(candidate -> {
                assertThat(candidate.eligibility()).isEqualTo(CandidateEligibility.BLOCKED);
                assertThat(candidate.diagnosticCodes()).containsExactly("FIELD_ROLE_MISSING");
            });
        assertThat(report.diagnostics()).filteredOn(diagnostic -> "FIELD_ROLE_MISSING".equals(diagnostic.code()))
            .singleElement().satisfies(diagnostic -> {
                assertThat(diagnostic.modelUniqueId()).isEqualTo(budgetId);
                assertThat(diagnostic.blocksImport()).isTrue();
                assertThat(diagnostic.message()).contains("is_latest_snapshot", "重新上传");
            });
    }

    @Test
    void reportsTheRealPjmArtifactArchiveAsImportable() throws Exception {
        Path module = Path.of("").toAbsolutePath().normalize();
        Path repository = module.endsWith(Path.of("source", "dts-platform")) ? module.getParent().getParent() : module;
        Path fixture = repository.resolve("worklog/v2.2.3/s10/_tools/datagovernance/legacy-inputs/pjm/models/pjm-dbt-model-v4.zip");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isRegularFile(fixture), "PJM repository fixture is unavailable");

        ModelPackage modelPackage = inspector.inspect(
            new MockMultipartFile("archive", fixture.getFileName().toString(), "application/zip", Files.readAllBytes(fixture))
        );
        var compatibility = new DbtCompatibilityEvaluator().evaluate(modelPackage);
        var report = projector.project(modelPackage, compatibility);

        assertThat(report.packageProfile()).isEqualTo(PackageProfile.ARTIFACT_RICH);
        assertThat(report.summary().discovered()).isEqualTo(43);
        assertThat(report.summary().technicalOnly()).isGreaterThanOrEqualTo(10);
        assertThat(report.summary().eligible()).isEqualTo(43);
        assertThat(report.summary().requiresMapping()).isZero();
        assertThat(report.summary().blocked()).isZero();
        assertThat(report.candidates()).allSatisfy(candidate ->
            assertThat(candidate.eligibility()).isEqualTo(CandidateEligibility.ELIGIBLE)
        );
        assertThat(report.diagnostics()).noneSatisfy(diagnostic -> assertThat(diagnostic.blocksImport()).isTrue());
    }

    @Test
    void technicalConversionFailuresRemainBlocking() {
        ModelPackage fixture = ModelPackageFixtures.validPackage();
        PackageModel original = fixture.models().getFirst();
        PackageModel blocked = new PackageModel(original.dbtUniqueId(), original.name(), original.description(),
            original.resourcePath(), original.sql(), original.materialization(), original.config(), original.tags(),
            original.columns(), original.tests(), original.dependencies(), original.semantics(),
            new ConversionResult(ConversionMode.BLOCKED, List.of("SOURCE_FIELDS_UNVERIFIED")));
        ModelPackage input = new ModelPackage(fixture.schemaVersion(), fixture.packageId(), fixture.packageChecksum(),
            fixture.dbt(), fixture.defaults(), fixture.sources(), fixture.technicalNodes(), List.of(blocked), fixture.issues());
        var report = projector.project(input, new DbtCompatibilityEvaluator().evaluate(input));
        assertThat(report.summary().blocked()).isEqualTo(1);
        assertThat(report.diagnostics()).anySatisfy(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("SOURCE_FIELDS_UNVERIFIED");
            assertThat(diagnostic.blocksImport()).isTrue();
            assertThat(diagnostic.severity()).isEqualTo(DbtArchiveInspectionContract.DiagnosticSeverity.ERROR);
        });
    }

    @Test
    void distinguishesEligibleAndBusinessMappingCandidatesWithoutWeakeningTechnicalBlocks() {
        ModelPackage fixture = ModelPackageFixtures.validPackage();
        PackageModel original = fixture.models().getFirst();
        PackageModel mappingCandidate = new PackageModel(
            original.dbtUniqueId(),
            original.name(),
            original.description(),
            original.resourcePath(),
            original.sql(),
            original.materialization(),
            original.config(),
            original.tags(),
            original.columns(),
            original.tests(),
            original.dependencies(),
            original.semantics(),
            new ConversionResult(ConversionMode.BLOCKED, List.of("SOURCE_SEMANTICS_INCOMPLETE"))
        );
        ModelPackage mappingPackage = new ModelPackage(
            fixture.schemaVersion(),
            fixture.packageId(),
            fixture.packageChecksum(),
            fixture.dbt(),
            fixture.defaults(),
            fixture.sources(),
            fixture.technicalNodes(),
            List.of(mappingCandidate),
            fixture.issues()
        );

        var artifactReport = projector.project(fixture, new DbtCompatibilityEvaluator().evaluate(fixture));
        var mappingReport = projector.project(mappingPackage, new DbtCompatibilityEvaluator().evaluate(mappingPackage));

        assertThat(artifactReport.packageProfile()).isEqualTo(PackageProfile.ARTIFACT_RICH);
        assertThat(artifactReport.candidates()).singleElement().extracting("eligibility").isEqualTo(CandidateEligibility.ELIGIBLE);
        assertThat(artifactReport.diagnostics())
            .filteredOn(diagnostic -> "SAFE_SQL_SUBSET".equals(diagnostic.code()))
            .singleElement()
            .satisfies(diagnostic -> {
                assertThat(diagnostic.message()).isEqualTo("SQL 可转换为可视化模型");
                assertThat(diagnostic.severity()).isEqualTo(DbtArchiveInspectionContract.DiagnosticSeverity.INFO);
                assertThat(diagnostic.axis()).isEqualTo(DbtArchiveInspectionContract.DiagnosticAxis.IMPORT_PROJECTION);
                assertThat(diagnostic.blocksImport()).isFalse();
            });
        assertThat(mappingReport.candidates())
            .singleElement()
            .extracting("eligibility")
            .isEqualTo(CandidateEligibility.REQUIRES_MAPPING);
        assertThat(mappingReport.summary().requiresMapping()).isEqualTo(1);
    }
}
