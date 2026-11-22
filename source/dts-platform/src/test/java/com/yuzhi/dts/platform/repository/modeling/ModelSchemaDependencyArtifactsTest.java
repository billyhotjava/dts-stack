package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationBuildRepository.CandidateBuildEntry;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationBuildRepository.CandidateBuildScope;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelRevisionRef;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class ModelSchemaDependencyArtifactsTest {
    @Test
    void schemaOnlyDoesNotReadLogicalUpstreamOrPhysicalObservations() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        CandidateBuildScope scope = scope(CandidateOrigin.SCHEMA_ONLY_INTENT);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(scope.tenantId()),
            eq(scope.candidateId()), eq(scope.candidateVersion()), eq(scope.executionTargetKey())))
            .thenReturn(true);
        var repository = new ModelMaterializationBuildRepository(jdbc, new ObjectMapper(), new ModelMaterializationProperties());
        assertThat(repository.loadPinnedDependencyArtifacts(scope)).isEmpty();
        verify(jdbc).queryForObject(contains("origin = 'SCHEMA_ONLY_INTENT'"), eq(Boolean.class),
            eq(scope.tenantId()), eq(scope.candidateId()), eq(scope.candidateVersion()), eq(scope.executionTargetKey()));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void ordinaryBuildStillRequiresPinnedRevisionEvidence() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        CandidateBuildScope scope = scope(CandidateOrigin.BATCH_WORKBENCH);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(scope.tenantId()),
            eq(scope.candidateId()), eq(scope.candidateVersion()), eq(scope.executionTargetKey())))
            .thenReturn(false);
        var repository = new ModelMaterializationBuildRepository(jdbc, new ObjectMapper(), new ModelMaterializationProperties());
        assertThatThrownBy(() -> repository.loadPinnedDependencyArtifacts(scope))
            .hasMessageContaining("selected model revision snapshot is unavailable");
    }

    @Test
    void retiredOdsPinLeavesTheReferenceForPhysicalBridging() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        CandidateBuildScope scope = scope(CandidateOrigin.STRUCTURE_BUILD);
        var repository = buildWithRetiredOds(jdbc, scope, "ods_orders");

        assertThat(repository.loadPinnedDependencyArtifacts(scope)).isEmpty();

        verify(jdbc).queryForObject(contains("origin = 'SCHEMA_ONLY_INTENT'"), eq(Boolean.class),
            eq(scope.tenantId()), eq(scope.candidateId()), eq(scope.candidateVersion()), eq(scope.executionTargetKey()));
        var entry = scope.entries().getFirst();
        verify(jdbc).query(contains("from modeling_model_spec_revision"), org.mockito.ArgumentMatchers.<RowMapper<String>>any(),
            eq(scope.tenantId()), eq(entry.modelSpecId()), eq(entry.modelRevision()), eq(entry.modelChecksum()));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void retiredOdsPinCannotShadowASelectedModelWithTheSameSelector() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        CandidateBuildScope scope = scope(CandidateOrigin.STRUCTURE_BUILD);
        var repository = buildWithRetiredOds(jdbc, scope, "target");

        assertThatThrownBy(() -> repository.loadPinnedDependencyArtifacts(scope))
            .hasMessageContaining("Pinned logical models resolve to the same dbt selector");
    }

    private static ModelMaterializationBuildRepository buildWithRetiredOds(
        JdbcTemplate jdbc, CandidateBuildScope scope, String table
    ) {
        UUID upstream = UUID.randomUUID();
        var entry = scope.entries().getFirst();
        when(jdbc.queryForObject(contains("origin = 'SCHEMA_ONLY_INTENT'"), eq(Boolean.class),
            eq(scope.tenantId()), eq(scope.candidateId()), eq(scope.candidateVersion()), eq(scope.executionTargetKey())))
            .thenReturn(false);
        when(jdbc.query(contains("from modeling_model_spec_revision"), org.mockito.ArgumentMatchers.<RowMapper<String>>any(),
            eq(scope.tenantId()), eq(entry.modelSpecId()), eq(entry.modelRevision()), eq(entry.modelChecksum())))
            .thenReturn(List.of("""
                {"dependsOn":[{"modelSpecId":"%s","revision":2}]}
                """.formatted(upstream)));
        OdsTemplateRepository templates = mock(OdsTemplateRepository.class);
        when(templates.findRetiredModelTables(scope.tenantId(), java.util.Set.of(upstream)))
            .thenReturn(Map.of(new ModelRevisionRef(upstream, 2), table));
        var repository = new ModelMaterializationBuildRepository(jdbc, new ObjectMapper(), new ModelMaterializationProperties());
        repository.setOdsTemplateRepository(templates);
        return repository;
    }

    private static CandidateBuildScope scope(CandidateOrigin origin) {
        var entry = new CandidateBuildEntry(UUID.randomUUID(), UUID.randomUUID(), 1, "a".repeat(64),
            1, "b".repeat(64), "DBT_MANAGED", "model.project.target", "target", List.of());
        return new CandidateBuildScope("default", UUID.randomUUID(), 2, UUID.randomUUID(),
            "postgres-primary", "c".repeat(64), List.of(entry),
            origin);
    }
}
