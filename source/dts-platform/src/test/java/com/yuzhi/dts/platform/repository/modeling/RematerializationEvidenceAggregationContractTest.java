package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class RematerializationEvidenceAggregationContractTest {

    @Test
    void publicationEvidenceSelectsTheLatestExactSuccessfulRunPerCandidateEntry() throws IOException {
        String source = read("CandidatePublicationEvidenceRepository.java");

        // Inspect the SQL fragments selected by the publication branch, then their actual outer join order.
        // Ingestion has its own earlier constants and must not satisfy this publication contract by accident.
        int publicationFrom = source.indexOf("String pipelineEvidenceSql = modelSpecId == null ?");
        int publicationTo = source.indexOf("INGESTION_RUN_EVIDENCE_SQL;", publicationFrom);
        String publicationPipeline = source.substring(publicationFrom, publicationTo);
        int outerFrom = source.indexOf("select e.id as entry_id", publicationTo);
        int outerTo = source.indexOf(".formatted(pipelineEvidenceSql, observationEvidenceSql", outerFrom);
        String publicationQuery = source.substring(outerFrom, outerTo);

        assertThat(source).contains("return currentEvidence(candidate, null, lockRows)");
        assertThat(publicationQuery.indexOf("join modeling_model_release_candidate_entry e"))
            .isLessThan(publicationQuery.indexOf("join lateral ("));
        assertThat(publicationQuery)
            .contains("join modeling_model_release_candidate_entry e")
            .contains("join lateral (")
            .contains("and e.status = c.status")
            .contains("pr.id = latest.pipeline_run_id");
        assertThat(publicationPipeline)
            .contains("select pr.id as pipeline_run_id")
            .contains("pr.release_candidate_entry_id = e.id")
            .contains("pr.status = 'BUILT'")
            .contains("d.status = 'COMPLETED'")
            .contains("order by d.attempt desc")
            .contains("pr.model_revision = e.revision")
            .contains("pr.implementation_revision = e.implementation_revision")
            .doesNotContain("DBT_SUCCEEDED")
            .doesNotContain("STRUCTURE_FAILED");
    }

    @Test
    void workbenchEvidenceRanksAttemptsPerCandidateEntryInsteadOfPerCandidate() throws IOException {
        String source = read("ReleaseCandidateWorkbenchEvidenceRepository.java");
        int currentFrom = source.indexOf("public List<EntryEvidenceView> findCurrent(");
        int latestFrom = source.indexOf("public List<ModelMaterializationStatusView> findLatest(", currentFrom);
        String currentQuery = source.substring(currentFrom, latestFrom);

        assertThat(currentQuery)
            .contains("pr.release_candidate_entry_id = e.id")
            .contains("order by d.attempt desc")
            .doesNotContain("pr.pipeline_run_group_id = d.id\n                   and pr.run_purpose = 'RELEASE_BUILD'");
    }

    @Test
    void qualityEvidenceAggregatesExactBuiltRunsAcrossCompletedAttempts() throws IOException {
        String source = read("ModelPublicationQualityEvidenceRepository.java");

        assertThat(source)
            .contains("pipeline.release_candidate_entry_id = entry.id")
            .contains("run.dispatch_status = 'COMPLETED'")
            .contains("order by materialization.attempt desc")
            .contains("pipeline.model_revision = entry.revision")
            .contains("pipeline.implementation_revision = entry.implementation_revision");
    }

    @Test
    void retryPreservesThePreviousPartialAttemptScope() throws IOException {
        String source = read("ModelMaterializationBuildRepository.java");
        int from = source.indexOf("private QueuedBuildGroup createSubsequentQueuedBuild(");
        int to = source.indexOf("@Override", from);
        String retry = source.substring(from, to);

        assertThat(retry)
            .contains("immutableScope.containsAll(retryScope)")
            .doesNotContain("entries.size() != candidate.entries().size()");
    }

    private static String read(String fileName) throws IOException {
        return Files.readString(
            Path.of("src/main/java/com/yuzhi/dts/platform/repository/modeling", fileName)
        );
    }
}
