package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationBuildRepository.BuildArtifact;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationBuildRepository.CandidateBuildEntry;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationBuildRepository.CandidateBuildScope;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelMaterializationArtifactProjectionTest {
    @Test
    void projectsIncrementalSettingsForSelectedNodesAndPinnedDependencies() throws Exception {
        ObjectMapper mapper = new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        BuildArtifact artifact = mapper.readValue("""
            {"path":"models/dwd/register.sql","contentChecksum":"s","content":"select 1 as id",
             "nodeKind":"MODEL","materialization":"incremental",
             "executionSettings":{"unique_key":["id","batch_id"],"incremental_strategy":"delete+insert"}}
            """, BuildArtifact.class);
        UUID id = UUID.fromString("20000000-0000-0000-0000-000000000003");
        CandidateBuildEntry entry = new CandidateBuildEntry(id, id, 1, "m", 1, "i", "DBT_MANAGED",
            "model.dts.register", "public.register", List.of(artifact));
        CandidateBuildScope scope = new CandidateBuildScope("tenant-a", id, 1, id, "pg-main", "bundle", List.of(entry),
            CandidateOrigin.BATCH_WORKBENCH);

        var projected = ModelMaterializationArtifactProjection.toArtifacts(scope, List.of(artifact), List.of())
            .getFirst().artifacts();

        assertThat(projected).hasSize(2);
        for (var node : projected) {
            assertThat(mapper.valueToTree(node).path("executionSettings"))
                .isEqualTo(mapper.readTree("{\"unique_key\":[\"id\",\"batch_id\"],\"incremental_strategy\":\"delete+insert\"}"));
        }
    }
}
