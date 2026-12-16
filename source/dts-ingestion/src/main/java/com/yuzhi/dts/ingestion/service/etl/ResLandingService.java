package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ResLandingService {
    private final JdbcTemplate registry;
    private final FileUploadService uploads;
    private final ManagedOdsTableWriter targets;

    private final ResCaseService cases;

    public ResLandingService(JdbcTemplate registry, FileUploadService uploads, ManagedOdsTableWriter targets, ResCaseService cases) {
        this.cases = cases;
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
                        String caseKey, UUID batch, ObjectNode spec, JsonNode config) {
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
            || !table.matches("[a-z_][a-z0-9_]{0,62}[.][a-z_][a-z0-9_]{0,62}")
            || dest == null || !datasource.equals(dest.path("targetDataSourceId").asText())
            || dest.path("table").size() != 1 || !table.equals(dest.path("table").path(0).asText())
            || Boolean.TRUE.equals(task.getAirflowEnabled())) {
            throw new IllegalStateException("RES_TARGET_INVALID: 请选择已配置的 RES 源模型并使用手动追加");
        }
        var target = targets.parseAndValidateTarget(table);
        IngestionTargetResolver.requireNotSystemOrInternal(target.schema(), target.table());
        if (!(source.path("_resCase") instanceof ObjectNode spec)
            || !spec.path("caseKey").asText("").matches("[a-zA-Z0-9_.-]{1,200}")
            || (spec.hasNonNull("expectedCurrentRevisionId") && !spec.hasNonNull("caseId"))
            || (spec.hasNonNull("batchId") && !spec.path("batchId").asText().matches(
                "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            || !spec.path("review").isObject() || !spec.path("review").path("annotations").isObject()
            || !spec.path("review").path("condition").isTextual() || spec.path("review").path("condition").asText().length() > 200) {
            throw new IllegalStateException("RES_CASE_INVALID: 请核对算例标识和工况");
        }
        return new Plan(UUID.fromString(datasource), table, id, hash, name, seal.path("fileFloor").asText(),
            spec.path("caseKey").asText(), spec.hasNonNull("batchId") ? UUID.fromString(spec.path("batchId").asText()) : null, spec, source);
    }

    private Connection open(UUID datasource) {
        try {
            return targets.openTargetConnection(datasource);
        } catch (Exception ex) {
            throw new IllegalStateException("RES_TARGET_UNAVAILABLE: 无法连接目标数据源", ex);
        }
    }

    public ResCaseService.Project bindModel(UUID datasource, String table, UUID planId, String planName, UUID modelId, String name) {
        if (planId == null || modelId == null || planName == null || planName.isBlank()
            || name == null || name.isBlank() || name.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择有效的建模方案和 RES 源模型");
        }
        prepareTarget(datasource, table, false, false);
        // Preserve the historical key referenced by revisions when adopting an existing table.
        int changed;
        try {
            changed = registry.update("""
                INSERT INTO wind_res_project_target(project_id,project_name,target_datasource_id,target_table,model_id,plan_id,plan_name)
                VALUES (?,?,?,?,?,?,?) ON CONFLICT (target_datasource_id,target_table) DO UPDATE
                  SET model_id=excluded.model_id, plan_id=excluded.plan_id, plan_name=excluded.plan_name,
                      project_name=excluded.project_name
                WHERE wind_res_project_target.model_id IS NULL OR
                  (wind_res_project_target.model_id=excluded.model_id AND wind_res_project_target.plan_id=excluded.plan_id)
                """, modelId, name.strip(), datasource, table, modelId, planId, planName);
        } catch (DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该模型已关联其他专用表", ex);
        }
        if (changed == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "该专用表已关联其他模型");
        return cases.requireProject(datasource, table);
    }

    public List<String> prepareTarget(UUID datasource, String table, boolean create, boolean requireEmpty) {
        if (datasource == null || table == null || !table.matches("[a-z_][a-z0-9_]{0,62}[.][a-z_][a-z0-9_]{0,62}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择有效的 RES 专用表");
        }
        var target = targets.parseAndValidateTarget(table);
        IngestionTargetResolver.requireNotSystemOrInternal(target.schema(), target.table());
        try (var connection = open(datasource)) {
            if (create) {
                String ddl = new ClassPathResource("wind/ddl/ods_wind_res_series.RES-01.sql")
                    .getContentAsString(StandardCharsets.UTF_8).replace("ods_wind_res_series", target.table());
                connection.setAutoCommit(false);
                try (var statement = connection.createStatement()) {
                    statement.execute("SET LOCAL search_path TO " + target.schema());
                    statement.execute(ddl);
                }
            }
            List<String> columns;
            try {
                columns = ResSeriesWriter.checkTable(connection, table);
            } catch (IllegalStateException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
            }
            if (requireEmpty) {
                try (var statement = connection.prepareStatement("SELECT 1 FROM " + table + " LIMIT 1");
                     var rows = statement.executeQuery()) {
                    if (rows.next()) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "已有数据的专用表须先核对表资产");
                }
            }
            if (create) connection.commit();
            return columns;
        } catch (SQLException | IOException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法创建或核对 RES 专用表", ex);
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
        var project = cases.requireProject(p.datasource(), p.table());
        if (project.modelId() == null || !project.modelId().toString().equals(p.spec().path("modelId").asText())
            || !project.planId().toString().equals(p.spec().path("planId").asText())
            || !project.projectId().toString().equals(p.spec().path("projectId").asText())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "RES 源模型或专用表已变更，请刷新模型后重新核对");
        }
        // Coordinate competing registrations of the same content before the bounded parser slot.
        registry.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", rs -> {},
            "res-file:" + p.scope() + ":" + p.hash());
        var inspected = uploads.inspectManagedUpload(p.fileId(), p.hash(), (upload, plain) -> {
            requireRes(upload);
            var profile = ResFileParser.parse(plain, "RES", 0).profile();
            ResSeriesWriter.checkProfile(profile, p.config());
            p.spec().put("firstDataLine", profile.firstDataLine());
            return profile;
        });
        try (var connection = open(p.datasource())) {
            ResSeriesWriter.checkTable(connection, p.table());
        } catch (SQLException ex) {
            throw new IllegalStateException("TARGET_SCHEMA_MISMATCH: 无法核对 PostgreSQL 专用表", ex);
        }
        String actor = task.getCreatedBy();
        if (p.batch() != null) {
            registry.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", rs -> {}, "wind-res:" + p.batch());
            if (Boolean.TRUE.equals(registry.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM wind_res_case_revision WHERE batch_id=?
                    AND (created_by<>? OR scope_key<>? OR classification<>?))
                """, Boolean.class, p.batch(), actor, p.scope(), p.floor()))) {
                throw new IllegalStateException("RES_BATCH_SCOPE_MISMATCH: 同一批次须使用相同操作人、密级和目标");
            }
        }
        JsonNode review = p.spec().path("review");
        if (Boolean.TRUE.equals(registry.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM wind_res_case_revision WHERE scope_key=? AND file_sha256=?
                AND status NOT IN ('FAILED','CANCELLED'))
            """, Boolean.class, p.scope(), p.hash()))) {
            throw new IllegalStateException("DUPLICATE_CONTENT: 该文件已登记，请查看原任务");
        }
        var selected = p.spec().hasNonNull("caseId") ? UUID.fromString(p.spec().get("caseId").asText()) : null;
        var expected = p.spec().hasNonNull("expectedCurrentRevisionId")
            ? UUID.fromString(p.spec().get("expectedCurrentRevisionId").asText()) : null;
        var identity = cases.lockCase(p.scope(), p.caseKey(), p.name(), actor, selected, expected);
        UUID caseId = identity.id();
        UUID revision = UUID.randomUUID();
        int inserted = registry.update("""
            INSERT INTO wind_res_case_revision (revision_id,case_id,scope_key,file_id,file_sha256,source_file_name,classification,
                task_id,template_version,dictionary_version,target_datasource_id,target_table,coverage,review,status,created_by,batch_id,previous_revision_id,revision_no)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?::jsonb,'ACCEPTED',?,?,?,?) ON CONFLICT DO NOTHING
            """, revision, caseId, p.scope(), p.fileId(), p.hash(), p.name(), p.floor(), task.getId(),
            p.spec().path("templateVersion").asText(), p.spec().path("dictionaryVersion").asText(), p.datasource(), p.table(),
            p.spec().path("coverage").toString(), review.toString(), actor, p.batch(), expected, identity.number());
        if (inserted != 1) {
            boolean duplicate = Boolean.TRUE.equals(registry.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM wind_res_case_revision WHERE scope_key=? AND file_sha256=?
                    AND status NOT IN ('FAILED','CANCELLED'))
                """, Boolean.class, p.scope(), p.hash()));
            throw new IllegalStateException(duplicate ? "DUPLICATE_CONTENT: 该文件已登记，请查看原任务"
                : "RES_REVISION_CONFLICT: 已有修订在处理，请刷新后重新核对");
        }
        ResQualityService.record(registry, revision, inspected);
        p.spec().put("projectId", project.projectId().toString()).put("projectName", project.name());
        p.spec().put("revisionNo", identity.number()).put("caseId", caseId.toString()).put("revisionId", revision.toString());
    }

    public record BatchItem(long taskId, String fileId, String fileName, String caseKey, UUID revisionId,
                            Long executionId, String state, Integer rows, String reason) {}

    /** The platform also checks current task access before returning any of these rows. */
    public List<BatchItem> batch(UUID batch, String actor) {
        return registry.query("""
            SELECT r.task_id, r.file_id, r.source_file_name, c.case_key, r.revision_id, r.status,
                   r.failure_code, r.row_count, e.id AS attempt, lower(e.status) AS execution_status,
                   lower(t.status) AS task_status
              FROM wind_res_case_revision r
              JOIN wind_res_case c ON c.case_id=r.case_id
              JOIN ingestion_task t ON t.id=r.task_id
              JOIN wind_res_project_target p ON p.target_datasource_id=r.target_datasource_id AND p.target_table=r.target_table
              LEFT JOIN LATERAL (SELECT id,status FROM ingestion_execution WHERE task_id=r.task_id
                                 ORDER BY created_at DESC, id DESC LIMIT 1) e ON true
             WHERE r.batch_id=? AND r.created_by=? ORDER BY r.task_id
            """, (row, index) -> {
            String status = row.getString("status");
            String execution = row.getString("execution_status");
            String task = row.getString("task_status");
            String failure = row.getString("failure_code");
            String state;
            if ("CANCELLED".equals(status) || "deleted".equals(task)) state = "CANCELLED";
            else if ("RES_DATA_MISMATCH".equals(failure)) state = "ISOLATED";
            else if (("EFFECTIVE".equals(status) || "SUPERSEDED".equals(status)) && "success".equals(execution)) state = "VERIFIED";
            else if ("FAILED".equals(status) && ("failed".equals(execution) || "error".equals(execution))) state = "FAILED";
            else if ("RUNNING".equals(status) && "running".equals(execution)) state = "RUNNING";
            else if (!"ACCEPTED".equals(status)) state = "VERIFYING";
            else if ("failed".equals(execution) || "error".equals(execution)) state = "FAILED";
            else if (execution != null) state = "QUEUED";
            else state = "draft".equals(task) ? "DRAFT" : "ACCEPTED";
            return new BatchItem(row.getLong("task_id"), row.getString("file_id"), row.getString("source_file_name"),
                row.getString("case_key"), row.getObject("revision_id", UUID.class), row.getObject("attempt", Long.class),
                state, row.getObject("row_count", Integer.class), failure);
        }, batch, actor);
    }

    /** A retry runs inside the same metadata transaction as creation of the child execution. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void prepareRetry(IngestionTask task, long parent) {
        Plan p = plan(task);
        cases.requireProject(p.datasource(), p.table());
        UUID revision = UUID.fromString(p.spec().path("revisionId").asText());
        var states = registry.queryForList("""
            SELECT status FROM wind_res_case_revision WHERE task_id=? AND revision_id=?
              AND ((status='FAILED' AND execution_id=?) OR (status='ACCEPTED' AND execution_id IS NULL))
              AND scope_key=? AND file_sha256=? AND file_id=? AND batch_id IS NOT DISTINCT FROM ? FOR UPDATE
            """, String.class, task.getId(), revision, parent, p.scope(), p.hash(), p.fileId(), p.batch());
        if (states.isEmpty()) throw new IllegalStateException("RES_RETRY_BLOCKED: 请先对账，只有原失败执行可以重试");
        try (Connection connection = open(p.datasource())) {
            ResSeriesWriter.checkTable(connection, p.table());
            try (var check = connection.prepareStatement("SELECT 1 FROM " + p.table() + " WHERE revision_id=? LIMIT 1")) {
                check.setObject(1, revision);
                try (var rows = check.executeQuery()) {
                    if (rows.next()) throw new IllegalStateException("RES_RETRY_BLOCKED: 目标已有该修订数据，禁止重写");
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("RES_RETRY_BLOCKED: 无法核对原修订，请稍后对账", ex);
        }
        cases.requireCurrent(revision);
        if ("FAILED".equals(states.getFirst())) {
            // Reacquire both uniqueness constraints. A corrected replacement may already own this case or hash.
            try {
                registry.update("""
                    UPDATE wind_res_case_revision SET status='ACCEPTED', execution_id=NULL, failure_code=NULL,
                        failure_message=NULL, updated_at=now(),lock_version=lock_version+1 WHERE revision_id=?
                    """, revision);
            } catch (org.springframework.dao.DuplicateKeyException ex) {
                throw new IllegalStateException("RES_RETRY_BLOCKED: 已有其他修订占用该算例或文件摘要", ex);
            }
        }
    }

    public record CheckResult(String state, int rows) {}

    /** No DML on the target: repair metadata only when every source position and provenance column matches. */
    @Transactional(propagation = Propagation.MANDATORY)
    public CheckResult reconcile(IngestionTask task, long executionId, boolean terminalFailure) {
        Plan p = plan(task);
        cases.requireProject(p.datasource(), p.table());
        UUID revision = UUID.fromString(p.spec().path("revisionId").asText());
        var states = registry.queryForList("""
            SELECT status FROM wind_res_case_revision WHERE revision_id=? AND task_id=? AND execution_id=?
              AND scope_key=? AND file_sha256=? AND file_id=? AND batch_id IS NOT DISTINCT FROM ?
              AND status IN ('RUNNING','VERIFYING','VERIFIED','FAILED','EFFECTIVE','SUPERSEDED') FOR UPDATE
            """, String.class, revision, task.getId(), executionId, p.scope(), p.hash(), p.fileId(), p.batch());
        if (states.isEmpty()) throw new IllegalStateException("RES_EXECUTION_MISMATCH: 修订与原执行不匹配");
        String previous = states.getFirst();
        Evidence evidence;
        try (var connection = open(p.datasource())) {
            ResSeriesWriter.checkTable(connection, p.table());
            evidence = inspect(connection, p, revision, task.getId(), executionId);
        } catch (SQLException ex) {
            throw new IllegalStateException("RES_RECONCILIATION_REQUIRED: 目标暂不可查，请保留原编号", ex);
        }
        int count = evidence.rows();
        if (evidence.complete()) {
            if (!"EFFECTIVE".equals(previous) && !"SUPERSEDED".equals(previous)) {
                if (registry.queryForList("""
                    SELECT 1 FROM wind_res_quality_report WHERE revision_id=? AND status IN ('PASSED','LEGACY_VERIFIED')
                    """, Integer.class, revision).isEmpty()) {
                    var recovered = uploads.inspectManagedUpload(p.fileId(), p.hash(), (upload, plain) -> {
                        requireRes(upload);
                        var profile = ResFileParser.parse(plain, "RES", 0).profile();
                        ResSeriesWriter.checkProfile(profile, p.config());
                        return profile;
                    });
                    ResQualityService.record(registry, revision, recovered);
                }
                JsonNode coverage = p.spec().get("coverage");
                cases.activate(revision, executionId, count, new BigDecimal(coverage.get("startTimeS").asText()),
                    new BigDecimal(coverage.get("endTimeS").asText()));
            }
            return new CheckResult("VERIFIED", count);
        }
        if ("EFFECTIVE".equals(previous) || "SUPERSEDED".equals(previous)) {
            throw new IllegalStateException("RES_DATA_MISMATCH: 历史实写异常，请人工核对");
        }
        if (count == 0 && !terminalFailure) return new CheckResult("VERIFYING", 0);
        if (count == 0 && !"VERIFIED".equals(previous)) {
            transition(revision, executionId, previous, "FAILED", null, "RES_NO_ROWS");
            return new CheckResult("FAILED", 0);
        }
        transition(revision, executionId, previous, "VERIFYING", null, "RES_DATA_MISMATCH");
        return new CheckResult("ISOLATED", count);
    }

    private record Evidence(int rows, boolean complete) {}

    private Evidence inspect(Connection connection, Plan p, UUID revision, long taskId, long executionId) throws SQLException {
        JsonNode coverage = p.spec().path("coverage");
        int expected = coverage.path("expectedRows").asInt();
        int firstLine = p.spec().path("firstDataLine").asInt();
        BigDecimal start = new BigDecimal(coverage.path("startTimeS").asText());
        BigDecimal end = new BigDecimal(coverage.path("endTimeS").asText());
        int count;
        boolean complete;
        try (var check = connection.prepareStatement("""
            SELECT count(*), min(time_s), max(time_s), bool_and(
                _dts_task_id=? AND _dts_execution_id=? AND _dts_file_id=? AND _dts_file_sha256=?
                AND _dts_batch_id IS NOT DISTINCT FROM ? AND time_s=? + (source_line-?)*0.1)
            FROM %s WHERE revision_id=?
            """.formatted(p.table()))) {
            check.setLong(1, taskId);
            check.setLong(2, executionId);
            check.setString(3, p.fileId());
            check.setString(4, p.hash());
            check.setObject(5, p.batch());
            check.setBigDecimal(6, start);
            check.setInt(7, firstLine);
            check.setObject(8, revision);
            try (var rows = check.executeQuery()) {
                rows.next();
                count = rows.getInt(1);
                complete = firstLine > 0 && count == expected && start.compareTo(rows.getBigDecimal(2)) == 0
                    && end.compareTo(rows.getBigDecimal(3)) == 0 && rows.getBoolean(4);
            }
        }
        return new Evidence(count, complete);
    }

    public void requireAccepted(long taskId) {
        if (!Boolean.TRUE.equals(registry.queryForObject(
            """
            SELECT EXISTS (SELECT 1 FROM wind_res_case_revision r
               JOIN wind_res_project_target p ON p.target_datasource_id=r.target_datasource_id AND p.target_table=r.target_table
             WHERE r.task_id=? AND r.status='ACCEPTED')
            """, Boolean.class, taskId))) {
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
               AND scope_key=? AND coverage=?::jsonb AND classification=? AND case_id=? AND batch_id IS NOT DISTINCT FROM ?
               AND EXISTS (SELECT 1 FROM wind_res_project_target p
                 WHERE p.target_datasource_id=wind_res_case_revision.target_datasource_id
                   AND p.target_table=wind_res_case_revision.target_table AND p.project_id=?)
            """, executionId, revision, task.getId(), p.fileId(), p.hash(), p.scope(), p.spec().path("coverage").toString(),
            p.floor(), UUID.fromString(p.spec().path("caseId").asText()), p.batch(), UUID.fromString(p.spec().path("projectId").asText()));
        if (claimed != 1) throw new IllegalStateException("RES_REVISION_NOT_ACCEPTED: 修订已执行或登记信息不一致，禁止重复写入");

        boolean committing = false;
        try (Connection connection = open(p.datasource())) {
            connection.setAutoCommit(false);
            ResFileParser.Profile profile;
            try {
                ResSeriesWriter.checkTable(connection, p.table());
                profile = uploads.inspectManagedUpload(p.fileId(), p.hash(), (upload, plain) -> {
                    requireRes(upload);
                    try {
                        return ResSeriesWriter.append(connection, p.table(), p.config(), task.getId(), executionId, revision, p.batch(), plain);
                    } catch (SQLException ex) {
                        throw new IllegalStateException("RES_INSERT_FAILED: 写入失败，请检查目标约束及权限", ex);
                    }
                });
                ResSeriesWriter.verify(connection, p.table(), revision, profile);
                ResQualityService.record(registry, revision, profile);
            } catch (SQLException | RuntimeException ex) {
                connection.rollback();
                throw ex;
            }
            committing = true;
            connection.commit();
            transition(revision, executionId, "RUNNING", "VERIFYING", profile, null);
            if (!inspect(connection, p, revision, task.getId(), executionId).complete()) {
                transition(revision, executionId, "VERIFYING", "VERIFYING", null, "RES_DATA_MISMATCH");
                throw new IllegalStateException("RES_DATA_MISMATCH: 目标实写与来源不一致");
            }
            cases.activate(revision, executionId, profile.rowCount(), profile.startTime(), profile.endTime());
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
