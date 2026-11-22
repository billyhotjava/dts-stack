package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;

class ModelingIntegratedOdsBuildTest {
    static Path repositoryFile(String relative) {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.isRegularFile(root.resolve("services/dts-dbt/macros/dts_platform/dts_schema_only.sql"))) root = root.getParent();
        if (root == null) throw new AssertionError("Repository fixture unavailable");
        return root.resolve(relative);
    }
    static String schemaMacro() throws Exception {
        return Files.readString(repositoryFile("services/dts-dbt/macros/dts_platform/dts_schema_only.sql"));
    }
    private static void require(List<CandidateArtifact> artifacts) {
        ModelingSqlReadSetGuard.requireArtifacts(List.of(new CandidateArtifactEntry(UUID.randomUUID(), 1, "m", 1, "i",
            "model.eqp_analytics_v1.ods_eqp_node_plan_import", artifacts)), List.of());
    }
    @Test void acceptsActualIntegratedOdsConfigurationWithoutAnySource() throws Exception {
        String sql = Files.readString(repositoryFile("worklog/v2.2.3/s10/datagovernance/03-modeling/eqp/dbt/models/ods/ods_eqp_node_plan_import.sql"));
        assertThatCode(() -> ModelingSqlReadSetGuard.requireDeclared(sql, List.of())).doesNotThrowAnyException();
    }
    @Test void acceptsIdenticalPlatformMaterializationAndInstalledDbtMacros() throws Exception {
        List<CandidateArtifact> artifacts = new ArrayList<>();
        artifacts.add(new CandidateArtifact("macros/dts_schema_only.sql", "fixture", schemaMacro()));
        try (var zip = new ZipFile(repositoryFile("worklog/v2.2.3/s10/_tools/datagovernance/legacy-inputs/eqp/models/eqp-dbt-model-20261017-integrated.zip").toFile())) {
            var manifestEntry = zip.stream().filter(e -> e.getName().endsWith("target/manifest.json")).findFirst().orElseThrow();
            var manifest = new ObjectMapper().readTree(zip.getInputStream(manifestEntry));
            for (String name : List.of("run_query", "statement")) {
                var macro = manifest.path("macros").path("macro.dbt." + name);
                assertThat(macro.path("macro_sql").asText()).isNotBlank();
                artifacts.add(new CandidateArtifact("macros/etc/statement.sql", "fixture", macro.path("macro_sql").asText()));
            }
        }
        artifacts.add(new CandidateArtifact("models/ods/example.sql", "fixture", "select cast(null as bigint) as id where false"));
        assertThatCode(() -> require(artifacts)).doesNotThrowAnyException();
    }
    @Test void rejectsChangedMaterializationAndExecutableOdsFlags() throws Exception {
        assertThatThrownBy(() -> require(List.of(new CandidateArtifact("macros/dts_schema_only.sql", "fixture",
            schemaMacro() + "\n{% macro leak() %}{{ run_query('select * from secret.payroll') }}{% endmacro %}"))))
            .isInstanceOf(ModelSpecException.class);
        for (String flag : List.of("dts_ods_landing='yes'", "dts_reuse_existing=run_query('select 1')")) {
            assertThatThrownBy(() -> ModelingSqlReadSetGuard.requireDeclared("{{ config(" + flag + ") }} select 1", List.of()))
                .isInstanceOf(ModelSpecException.class);
        }
    }

    @Test void acceptsTheActualEquipmentModelAndMacroClosure() throws Exception {
        Path project = repositoryFile("worklog/v2.2.3/s10/datagovernance/03-modeling/eqp/dbt");
        List<CandidateArtifact> artifacts = new ArrayList<>();
        try (var zip = new ZipFile(repositoryFile("worklog/v2.2.3/s10/_tools/datagovernance/legacy-inputs/eqp/models/eqp-dbt-model-20261017-integrated.zip").toFile())) {
            var manifestEntry = zip.stream().filter(e -> e.getName().endsWith("target/manifest.json")).findFirst().orElseThrow();
            var manifest = new ObjectMapper().readTree(zip.getInputStream(manifestEntry));
            Set<String> macroIds = new LinkedHashSet<>();
            macroIds.add("macro.eqp_analytics_v1.materialization_dts_schema_only_postgres");
            for (var node : manifest.path("nodes")) {
                if (!"model".equals(node.path("resource_type").asText())) continue;
                String path = node.path("original_file_path").asText();
                artifacts.add(new CandidateArtifact(path, "fixture", Files.readString(project.resolve(path))));
                for (var macro : node.path("depends_on").path("macros")) macroIds.add(macro.asText());
            }
            var queue = new ArrayList<>(macroIds);
            for (int i = 0; i < queue.size(); i++) {
                var macro = manifest.path("macros").path(queue.get(i));
                assertThat(macro.isMissingNode()).as(queue.get(i)).isFalse();
                String path = macro.path("original_file_path").asText();
                String content = Files.isRegularFile(project.resolve(path))
                    ? Files.readString(project.resolve(path)) : macro.path("macro_sql").asText();
                artifacts.add(new CandidateArtifact(path, "fixture", content));
                for (var dependency : macro.path("depends_on").path("macros"))
                    if (macroIds.add(dependency.asText())) queue.add(dependency.asText());
            }
        }
        assertThatCode(() -> require(artifacts)).doesNotThrowAnyException();
    }
}
