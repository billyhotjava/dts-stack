package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseProgressRepository;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.WorkbenchView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.DataState;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.PrimaryAction;
import com.yuzhi.dts.platform.service.modeling.imports.delivery.ModelImportBatchPublicationScope;
import com.yuzhi.dts.platform.service.modeling.imports.support.ImportDbFixture;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.test.util.ReflectionTestUtils;

/** Reads the real immutable candidate entries while excluding a model omitted by its approval. */
@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class ModelReleaseExcludedProgressDbTest {
    private final UUID plan = UUID.randomUUID(), release = UUID.randomUUID(), excluded = UUID.randomUUID(), kept = UUID.randomUUID();
    private static final String TENANT = "excluded-progress", CHECKSUM = "a".repeat(64);
    private ImportDbFixture database;
    private ModelReleaseProgressRepository progress;
    private ModelReleaseCandidateRepository candidates;

    @BeforeEach void setUp() {
        database = new ImportDbFixture();
        database.jdbc.execute("""
            create table modeling_model_release_candidate (
                id uuid, tenant_id text, plan_id uuid, environment text, origin text, status text, version integer,
                idempotency_key text, request_hash text, created_by text, created_date timestamptz,
                submitted_by text, submitted_date timestamptz, approved_by text, approved_date timestamptz,
                published_by text, published_date timestamptz, last_modified_by text, last_modified_date timestamptz,
                execution_target_key text, adapter text, profile_key text, target_name text,
                review_excluded_model_ids jsonb not null default '[]')
            """);
        database.jdbc.execute("""
            create table modeling_model_release_candidate_entry (
                id uuid, tenant_id text, candidate_id uuid, plan_id uuid, model_spec_id uuid, revision integer,
                checksum text, implementation_id uuid, implementation_mode text, status text, sort_order integer, selected_reason text)
            """);
        database.jdbc.update("""
            insert into modeling_model_release_candidate (
                id,tenant_id,plan_id,environment,origin,status,version,idempotency_key,request_hash,
                created_by,created_date,submitted_by,submitted_date,approved_by,approved_date,
                published_by,published_date,last_modified_by,last_modified_date,review_excluded_model_ids)
            values (?,?,?,'dev','BATCH_WORKBENCH','PUBLISHED',7,'create',?,'alice',now()-interval '3 minutes',
                'alice',now()-interval '2 minutes','bob',now()-interval '1 minute','bob',now(),'bob',now(),jsonb_build_array(?::text))
            """, release, TENANT, plan, CHECKSUM, excluded.toString());
        int order = 0;
        for (UUID model : List.of(excluded, kept)) database.jdbc.update("""
            insert into modeling_model_release_candidate_entry
            values (?,?,?,?,?,2,?,null,'DBT_MANAGED','PUBLISHED',?,'root')
            """, UUID.randomUUID(), TENANT, release, plan, model, CHECKSUM, order++);
        progress = new ModelReleaseProgressRepository(database.jdbc);
        candidates = new ModelReleaseCandidateRepository(database.jdbc);
    }

    @AfterEach void close() { if (database != null) database.close(); }

    @Test void anExcludedModelDoesNotInheritTheKeptModelsPublishedCandidate() {
        assertThat(progress.latestDataCandidates(TENANT, plan, "dev", List.of(excluded, kept)))
            .containsOnlyKeys(kept).containsEntry(kept, release);
    }

    @Test void modelBoundWorkbenchCannotSelectTheExcludedEntryAsAPublishedRelease() {
        assertThat(candidates.findLatestForModelCurrentRevision(TENANT, plan, excluded, 2, CHECKSUM, "dev")).isEmpty();
        var selected = candidates.findLatestForModelCurrentRevision(TENANT, plan, kept, 2, CHECKSUM, "dev").orElseThrow();
        assertThat(selected.entries()).hasSize(2);
        assertThat(database.jdbc.queryForObject("select count(*) from modeling_model_release_candidate_entry", Integer.class)).isEqualTo(2);
    }

    @Test void progressScopeUsesTheKeptModelsWithoutChangingTheOriginalAuditEntries() {
        var candidate = candidates.find(TENANT, release).orElseThrow();
        var applications = mock(ModelReleaseCandidateApplicationService.class);
        var models = mock(ModelSpecApplicationService.class);
        var lookups = mock(ModelReleaseProgressRepository.class);
        var waits = mock(com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.class);
        WorkbenchView workspace = mock(WorkbenchView.class);
        when(workspace.candidate()).thenReturn(candidate);
        when(workspace.allowedActions()).thenReturn(List.of());
        when(lookups.latestDataCandidates(eq(TENANT), eq(plan), eq("dev"), any())).thenReturn(Map.of(kept, release));
        when(applications.workspaceForCandidate(TENANT, "bob", plan, release)).thenReturn(workspace);
        for (UUID id : List.of(excluded, kept)) {
            var model = mock(ModelSpecContract.ModelSpecView.class);
            when(model.id()).thenReturn(id);
            when(model.name()).thenReturn(id.equals(excluded) ? "excluded-a" : "kept-b");
            when(model.revision()).thenReturn(2);
            when(models.get(TENANT, id)).thenReturn(model);
        }
        var service = new ModelReleaseProgressService(applications, models, lookups, waits, mock(ModelStructureBuildService.class), mock(ModelCurrentProgressQueryService.class));
        var scope = new ModelImportBatchPublicationScope(database.jdbc, new ObjectMapper(),
            mock(com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository.class), mock(ModelSpecSnapshotCodec.class));
        ReflectionTestUtils.setField(service, "publicationScope", scope);
        var progressView = service.progress(TENANT, "bob", plan, "dev", List.of(excluded, kept));
        assertThat(progressView.models()).extracting(ModelReleaseProgressService.ModelProgress::data)
            .containsExactly(DataState.NONE, DataState.PUBLISHED);
        assertThat(progressView.primary().action()).isEqualTo(PrimaryAction.BUILD);
        assertThat(progressView.candidates().getFirst().modelSpecIds()).containsExactly(kept);
        assertThat(candidate.entries()).hasSize(2);
    }
}
