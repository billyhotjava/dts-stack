package com.yuzhi.dts.platform.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.DbtProperties;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.ScopedProjectException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class DbtScopedProjectDeclarationConflictTest {

    private static final String SHARED_PATH = "models/stg_shared.sql";
    private static final String SHARED_SQL = "select 1 as id, 2 as event_id\n";

    @TempDir
    Path workspace;

    private DbtScopedProjectService service;

    @BeforeEach
    void setUp() throws Exception {
        Files.writeString(
            workspace.resolve("dbt_project.yml"),
            "name: dts_test\nversion: 1.0.0\nconfig-version: 2\nprofile: dts_test\nmodel-paths: [models]\n"
        );
        Files.createDirectories(workspace.resolve("models"));
        DbtConfigService config = mock(DbtConfigService.class);
        when(config.resolveProjectDir()).thenReturn(workspace.toString());
        service = new DbtScopedProjectService(config, new DbtProperties());
    }

    @ParameterizedTest
    @ValueSource(strings = { "models/stg_shared.sql", "models/alternate/stg_shared.sql" })
    void rejectsSharedSqlWithConflictingMaterializations(String secondPath) throws Exception {
        var first = entry(1, artifact(SHARED_PATH, SHARED_SQL, "STG", "view", Map.of()));
        var second = entry(2, artifact(secondPath, SHARED_SQL, "STG", "table", Map.of()));

        assertThatThrownBy(() -> service.prepareCandidate(List.of(first, second)))
            .isInstanceOfSatisfying(ScopedProjectException.class, failure ->
                assertThat(failure.code()).isEqualTo("MATERIALIZATION_NODE_CONFLICT")
            );
    }

    @ParameterizedTest
    @CsvSource({
        "models/stg_shared.sql, unique_key, id, event_id",
        "models/alternate/stg_shared.sql, unique_key, id, event_id",
        "models/stg_shared.sql, incremental_strategy, append, merge",
        "models/alternate/stg_shared.sql, incremental_strategy, append, merge"
    })
    void rejectsSharedSqlWithConflictingIncrementalSettings(
        String secondPath, String key, String firstValue, String secondValue
    ) throws Exception {
        Map<String, Object> firstSettings = new LinkedHashMap<>(Map.of(
            "unique_key", "id", "incremental_strategy", "merge"
        ));
        Map<String, Object> secondSettings = new LinkedHashMap<>(firstSettings);
        firstSettings.put(key, firstValue);
        secondSettings.put(key, secondValue);
        var first = entry(1, artifact(SHARED_PATH, SHARED_SQL, "STG", "incremental", firstSettings));
        var second = entry(2, artifact(secondPath, SHARED_SQL, "STG", "incremental", secondSettings));

        assertThatThrownBy(() -> service.prepareCandidate(List.of(first, second)))
            .isInstanceOfSatisfying(ScopedProjectException.class, failure ->
                assertThat(failure.code()).isEqualTo("MATERIALIZATION_NODE_CONFLICT")
            );
    }

    @ParameterizedTest
    @ValueSource(strings = { "models/stg_shared.sql", "models/alternate/stg_shared.sql" })
    void mergesSharedSqlWithTheSameDeclaration(String secondPath) throws Exception {
        Map<String, Object> firstSettings = new LinkedHashMap<>();
        firstSettings.put("unique_key", "id");
        firstSettings.put("incremental_strategy", "merge");
        Map<String, Object> secondSettings = new LinkedHashMap<>();
        secondSettings.put("incremental_strategy", "merge");
        secondSettings.put("unique_key", "id");
        var first = entry(1, artifact(SHARED_PATH, SHARED_SQL, "STG", "incremental", firstSettings));
        var second = entry(2, artifact(secondPath, SHARED_SQL, "STG", "incremental", secondSettings));

        var prepared = service.prepareCandidate(List.of(first, second));

        Path project = Path.of(prepared.projectDir());
        assertThat(Files.readString(project.resolve(SHARED_PATH))).contains(SHARED_SQL);
        assertThat(project.resolve("models/model_1.sql")).isRegularFile();
        assertThat(project.resolve("models/model_2.sql")).isRegularFile();
        try (var files = Files.walk(project.resolve("models"))) {
            assertThat(files.filter(path -> path.getFileName().toString().equals("stg_shared.sql")).count()).isEqualTo(1);
        }
    }

    @ParameterizedTest
    @CsvSource({
        "true,false,models/stg_shared.sql",
        "false,false,models/stg_shared.sql",
        "true,true,models/stg_shared.sql",
        "false,true,models/stg_shared.sql",
        "true,false,models/alternate/stg_shared.sql",
        "false,false,models/alternate/stg_shared.sql",
        "true,true,models/alternate/stg_shared.sql",
        "false,true,models/alternate/stg_shared.sql"
    })
    void mergesTheSameSqlAsASelectedModelAndAnotherModelsDependency(
        boolean modelFirst, boolean structureBuild, String stgPath
    ) throws Exception {
        Map<String, Object> settings = Map.of("unique_key", "id", "incremental_strategy", "delete+insert");
        CandidateArtifact model = artifact(SHARED_PATH, SHARED_SQL, "MODEL", "incremental", settings);
        CandidateArtifact stg = artifact(stgPath, SHARED_SQL, "STG", "incremental", settings);
        int modelId = modelFirst ? 1 : 2;
        int dependentId = modelFirst ? 2 : 1;
        CandidateArtifactEntry selected = new CandidateArtifactEntry(
            new UUID(0, modelId), 1, "a".repeat(64), 1, "b".repeat(64),
            "model.dts_test.stg_shared", List.of(model)
        );
        CandidateArtifactEntry dependent = entry(dependentId, stg);
        if (structureBuild) {
            Files.createDirectories(workspace.resolve("macros"));
            Files.writeString(workspace.resolve("macros/dts_structure_create.sql"),
                "{% materialization dts_structure_table, adapter='postgres' %}{% endmaterialization %}\n");
        }

        var project = service.prepareCandidate(List.of(selected, dependent),
            structureBuild ? CandidateOrigin.STRUCTURE_BUILD : CandidateOrigin.BATCH_WORKBENCH);

        Path projectPath = Path.of(project.projectDir());
        String actual = Files.readString(projectPath.resolve(SHARED_PATH));
        try (var files = Files.walk(projectPath.resolve("models"))) {
            assertThat(files.filter(path -> path.getFileName().toString().equals("stg_shared.sql")).count()).isEqualTo(1);
        }
        assertThat(actual).contains(SHARED_SQL, "materialized='incremental'");
        if (structureBuild) {
            assertThat(actual).contains("materialized='dts_structure_table'", "dts_build_purpose='STRUCTURE_BUILD'");
        } else {
            assertThat(actual).doesNotContain("dts_build_purpose", "materialized='dts_structure_table'");
        }
    }

    private CandidateArtifactEntry entry(int id, CandidateArtifact shared) throws Exception {
        String name = "model_" + id;
        return new CandidateArtifactEntry(
            new UUID(0, id), 1, "a".repeat(64), 1, "b".repeat(64), "model.dts_test." + name,
            List.of(
                artifact("models/" + name + ".sql", "select * from {{ ref('stg_shared') }}\n", "MODEL", "table", Map.of()),
                shared
            )
        );
    }

    private static CandidateArtifact artifact(
        String path, String sql, String kind, String materialization, Map<String, Object> executionSettings
    ) throws Exception {
        String checksum = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8))
        );
        ObjectMapper mapper = new ObjectMapper();
        return mapper.readerFor(CandidateArtifact.class)
            .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .readValue(mapper.writeValueAsBytes(Map.of(
                "path", path,
                "contentChecksum", checksum,
                "content", sql,
                "nodeKind", kind,
                "materialization", materialization,
                "executionSettings", executionSettings
            )));
    }
}
