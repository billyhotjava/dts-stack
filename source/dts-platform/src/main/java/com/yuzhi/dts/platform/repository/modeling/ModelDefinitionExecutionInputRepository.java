package com.yuzhi.dts.platform.repository.modeling;

import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException.Kind;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Definition publication and compiled implementation facts; task state stays in the existing deployment repository. */
@Repository
public class ModelDefinitionExecutionInputRepository {
    private final JdbcTemplate jdbc;

    public ModelDefinitionExecutionInputRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final String COLUMNS = """
        publication.id as publication_id,publication.model_spec_id,publication.model_revision,publication.model_checksum,
        snapshot.snapshot_json ->> 'name' as model_name,implementation.id as implementation_id,
        revision.revision as implementation_revision,revision.content_checksum as implementation_checksum,
        implementation.dbt_unique_id,btrim(revision.settings_json ->> 'targetPhysicalName') as target_identifier,
        revision.materialization
        """;

    /** Returns one metadata option per model. Missing compilation remains an explicit nullable implementation. */
    public List<Input> options(String tenant, UUID plan, UUID afterModelId, int limit) {
        return jdbc.query("select " + COLUMNS + """
              from modeling_model_spec model
              join lateral(
                  select event.* from modeling_model_definition_event event
                   where event.tenant_id=model.tenant_id and event.model_spec_id=model.id and event.action='PUBLISH'
                     and not exists(select 1 from modeling_model_definition_event withdrawal
                         where withdrawal.tenant_id=event.tenant_id and withdrawal.model_spec_id=event.model_spec_id
                           and withdrawal.publication_id=event.id and withdrawal.action='WITHDRAW')
                   order by event.event_order desc limit 1
              ) publication on true
              join modeling_model_spec_revision snapshot
                on snapshot.tenant_id=model.tenant_id and snapshot.model_spec_id=model.id
               and snapshot.revision=publication.model_revision and snapshot.content_checksum=publication.model_checksum
               and snapshot.contract_version=2
              left join modeling_model_implementation implementation
                on implementation.tenant_id=model.tenant_id and implementation.model_spec_id=model.id and implementation.plan_id=model.plan_id
              left join lateral(
                  select history.* from modeling_model_implementation_revision history
                   where history.tenant_id=model.tenant_id and history.implementation_id=implementation.id
                     and exists(select 1 from modeling_dbt_artifact artifact
                         where artifact.model_spec_id=model.id and artifact.plan_id=model.plan_id
                           and artifact.revision=publication.model_revision and artifact.model_checksum=publication.model_checksum
                           and artifact.implementation_revision=history.revision and artifact.ownership=history.ownership
                           and artifact.dbt_unique_id=implementation.dbt_unique_id
                           and artifact.artifact_type='SQL' and artifact.status='COMPILED')
                   order by history.revision desc limit 1
              ) revision on true
             where model.tenant_id=? and model.plan_id=? and model.contract_version=2 and model.status<>'ARCHIVED'
               and not(snapshot.snapshot_json ->> 'modelType'='SOURCE' and snapshot.snapshot_json ->> 'layer'='ODS')
               and (?::uuid is null or model.id>?::uuid)
             order by model.id limit ?
            """, ModelDefinitionExecutionInputRepository::map, tenant, plan, afterModelId, afterModelId, limit);
    }

    /** Serializes publication withdrawal with deployment without locking another module's state. */
    public List<UUID> lockSelectedModels(String tenant, UUID plan, List<Selection> selected) {
        String placeholders = String.join(",", Collections.nCopies(selected.size(), "?"));
        List<Object> parameters = new ArrayList<>(List.of(tenant, plan));
        parameters.addAll(selected.stream().map(Selection::publicationId).toList());
        return jdbc.query("""
            select model.id from modeling_model_spec model where model.tenant_id=? and model.plan_id=?
               and model.contract_version=2 and model.status<>'ARCHIVED'
               and model.id in(select publication.model_spec_id from modeling_model_definition_event publication
                   where publication.id in (
            """ + placeholders + ") and publication.tenant_id=model.tenant_id and publication.action='PUBLISH') order by model.id for update",
            (row,n) -> row.getObject("id", UUID.class), parameters.toArray());
    }

    public List<Input> selected(String tenant, UUID plan, List<Selection> selected) {
        String tuples = String.join(",", Collections.nCopies(selected.size(), "(?::uuid,?::int,?::varchar)"));
        List<Object> parameters = new ArrayList<>();
        for (Selection selection : selected) {
            parameters.add(selection.publicationId());
            parameters.add(selection.implementationRevision());
            parameters.add(selection.implementationChecksum());
        }
        parameters.add(tenant);
        parameters.add(plan);
        return jdbc.query("with requested(publication_id,implementation_revision,implementation_checksum) as (values " + tuples +
            ") select " + COLUMNS + """
              from requested
              join modeling_model_definition_event publication on publication.id=requested.publication_id and publication.action='PUBLISH'
              join modeling_model_spec model on model.id=publication.model_spec_id and model.tenant_id=publication.tenant_id
              join modeling_model_spec_revision snapshot on snapshot.tenant_id=model.tenant_id and snapshot.model_spec_id=model.id
               and snapshot.revision=publication.model_revision and snapshot.content_checksum=publication.model_checksum
               and snapshot.contract_version=2
              join modeling_model_implementation implementation
                on implementation.tenant_id=model.tenant_id and implementation.model_spec_id=model.id and implementation.plan_id=model.plan_id
              join modeling_model_implementation_revision revision
                on revision.tenant_id=model.tenant_id and revision.implementation_id=implementation.id
               and revision.revision=requested.implementation_revision and revision.content_checksum=requested.implementation_checksum
             where model.tenant_id=? and model.plan_id=? and model.contract_version=2 and model.status<>'ARCHIVED'
               and not(snapshot.snapshot_json ->> 'modelType'='SOURCE' and snapshot.snapshot_json ->> 'layer'='ODS')
               and not exists(select 1 from modeling_model_definition_event withdrawal
                   where withdrawal.tenant_id=publication.tenant_id and withdrawal.model_spec_id=publication.model_spec_id
                     and withdrawal.publication_id=publication.id and withdrawal.action='WITHDRAW')
               and exists(select 1 from modeling_dbt_artifact artifact
                   where artifact.model_spec_id=model.id and artifact.plan_id=model.plan_id
                     and artifact.revision=publication.model_revision and artifact.model_checksum=publication.model_checksum
                     and artifact.implementation_revision=revision.revision and artifact.ownership=revision.ownership
                     and artifact.dbt_unique_id=implementation.dbt_unique_id and artifact.artifact_type='SQL' and artifact.status='COMPILED')
             order by model.id
            """, ModelDefinitionExecutionInputRepository::map, parameters.toArray());
    }

    public List<CandidateArtifactEntry> artifacts(String tenant, UUID plan, List<Input> inputs) {
        String tuples = String.join(",", Collections.nCopies(inputs.size(),
            "(?::uuid,?::int,?::varchar,?::uuid,?::int,?::varchar,?::varchar)"));
        List<Object> parameters = new ArrayList<>();
        for (Input input : inputs) {
            parameters.addAll(List.of(input.modelSpecId(),input.modelRevision(),input.modelChecksum(),input.implementationId(),
                input.implementationRevision(),input.implementationChecksum(),input.dbtUniqueId()));
        }
        parameters.add(tenant);
        parameters.add(plan);
        List<Artifact> rows = jdbc.query("""
            with requested(model_spec_id,model_revision,model_checksum,implementation_id,implementation_revision,
                implementation_checksum,dbt_unique_id) as (values
            """ + tuples + """
            )
            select requested.*,a.path,a.content_checksum,a.content,a.node_kind,a.materialization,cfg.content as execution_settings
              from requested
              join modeling_model_implementation_revision revision
                on revision.implementation_id=requested.implementation_id and revision.revision=requested.implementation_revision
               and revision.content_checksum=requested.implementation_checksum and revision.tenant_id=?
              join modeling_dbt_artifact a
                on a.model_spec_id=requested.model_spec_id and a.revision=requested.model_revision
               and a.model_checksum=requested.model_checksum and a.implementation_revision=requested.implementation_revision
               and a.ownership=revision.ownership and a.plan_id=?
               and (a.status='COMPILED'
                    or (a.status='IMPORTED' and a.node_kind in ('STG','EPHEMERAL') and lower(a.path) like 'models/%.sql')
                    or (a.status='IMPORTED' and a.node_kind='SOURCE' and a.artifact_type='SCHEMA'
                        and position('models/_dts_import_sources/' in lower(a.path))=1))
               and (a.artifact_type in ('SQL','TEST','STG_SQL')
                    or (a.artifact_type='SCHEMA' and (lower(a.path) like '%.yml' or lower(a.path) like '%.yaml')))
              left join modeling_dbt_artifact cfg
                on cfg.model_spec_id=a.model_spec_id and cfg.revision=a.revision and cfg.model_checksum=a.model_checksum
               and cfg.implementation_revision=a.implementation_revision and cfg.ownership=a.ownership
               and (cfg.dbt_unique_id=a.dbt_unique_id or cfg.path='.dts/dbt-project-bundle.json')
               and cfg.artifact_type='CONFIG' and cfg.status in ('COMPILED','IMPORTED')
             order by requested.model_spec_id,a.artifact_key,a.id
            """, (row,n) -> new Artifact(row.getObject("model_spec_id",UUID.class),row.getInt("model_revision"),
                row.getString("model_checksum"),row.getInt("implementation_revision"),row.getString("implementation_checksum"),
                row.getString("dbt_unique_id"),new CandidateArtifact(row.getString("path"),row.getString("content_checksum"),
                    row.getString("content"),row.getString("node_kind"),row.getString("materialization"),
                    DbtArtifactExecutionSettings.read(row.getString("execution_settings"),row.getString("path")))), parameters.toArray());
        Map<UUID,List<Artifact>> grouped = new LinkedHashMap<>();
        rows.forEach(row -> grouped.computeIfAbsent(row.modelSpecId(),ignored -> new ArrayList<>()).add(row));
        if (grouped.size()!=inputs.size()) throw new PlanExecutionException("MODEL_DEFINITION_TASK_ARTIFACTS_INCOMPLETE",
            "所选加工版本的产物不完整，请重新编译后部署",Kind.CONFLICT);
        return grouped.values().stream().map(group -> {
            Artifact first=group.getFirst();
            return new CandidateArtifactEntry(first.modelSpecId(),first.modelRevision(),first.modelChecksum(),
                first.implementationRevision(),first.implementationChecksum(),first.dbtUniqueId(),
                group.stream().map(Artifact::artifact).toList());
        }).toList();
    }

    private static Input map(ResultSet row, int index) throws SQLException {
        return new Input(row.getObject("publication_id",UUID.class),row.getObject("model_spec_id",UUID.class),
            row.getInt("model_revision"),row.getString("model_checksum"),row.getString("model_name"),
            row.getObject("implementation_id",UUID.class),row.getObject("implementation_revision",Integer.class),
            row.getString("implementation_checksum"),row.getString("dbt_unique_id"),row.getString("target_identifier"),
            row.getString("materialization"));
    }

    public record Selection(UUID publicationId,Integer implementationRevision,String implementationChecksum) {}
    public record Input(UUID publicationId,UUID modelSpecId,int modelRevision,String modelChecksum,String modelName,
        UUID implementationId,Integer implementationRevision,String implementationChecksum,String dbtUniqueId,
        String targetIdentifier,String materialization) {}
    private record Artifact(UUID modelSpecId,int modelRevision,String modelChecksum,int implementationRevision,
        String implementationChecksum,String dbtUniqueId,CandidateArtifact artifact) {}
}
