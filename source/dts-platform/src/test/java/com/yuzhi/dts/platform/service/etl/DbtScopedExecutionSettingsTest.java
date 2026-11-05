package com.yuzhi.dts.platform.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.DbtProperties;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class DbtScopedExecutionSettingsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SQL = "select 1 as id, 2 as tenant_id\n";
    @TempDir Path workspace;
    private DbtScopedProjectService service;

    @BeforeEach
    void setUp() throws Exception {
        Files.writeString(workspace.resolve("dbt_project.yml"),
            "name: dts_test\nversion: '1.0'\nconfig-version: 2\nprofile: dts_test\n");
        Files.createDirectories(workspace.resolve("models"));
        DbtConfigService config = mock(DbtConfigService.class);
        when(config.resolveProjectDir()).thenReturn(workspace.toString());
        service = new DbtScopedProjectService(config, new DbtProperties());
    }

    @Test
    void restoresAStringUniqueKeyAndTheDeleteInsertStrategy() throws Exception {
        String actual = prepare(SQL, Map.of("unique_key", "id", "incremental_strategy", "delete+insert"));
        System.out.println("BEGIN_DTS_INCREMENTAL_RENDERED_SQL\n" + actual);
        System.out.println("END_DTS_INCREMENTAL_RENDERED_SQL");
        assertThat(renderedSettings(actual)).containsExactlyInAnyOrderEntriesOf(
            Map.of("unique_key", "id", "incremental_strategy", "delete+insert"));
    }

    @Test
    void keepsCompositeUniqueKeysAsAJsonArray() throws Exception {
        String actual = prepare(SQL, Map.of("unique_key", List.of("tenant_id", "id"), "incremental_strategy", "merge"));
        assertThat(renderedSettings(actual).get("unique_key")).isEqualTo(List.of("tenant_id", "id"));
        assertThat(renderedSettings(actual).get("incremental_strategy")).isEqualTo("merge");
    }

    @Test
    void leavesSqlConfigurationAfterTheImportedExecutionDefaults() throws Exception {
        String sql = "{{ config(unique_key='tenant_id', incremental_strategy='append') }}\n" + SQL;
        String actual = prepare(sql, Map.of("unique_key", "id", "incremental_strategy", "delete+insert"));
        renderedSettings(actual);
        assertThat(actual.indexOf("config(**fromjson(")).isLessThan(actual.indexOf(sql));
    }

    @Test
    void doesNotRestorePackageExecutionTargetsOrHooks() throws Exception {
        String actual = prepare(SQL, Map.of(
            "unique_key", "id", "schema", "package_schema", "database", "package_database",
            "alias", "package_alias", "post-hook", "select untrusted_hook()"));
        assertThat(renderedSettings(actual)).containsExactlyInAnyOrderEntriesOf(Map.of("unique_key", "id"));
        assertThat(actual).doesNotContain("package_schema", "package_database", "package_alias", "untrusted_hook");
    }

    @Test
    void settingsOrderDoesNotChangeTheImmutableBundle() throws Exception {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("unique_key", List.of("tenant_id", "id"));
        first.put("incremental_strategy", "delete+insert");
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("incremental_strategy", "delete+insert");
        second.put("unique_key", List.of("tenant_id", "id"));
        var left = service.prepareCandidate(List.of(entry(artifact(SQL, first))));
        var right = service.prepareCandidate(List.of(entry(artifact(SQL, second))));
        assertThat(left.bundleChecksum()).isEqualTo(right.bundleChecksum());
    }

    @Test
    void structureBuildStillAppliesItsCreateOnlyMaterializationLast() throws Exception {
        Files.createDirectories(workspace.resolve("macros"));
        Files.writeString(workspace.resolve("macros/dts_structure_create.sql"),
            "{% materialization dts_structure_table, adapter='postgres' %}{% endmaterialization %}\n");
        var project = service.prepareCandidate(
            List.of(entry(artifact(SQL, Map.of("unique_key", "id", "incremental_strategy", "delete+insert")))),
            CandidateOrigin.STRUCTURE_BUILD);
        String actual = Files.readString(Path.of(project.projectDir()).resolve("models/incremental_node.sql"));
        renderedSettings(actual);
        assertThat(actual.lastIndexOf("materialized='dts_structure_table'"))
            .isGreaterThan(actual.indexOf(SQL));
    }

    @ParameterizedTest
    @MethodSource("unsafeUniqueKeys")
    void rejectsAnExecutionKeyThatIsNotAFieldName(Object key) {
        assertThatThrownBy(() -> prepare(SQL, Map.of("unique_key", key)))
            .isInstanceOf(DbtScopedProjectService.ScopedProjectException.class)
            .extracting(error -> ((DbtScopedProjectService.ScopedProjectException) error).code())
            .isEqualTo("MATERIALIZATION_EXECUTION_SETTING_INVALID");
    }

    static Stream<Object> unsafeUniqueKeys() {
        return Stream.of("id); delete from other_table; --", "concat(tenant_id, id)", List.of("id", "other.id"), 42);
    }

    @Test
    void rejectsAnIncrementalStrategyContainingJinjaCode() {
        assertThatThrownBy(() -> prepare(SQL, Map.of("incremental_strategy", "append') }}{{ run_query('delete')")))
            .isInstanceOf(DbtScopedProjectService.ScopedProjectException.class)
            .extracting(error -> ((DbtScopedProjectService.ScopedProjectException) error).code())
            .isEqualTo("MATERIALIZATION_EXECUTION_SETTING_INVALID");
    }

    private String prepare(String sql, Map<String, Object> settings) throws Exception {
        var project = service.prepareCandidate(List.of(entry(artifact(sql, settings))));
        return Files.readString(Path.of(project.projectDir()).resolve("models/incremental_node.sql"));
    }

    private static CandidateArtifact artifact(String sql, Map<String, Object> settings) throws Exception {
        // The JSON boundary lets the pre-fix record ignore the new field, so RED reports the missing behavior.
        return JSON.readerFor(CandidateArtifact.class).without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .readValue(JSON.writeValueAsString(Map.of(
                "path", "models/incremental_node.sql", "contentChecksum", sha256(sql), "content", sql,
                "nodeKind", "MODEL", "materialization", "incremental", "executionSettings", settings)));
    }

    private static CandidateArtifactEntry entry(CandidateArtifact artifact) {
        return new CandidateArtifactEntry(UUID.fromString("30000000-0000-0000-0000-000000000001"),
            1, "a".repeat(64), 1, "b".repeat(64), "model.dts_test.incremental_node", List.of(artifact));
    }

    private static Map<String, Object> renderedSettings(String sql) throws Exception {
        String marker = "{{ config(**fromjson(";
        int start = sql.indexOf(marker);
        assertThat(start).as("imported incremental settings must be rendered before the model SQL").isNotNegative();
        int end = sql.indexOf(")) }}", start);
        assertThat(end).isGreaterThan(start);
        String literal = sql.substring(start + marker.length(), end);
        String json = JSON.readValue(literal, String.class);
        return JSON.readValue(json, new TypeReference<>() {});
    }

    private static String sha256(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }
}
