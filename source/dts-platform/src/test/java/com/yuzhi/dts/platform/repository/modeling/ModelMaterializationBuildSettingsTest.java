package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class ModelMaterializationBuildSettingsTest {
    private static final UUID MODEL = UUID.fromString("20000000-0000-0000-0000-000000000003");
    private static final UUID GROUP = UUID.fromString("30000000-0000-0000-0000-000000000003");
    private static final String PATH = "models/dwd/register.sql";
    private static final String SQL = "select 1 as id";
    private static final String SQL_CHECKSUM = ModelPackageChecksum.sha256(SQL.getBytes(StandardCharsets.UTF_8));
    private static final String SETTINGS = "{\"unique_key\":\"id\",\"incremental_strategy\":\"merge\",\"database\":\"outside\"}";
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void currentArtifactsCarryIncrementalSettingsWithoutAddingConfigFiles() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ResultSet artifact = artifactRow();
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Object>>any(), any(Object[].class)))
            .thenAnswer(call -> List.of(call.<RowMapper<Object>>getArgument(1).mapRow(artifact, 0)));

        var artifacts = new ModelMaterializationBuildRepository(jdbc, mapper, new ModelMaterializationProperties())
            .currentArtifacts("tenant-a", MODEL, 1, "m", 1, "DBT_MANAGED");

        assertThat(artifacts).hasSize(1);
        assertThat(artifacts.getFirst().path()).isEqualTo(PATH);
        assertThat(mapper.valueToTree(artifacts.getFirst()).path("executionSettings"))
            .isEqualTo(mapper.readTree("{\"unique_key\":\"id\",\"incremental_strategy\":\"merge\"}"));
    }

    @Test
    void queuedBuildScopeCarriesIncrementalSettingsAlongsideItsOriginalArtifactFingerprint() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        String artifactKey = "SQL:model.dts.register";
        String entryChecksum = digest(List.of(artifactKey, PATH, SQL_CHECKSUM));
        String dependencyChecksum = "d".repeat(64);
        String groupChecksum = digest(List.of(MODEL.toString(), entryChecksum, dependencyChecksum));
        ResultSet scope = row(Map.ofEntries(
            Map.entry("pipeline_run_id", UUID.fromString("40000000-0000-0000-0000-000000000003")),
            Map.entry("model_spec_id", MODEL), Map.entry("model_revision", 1), Map.entry("model_checksum", "m"),
            Map.entry("implementation_revision", 1), Map.entry("implementation_checksum", "i"),
            Map.entry("release_candidate_id", UUID.fromString("50000000-0000-0000-0000-000000000003")),
            Map.entry("release_candidate_version", 2), Map.entry("pipeline_run_group_id", GROUP),
            Map.entry("group_artifact_checksum", groupChecksum), Map.entry("implementation_mode", "DBT_MANAGED"),
            Map.entry("dbt_unique_id", "model.dts.register"), Map.entry("target_identifier", "public.register"),
            Map.entry("entry_artifact_checksum", entryChecksum), Map.entry("dependency_snapshot_checksum", dependencyChecksum),
            Map.entry("execution_target_key", "pg-main"), Map.entry("candidate_origin", "BATCH_WORKBENCH"),
            Map.entry("model_fields", "[{\"name\":\"id\"}]")
        ));
        ResultSet artifact = artifactRow();
        ResultSet frozen = row(Map.of("inputs_json", "[]"));
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Object>>any(), any(Object[].class)))
            .thenAnswer(call -> {
                String sql = call.getArgument(0);
                ResultSet values = sql.contains("from modeling_pipeline_run pr") ? scope
                    : sql.contains("ir.inputs_json") ? frozen : artifact;
                return List.of(call.<RowMapper<Object>>getArgument(1).mapRow(values, 0));
            });

        var result = new ModelMaterializationBuildRepository(jdbc, mapper, new ModelMaterializationProperties())
            .loadCandidateBuildScope("tenant-a", GROUP);

        assertThat(result.artifactBundleChecksum()).isEqualTo(groupChecksum);
        assertThat(result.entries().getFirst().artifacts()).hasSize(1);
        assertThat(mapper.valueToTree(result.entries().getFirst().artifacts().getFirst()).path("executionSettings"))
            .isEqualTo(mapper.readTree("{\"unique_key\":\"id\",\"incremental_strategy\":\"merge\"}"));
    }

    private ResultSet artifactRow() throws Exception {
        return row(Map.of(
            "artifact_key", "SQL:model.dts.register", "path", PATH, "content", SQL,
            "content_checksum", SQL_CHECKSUM, "artifact_type", "SQL", "node_kind", "MODEL",
            "dbt_unique_id", "model.dts.register", "materialization", "incremental", "execution_settings", SETTINGS
        ));
    }

    private static ResultSet row(Map<String, Object> values) throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.getString(anyString())).thenAnswer(call -> (String) values.get(call.getArgument(0)));
        when(row.getInt(anyString())).thenAnswer(call -> values.getOrDefault(call.getArgument(0), 0));
        when(row.getObject(anyString(), eq(UUID.class))).thenAnswer(call -> values.get(call.getArgument(0)));
        return row;
    }

    private static String digest(List<String> values) {
        return ModelPackageChecksum.sha256((String.join("\0", values) + "\0").getBytes(StandardCharsets.UTF_8));
    }
}
