package com.yuzhi.dts.platform.repository.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.PhysicalRelationInspector.ExpectedRelationType;
import com.yuzhi.dts.platform.service.modeling.PhysicalRelationInspector.PhysicalColumn;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Append-only PostgreSQL adapter for revision-bound physical relation observations. */
@Repository
public class PhysicalRelationObservationRepository {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public PhysicalRelationObservationRepository(
        JdbcTemplate jdbcTemplate,
        ObjectMapper objectMapper
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public List<PersistedObservation> appendAll(
        List<ObservationWrite> observations
    ) {
        if (observations == null || observations.isEmpty()) {
            throw new IllegalArgumentException(
                "observations are required"
            );
        }
        List<PersistedObservation> persisted =
            new ArrayList<>(observations.size());
        for (ObservationWrite observation : observations) {
            persisted.add(append(observation));
        }
        return List.copyOf(persisted);
    }

    @Transactional(readOnly = true)
    /**
     * The table each model was last recorded as built into, by a release build of this environment and execution
     * target, when that node verified it exists. Successful structure nodes retain their evidence even if another
     * node failed. A verified historical revision can prove physical ownership for the same model identity;
     * the caller must still compare the current target name and inspect its actual columns before keeping it.
     * Ownership does not establish that the current revision has been built.
     */
    public java.util.Map<UUID, String> builtRelations(
        String tenantId,
        String environment,
        String executionTargetKey,
        java.util.Collection<UUID> modelSpecIds
    ) {
        if (modelSpecIds == null || modelSpecIds.isEmpty()) return java.util.Map.of();
        List<UUID> ids = List.copyOf(new java.util.LinkedHashSet<>(modelSpecIds));
        List<Object> arguments = new ArrayList<>(List.of(tenantId, environment, executionTargetKey));
        arguments.addAll(ids);
        java.util.Map<UUID, String> built = new java.util.LinkedHashMap<>();
        jdbcTemplate.query(
            """
            with latest as (
                select distinct on (o.model_spec_id) o.*, c.adapter as expected_adapter
                  from modeling_physical_relation_observation o
                  join modeling_model_release_candidate c
                    on c.tenant_id = o.tenant_id and c.id = o.release_candidate_id
                 where o.tenant_id = ?
                   and o.run_purpose = 'RELEASE_BUILD'
                   and c.environment = ?
                   and c.execution_target_key = ?
                   and o.model_spec_id in (%s)
                 order by o.model_spec_id, o.observed_at desc, o.created_date desc, o.id desc
            )
            select o.model_spec_id, o.identifier, o.verified, o.relation_exists
              from latest o
              join modeling_pipeline_run p
                on p.tenant_id = o.tenant_id and p.id = o.pipeline_run_id
               and p.release_candidate_id = o.release_candidate_id
               and p.release_candidate_version = o.release_candidate_version
               and p.pipeline_run_group_id = o.pipeline_run_group_id
               and p.model_spec_id = o.model_spec_id
               and p.model_revision = o.model_revision and p.model_checksum = o.model_checksum
               and p.implementation_revision = o.implementation_revision
               and p.implementation_checksum = o.implementation_checksum
               and p.dbt_invocation_id = o.dbt_invocation_id
               and p.scoped_bundle_checksum = o.scoped_bundle_checksum
               and p.run_purpose = o.run_purpose
               and o.identifier = p.target and o.adapter = o.expected_adapter
               and p.status in ('DBT_SUCCEEDED', 'BUILT', 'PUBLISHED')
              join modeling_model_spec s
                on s.tenant_id = o.tenant_id and s.id = o.model_spec_id
              join modeling_model_implementation i
                on i.tenant_id = s.tenant_id and i.model_spec_id = s.id and i.status = 'ACTIVE'
               and i.model_revision = s.revision and i.model_checksum = s.current_checksum
            """.formatted(String.join(",", java.util.Collections.nCopies(ids.size(), "?"))),
            row -> {
                if (row.getBoolean("verified") && row.getBoolean("relation_exists")) {
                    built.put(row.getObject("model_spec_id", UUID.class), row.getString("identifier"));
                }
            },
            arguments.toArray()
        );
        return java.util.Map.copyOf(built);
    }

    public List<PersistedObservation> findCurrent(
        UUID pipelineRunGroupId
    ) {
        if (pipelineRunGroupId == null) {
            throw new IllegalArgumentException(
                "pipelineRunGroupId is required"
            );
        }
        return jdbcTemplate.query(
            """
            select distinct on (pipeline_run_id)
                   id, pipeline_run_id, model_spec_id,
                   observation_attempt, verified, relation_exists,
                   adapter, database_name, schema_name, identifier,
                   expected_type, actual_type, column_count,
                   observed_at, error_code, metadata_checksum
              from modeling_physical_relation_observation
             where pipeline_run_group_id = ?
             order by pipeline_run_id,
                      observation_attempt desc,
                      created_date desc,
                      id desc
            """,
            (row, rowNumber) ->
                new PersistedObservation(
                    row.getObject("id", UUID.class),
                    row.getObject(
                        "pipeline_run_id",
                        UUID.class
                    ),
                    row.getObject(
                        "model_spec_id",
                        UUID.class
                    ),
                    row.getInt("observation_attempt"),
                    row.getBoolean("verified"),
                    row.getBoolean("relation_exists"),
                    row.getString("adapter"),
                    row.getString("database_name"),
                    row.getString("schema_name"),
                    row.getString("identifier"),
                    ExpectedRelationType.valueOf(
                        row.getString("expected_type")
                    ),
                    row.getString("actual_type") == null
                        ? null
                        : ExpectedRelationType.valueOf(
                            row.getString("actual_type")
                        ),
                    row.getInt("column_count"),
                    row
                        .getTimestamp("observed_at")
                        .toInstant(),
                    row.getString("error_code"),
                    row.getString("metadata_checksum")
                ),
            pipelineRunGroupId
        );
    }

    public record PhysicalIdentity(UUID dataSourceId, String database, String schema, String identifier,
        Long objectId, boolean verified, boolean exists, UUID observationId, UUID confirmationId,
        String implementationChecksum) {
        public PhysicalIdentity(UUID dataSourceId, String database, String schema, String identifier,
            Long objectId, boolean verified, boolean exists, UUID observationId, UUID confirmationId) {
            this(dataSourceId, database, schema, identifier, objectId, verified, exists, observationId, confirmationId, null);
        }
        public boolean matches(com.yuzhi.dts.platform.service.modeling.OdsTargetSchemaInspector.Observation actual) {
            return verified && exists && dataSourceId != null && objectId != null && actual != null
                && dataSourceId.equals(actual.dataSourceId()) && database.equals(actual.database())
                && schema.equals(actual.schema()) && identifier.equals(actual.table())
                && objectId.equals(actual.structure().objectId());
        }
    }

    /** Last verified ownership survives a failed attempt. Reuse still compares it with a fresh physical inspection. */
    public java.util.Map<UUID, PhysicalIdentity> latestIdentities(String tenant, String environment, String target,
        java.util.Collection<UUID> modelIds) {
        if (modelIds.isEmpty()) return java.util.Map.of();
        if (modelIds.size() > 100) throw new IllegalArgumentException("At most 100 model identities can be queried");
        List<Object> parameters = new ArrayList<>(List.of(tenant, environment, target, target));
        parameters.addAll(modelIds);
        String sql = """
            select distinct on (o.model_spec_id) o.model_spec_id,o.data_source_id,o.database_name,o.schema_name,
                   o.identifier,o.object_id,o.verified,o.relation_exists,o.id,o.implementation_checksum
              from modeling_physical_relation_observation o
              join modeling_pipeline_run p on p.tenant_id=o.tenant_id and p.id=o.pipeline_run_id
               and p.model_spec_id=o.model_spec_id and p.model_revision=o.model_revision and p.model_checksum=o.model_checksum
               and p.implementation_revision=o.implementation_revision and p.implementation_checksum=o.implementation_checksum
               and p.pipeline_run_group_id=o.pipeline_run_group_id and p.run_purpose=o.run_purpose
               and p.dbt_invocation_id=o.dbt_invocation_id and p.scoped_bundle_checksum=o.scoped_bundle_checksum
              left join modeling_model_release_candidate c on c.tenant_id=o.tenant_id and c.id=o.release_candidate_id
              left join modeling_operational_run_dispatch d on d.tenant_id=o.tenant_id and d.id=o.pipeline_run_group_id
             where o.tenant_id=? and p.environment=? and o.verified and o.relation_exists
               and ((o.run_purpose='RELEASE_BUILD' and c.execution_target_key=?)
                 or (o.run_purpose='OPERATIONAL_RUN' and d.execution_target_key=?))
               and o.model_spec_id in (%s)
             order by o.model_spec_id,o.observed_at desc,o.created_date desc,o.id desc
            """.formatted(String.join(",", java.util.Collections.nCopies(modelIds.size(), "?")));
        java.util.Map<UUID, PhysicalIdentity> result = new java.util.LinkedHashMap<>();
        jdbcTemplate.query(sql, row -> {
            result.put(row.getObject("model_spec_id", UUID.class), new PhysicalIdentity(row.getObject("data_source_id", UUID.class),
                row.getString("database_name"), row.getString("schema_name"), row.getString("identifier"),
                row.getObject("object_id", Long.class), row.getBoolean("verified"), row.getBoolean("relation_exists"), row.getObject("id", UUID.class), null,
                row.getString("implementation_checksum")));
        }, parameters.toArray());
        List<Object> confirmationArguments=new ArrayList<>(List.of(tenant,environment,target)); confirmationArguments.addAll(modelIds);
        jdbcTemplate.query("""
            select distinct on (e.model_spec_id) e.model_spec_id,e.id,e.external_ref,
                   (e.details_json #>> '{target,dataSourceId}')::uuid as source_id,
                   e.details_json #>> '{target,databaseName}' as database_name,
                   e.details_json #>> '{target,schemaName}' as schema_name,
                   e.details_json #>> '{target,identifier}' as identifier,
                   (e.details_json #>> '{target,objectId}')::bigint as object_id
              from modeling_model_lifecycle_event e where e.tenant_id=?
               and e.event_type='STRUCTURE_CONFIRMATION' and e.status='CONFIRMED'
               and e.details_json ->> 'environment'=? and e.details_json ->> 'executionTargetKey'=?
               and e.model_spec_id in (%s) order by e.model_spec_id,e.created_date desc,e.id desc
            """.formatted(String.join(",",java.util.Collections.nCopies(modelIds.size(),"?"))),row -> {
            UUID model=row.getObject("model_spec_id",UUID.class);
            PhysicalIdentity previous=result.get(model);
            if (previous!=null && previous.verified() && previous.exists()
                && previous.observationId().toString().equals(row.getString("external_ref"))
                && previous.database().equals(row.getString("database_name")) && previous.schema().equals(row.getString("schema_name"))
                && previous.identifier().equals(row.getString("identifier"))) {
                UUID source=row.getObject("source_id",UUID.class); Long oid=row.getObject("object_id",Long.class);
                if (source!=null && oid!=null && (previous.dataSourceId()==null || previous.dataSourceId().equals(source))
                    && (previous.objectId()==null || previous.objectId().equals(oid))) {
                    result.put(model,new PhysicalIdentity(source,previous.database(),previous.schema(),previous.identifier(),oid,
                        true,true,previous.observationId(),row.getObject("id",UUID.class),previous.implementationChecksum()));
                }
            }
        },confirmationArguments.toArray());
        return java.util.Map.copyOf(result);
    }

    private PersistedObservation append(
        ObservationWrite observation
    ) {
        Objects.requireNonNull(
            observation,
            "observation is required"
        );
        PipelineIdentity pipeline = lockPipeline(
            observation.pipelineRunId()
        );
        requireBound(observation, pipeline);
        Integer nextAttempt = jdbcTemplate.queryForObject(
            """
            select coalesce(max(observation_attempt), 0) + 1
              from modeling_physical_relation_observation
             where pipeline_run_id = ?
               and model_spec_id = ?
               and implementation_revision = ?
            """,
            Integer.class,
            observation.pipelineRunId(),
            observation.modelSpecId(),
            observation.implementationRevision()
        );
        int attempt = nextAttempt == null ? 1 : nextAttempt;
        UUID id = UUID.randomUUID();
        String actualColumns = observation.relationExists()
            ? json(observation.actualColumns())
            : null;
        int inserted = jdbcTemplate.update(
            """
            insert into modeling_physical_relation_observation (
                id, tenant_id, release_candidate_id,
                release_candidate_version, run_purpose,
                execution_binding_id, binding_version,
                pipeline_run_group_id,
                pipeline_run_id, model_spec_id, model_revision,
                model_checksum, implementation_revision,
                implementation_checksum, dbt_invocation_id,
                scoped_bundle_checksum, observation_attempt,
                adapter, credential_version_ref, database_name,
                schema_name, identifier, expected_type, actual_type,
                relation_exists, verified, column_count,
                expected_columns_checksum, columns_checksum,
                actual_columns, metadata_checksum, error_code,
                observed_at, created_date, data_source_id, object_id
            ) values (
                ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?,
                ?, ?, ?, ?
            )
            """,
            id,
            observation.tenantId(),
            observation.candidateId(),
            observation.candidateId() == null
                ? null
                : observation.candidateVersion(),
            observation.runPurpose(),
            observation.executionBindingId(),
            observation.executionBindingId() == null
                ? null
                : observation.bindingVersion(),
            observation.pipelineRunGroupId(),
            observation.pipelineRunId(),
            observation.modelSpecId(),
            observation.modelRevision(),
            observation.modelChecksum(),
            observation.implementationRevision(),
            observation.implementationChecksum(),
            observation.dbtInvocationId(),
            observation.scopedBundleChecksum(),
            attempt,
            observation.adapter(),
            observation.credentialVersionRef(),
            observation.databaseName(),
            observation.schemaName(),
            observation.identifier(),
            observation.expectedType().name(),
            observation.actualType() == null
                ? null
                : observation.actualType().name(),
            observation.relationExists(),
            observation.verified(),
            observation.actualColumns().size(),
            observation.expectedColumnsChecksum(),
            observation.columnsChecksum(),
            actualColumns,
            observation.metadataChecksum(),
            observation.errorCode(),
            Timestamp.from(observation.observedAt()),
            Timestamp.from(observation.createdAt()),
            observation.dataSourceId(),
            observation.objectId()
        );
        if (inserted != 1) {
            throw new IllegalStateException(
                "Physical relation observation was not appended"
            );
        }
        return new PersistedObservation(
            id,
            observation.pipelineRunId(),
            observation.modelSpecId(),
            attempt,
            observation.verified(),
            observation.relationExists(),
            observation.adapter(),
            observation.databaseName(),
            observation.schemaName(),
            observation.identifier(),
            observation.expectedType(),
            observation.actualType(),
            observation.actualColumns().size(),
            observation.observedAt(),
            observation.errorCode(),
            observation.metadataChecksum()
        );
    }

    private PipelineIdentity lockPipeline(UUID pipelineRunId) {
        if (pipelineRunId == null) {
            throw new IllegalArgumentException(
                "pipelineRunId is required"
            );
        }
        return jdbcTemplate
            .query(
                """
                select tenant_id, release_candidate_id,
                       release_candidate_version,
                       run_purpose, execution_binding_id,
                       binding_version,
                       pipeline_run_group_id, model_spec_id,
                       model_revision, model_checksum,
                       implementation_revision,
                       implementation_checksum,
                       dbt_invocation_id, scoped_bundle_checksum,
                       status, started_date
                  from modeling_pipeline_run
                 where id = ?
                   and run_purpose in (
                       'RELEASE_BUILD', 'OPERATIONAL_RUN'
                   )
                 for update
                """,
                (row, rowNumber) ->
                    new PipelineIdentity(
                        row.getString("tenant_id"),
                        row.getObject(
                            "release_candidate_id",
                            UUID.class
                        ),
                        row.getInt(
                            "release_candidate_version"
                        ),
                        row.getString("run_purpose"),
                        row.getObject(
                            "execution_binding_id",
                            UUID.class
                        ),
                        row.getInt("binding_version"),
                        row.getObject(
                            "pipeline_run_group_id",
                            UUID.class
                        ),
                        row.getObject(
                            "model_spec_id",
                            UUID.class
                        ),
                        row.getInt("model_revision"),
                        row.getString("model_checksum"),
                        row.getInt(
                            "implementation_revision"
                        ),
                        row.getString(
                            "implementation_checksum"
                        ),
                        row.getObject(
                            "dbt_invocation_id",
                            UUID.class
                        ),
                        row.getString(
                            "scoped_bundle_checksum"
                        ),
                        row.getString("status"),
                        row.getTimestamp("started_date") == null
                            ? null
                            : row
                                .getTimestamp("started_date")
                                .toInstant()
                    ),
                pipelineRunId
            )
            .stream()
            .findFirst()
            .orElseThrow(() ->
                new IllegalStateException(
                    "Physical relation observation has no pipeline run"
                )
            );
    }

    private static void requireBound(
        ObservationWrite observation,
        PipelineIdentity pipeline
    ) {
        if (
            !Objects.equals(
                observation.tenantId(),
                pipeline.tenantId()
            ) ||
            !ownershipMatches(observation, pipeline) ||
            !Objects.equals(
                observation.pipelineRunGroupId(),
                pipeline.pipelineRunGroupId()
            ) ||
            !Objects.equals(
                observation.modelSpecId(),
                pipeline.modelSpecId()
            ) ||
            observation.modelRevision() !=
            pipeline.modelRevision() ||
            !Objects.equals(
                observation.modelChecksum(),
                pipeline.modelChecksum()
            ) ||
            observation.implementationRevision() !=
            pipeline.implementationRevision() ||
            !Objects.equals(
                observation.implementationChecksum(),
                pipeline.implementationChecksum()
            ) ||
            !Objects.equals(
                observation.dbtInvocationId(),
                pipeline.dbtInvocationId()
            ) ||
            !Objects.equals(
                observation.scopedBundleChecksum(),
                pipeline.scopedBundleChecksum()
            ) ||
            !java.util.Set.of(
                "DBT_SUCCEEDED",
                "BUILT"
            ).contains(pipeline.status()) ||
            pipeline.startedAt() == null ||
            observation
                .observedAt()
                .isBefore(pipeline.startedAt())
        ) {
            throw new IllegalStateException(
                "Physical relation observation is stale or not revision-bound"
            );
        }
    }

    private static boolean ownershipMatches(
        ObservationWrite observation,
        PipelineIdentity pipeline
    ) {
        if (
            !Objects.equals(
                observation.runPurpose(),
                pipeline.runPurpose()
            )
        ) {
            return false;
        }
        if ("RELEASE_BUILD".equals(pipeline.runPurpose())) {
            return (
                observation.executionBindingId() == null &&
                Objects.equals(
                    observation.candidateId(),
                    pipeline.candidateId()
                ) &&
                observation.candidateVersion() ==
                pipeline.candidateVersion()
            );
        }
        return (
            "OPERATIONAL_RUN".equals(pipeline.runPurpose()) &&
            observation.candidateId() == null &&
            Objects.equals(
                observation.executionBindingId(),
                pipeline.executionBindingId()
            ) &&
            observation.bindingVersion() ==
            pipeline.bindingVersion()
        );
    }

    private String json(List<PhysicalColumn> columns) {
        try {
            return objectMapper.writeValueAsString(columns);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException(
                "Physical relation columns cannot be serialized",
                failure
            );
        }
    }

    private record PipelineIdentity(
        String tenantId,
        UUID candidateId,
        int candidateVersion,
        String runPurpose,
        UUID executionBindingId,
        int bindingVersion,
        UUID pipelineRunGroupId,
        UUID modelSpecId,
        int modelRevision,
        String modelChecksum,
        int implementationRevision,
        String implementationChecksum,
        UUID dbtInvocationId,
        String scopedBundleChecksum,
        String status,
        Instant startedAt
    ) {}

    public record ObservationWrite(
        String tenantId,
        UUID candidateId,
        int candidateVersion,
        UUID pipelineRunGroupId,
        UUID pipelineRunId,
        UUID modelSpecId,
        int modelRevision,
        String modelChecksum,
        int implementationRevision,
        String implementationChecksum,
        UUID dbtInvocationId,
        String scopedBundleChecksum,
        String adapter,
        String credentialVersionRef,
        String databaseName,
        String schemaName,
        String identifier,
        ExpectedRelationType expectedType,
        ExpectedRelationType actualType,
        boolean relationExists,
        boolean verified,
        List<PhysicalColumn> actualColumns,
        String expectedColumnsChecksum,
        String columnsChecksum,
        String metadataChecksum,
        String errorCode,
        Instant observedAt,
        Instant createdAt,
        String runPurpose,
        UUID executionBindingId,
        int bindingVersion,
        UUID dataSourceId,
        Long objectId
    ) {
        public ObservationWrite(String tenantId, UUID candidateId, int candidateVersion, UUID pipelineRunGroupId,
            UUID pipelineRunId, UUID modelSpecId, int modelRevision, String modelChecksum, int implementationRevision,
            String implementationChecksum, UUID dbtInvocationId, String scopedBundleChecksum, String adapter,
            String credentialVersionRef, String databaseName, String schemaName, String identifier,
            ExpectedRelationType expectedType, ExpectedRelationType actualType, boolean relationExists, boolean verified,
            List<PhysicalColumn> actualColumns, String expectedColumnsChecksum, String columnsChecksum,
            String metadataChecksum, String errorCode, Instant observedAt, Instant createdAt, String runPurpose,
            UUID executionBindingId, int bindingVersion) {
            this(tenantId, candidateId, candidateVersion, pipelineRunGroupId, pipelineRunId, modelSpecId, modelRevision,
                modelChecksum, implementationRevision, implementationChecksum, dbtInvocationId, scopedBundleChecksum,
                adapter, credentialVersionRef, databaseName, schemaName, identifier, expectedType, actualType,
                relationExists, verified, actualColumns, expectedColumnsChecksum, columnsChecksum, metadataChecksum,
                errorCode, observedAt, createdAt, runPurpose, executionBindingId, bindingVersion, null, null);
        }

        public ObservationWrite withPhysicalIdentity(UUID sourceId, Long oid) {
            return new ObservationWrite(tenantId, candidateId, candidateVersion, pipelineRunGroupId, pipelineRunId,
                modelSpecId, modelRevision, modelChecksum, implementationRevision, implementationChecksum,
                dbtInvocationId, scopedBundleChecksum, adapter, credentialVersionRef, databaseName, schemaName,
                identifier, expectedType, actualType, relationExists, verified, actualColumns, expectedColumnsChecksum,
                columnsChecksum, metadataChecksum, errorCode, observedAt, createdAt, runPurpose, executionBindingId,
                bindingVersion, sourceId, oid);
        }

        public ObservationWrite(
            String tenantId,
            UUID candidateId,
            int candidateVersion,
            UUID pipelineRunGroupId,
            UUID pipelineRunId,
            UUID modelSpecId,
            int modelRevision,
            String modelChecksum,
            int implementationRevision,
            String implementationChecksum,
            UUID dbtInvocationId,
            String scopedBundleChecksum,
            String adapter,
            String credentialVersionRef,
            String databaseName,
            String schemaName,
            String identifier,
            ExpectedRelationType expectedType,
            ExpectedRelationType actualType,
            boolean relationExists,
            boolean verified,
            List<PhysicalColumn> actualColumns,
            String expectedColumnsChecksum,
            String columnsChecksum,
            String metadataChecksum,
            String errorCode,
            Instant observedAt,
            Instant createdAt
        ) {
            this(
                tenantId,
                candidateId,
                candidateVersion,
                pipelineRunGroupId,
                pipelineRunId,
                modelSpecId,
                modelRevision,
                modelChecksum,
                implementationRevision,
                implementationChecksum,
                dbtInvocationId,
                scopedBundleChecksum,
                adapter,
                credentialVersionRef,
                databaseName,
                schemaName,
                identifier,
                expectedType,
                actualType,
                relationExists,
                verified,
                actualColumns,
                expectedColumnsChecksum,
                columnsChecksum,
                metadataChecksum,
                errorCode,
                observedAt,
                createdAt,
                "RELEASE_BUILD",
                null,
                0
            );
        }

        public ObservationWrite {
            actualColumns = actualColumns == null
                ? List.of()
                : List.copyOf(actualColumns);
        }
    }

    public record PersistedObservation(
        UUID id,
        UUID pipelineRunId,
        UUID modelSpecId,
        int observationAttempt,
        boolean verified,
        boolean relationExists,
        String adapter,
        String databaseName,
        String schemaName,
        String identifier,
        ExpectedRelationType expectedType,
        ExpectedRelationType actualType,
        int columnCount,
        Instant observedAt,
        String errorCode,
        String metadataChecksum
    ) {}
}
