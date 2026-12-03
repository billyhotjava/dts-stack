package com.yuzhi.dts.platform.repository.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelPipelineDataStageExecutor.TargetIdentity;
import com.yuzhi.dts.platform.service.modeling.ModelPipelineDataStageExecutor.UpstreamDataset;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline.OrchestrationPlan;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipelineOrchestrationService.StageExecutionResult;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ModelPipelineRunRepository {
    private static final TypeReference<Map<String, StageProgress>> STAGES = new TypeReference<>() {};
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public ModelPipelineRunRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public record ApprovedLoad(long revisionId, String checksum) {}

    public record StageProgress(StageExecutionResult result, UpstreamDataset output, ApprovedLoad approvedLoad, Instant checkedAt) {
        public StageProgress(StageExecutionResult result, UpstreamDataset output, ApprovedLoad approvedLoad) {
            this(result, output, approvedLoad, Instant.now());
        }

        public StageProgress checkedNow() {
            return new StageProgress(result, output, approvedLoad);
        }
    }

    public record Run(
        UUID id, String tenant, UUID modelId, int modelRevision, String modelChecksum,
        String actor, String department, int previewLimit, TargetIdentity targetBinding, OrchestrationPlan plan, Map<String, StageProgress> stages,
        String status, String failureCode, int version, int failureAttempts, Instant deadline
    ) {}

    public void insert(Run run, Instant now) {
        jdbc.update("""
            insert into modeling_graph_orchestration_run (
                id, tenant_id, model_spec_id, model_revision, model_checksum, actor_id, active_dept, preview_limit,
                target_binding, plan_json, status, created_at, next_step_at, deadline_at
            ) values (?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), cast(? as jsonb), 'PENDING', ?, ?, ?)
            """, run.id(), run.tenant(), run.modelId(), run.modelRevision(), run.modelChecksum(), run.actor(), run.department(),
            run.previewLimit(), encode(run.targetBinding()), encode(run.plan()), Timestamp.from(now), Timestamp.from(now), Timestamp.from(run.deadline()));
    }

    public Optional<Run> find(String tenant, UUID modelId, String actor, UUID runId) {
        return jdbc.query("""
            select * from modeling_graph_orchestration_run where id = ? and tenant_id = ? and model_spec_id = ? and actor_id = ?
            """, this::read, runId, tenant, modelId, actor).stream().findFirst();
    }

    public List<UUID> selectDue(Instant now, int limit) {
        return jdbc.query("""
            select id from modeling_graph_orchestration_run
             where status in ('PENDING', 'WAITING') and next_step_at <= ?
             order by next_step_at, id limit ?
            """, (row, number) -> row.getObject(1, UUID.class), Timestamp.from(now), limit);
    }

    public Optional<Run> lockDue(UUID id, Instant now) {
        return jdbc.query("""
            select * from modeling_graph_orchestration_run where id = ? and status in ('PENDING', 'WAITING') and next_step_at <= ?
             for update skip locked
            """, this::read, id, Timestamp.from(now)).stream().findFirst();
    }

    public void checkpoint(Run run, Map<String, StageProgress> stages, String status, String failureCode, Instant nextStep) {
        jdbc.update("""
            update modeling_graph_orchestration_run
               set stages_json = cast(? as jsonb), status = ?, failure_code = ?, failure_attempts = 0,
                   next_step_at = ?, version = version + 1
             where id = ? and version = ? and status in ('PENDING', 'WAITING')
            """, encode(stages), status, failureCode, Timestamp.from(nextStep), run.id(), run.version());
    }

    public void defer(Run run, Instant nextStep) {
        jdbc.update("""
            update modeling_graph_orchestration_run
               set status = 'WAITING', failure_attempts = failure_attempts + 1, version = version + 1, next_step_at = ?
             where id = ? and version = ? and status in ('PENDING', 'WAITING')
            """, Timestamp.from(nextStep), run.id(), run.version());
    }

    private Run read(ResultSet row, int number) throws SQLException {
        try {
            return new Run(row.getObject("id", UUID.class), row.getString("tenant_id"), row.getObject("model_spec_id", UUID.class),
                row.getInt("model_revision"), row.getString("model_checksum"), row.getString("actor_id"), row.getString("active_dept"), row.getInt("preview_limit"),
                json.readValue(row.getString("target_binding"), TargetIdentity.class),
                json.readValue(row.getString("plan_json"), OrchestrationPlan.class), json.readValue(row.getString("stages_json"), STAGES),
                row.getString("status"), row.getString("failure_code"), row.getInt("version"), row.getInt("failure_attempts"),
                row.getTimestamp("deadline_at").toInstant());
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法读取编排运行记录", ex);
        }
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法保存编排运行记录", ex);
        }
    }
}
