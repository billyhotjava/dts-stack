package com.yuzhi.dts.platform.repository.modeling;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.EntryView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException.Kind;
import com.yuzhi.dts.platform.service.modeling.PhysicalRelationInspector.ExpectedRelationType;
import com.yuzhi.dts.platform.service.modeling.PhysicalRelationInspector.PhysicalColumn;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Resolves the one immutable, successfully materialized physical observation set that a Candidate may publish.
 */
@Repository
public class CandidatePublicationEvidenceRepository {

    static String successfulStructureRun(String candidateStatus, String entryStatus, String origin, String dispatch) {
        return """
            (%1$s = %2$s and %1$s not in ('DRAFT','BUILDING','BUILD_FAILED','STALE','CANCELLED','REJECTED','ROLLED_BACK')
             and ((pr.status in ('BUILT','PUBLISHED') and %4$s.status='COMPLETED')
               or (%3$s='STRUCTURE_BUILD' and %1$s='STRUCTURE_FAILED'
                   and pr.status='DBT_SUCCEEDED' and %4$s.status='FAILED')))
            """.formatted(candidateStatus, entryStatus, origin, dispatch);
    }

    /** Ingestion may use one verified table from a failed structure batch, never uncalculated data from an ordinary batch.
     * Select the latest pipeline/observation first; an unverified later attempt must not reveal an older success.
     * Shared with ingestion candidate discovery so discovery and execution apply the same evidence contract.
     */
    static final String INGESTION_RUN_EVIDENCE_SQL = """
        select pr.id as pipeline_run_id, pr.pipeline_run_group_id
          from (
            select p.* from modeling_pipeline_run p
             where p.tenant_id=c.tenant_id and p.release_candidate_id=c.id
               and p.release_candidate_entry_id=e.id and p.run_purpose='RELEASE_BUILD'
             order by p.attempt desc, p.created_date desc, p.id desc limit 1
          ) pr
          join modeling_materialization_dispatch d on d.tenant_id=pr.tenant_id and d.id=pr.pipeline_run_group_id
           and d.candidate_id=c.id and d.candidate_version=pr.release_candidate_version
           and d.scoped_bundle_checksum=pr.scoped_bundle_checksum
         where %s
           and pr.model_spec_id=e.model_spec_id and pr.model_revision=e.revision and pr.model_checksum=e.checksum
           and pr.implementation_revision=e.implementation_revision and pr.implementation_checksum=e.implementation_checksum
           and pr.target=e.target_identifier
        """.formatted(successfulStructureRun("c.status", "e.status", "c.origin", "d"));

    // Rank observations before validating them so a failed recheck cannot reveal an older success.
    static final String LATEST_RUN_OBSERVATION_SQL = """
        select o.* from modeling_physical_relation_observation o
         where o.tenant_id=pr.tenant_id and o.pipeline_run_id=pr.id
         order by o.observation_attempt desc, o.created_date desc, o.id desc limit 1
        """;

    // pr is the run chosen by the consumer's revision policy; c supplies its target and adapter.
    static final String GENERATION_CURRENT_SQL = """
        not exists(select 1 from modeling_ods_generation_fence f
            where f.tenant_id=observation.tenant_id and f.model_spec_id=observation.model_spec_id
              and f.execution_target_key=c.execution_target_key
              and (f.suspended or observation.created_date<=f.invalidated_before))
        """;

    static final String VERIFIED_RUN_OBSERVATION_SQL = """
        observation.verified and observation.relation_exists and observation.metadata_checksum is not null
        and observation.release_candidate_id=pr.release_candidate_id
        and observation.release_candidate_version=pr.release_candidate_version
        and observation.pipeline_run_group_id=pr.pipeline_run_group_id
        and observation.dbt_invocation_id=pr.dbt_invocation_id
        and observation.scoped_bundle_checksum=pr.scoped_bundle_checksum and observation.run_purpose=pr.run_purpose
        and observation.model_spec_id=pr.model_spec_id and observation.model_revision=pr.model_revision
        and observation.model_checksum=pr.model_checksum and observation.implementation_revision=pr.implementation_revision
        and observation.implementation_checksum=pr.implementation_checksum
        and observation.identifier=pr.target and observation.adapter=c.adapter
        and %s
        """.formatted(GENERATION_CURRENT_SQL);

    static final String SCOPED_OBSERVATION_SQL = """
        select observation.* from (%s) observation where %s %%s
        """.formatted(LATEST_RUN_OBSERVATION_SQL, VERIFIED_RUN_OBSERVATION_SQL);

    static final String INGESTION_OBSERVATION_SQL = SCOPED_OBSERVATION_SQL.formatted("and observation.actual_type='TABLE'");

    /** Verified entry for the registered ODS relation (candidate c, entry e, target t). */
    static final String VERIFIED_ODS_TARGET_SQL = """
        exists(select 1 from lateral (%s) latest
            join modeling_pipeline_run pr on pr.tenant_id=c.tenant_id and pr.id=latest.pipeline_run_id
            join lateral (%s) o on true
           where o.database_name=t.database_name and o.schema_name=t.schema_name and o.identifier=t.identifier)
        """.formatted(INGESTION_RUN_EVIDENCE_SQL, INGESTION_OBSERVATION_SQL);


    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.yuzhi.dts.platform.service.modeling.imports.delivery.ModelImportBatchPublicationScope importBatchScope;

    public CandidatePublicationEvidenceRepository(
        JdbcTemplate jdbcTemplate,
        ObjectMapper objectMapper
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public List<PublicationEntryEvidence> requireCurrent(CandidateView candidate, boolean lockRows) {
        return currentEvidence(candidate, null, lockRows, false);
    }

    /** Ingestion owns one ODS target; unrelated entries in the same build do not form its binding. */
    @Transactional
    public PublicationEntryEvidence requireCurrentForModel(CandidateView candidate, UUID modelSpecId, boolean lockRows) {
        if (modelSpecId == null) throw new IllegalArgumentException("modelSpecId is required");
        return currentEvidence(candidate, modelSpecId, lockRows, true).getFirst();
    }

    /** Registration reads a single output while retaining the completed-build evidence rules for tables and views. */
    @Transactional
    public PublicationEntryEvidence requireRegistrationOutput(CandidateView candidate, UUID modelSpecId) {
        java.util.Objects.requireNonNull(modelSpecId, "modelSpecId is required");
        return currentEvidence(candidate, modelSpecId, false, false).getFirst();
    }

    private List<PublicationEntryEvidence> currentEvidence(CandidateView candidate, UUID modelSpecId, boolean lockRows,
        boolean ingestion) {
        if (candidate == null) throw new IllegalArgumentException("candidate is required");
        // Import publication scope belongs to the all-entry publication path, not single-model discovery or ingestion.
        if (modelSpecId == null && importBatchScope != null) candidate = importBatchScope.selected(candidate);
        String pipelineEvidenceSql = modelSpecId == null ? """
                    select pr.id as pipeline_run_id,
                           pr.pipeline_run_group_id
                      from modeling_pipeline_run pr
                      join modeling_materialization_dispatch d
                        on d.tenant_id = pr.tenant_id
                       and d.id = pr.pipeline_run_group_id
                       and d.candidate_id = pr.release_candidate_id
                       and d.status = 'COMPLETED'
                     where pr.tenant_id = c.tenant_id
                       and pr.release_candidate_id = c.id
                       and pr.release_candidate_entry_id = e.id
                       and pr.run_purpose = 'RELEASE_BUILD'
                       and pr.status = 'BUILT'
                       and pr.model_revision = e.revision
                       and pr.model_checksum = e.checksum
                       and pr.implementation_revision = e.implementation_revision
                       and pr.implementation_checksum = e.implementation_checksum
                       and pr.target = e.target_identifier
                     order by d.attempt desc,
                              d.last_modified_at desc,
                              d.id desc,
                              pr.id desc
                     limit 1
            """ : INGESTION_RUN_EVIDENCE_SQL;
        String observationEvidenceSql = modelSpecId == null ? """
                    select observation.adapter, observation.database_name,
                           observation.schema_name, observation.identifier,
                           observation.actual_type, observation.actual_columns,
                           observation.metadata_checksum, observation.observed_at
                      from modeling_physical_relation_observation observation
                     where observation.tenant_id = c.tenant_id
                       and observation.release_candidate_id = c.id
                       and observation.pipeline_run_group_id = latest.pipeline_run_group_id
                       and observation.pipeline_run_id = pr.id
                       and observation.model_spec_id = e.model_spec_id
                       and observation.model_revision = e.revision
                       and observation.model_checksum = e.checksum
                       and observation.implementation_revision = e.implementation_revision
                       and observation.implementation_checksum = e.implementation_checksum
                       and not exists(select 1 from modeling_ods_generation_fence f
                        where f.tenant_id=observation.tenant_id and f.model_spec_id=observation.model_spec_id
                         and f.execution_target_key=c.execution_target_key
                         and (f.suspended or observation.created_date<=f.invalidated_before))
                       and observation.verified = true
                       and observation.relation_exists = true
                       and observation.metadata_checksum is not null
                     order by observation.observation_attempt desc,
                              observation.created_date desc,
                              observation.id desc
                     limit 1
            """ : ingestion ? INGESTION_OBSERVATION_SQL : SCOPED_OBSERVATION_SQL.formatted("");
        String currentRegistrationImplementation = modelSpecId != null && !ingestion ? """
               and exists(select 1 from modeling_model_implementation i
                    where i.tenant_id=e.tenant_id and i.model_spec_id=e.model_spec_id and i.id=e.implementation_id
                      and i.status='ACTIVE' and i.model_revision=e.revision and i.model_checksum=e.checksum
                      and i.implementation_revision=e.implementation_revision
                      and i.current_implementation_checksum=e.implementation_checksum)
            """ : "";
        List<PublicationEntryEvidence> evidence = jdbcTemplate.query(
            """
            select e.id as entry_id, e.model_spec_id, e.revision as model_revision,
                   e.checksum as model_checksum, e.implementation_revision,
                   e.implementation_checksum, e.dbt_unique_id, e.target_identifier,
                   e.artifact_bundle_checksum, e.dependency_snapshot_checksum,
                   latest.pipeline_run_group_id, pr.id as pipeline_run_id, pr.dbt_invocation_id,
                   o.adapter, o.database_name, o.schema_name, o.identifier,
                   o.actual_type as relation_type, o.actual_columns,
                   o.metadata_checksum, o.observed_at
              from modeling_model_release_candidate c
              join modeling_model_release_candidate_entry e
                on e.tenant_id = c.tenant_id
               and e.candidate_id = c.id
               and e.status = c.status
              join lateral (
                    %s
              ) latest on true
              join modeling_pipeline_run pr
                on pr.tenant_id = c.tenant_id
               and pr.id = latest.pipeline_run_id
              join lateral (
                    %s
              ) o on true
             where c.tenant_id = ?
               and c.id = ?
               and c.plan_id = ?
               and c.version = ?
               and c.status = ?
               and (?::uuid is null or e.model_spec_id = ?::uuid)
             %s
             order by e.sort_order, e.id
            %s
            """.formatted(pipelineEvidenceSql, observationEvidenceSql, currentRegistrationImplementation,
                lockRows ? "for share of c, e, pr" : ""),
            (row, rowNumber) ->
                new PublicationEntryEvidence(
                    row.getObject("entry_id", UUID.class),
                    row.getObject("model_spec_id", UUID.class),
                    row.getInt("model_revision"),
                    row.getString("model_checksum"),
                    row.getInt("implementation_revision"),
                    row.getString("implementation_checksum"),
                    row.getString("dbt_unique_id"),
                    row.getString("target_identifier"),
                    row.getString("artifact_bundle_checksum"),
                    row.getString("dependency_snapshot_checksum"),
                    row.getObject("pipeline_run_group_id", UUID.class),
                    row.getObject("pipeline_run_id", UUID.class),
                    row.getObject("dbt_invocation_id", UUID.class),
                    row.getString("adapter"),
                    row.getString("database_name"),
                    row.getString("schema_name"),
                    row.getString("identifier"),
                    ExpectedRelationType.valueOf(row.getString("relation_type")),
                    readColumns(row.getString("actual_columns")),
                    row.getString("metadata_checksum"),
                    row.getTimestamp("observed_at").toInstant()
                ),
            candidate.tenantId(),
            candidate.id(),
            candidate.planId(),
            candidate.version(),
            candidate.status().name(),
            modelSpecId,
            modelSpecId
        );
        List<EntryView> expectedEntries = candidate.entries()
            .stream().filter(entry -> modelSpecId == null || modelSpecId.equals(entry.modelSpecId())).toList();
        Set<UUID> expectedModels = expectedEntries.stream()
            .map(entry -> entry.modelSpecId())
            .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        evidence = evidence.stream().filter(item -> expectedModels.contains(item.modelSpecId())).toList();
        Set<UUID> observedModels = evidence
            .stream()
            .map(PublicationEntryEvidence::modelSpecId)
            .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        if (
            evidence.size() != expectedEntries.size() ||
            evidence.isEmpty() ||
            !expectedModels.equals(observedModels) ||
            evidence.stream().anyMatch(item -> item.actualColumns().isEmpty())
        ) {
            throw new ModelReleaseCandidateException(
                "MODEL_RELEASE_CURRENT_PHYSICAL_OBSERVATION_REQUIRED",
                modelSpecId == null ? "Every Candidate entry requires one current verified physical relation observation"
                    : ingestion ? "当前贴源表缺少成功建表与物理表核验记录，请先检查建表结果后再接入"
                        : "当前模型缺少已核验的物理产出，请检查构建结果",
                Kind.UNPROCESSABLE,
                Map.of(
                    "candidateId",
                    candidate.id(),
                    "expectedEntries",
                    expectedEntries.size(),
                    "verifiedEntries",
                    evidence.size()
                )
            );
        }
        return List.copyOf(evidence);
    }

    @Transactional(readOnly = true)
    public UUID requirePublishedAssetId(
        CandidateView candidate,
        PublicationEntryEvidence observation
    ) {
        if (candidate == null) throw new IllegalArgumentException("candidate is required");
        if (observation == null) throw new IllegalArgumentException("observation is required");
        List<String> values = jdbcTemplate.queryForList(
            """
            select event.details_json ->> 'physicalAssetId'
              from modeling_model_lifecycle_event event
             where event.tenant_id = ?
               and event.model_spec_id = ?
               and event.model_revision = ?
               and event.model_checksum = ?
               and event.event_type = 'RELEASE'
               and event.status = 'PUBLISHED'
               and event.details_json ->> 'candidateId' = ?
               and event.details_json ->> 'executionTargetKey' = ?
               and upper(event.details_json ->> 'environment') = upper(?)
               and nullif(
                       btrim(event.details_json ->> 'physicalAssetId'),
                       ''
                   ) is not null
             order by event.created_date desc, event.id desc
             limit 2
            """,
            String.class,
            candidate.tenantId(),
            observation.modelSpecId(),
            observation.modelRevision(),
            observation.modelChecksum(),
            candidate.id().toString(),
            candidate.executionTargetKey(),
            candidate.environment()
        );
        if (values.size() != 1) {
            throw publishedAssetConflict(
                candidate,
                observation,
                "Rollback requires one exact published physical asset reference"
            );
        }
        try {
            return UUID.fromString(values.getFirst());
        } catch (RuntimeException failure) {
            throw publishedAssetConflict(
                candidate,
                observation,
                "Published physical asset reference is invalid"
            );
        }
    }

    private List<PhysicalColumn> readColumns(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        try {
            List<PhysicalColumn> columns = objectMapper.readValue(
                value,
                new TypeReference<List<PhysicalColumn>>() {}
            );
            return columns == null ? List.of() : List.copyOf(columns);
        } catch (Exception failure) {
            throw new ModelReleaseCandidateException(
                "MODEL_RELEASE_PHYSICAL_COLUMNS_INVALID",
                "Current physical observation columns cannot be projected to Catalog",
                Kind.UNPROCESSABLE
            );
        }
    }

    private static ModelReleaseCandidateException publishedAssetConflict(
        CandidateView candidate,
        PublicationEntryEvidence observation,
        String message
    ) {
        return new ModelReleaseCandidateException(
            "MODEL_RELEASE_PUBLISHED_ASSET_REQUIRED",
            message,
            Kind.CONFLICT,
            Map.of(
                "candidateId",
                candidate.id(),
                "modelSpecId",
                observation.modelSpecId(),
                "modelRevision",
                observation.modelRevision()
            )
        );
    }

    public record PublicationEntryEvidence(
        UUID entryId,
        UUID modelSpecId,
        int modelRevision,
        String modelChecksum,
        int implementationRevision,
        String implementationChecksum,
        String dbtUniqueId,
        String targetIdentifier,
        String artifactChecksum,
        String dependencySnapshotChecksum,
        UUID pipelineRunGroupId,
        UUID pipelineRunId,
        UUID dbtInvocationId,
        String adapter,
        String databaseName,
        String schemaName,
        String identifier,
        ExpectedRelationType relationType,
        List<PhysicalColumn> actualColumns,
        String metadataChecksum,
        Instant observedAt
    ) {
        public PublicationEntryEvidence {
            actualColumns = actualColumns == null
                ? List.of()
                : List.copyOf(actualColumns);
        }

        public PublicationEntryEvidence(
            UUID entryId,
            UUID modelSpecId,
            int modelRevision,
            String modelChecksum,
            int implementationRevision,
            String implementationChecksum,
            String dbtUniqueId,
            String targetIdentifier,
            String artifactChecksum,
            String dependencySnapshotChecksum,
            UUID pipelineRunGroupId,
            UUID pipelineRunId,
            UUID dbtInvocationId,
            String adapter,
            String databaseName,
            String schemaName,
            String identifier,
            ExpectedRelationType relationType,
            String metadataChecksum,
            Instant observedAt
        ) {
            this(
                entryId,
                modelSpecId,
                modelRevision,
                modelChecksum,
                implementationRevision,
                implementationChecksum,
                dbtUniqueId,
                targetIdentifier,
                artifactChecksum,
                dependencySnapshotChecksum,
                pipelineRunGroupId,
                pipelineRunId,
                dbtInvocationId,
                adapter,
                databaseName,
                schemaName,
                identifier,
                relationType,
                List.of(),
                metadataChecksum,
                observedAt
            );
        }
    }
}
