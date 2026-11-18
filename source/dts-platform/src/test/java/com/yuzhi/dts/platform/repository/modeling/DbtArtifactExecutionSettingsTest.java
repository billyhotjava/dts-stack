package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class DbtArtifactExecutionSettingsTest {
    private static final UUID MODEL = UUID.fromString("20000000-0000-0000-0000-000000000004");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PROJECT = """
        name: patent
        model-paths: [models]
        models:
          +unique_key: global_id
          +incremental_strategy: append
          other_project:
            +unique_key: other_id
          patent:
            +unique_key: project_id
            dwd:
              +incremental_strategy: delete+insert
              register:
                +unique_key: [id, line_id]
            staging:
              dependency:
                +unique_key: dependency_id
                +incremental_strategy: merge
        """;

    @Test
    void flatConfigRetainsOnlyDeclaredIncrementalSettings() {
        assertThat(DbtArtifactExecutionSettings.read(
            "{\"unique_key\":[\"id\",\"batch_id\"],\"incremental_strategy\":\"merge\",\"schema\":\"external\",\"database\":\"other\",\"alias\":\"elsewhere\"}",
            "models/dwd/register.sql"
        )).isEqualTo(Map.of("unique_key", List.of("id", "batch_id"), "incremental_strategy", "merge"));
        assertThat(DbtArtifactExecutionSettings.read("{\"unique_key\":null}", "models/dwd/register.sql")).isEmpty();
        assertThat(DbtArtifactExecutionSettings.read(null, "models/dwd/register.sql")).isEmpty();
    }

    @Test
    void bundleAppliesGlobalProjectFolderAndNodeOverridesInOrder() throws Exception {
        String manifest = bundle(Map.of("dbt_project.yml", PROJECT));

        assertThat(DbtArtifactExecutionSettings.read(manifest, "models/dwd/register.sql"))
            .isEqualTo(Map.of("unique_key", List.of("id", "line_id"), "incremental_strategy", "delete+insert"));
        assertThat(DbtArtifactExecutionSettings.read(manifest, "models/dwd/other.sql"))
            .isEqualTo(Map.of("unique_key", "project_id", "incremental_strategy", "delete+insert"));
        assertThat(DbtArtifactExecutionSettings.read(manifest, "models/root.sql"))
            .isEqualTo(Map.of("unique_key", "project_id", "incremental_strategy", "append"));
    }

    @Test
    void bundleKeepsGlobalConfigWhenCurrentProjectHasNoOverrides() throws Exception {
        String manifest = bundle(Map.of("dbt_project.yml", """
            name: patent
            models:
              unique_key: global_id
              +incremental_strategy: append
              other_project:
                +unique_key: other_id
            """));

        assertThat(DbtArtifactExecutionSettings.read(manifest, "models/register.sql"))
            .isEqualTo(Map.of("unique_key", "global_id", "incremental_strategy", "append"));
    }

    @Test
    void bundleResolvesFoldersRelativeToConfiguredModelPath() throws Exception {
        String manifest = bundle(Map.of("dbt_project.yml", """
            name: patent
            model-paths: [warehouse, transforms]
            models:
              patent:
                dwd:
                  register:
                    +unique_key: id
                    +incremental_strategy: merge
            """));

        assertThat(DbtArtifactExecutionSettings.read(manifest, "warehouse/dwd/register.sql"))
            .isEqualTo(Map.of("unique_key", "id", "incremental_strategy", "merge"));
        assertThat(DbtArtifactExecutionSettings.read(manifest, "transforms/dwd/register.sql"))
            .isEqualTo(Map.of("unique_key", "id", "incremental_strategy", "merge"));
    }

    @Test
    void schemaNodeConfigOverridesProjectConfigAndCannotOverrideTarget() throws Exception {
        String manifest = bundle(Map.of(
            "dbt_project.yml", PROJECT,
            "models/dwd/schema.yaml", """
                version: 2
                models:
                  - name: another
                    config:
                      unique_key: ignored_id
                  - name: register
                    config:
                      unique_key: schema_id
                      incremental_strategy: merge
                      schema: external
                      database: other
                      alias: elsewhere
                """
        ));

        assertThat(DbtArtifactExecutionSettings.read(manifest, "models/dwd/register.sql"))
            .isEqualTo(Map.of("unique_key", "schema_id", "incremental_strategy", "merge"));
        assertThat(DbtArtifactExecutionSettings.read(manifest, "models/dwd/other.sql"))
            .isEqualTo(Map.of("unique_key", "project_id", "incremental_strategy", "delete+insert"));
    }

    @Test
    void schemaNullIsUndeclaredAndNonModelArtifactGetsNoSettings() throws Exception {
        String manifest = bundle(Map.of(
            "dbt_project.yml", PROJECT,
            "models/schema.yml", """
                version: 2
                models:
                  - name: register
                    config:
                      unique_key: null
                """
        ));

        assertThat(DbtArtifactExecutionSettings.read(manifest, "models/dwd/register.sql"))
            .isEqualTo(Map.of("unique_key", List.of("id", "line_id"), "incremental_strategy", "delete+insert"));
        assertThat(DbtArtifactExecutionSettings.read(manifest, "models/schema.yml")).isEmpty();
        assertThat(DbtArtifactExecutionSettings.read(manifest, "macros/register.sql")).isEmpty();
    }

    @Test
    void actualBuildMapperResolvesDependencySettingsFromItsOwnPathInOwnersBundle() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        String manifest = bundle(Map.of("dbt_project.yml", PROJECT));
        List<ResultSet> rows = List.of(
            artifact("models/dwd/register.sql", "MODEL", manifest),
            artifact("models/staging/dependency.sql", "STG", manifest)
        );
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Object>>any(), any(Object[].class)))
            .thenAnswer(call -> mapped(call.getArgument(1), rows));

        var artifacts = new ModelMaterializationBuildRepository(jdbc, JSON, new ModelMaterializationProperties())
            .currentArtifacts("tenant-a", MODEL, 1, "m", 1, "DBT_MANAGED");

        assertThat(artifacts).hasSize(2);
        assertThat(artifacts.getFirst().executionSettings())
            .isEqualTo(Map.of("unique_key", List.of("id", "line_id"), "incremental_strategy", "delete+insert"));
        assertThat(artifacts.getLast().executionSettings())
            .isEqualTo(Map.of("unique_key", "dependency_id", "incremental_strategy", "merge"));
    }

    @Test
    void actualOperationalMapperRestoresWholeBundleSettingsForEachSqlNode() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        String manifest = bundle(Map.of("dbt_project.yml", PROJECT));
        List<ResultSet> rows = List.of(
            artifact("models/dwd/register.sql", "MODEL", manifest),
            artifact("models/staging/dependency.sql", "STG", manifest)
        );
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Object>>any(), any()))
            .thenAnswer(call -> mapped(call.getArgument(1), rows));

        when(jdbc.queryForObject(anyString(), org.mockito.ArgumentMatchers.eq(Integer.class), org.mockito.ArgumentMatchers.eq(MODEL)))
            .thenReturn(1);
        var artifacts = new PlanOperationalRunRepository(jdbc).loadScope(MODEL).entries().getFirst().artifacts();

        assertThat(artifacts).hasSize(2);
        assertThat(artifacts.getFirst().executionSettings())
            .isEqualTo(Map.of("unique_key", List.of("id", "line_id"), "incremental_strategy", "delete+insert"));
        assertThat(artifacts.getLast().executionSettings())
            .isEqualTo(Map.of("unique_key", "dependency_id", "incremental_strategy", "merge"));
    }

    private static String bundle(Map<String, String> files) throws Exception {
        List<Map<String, Object>> entries = files.entrySet().stream()
            .map(file -> Map.<String, Object>of("path", file.getKey(), "content", file.getValue()))
            .toList();
        return JSON.writeValueAsString(Map.of("manifestVersion", 1, "projectKey", "patent", "files", entries));
    }

    private static ResultSet artifact(String path, String kind, String settings) throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.getString("path")).thenReturn(path);
        when(row.getString("artifact_key")).thenReturn("SQL:" + path);
        when(row.getString("content")).thenReturn("select 1 as id");
        when(row.getString("node_kind")).thenReturn(kind);
        when(row.getString("materialization")).thenReturn("incremental");
        when(row.getString("execution_settings")).thenReturn(settings);
        when(row.getObject("model_spec_id", UUID.class)).thenReturn(MODEL);
        return row;
    }

    private static List<Object> mapped(RowMapper<Object> mapper, List<ResultSet> rows) throws Exception {
        List<Object> values = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) values.add(mapper.mapRow(rows.get(i), i));
        return values;
    }
}
