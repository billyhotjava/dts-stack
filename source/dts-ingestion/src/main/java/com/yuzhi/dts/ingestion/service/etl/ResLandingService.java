package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ResLandingService {
    private final JdbcTemplate registry;
    private final FileUploadService uploads;
    private final ManagedOdsTableWriter targets;

    public ResLandingService(JdbcTemplate registry, FileUploadService uploads, ManagedOdsTableWriter targets) {
        this.registry = registry;
        this.uploads = uploads;
        this.targets = targets;
    }

    public static boolean isRes(IngestionTask task) {
        JsonNode source = task.getSourceConfig();
        return source != null && (source.has("_resCase") || "res".equalsIgnoreCase(source.path("_fileType").asText())
            || "RES_APPEND".equals(source.path("_fileLanding").path("mode").asText()));
    }

    private record Plan(UUID datasource, String table, String fileId, String hash, String name, String floor,
                        String caseKey, ObjectNode spec, JsonNode config) {
        String scope() { return datasource + ":" + table; }
    }

    private Plan plan(IngestionTask task) {
        JsonNode source = task.getSourceConfig();
        JsonNode seal = task.getClassificationSeal();
        String id = source.path("_fileId").asText();
        String hash = source.path("_fileHash").asText();
        String name = source.path("_originalName").asText();
        if (!"res".equals(source.path("_fileType").asText()) || !id.matches("[a-zA-Z0-9_-]{1,64}")
            || !hash.matches("[a-f0-9]{64}") || !name.matches("(?i)[^/\\\\]{1,251}[.]res")
            || seal == null || !id.equals(seal.path("fileId").asText()) || !hash.equals(seal.path("fileChecksum").asText())
            || !("ingestion-upload:" + id).equals(seal.path("fileSubjectKey").asText())
            || seal.path("fileFloor").asText("").isBlank()) {
            throw new IllegalStateException("FILE_UPLOAD_EVIDENCE_INVALID: 请重新上传并核对 RES 文件密级和摘要");
        }
        JsonNode dest = task.getDestinationConfig();
        JsonNode landing = source.path("_fileLanding");
        String table = landing.path("targetTable").asText();
        String datasource = landing.path("targetDataSourceId").asText();
        if (!"RES_APPEND".equals(landing.path("mode").asText()) || !"append".equals(landing.path("loadMode").asText())
            || !"APPEND".equals(landing.path("writeMode").asText()) || landing.has("landingMode")
            || !table.matches("[a-z_][a-z_0-9]{0,62}[.]ods_wind_res_series(_accept)?")
            || dest == null || !datasource.equals(dest.path("targetDataSourceId").asText())
            || dest.path("table").size() != 1 || !table.equals(dest.path("table").path(0).asText())
            || Boolean.TRUE.equals(task.getAirflowEnabled())) {
            throw new IllegalStateException("RES_TARGET_INVALID: 请选择已预建的 RES 专用表并使用手动追加");
        }
        var target = targets.parseAndValidateTarget(table);
        IngestionTargetResolver.requireNotSystemOrInternal(target.schema(), target.table());
        if (!(source.path("_resCase") instanceof ObjectNode spec)
            || !spec.path("caseKey").asText("").matches("[a-zA-Z0-9_.-]{1,200}")
            || spec.hasNonNull("expectedCurrentRevisionId") || spec.hasNonNull("batchId")
            || !spec.path("review").isObject() || !spec.path("review").path("annotations").isObject()
            || !spec.path("review").path("condition").isTextual() || spec.path("review").path("condition").asText().length() > 200) {
            throw new IllegalStateException("RES_CASE_INVALID: 请核对算例标识和工况");
        }
        return new Plan(UUID.fromString(datasource), table, id, hash, name, seal.path("fileFloor").asText(),
            spec.path("caseKey").asText(), spec, source);
    }

    private Connection open(Plan p) {
        try {
            return targets.openTargetConnection(p.datasource());
        } catch (Exception ex) {
            throw new IllegalStateException("RES_TARGET_UNAVAILABLE: 无法连接目标数据源", ex);
        }
    }

    private static void requireRes(FileUploadService.ManagedUpload upload) {
        if (!upload.hostPath().toLowerCase(Locale.ROOT).endsWith(".res.enc")) {
            throw new IllegalStateException("RES_FILE_REQUIRED: 仅允许已加密的 RES 文件");
        }
    }

    /** Joins task creation. No metadata survives a rejected file, target or concurrent duplicate. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void register(IngestionTask task) {
        Plan p = plan(task);
        uploads.inspectManagedUpload(p.fileId(), p.hash(), (upload, plain) -> {
            requireRes(upload);
            ResSeriesWriter.checkProfile(ResFileParser.parse(plain, "RES", 0).profile(), p.config());
            return null;
        });
        try (var connection = open(p)) {
            ResSeriesWriter.checkTable(connection, p.table());
        } catch (SQLException ex) {
            throw new IllegalStateException("TARGET_SCHEMA_MISMATCH: 无法核对 PostgreSQL 专用表", ex);
        }
        String actor = task.getCreatedBy();
        String stem = p.name().substring(0, p.name().length() - 4);
        JsonNode review = p.spec().path("review");
        String condition = review.path("condition").asText().strip();
        UUID caseId = registry.queryForObject("""
            INSERT INTO wind_res_case (case_id,scope_key,case_key,source_file_name,name_segments,condition_attrs,condition_confirmed,created_by)
            VALUES (?,?,?,?,CASE WHEN strpos(?, '_')>0 THEN to_jsonb(string_to_array(?, '_')) ELSE '[]'::jsonb END,
                    CASE WHEN ?='' THEN '{}'::jsonb ELSE jsonb_build_object('description',?::text) END,?,?)
            ON CONFLICT (scope_key,case_key) DO UPDATE SET updated_at=now(),
                condition_attrs=excluded.condition_attrs,condition_confirmed=excluded.condition_confirmed
            RETURNING case_id
            """, UUID.class, UUID.randomUUID(), p.scope(), p.caseKey(), p.name(), stem, stem, condition, condition,
            !condition.isEmpty(), actor);
        UUID revision = UUID.randomUUID();
        int inserted = registry.update("""
            INSERT INTO wind_res_case_revision (revision_id,case_id,scope_key,file_id,file_sha256,source_file_name,classification,
                task_id,template_version,dictionary_version,target_datasource_id,target_table,coverage,review,status,created_by)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?::jsonb,'ACCEPTED',?) ON CONFLICT DO NOTHING
            """, revision, caseId, p.scope(), p.fileId(), p.hash(), p.name(), p.floor(), task.getId(),
            p.spec().path("templateVersion").asText(), p.spec().path("dictionaryVersion").asText(), p.datasource(), p.table(),
            p.spec().path("coverage").toString(), review.toString(), actor);
        if (inserted != 1) {
            boolean duplicate = Boolean.TRUE.equals(registry.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM wind_res_case_revision WHERE scope_key=? AND file_sha256=?
                    AND status NOT IN ('FAILED','CANCELLED'))
                """, Boolean.class, p.scope(), p.hash()));
            throw new IllegalStateException(duplicate ? "DUPLICATE_CONTENT: 该文件已登记，请查看原任务"
                : "CASE_ALREADY_EXISTS: 该算例已有修订，禁止覆盖");
        }
        p.spec().put("caseId", caseId.toString()).put("revisionId", revision.toString());
    }

    public void requireAccepted(long taskId) {
        if (!Boolean.TRUE.equals(registry.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM wind_res_case_revision WHERE task_id=? AND status='ACCEPTED')",
            Boolean.class, taskId))) {
            throw new IllegalStateException("RES_REVISION_NOT_ACCEPTED: 该修订已处理，请核对原执行记录");
        }
    }

    public void cancel(long taskId) {
        registry.update("""
            UPDATE wind_res_case_revision SET status='CANCELLED', updated_at=now(), lock_version=lock_version+1
            WHERE task_id=? AND status='ACCEPTED'
            """, taskId);
    }

    /** A claim commits before target IO. Unknown commit outcomes retain their claim for reconciliation. */
    @Transactional(propagation = Propagation.NEVER)
    public int execute(IngestionTask task, long executionId) {
        Plan p = plan(task);
        UUID revision = UUID.fromString(p.spec().path("revisionId").asText());
        int claimed = registry.update("""
            UPDATE wind_res_case_revision SET status='RUNNING', execution_id=?, updated_at=now(), lock_version=lock_version+1
             WHERE revision_id=? AND task_id=? AND status='ACCEPTED' AND file_id=? AND file_sha256=?
               AND scope_key=? AND coverage=?::jsonb AND classification=? AND case_id=?
            """, executionId, revision, task.getId(), p.fileId(), p.hash(), p.scope(), p.spec().path("coverage").toString(),
            p.floor(), UUID.fromString(p.spec().path("caseId").asText()));
        if (claimed != 1) throw new IllegalStateException("RES_REVISION_NOT_ACCEPTED: 修订已执行或登记信息不一致，禁止重复写入");

        boolean committing = false;
        try (Connection connection = open(p)) {
            connection.setAutoCommit(false);
            ResFileParser.Profile profile;
            try {
                ResSeriesWriter.checkTable(connection, p.table());
                profile = uploads.inspectManagedUpload(p.fileId(), p.hash(), (upload, plain) -> {
                    requireRes(upload);
                    try {
                        return ResSeriesWriter.append(connection, p.table(), p.config(), task.getId(), executionId, revision, plain);
                    } catch (SQLException ex) {
                        throw new IllegalStateException("RES_INSERT_FAILED: 写入失败，请检查目标约束及权限", ex);
                    }
                });
                ResSeriesWriter.verify(connection, p.table(), revision, profile);
            } catch (SQLException | RuntimeException ex) {
                connection.rollback();
                throw ex;
            }
            committing = true;
            connection.commit();
            transition(revision, executionId, "RUNNING", "VERIFYING", profile, null);
            ResSeriesWriter.verify(connection, p.table(), revision, profile);
            transition(revision, executionId, "VERIFYING", "VERIFIED", profile, null);
            return profile.rowCount();
        } catch (SQLException | RuntimeException ex) {
            if (committing) {
                throw new IllegalStateException("RES_RECONCILIATION_REQUIRED: 目标提交结果待核对，请勿重复入库", ex);
            }
            transition(revision, executionId, "RUNNING", "FAILED", null, "RES_WRITE_FAILED");
            throw new IllegalStateException("RES_WRITE_FAILED: 修订写入失败，未提交目标数据", ex);
        }
    }

    private void transition(UUID revision, long executionId, String from, String to, ResFileParser.Profile profile, String failure) {
        int changed = registry.update("""
            UPDATE wind_res_case_revision SET status=?, row_count=?, start_time_s=?, end_time_s=?, failure_code=?,
                updated_at=now(), lock_version=lock_version+1 WHERE revision_id=? AND execution_id=? AND status=?
            """, to, profile == null ? null : profile.rowCount(), profile == null ? null : profile.startTime(),
            profile == null ? null : profile.endTime(), failure, revision, executionId, from);
        if (changed != 1) throw new IllegalStateException("RES_STATE_CONFLICT: 修订状态已变化，请核对执行记录");
    }
}
