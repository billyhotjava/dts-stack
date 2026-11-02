package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.governance.QualitySqlScopeValidator;
import com.yuzhi.dts.platform.service.modeling.imports.check.ModelPackageOfflineCheck;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PatentBuildReadSetCompatibilityTest {
    private static Path archive() throws Exception {
        Path repository = ModelingIntegratedOdsBuildTest.repositoryFile("imgversion.conf").getParent();
        Path assets = repository.resolve("worklog/v2.2.3/s10/datagovernance");
        var delivery = new ObjectMapper().readTree(assets.resolve("06-delivery/delivery-manifest.json").toFile());
        return assets.resolve(delivery.path("modelPackages").path("patent").path("package").asText());
    }

    private static CandidateArtifact artifact(ZipFile zip, String path) throws Exception {
        return new CandidateArtifact(path, "read-set-test",
            new String(zip.getInputStream(zip.getEntry(path)).readAllBytes(), StandardCharsets.UTF_8));
    }

    private static List<CandidateArtifact> modelArtifacts(ZipFile zip, String path) throws Exception {
        var artifacts = new ArrayList<CandidateArtifact>();
        artifacts.add(artifact(zip, path));
        // Match the imported candidate closure; global on-run-start hooks are supplied by the runtime.
        if (path.startsWith("models/ods/")) {
            artifacts.add(artifact(zip, "macros/dts_schema_only.sql"));
        }
        if (path.startsWith("models/dwd/")) {
            artifacts.add(artifact(zip, "models/stg/stg_patent__register.sql"));
        }
        return artifacts;
    }

    private static CandidateArtifactEntry entry(String model, List<CandidateArtifact> artifacts) {
        return new CandidateArtifactEntry(UUID.randomUUID(), 1, model, 1, "implementation", "model.patent_reverse_model." + model, artifacts);
    }

    @Test
    void currentFormalPatentArchivePassesTheRealPreBuildCheck() throws Exception {
        var report = ModelPackageOfflineCheck.check(archive());
        assertThat(report.models()).isEqualTo(6);
        assertThat(report.errors()).as(report.findings().toString()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"models/ods/ods_patent_register.sql", "models/dim/dim_patent_lifecycle_status.sql", "models/dim/dim_patent_type.sql"})
    void rootsPassReadSetVerificationInIsolation(String modelPath) throws Exception {
        try (var zip = new ZipFile(archive().toFile())) {
            var artifacts = modelArtifacts(zip, modelPath);
            assertThatCode(() -> ModelingSqlReadSetGuard.requireArtifacts(List.of(entry(modelPath, artifacts)), List.of()))
                .doesNotThrowAnyException();
        }
    }

    @Test
    void wholePatentCandidateVerifiesSixModelsAndTheirTechnicalDependency() throws Exception {
        try (var zip = new ZipFile(archive().toFile())) {
            var entries = new ArrayList<CandidateArtifactEntry>();
            for (var item : zip.stream().filter(e -> e.getName().startsWith("models/")
                    && !e.getName().startsWith("models/stg/") && e.getName().endsWith(".sql")).toList()) {
                entries.add(entry(item.getName(), modelArtifacts(zip, item.getName())));
            }
            assertThat(entries).hasSize(6);
            assertThatCode(() -> ModelingSqlReadSetGuard.requireArtifacts(entries, List.of())).doesNotThrowAnyException();
        }
    }

    @Test
    void acceptsJsonArrayEncodingOfTheMonthlyGrainWithoutLosingTheReadSet() {
        assertThatCode(() -> ModelingSqlReadSetGuard.requireDeclared(
            "select md5(json_build_array(o.id, o.department_name)::text) from ods.patents o", List.of("ods.patents")))
            .doesNotThrowAnyException();
        assertThat(QualitySqlScopeValidator.modelingReadTables(
            "select json_build_array((select max(id) from ods.patents), null, true)"))
            .containsExactly("ods.patents");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "select json_build_array((select max(salary) from secret.payroll)) from ods.patents",
        "select json_build_array(pg_read_file('/etc/passwd')) from ods.patents",
        "select secret.json_build_array(id) from ods.patents",
        "select pg_catalog.json_build_array(id) from ods.patents",
        "select * from json_build_array(1)",
        "select json_build_array(id order by (select max(salary) from secret.payroll)) from ods.patents"
    })
    void jsonArrayEncodingCannotHideUndeclaredSourcesOrUnsafeFunctions(String sql) {
        assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared(sql, List.of("ods.patents")))
            .isInstanceOf(ModelSpecException.class);
    }

}
