package com.yuzhi.dts.platform.service.modeling.imports.preview;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportRetentionPolicy;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelImportBackgroundTaskPort.*;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.*;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Durable inputs on the existing import job row, with tenant storage bounds and lease fencing. */
@Repository
@Transactional
public class ModelImportDurableJobPayloads {
    private static final int MAX_JSON_BYTES = 80 * 1024 * 1024;
    private static final long MAX_TENANT_BYTES = 512L * 1024 * 1024;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ModelImportRetentionPolicy retention;
    private final ModelSpecPlanWriteAccessPort plans;

    private final long maxTenantBytes;

    public ModelImportDurableJobPayloads(JdbcTemplate jdbc, ObjectMapper mapper, ModelImportRetentionPolicy retention, ModelSpecPlanWriteAccessPort plans) {
        this(jdbc, mapper, retention, plans, MAX_TENANT_BYTES);
    }
    @Autowired
    public ModelImportDurableJobPayloads(JdbcTemplate jdbc, ObjectMapper mapper, ModelImportRetentionPolicy retention,
        ModelSpecPlanWriteAccessPort plans, @Value("${dts.modeling.import.job-storage-bytes:536870912}") long maxTenantBytes) {
        if (maxTenantBytes < 1 || maxTenantBytes > MAX_TENANT_BYTES) throw new IllegalArgumentException("job-storage-bytes must be 1..536870912");
        this.jdbc = jdbc; this.mapper = mapper; this.retention = retention; this.plans = plans;
        this.maxTenantBytes = maxTenantBytes;
    }
    public record Input(UUID jobId, UUID planId, String actorId, TaskKind kind, JsonNode request, byte[] archive) {}

    @Transactional
    public UUID create(String tenant, String actor, UUID plan, TaskKind kind, JsonNode input, byte[] archive, Instant now) {
        if (plan == null || !plans.canMaintain(tenant, plan, actor)) throw failure("MODEL_IMPORT_PLAN_NOT_FOUND", "目标规划不存在或不可用", Kind.NOT_FOUND);
        String json = write(input);
        long bytes = json.getBytes(StandardCharsets.UTF_8).length + (archive == null ? 0 : archive.length);
        if (bytes > MAX_JSON_BYTES) throw failure("MODEL_IMPORT_JOB_INPUT_TOO_LARGE", "后台检查或预览请求超过存储限额", Kind.BAD_REQUEST);
        // Serialize quota checks across instances; only the job's bounded control-plane write is locked.
        jdbc.query("select pg_advisory_xact_lock(hashtextextended(?, 106))", row -> {}, tenant);
        Long count = jdbc.queryForObject("""
            select count(*) from modeling_model_spec_import_preview_job
             where tenant_id = ? and actor_id = ? and status in ('QUEUED', 'RUNNING') and expires_at > ?
            """, Long.class, tenant, actor, Timestamp.from(now));
        Long tenantCount = jdbc.queryForObject("""
            select count(*) from modeling_model_spec_import_preview_job
             where tenant_id = ? and status in ('QUEUED', 'RUNNING') and expires_at > ?
            """, Long.class, tenant, Timestamp.from(now));
        if (count != null && count >= 5 || tenantCount != null && tenantCount >= 20) {
            throw failure("MODEL_IMPORT_JOB_CAPACITY_EXCEEDED", "后台作业或暂存空间已满，请等待已有作业完成或清理过期批次", Kind.RATE_LIMITED);
        }
        UUID id = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_model_spec_import_preview_job
             (id, tenant_id, plan_id, actor_id, status, lease_expires_at, created_date, last_modified_date,
              job_kind, input_json, input_archive, expires_at)
             values (?, ?, ?, ?, 'QUEUED', ?, ?, ?, ?, cast(? as jsonb), ?, ?)
            """, id, tenant, plan, actor, Timestamp.from(now.plusSeconds(120)), Timestamp.from(now), Timestamp.from(now),
            kind.name(), json, archive, Timestamp.from(now.plus(retention.ttl())));
        requireStorageCapacity(tenant, now);
        return id;
    }

    public boolean canRead(String tenant, String actor, UUID plan) {
        return plan != null && plans.canMaintain(tenant, plan, actor);
    }

    public Input input(String tenant, UUID id) {
        return jdbc.query("""
            select id, plan_id, actor_id, job_kind, input_json::text, input_archive
              from modeling_model_spec_import_preview_job
             where tenant_id = ? and id = ? and input_json is not null and expires_at > current_timestamp
            """, (row, index) -> new Input(row.getObject("id", UUID.class), row.getObject("plan_id", UUID.class),
                row.getString("actor_id"), TaskKind.valueOf(row.getString("job_kind")), read(row.getString("input_json")), row.getBytes("input_archive")),
            tenant, id).stream().findFirst().orElseThrow(() -> failure("MODEL_IMPORT_JOB_INPUT_EXPIRED", "后台作业输入已过期，请重新上传或预览", Kind.GONE));
    }

    public boolean durable(String tenant, UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select input_json is not null from modeling_model_spec_import_preview_job where tenant_id = ? and id = ?
            """, Boolean.class, tenant, id));
    }
    public boolean claim(String tenant, UUID id, UUID token, Instant now) {
        return jdbc.update("""
            update modeling_model_spec_import_preview_job
               set status = 'RUNNING', worker_token = ?, lease_expires_at = ?, last_modified_date = ?
             where tenant_id = ? and id = ? and status = 'QUEUED' and input_json is not null and expires_at > ?
            """, token, Timestamp.from(now.plusSeconds(120)), Timestamp.from(now), tenant, id, Timestamp.from(now)) == 1;
    }
    public boolean reserveAbandoned(String tenant, UUID id, Instant now) {
        return jdbc.update("""
            update modeling_model_spec_import_preview_job
               set status = 'QUEUED', worker_token = null, lease_expires_at = ?, last_modified_date = ?
             where tenant_id = ? and id = ? and status in ('QUEUED', 'RUNNING') and lease_expires_at <= ?
               and input_json is not null and expires_at > ?
            """, Timestamp.from(now.plusSeconds(120)), Timestamp.from(now), tenant, id, Timestamp.from(now), Timestamp.from(now)) == 1;
    }
    public List<UUID> abandoned(String tenant, Instant now) {
        return jdbc.query("""
            select id from modeling_model_spec_import_preview_job where tenant_id = ? and status in ('QUEUED', 'RUNNING')
              and input_json is not null and lease_expires_at <= ? and expires_at > ?
             order by created_date, id limit 20
            """, (row, index) -> row.getObject(1, UUID.class), tenant, Timestamp.from(now), Timestamp.from(now));
    }
    public boolean heartbeat(String tenant, UUID id, UUID token, Instant now) {
        return jdbc.update("""
            update modeling_model_spec_import_preview_job set lease_expires_at = ?
             where tenant_id = ? and id = ? and worker_token = ? and status = 'RUNNING' and expires_at > ?
            """, Timestamp.from(now.plusSeconds(120)), tenant, id, token, Timestamp.from(now)) == 1;
    }
    public boolean progress(String tenant, UUID id, UUID token, int done, int total, Instant now) {
        int changed = jdbc.update("""
            update modeling_model_spec_import_preview_job set done_count = ?, total_count = ?, lease_expires_at = ?, last_modified_date = ?
             where tenant_id = ? and id = ? and worker_token = ? and status = 'RUNNING' and expires_at > ?
            """, done, total, Timestamp.from(now.plusSeconds(120)), Timestamp.from(now), tenant, id, token, Timestamp.from(now));
        if (changed != 1) throw new ModelSpecImportPreviewProgress.CancelledException();
        return Boolean.TRUE.equals(jdbc.queryForObject("select cancel_requested from modeling_model_spec_import_preview_job where tenant_id = ? and id = ?",
            Boolean.class, tenant, id));
    }
    @Transactional
    public void finish(String tenant, UUID id, UUID token, String status, Result result, String code, String message, Instant now) {
        String json = result == null || result.payload() == null ? null : write(result.payload());
        if (json != null && json.getBytes(StandardCharsets.UTF_8).length > MAX_JSON_BYTES) throw failure("MODEL_IMPORT_JOB_RESULT_TOO_LARGE", "检查结果超过存储限额", Kind.UNPROCESSABLE);
        if (json != null) jdbc.query("select pg_advisory_xact_lock(hashtextextended(?, 106))", row -> {}, tenant);
        int changed = jdbc.update("""
            update modeling_model_spec_import_preview_job
               set status = ?, run_id = ?, result_json = cast(? as jsonb), error_code = ?, error_message = ?,
                   input_json = null, input_archive = null, worker_token = null, last_modified_date = ?,
                   done_count = case when ? = 'SUCCEEDED' then total_count else done_count end
             where tenant_id = ? and id = ? and worker_token = ? and status = 'RUNNING'
            """, status, result == null ? null : result.referenceId(), json, code,
            message == null ? null : message.substring(0, Math.min(message.length(), 1000)), Timestamp.from(now), status, tenant, id, token);
        if (changed == 1 && json != null) requireStorageCapacity(tenant, now);
    }

    private void requireStorageCapacity(String tenant, Instant now) {
        Long storedBytes = jdbc.queryForObject("""
            select coalesce(sum(coalesce(octet_length(input_json::text), 0) + coalesce(octet_length(input_archive), 0)
                + coalesce(octet_length(result_json::text), 0)), 0)
              from modeling_model_spec_import_preview_job where tenant_id = ? and expires_at > ?
            """, Long.class, tenant, Timestamp.from(now));
        if (storedBytes != null && storedBytes > maxTenantBytes) throw failure("MODEL_IMPORT_JOB_CAPACITY_EXCEEDED",
            "后台作业暂存空间已满，请等待清理过期批次或缩小导入范围", Kind.RATE_LIMITED);
    }

    public JsonNode inspectionResult(String tenant, String actor, UUID id) {
        return jdbc.query("""
            select result_json::text from modeling_model_spec_import_preview_job
             where tenant_id = ? and actor_id = ? and id = ? and job_kind = 'INSPECT'
               and status = 'SUCCEEDED' and result_json is not null and expires_at > current_timestamp
            """, (row, index) -> read(row.getString(1)), tenant, actor, id).stream().findFirst().orElseThrow(() ->
                failure("MODEL_IMPORT_INSPECTION_RESULT_UNAVAILABLE", "检查结果尚未完成或已过期", Kind.GONE));
    }
    public List<UUID> inspections(String tenant, String actor, Instant now) {
        return jdbc.query("""
            select id from modeling_model_spec_import_preview_job where tenant_id = ? and actor_id = ?
              and job_kind = 'INSPECT' and expires_at > ? order by created_date desc, id desc limit 20
            """, (row, index) -> row.getObject(1, UUID.class), tenant, actor, Timestamp.from(now));
    }
    public int redactExpired(String tenant, Instant now) {
        return jdbc.update("""
            update modeling_model_spec_import_preview_job
               set input_json = null, input_archive = null, result_json = null, worker_token = null,
                   status = case when status in ('QUEUED', 'RUNNING') then 'FAILED' else status end,
                   error_code = case when status in ('QUEUED', 'RUNNING') then 'MODEL_IMPORT_JOB_INPUT_EXPIRED' else error_code end
             where tenant_id = ? and expires_at <= ? and (input_json is not null or input_archive is not null or result_json is not null)
            """, tenant, Timestamp.from(now));
    }
    private String write(JsonNode node) {
        try { return mapper.writeValueAsString(node); } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) { throw new IllegalArgumentException(invalid); }
    }
    private JsonNode read(String value) {
        try { return mapper.readTree(value); } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) { throw new IllegalStateException(invalid); }
    }
    private static ModelSpecImportPreviewException failure(String code, String message, Kind kind) {
        return new ModelSpecImportPreviewException(code, message, kind, java.util.Map.of());
    }
}
