package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelRunSchemaArtifactsTest {

    private static final String ROOT = "models/dwd/budget.sql";
    private static final CandidateArtifact SQL = artifact(ROOT, "select 1 as budget_id", "MODEL");
    private static final String PINNED_SCHEMA = """
        {"columns":[{"name":"budget_id","dataType":"int8","tests":["not_null"]},
        {"name":"observed_at","dataType":"timestamp without time zone"}],"tests":["custom"]}
        """;

    @Test
    void convertsTheExactImportedRootSchemaIntoADbtColumnContract() {
        var rootSchema = artifact(ROOT + "#schema", PINNED_SCHEMA, "MODEL");
        var stageSchema = artifact("models/stg/staged_budget.sql#schema", "{\"columns\":[]}", "STG");
        var result = ModelRunSchemaArtifacts.forDataRun(List.of(entry(SQL, rootSchema, stageSchema)), true).getFirst();

        assertThat(result.artifacts()).extracting(CandidateArtifact::path).containsExactly(ROOT, ROOT + ".dts-run-contract.yml");
        assertThat(result.artifacts().getLast().content())
            .contains("budget_id", "data_type: bigint", "observed_at", "timestamp without time zone")
            .doesNotContain("not_null", "custom");
    }

    @Test
    void existingCompleteYamlRemainsTheOnlyColumnContract() {
        var schema = artifact(ROOT + "#schema", PINNED_SCHEMA, "MODEL");
        var yaml = artifact("models/dwd/budget.yml", """
            version: 2
            models:
              - name: budget
                columns:
                  - name: budget_id
                    data_type: bigint
            """, "MODEL");

        var result = ModelRunSchemaArtifacts.forDataRun(List.of(entry(SQL, schema, yaml)), true).getFirst();

        assertThat(result.artifacts()).extracting(CandidateArtifact::path).containsExactly(ROOT, yaml.path());
    }

    @Test
    void failsClosedWhenTheImportedSchemaDoesNotMatchTheSqlOrChecksum() {
        var unrelated = artifact("models/other/budget.sql#schema", PINNED_SCHEMA, "MODEL");
        assertThatThrownBy(() -> ModelRunSchemaArtifacts.forDataRun(List.of(entry(SQL, unrelated)), true))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("缺少完整字段类型声明");

        var stale = new CandidateArtifact(ROOT + "#schema", "c".repeat(64), PINNED_SCHEMA, "MODEL", "table");
        assertThatThrownBy(() -> ModelRunSchemaArtifacts.forDataRun(List.of(entry(SQL, stale)), true))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("字段声明校验失败");
    }

    private static CandidateArtifactEntry entry(CandidateArtifact... artifacts) {
        return new CandidateArtifactEntry(UUID.randomUUID(), 1, "a".repeat(64), 1, "b".repeat(64),
            "model.finance.budget", List.of(artifacts));
    }

    private static CandidateArtifact artifact(String path, String content, String kind) {
        return new CandidateArtifact(path, ModelRunPlanSqlCompiler.sha256(content), content, kind, "table");
    }
}
