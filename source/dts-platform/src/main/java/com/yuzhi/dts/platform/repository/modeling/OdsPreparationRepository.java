package com.yuzhi.dts.platform.repository.modeling;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Preparation metadata references canonical model/candidate IDs; never owns another model ledger.
 */
@Repository
public class OdsPreparationRepository {
    private final JdbcTemplate jdbc;

    private final com.yuzhi.dts.platform.service.modeling.OdsIngestionEvidenceClient ingestion;

    public OdsPreparationRepository(JdbcTemplate jdbc, com.yuzhi.dts.platform.service.modeling.OdsIngestionEvidenceClient ingestion) {
        this.jdbc = jdbc;
        this.ingestion = ingestion;
    }

    public record Target(
            UUID id,
            String tenantId,
            UUID modelId,
            UUID dataSourceId,
            String executionTargetKey,
            String database,
            String schema,
            String table,
            Long objectId,
            String fingerprint,
            UUID physicalVersion,
            String dataState,
            String confirmedBy,
            boolean ownerArchived) {
        public Target(
                UUID id,
                String tenantId,
                UUID modelId,
                UUID dataSourceId,
                String executionTargetKey,
                String database,
                String schema,
                String table,
                Long objectId,
                String fingerprint,
                UUID physicalVersion,
                String dataState,
                String confirmedBy) {
            this(id, tenantId, modelId, dataSourceId, executionTargetKey, database, schema, table, objectId,
                    fingerprint, physicalVersion, dataState, confirmedBy, false);
        }

        /** Who holds this table name for the given model; see {@link Holding}. */
        public Holding holding(String tenant, UUID model, String executionKey, Long currentObjectId) {
            boolean sameScope = tenant.equals(tenantId) && executionKey.equals(executionTargetKey);
            if (sameScope && model.equals(modelId)) return Holding.OWN;
            if (!ownerArchived) return Holding.OTHER;
            return Holding.FREE;
        }
    }

    /**
     * The single ownership rule for an ODS table name: a name belongs to one live (not deleted) model. A deleted
     * model holds nothing. Reuse and transfer of an existing relation require the current build decision.
     */
    public enum Holding {
        /** Registered to this live model. */
        OWN,
        /** Held by another live model. */
        OTHER,
        /** Not held by anyone. */
        FREE
    }

    /** SQL condition: the model owning the registration row {@code alias} is deleted. */
    public static String ownerDeleted(String alias) {
        return "not exists(select 1 from modeling_model_spec dm where dm.id=%1$s.model_spec_id and dm.tenant_id=%1$s.tenant_id)"
                .formatted(alias);
    }

    public List<Target> targets(
            UUID sourceId, String database, String schema, List<String> tables) {
        if (tables.isEmpty()) return List.of();
        if (tables.size() > 500)
            throw new IllegalArgumentException("ODS target window exceeds 500");
        return new NamedParameterJdbcTemplate(jdbc)
                .query(
                        """
select t.*, %s as owner_archived
  from modeling_ods_target t where t.data_source_id=:source and t.database_name=:database
  and t.schema_name=:schema and t.identifier in (:tables)
""".formatted(ownerDeleted("t")),
                        Map.of(
                                "source",
                                sourceId,
                                "database",
                                database,
                                "schema",
                                schema,
                                "tables",
                                tables),
                        (r, n) ->
                                new Target(
                                        r.getObject("id", UUID.class),
                                        r.getString("tenant_id"),
                                        r.getObject("model_spec_id", UUID.class),
                                        r.getObject("data_source_id", UUID.class),
                                        r.getString("execution_target_key"),
                                        r.getString("database_name"),
                                        r.getString("schema_name"),
                                        r.getString("identifier"),
                                        r.getObject("object_id", Long.class),
                                        r.getString("schema_fingerprint"),
                                        r.getObject("physical_version", UUID.class),
                                        r.getString("data_state"),
                                        r.getString("confirmed_by"),
                                        r.getBoolean("owner_archived")));
    }


    /** A newer unconfirmed/failed batch cannot borrow the previous batch's readiness receipt. */
    public java.util.Set<UUID> unconfirmedIngestion(String tenant, String executionKey, String environment, List<UUID> modelIds) {
        if(modelIds.isEmpty()) return java.util.Set.of();
        if(modelIds.size()>500) throw new IllegalArgumentException("ODS target window exceeds 500");
        var parameters = new java.util.HashMap<String,Object>(Map.of("tenant",tenant,"executionKey",executionKey,"models",modelIds));
        parameters.put("environment", environment);
        var named = new NamedParameterJdbcTemplate(jdbc);
        var scopes = named.query("""
            select t.* from modeling_ods_target t
              join modeling_model_spec s on s.id=t.model_spec_id and s.tenant_id=t.tenant_id
             where t.tenant_id=:tenant and t.execution_target_key=:executionKey and t.model_spec_id in (:models)
               and t.object_id is not null
            """, parameters, (row,index) -> OdsCurrentBatchSql.scope(row));
        parameters.put("observations",ingestion.observations(scopes));
        return java.util.Set.copyOf(named.query(
            """
            select t.model_spec_id from modeling_ods_target t
              join modeling_model_spec s on s.id=t.model_spec_id and s.tenant_id=t.tenant_id
              left join lateral (%s) batch on true
             where t.tenant_id=:tenant and t.execution_target_key=:executionKey and t.model_spec_id in (:models)
               and ((batch.id is null and t.data_state in ('READY_INGESTED','READY_EMPTY'))
                 or (batch.id is not null and not coalesce((%s)
                 and exists (select 1 from modeling_model_release_candidate c
                        join modeling_model_release_candidate_entry e on e.candidate_id=c.id and e.tenant_id=c.tenant_id
                       where c.tenant_id=t.tenant_id and c.plan_id=s.plan_id and c.execution_target_key=t.execution_target_key
                         and c.id::text=batch.binding->>'candidateId' and c.environment=batch.binding->>'environment'
                         and (cast(:environment as text) is null or c.environment=:environment)
                         and e.model_spec_id=t.model_spec_id and e.revision::text=batch.binding->>'modelRevision'
                         and e.checksum=batch.binding->>'modelChecksum'
                         and e.implementation_revision::text=batch.binding->>'implementationRevision'
                         and e.implementation_checksum=batch.binding->>'implementationChecksum'
                         and e.status=c.status and c.status not in ('DRAFT','BUILDING','BUILD_FAILED','STALE','CANCELLED','REJECTED','ROLLED_BACK')
                         and %s),false)))
            """.formatted(OdsCurrentBatchSql.LATEST, OdsCurrentBatchSql.RECEIPTED,
                CandidatePublicationEvidenceRepository.VERIFIED_ODS_TARGET_SQL),
            parameters,
            (row,index)->row.getObject(1,UUID.class)));
    }

    /**
     * A different model starts with its own physical version and readiness evidence, even when the OID is unchanged.
     */
    private static final String FRESH_OWNER = "modeling_ods_target.model_spec_id<>excluded.model_spec_id";

    @org.springframework.transaction.annotation.Transactional
    public boolean claim(
            String tenant,
            UUID model,
            UUID source,
            String executionKey,
            String database,
            String schema,
            String table,
            Long objectId,
            String fingerprint,
            String actor,
            String state) {
        return jdbc.update(
                        """
insert into modeling_ods_target(id,tenant_id,model_spec_id,data_source_id,execution_target_key,
  database_name,schema_name,identifier,object_id,schema_fingerprint,physical_version,data_state,confirmed_by,updated_at)
values (?,?,?,?,?,?,?,?,?,?,?, ?,?,current_timestamp)
on conflict(data_source_id,database_name,schema_name,identifier) do update
  set tenant_id=excluded.tenant_id,model_spec_id=excluded.model_spec_id,execution_target_key=excluded.execution_target_key,
      object_id=excluded.object_id,schema_fingerprint=excluded.schema_fingerprint,updated_at=current_timestamp,
      physical_version=case when %1$s then excluded.physical_version
        when modeling_ods_target.object_id is not null and modeling_ods_target.object_id is distinct from excluded.object_id
        then excluded.physical_version else modeling_ods_target.physical_version end,
      data_state=case when %1$s then excluded.data_state
        when modeling_ods_target.object_id is not null and modeling_ods_target.object_id is distinct from excluded.object_id
        then 'EXISTING_UNVERIFIED' else modeling_ods_target.data_state end,
      confirmed_by=case when %1$s then excluded.confirmed_by
        when modeling_ods_target.object_id is distinct from excluded.object_id then null else modeling_ods_target.confirmed_by end,
      confirmed_at=case when %1$s or modeling_ods_target.object_id is distinct from excluded.object_id
        then null else modeling_ods_target.confirmed_at end
  where (modeling_ods_target.tenant_id=excluded.tenant_id and modeling_ods_target.model_spec_id=excluded.model_spec_id
      and modeling_ods_target.execution_target_key=excluded.execution_target_key)
    -- a deleted model holds nothing, unless its table is being rebuilt right now
    or (%2$s
      and not exists(select 1 from modeling_ods_rebuild j where j.target_id=modeling_ods_target.id and j.state='ACTIVE'))
""".formatted(FRESH_OWNER, ownerDeleted("modeling_ods_target")),
                        UUID.randomUUID(),
                        tenant,
                        model,
                        source,
                        executionKey,
                        database,
                        schema,
                        table,
                        objectId,
                        fingerprint,
                        UUID.randomUUID(),
                        state,
                        actor)
                == 1;
    }

    @org.springframework.transaction.annotation.Transactional
    public void confirmData(UUID targetId, String fingerprint, String actor) {
        if (jdbc.update(
                        """
update modeling_ods_target set data_state='READY_CONFIRMED',confirmed_by=?,confirmed_at=current_timestamp,updated_at=current_timestamp
 where id=? and schema_fingerprint=? and object_id is not null
""",
                        actor,
                        targetId,
                        fingerprint)
                != 1) throw new IllegalStateException("ODS_DATA_CONFIRMATION_STALE");
    }

    public List<com.yuzhi.dts.platform.service.modeling.OdsIngestionEvidenceClient.TargetUsage> sourceMaintainers(
            UUID source, String schema, List<String> tables) {
        return tables.isEmpty() ? List.of() : ingestion.sourceMaintainers(source, schema, tables);
    }

    public record ModelUse(UUID modelId, String department, String tenantId,String name) {}

    public List<ModelUse> otherUsers(UUID model, UUID source, String database, String schema, String name) {
        return jdbc.query("""
            select distinct m.id, p.owner_department_id, m.tenant_id, m.name from modeling_model_spec m
              join modeling_warehouse_plan p on p.id=m.plan_id and p.tenant_id=m.tenant_id
             where m.id<>? and m.layer='ODS' and (exists (
                select 1 from modeling_model_implementation i where i.model_spec_id=m.id and i.tenant_id=m.tenant_id
                  and i.status='ACTIVE' and i.settings_json->>'targetPhysicalName'=?)
              or exists(select 1 from modeling_physical_relation_observation o
                where m.id=o.model_spec_id and m.tenant_id=o.tenant_id and o.verified and o.relation_exists
                  and o.database_name=? and o.schema_name=? and o.identifier=? and (o.data_source_id is null or o.data_source_id=?)))
             order by m.id
            """, (row,n) -> new ModelUse(row.getObject(1,UUID.class),row.getString(2),row.getString(3),row.getString(4)),
            model,name,database,schema,name,source);
    }

    @org.springframework.transaction.annotation.Transactional
    public void lockTarget(String source, String database, String schema, String table) {
        if (!Boolean.TRUE.equals(jdbc.queryForObject("select pg_try_advisory_xact_lock(hashtextextended(?, 0))",
                Boolean.class,String.join("|", source, database, schema, table))))
            throw new com.yuzhi.dts.platform.service.modeling.OdsPreparationFailure("ODS_TARGET_BUSY",true);
        jdbc.query("select id from modeling_ods_target where data_source_id=? and database_name=? and schema_name=? and identifier=? for update nowait",
                (row,n) -> row.getObject(1, UUID.class), UUID.fromString(source), database, schema, table);
    }

    @org.springframework.transaction.annotation.Transactional
    public void recordPreviousVersion(UUID approval, Target before) {
        jdbc.update("""
            update modeling_ods_preparation set expected_json=expected_json ||
                jsonb_build_object('previousModelId',?::text,'previousVersion',?::text)
            where id=?
            """,before.modelId().toString(),before.physicalVersion().toString(),approval);
    }

    public boolean transferredBinding(String tenant, UUID model, UUID version, Long oid, UUID source,
            String database,String schema,String table) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from modeling_ods_preparation a join modeling_ods_target t
                on t.tenant_id=a.tenant_id and t.data_source_id=? and t.object_id=a.original_object_id
             where a.tenant_id=? and a.state='SUCCEEDED' and a.expected_json->>'previousModelId'=? and a.expected_json->>'previousVersion'=?
               and t.object_id=? and t.database_name=? and t.schema_name=? and t.identifier=?
               and a.expected_json->>'dataSourceId'=t.data_source_id::text and a.expected_json->>'databaseName'=t.database_name
               and a.expected_json->>'schemaName'=t.schema_name and a.expected_json->>'tableName'=t.identifier
               and not exists(select 1 from modeling_ods_rebuild j where j.target_id=t.id and j.state='ACTIVE'))
            """,Boolean.class,source,tenant,model.toString(),version.toString(),oid,database,schema,table));
    }

    @org.springframework.transaction.annotation.Transactional
    public void recordEffectiveVersion(UUID approval, UUID version) {
        jdbc.update("update modeling_ods_preparation set expected_json=jsonb_set(expected_json,'{effectiveVersion}',to_jsonb(?::text)) where id=?",
                version.toString(),approval);
    }

    public boolean siblingApplied(String tenant, UUID candidate, UUID owner,
            com.yuzhi.dts.platform.service.modeling.OdsPreparationService.Preparation current) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from modeling_ods_preparation a join modeling_ods_target t
                on t.model_spec_id=a.model_spec_id and t.tenant_id=a.tenant_id
                where a.tenant_id=? and a.candidate_id=? and a.model_spec_id=? and a.state='SUCCEEDED'
                  and a.result_fingerprint=? and a.expected_json->>'effectiveVersion'=t.physical_version::text
                  and t.data_source_id=? and t.database_name=? and t.schema_name=? and t.identifier=?)
            """, Boolean.class,tenant,candidate,owner,current.fingerprint(),current.dataSourceId(),current.databaseName(),
            current.schemaName(),current.tableName()));
    }

    public String approver(UUID approval) {
        return jdbc.queryForObject("select approved_by from modeling_ods_preparation where id=?", String.class, approval);
    }

    @org.springframework.transaction.annotation.Transactional
    public void transfer(Target before, String tenant, UUID model, String executionKey, String fingerprint, String actor, String state) {
        if (jdbc.update("""
            update modeling_ods_target set model_spec_id=?,execution_target_key=?,physical_version=?,data_state=?,schema_fingerprint=?,
                   confirmed_by=?,confirmed_at=null,updated_at=current_timestamp
             where id=? and tenant_id=? and model_spec_id=? and physical_version=? and object_id=?
               and not exists(select 1 from modeling_ods_rebuild where target_id=? and state='ACTIVE')
            """, model, executionKey, UUID.randomUUID(), state, fingerprint, actor, before.id(), tenant, before.modelId(),
                before.physicalVersion(), before.objectId(), before.id()) != 1)
            throw new IllegalStateException("ODS_MAINTAINER_PREVIEW_STALE");
    }

    public record Approval(
            UUID id,
            UUID candidateId,
            UUID modelId,
            String tenantId,
            String fingerprint,
            String definitionChecksum,
            String action,
            String state,
            String resultFingerprint,
            Long originalObjectId,
            String expectedJson) {}

    public List<Approval> approvals(String tenant, UUID candidateId) {
        return jdbc.query(
                "select * from modeling_ods_preparation where tenant_id=? and candidate_id=? order"
                    + " by id",
                (r, n) ->
                        new Approval(
                                r.getObject("id", UUID.class),
                                r.getObject("candidate_id", UUID.class),
                                r.getObject("model_spec_id", UUID.class),
                                r.getString("tenant_id"),
                                r.getString("expected_fingerprint"),
                                r.getString("definition_checksum"),
                                r.getString("action"),
                                r.getString("state"),
                                r.getString("result_fingerprint"),
                                r.getObject("original_object_id", Long.class),
                                r.getString("expected_json")),
                tenant,
                candidateId);
    }

    /** True when the approval recorded this tenant's CREATE of the model's ODS table. */
    public boolean createdFor(String tenant, UUID model, UUID approval) {
        Integer found =
                jdbc.queryForObject(
                        "select count(*) from modeling_ods_preparation where id=? and tenant_id=?"
                                + " and model_spec_id=? and action='CREATE'",
                        Integer.class,
                        approval,
                        tenant,
                        model);
        return found != null && found > 0;
    }

    @org.springframework.transaction.annotation.Transactional
    public void approve(
            String tenant,
            UUID candidate,
            UUID model,
            String fingerprint,
            String definitionChecksum,
            String action,
            Long objectId,
            String expectedJson,
            String actor) {
        int updated =
                jdbc.update(
                        """
insert into modeling_ods_preparation(id,tenant_id,candidate_id,model_spec_id,expected_fingerprint,
  definition_checksum,action,state,original_object_id,expected_json,approved_by,updated_at)
values (?,?,?,?,?,?,?,'APPROVED',?,?::jsonb,?,current_timestamp)
on conflict(tenant_id,candidate_id,model_spec_id) do update set expected_fingerprint=excluded.expected_fingerprint,
  definition_checksum=excluded.definition_checksum,action=excluded.action,state='APPROVED',
  original_object_id=excluded.original_object_id,expected_json=excluded.expected_json,approved_by=excluded.approved_by,
  result_fingerprint=null,error_code=null,updated_at=current_timestamp
where modeling_ods_preparation.state<>'RUNNING'
""",
                        UUID.randomUUID(),
                        tenant,
                        candidate,
                        model,
                        fingerprint,
                        definitionChecksum,
                        action,
                        objectId,
                        expectedJson,
                        actor);
        if (updated != 1) throw new IllegalStateException("ODS_PREPARATION_BUSY");
    }

    @org.springframework.transaction.annotation.Transactional
    public boolean begin(UUID approval, String fingerprint) {
        return jdbc.update(
                        """
update modeling_ods_preparation set state='RUNNING',updated_at=current_timestamp where id=? and expected_fingerprint=?
  and (state in ('APPROVED','FAILED') or (state='RUNNING' and updated_at<current_timestamp-interval '90 seconds'))
""",
                        approval,
                        fingerprint)
                == 1;
    }

    @org.springframework.transaction.annotation.Transactional
    public void complete(UUID approval, String fingerprint) {
        if (jdbc.update(
                        "update modeling_ods_preparation set"
                            + " state='SUCCEEDED',result_fingerprint=?,error_code=null,updated_at=current_timestamp"
                            + " where id=? and state='RUNNING'",
                        fingerprint,
                        approval)
                != 1) throw new IllegalStateException("ODS_PREPARATION_CLAIM_LOST");
    }

    @org.springframework.transaction.annotation.Transactional
    public void fail(UUID approval, String code) {
        if (jdbc.update(
                        "update modeling_ods_preparation set"
                            + " state='FAILED',error_code=?,updated_at=current_timestamp where id=?"
                            + " and state='RUNNING'",
                        code,
                        approval)
                != 1) throw new IllegalStateException("ODS_PREPARATION_CLAIM_LOST");
    }
}
