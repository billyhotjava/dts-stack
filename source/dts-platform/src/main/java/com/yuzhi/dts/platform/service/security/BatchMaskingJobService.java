package com.yuzhi.dts.platform.service.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.security.SecurityMaskingJob;
import com.yuzhi.dts.platform.domain.security.SecurityMaskingRun;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.security.SecurityMaskingJobRepository;
import com.yuzhi.dts.platform.repository.security.SecurityMaskingRunRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.sql.JdbcSqlExecutor;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional
public class BatchMaskingJobService {

    private static final Pattern SAFE_TABLE = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?$");
    private static final Pattern SAFE_IDENT = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final Set<String> LOCAL_DATASET_TYPES = Set.of("jdbc", "postgres", "postgresql", "pg");
    private static final Set<String> SYSTEM_SCHEMAS = Set.of("pg_catalog", "information_schema", "pg_toast");
    private static final Set<String> DEDICATED_MASKING_SCHEMAS = Set.of("masked", "masking", "dts_masked");
    private static final Set<String> MANAGED_TARGET_SCHEMAS = Set.of(
        "ods",
        "dwd",
        "dws",
        "ads",
        "dm",
        "masked",
        "masking",
        "dts_masked",
        "sandbox",
        "staging",
        "analytics",
        "warehouse",
        "temp",
        "tmp"
    );
    private static final List<String> RESERVED_TABLE_PREFIXES = List.of(
        "databasechangelog",
        "catalog_",
        "security_",
        "iam_",
        "infra_",
        "jhi_",
        "portal_",
        "sys_",
        "gov_",
        "dev_",
        "fill_",
        "model_",
        "svc_",
        "bi_",
        "ods_table_mapping",
        "warehouse_plan",
        "platform_"
    );

    private final SecurityMaskingJobRepository jobRepo;
    private final SecurityMaskingRunRepository runRepo;
    private final CatalogDatasetRepository datasetRepo;
    private final AccessChecker accessChecker;
    private final JdbcTemplate jdbcTemplate;
    private final InfraDataSourceRepository dataSourceRepository;
    private final JdbcSqlExecutor jdbcSqlExecutor;
    private final ObjectMapper objectMapper;
    private final AuditService auditService;

    public BatchMaskingJobService(
        SecurityMaskingJobRepository jobRepo,
        SecurityMaskingRunRepository runRepo,
        CatalogDatasetRepository datasetRepo,
        AccessChecker accessChecker,
        JdbcTemplate jdbcTemplate,
        InfraDataSourceRepository dataSourceRepository,
        JdbcSqlExecutor jdbcSqlExecutor,
        ObjectMapper objectMapper,
        AuditService auditService
    ) {
        this.jobRepo = jobRepo;
        this.runRepo = runRepo;
        this.datasetRepo = datasetRepo;
        this.accessChecker = accessChecker;
        this.jdbcTemplate = jdbcTemplate;
        this.dataSourceRepository = dataSourceRepository;
        this.jdbcSqlExecutor = jdbcSqlExecutor;
        this.objectMapper = objectMapper;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public List<SecurityMaskingJob> listJobs() {
        return jobRepo
            .findAllByOrderByUpdatedAtDesc()
            .stream()
            .filter(this::canAccessBoundDataset)
            .toList();
    }

    public SecurityMaskingJob createJob(Map<String, Object> body, String actor) {
        String name = requiredText(body, "name");
        UUID sourceDatasetId = parseRequiredDatasetId(body);
        CatalogDataset dataset = loadAndAuthorizeDataset(sourceDatasetId);
        String requestedSource = body != null && body.get("sourceTable") != null ? String.valueOf(body.get("sourceTable")).trim() : null;
        String sourceTable = resolveAuthoritativeSourceTable(dataset, requestedSource);
        String writeMode = normalizeWriteMode(body.get("writeMode"));
        String targetTable = validateAndAuthorizeTargetTable(requiredText(body, "targetTable"), sourceTable, writeMode, dataset.getSourceId()).targetTable();
        String rulesJson = serializeRules(body.get("columnRules"));

        SecurityMaskingJob job = new SecurityMaskingJob();
        job.setId(UUID.randomUUID());
        job.setName(name);
        job.setSourceDatasetId(sourceDatasetId);
        job.setSourceTable(sourceTable);
        job.setTargetTable(targetTable);
        job.setColumnRulesJson(rulesJson);
        job.setWriteMode(writeMode);
        job.setStatus("READY");
        job.setCreatedBy(actor);
        SecurityMaskingJob saved = jobRepo.save(job);
        auditService.auditAction(
            "SECURITY_MASKING_JOB_CREATE",
            AuditStage.SUCCESS,
            saved.getId().toString(),
            Map.of("name", name, "sourceDatasetId", sourceDatasetId.toString(), "sourceTable", sourceTable, "targetTable", targetTable)
        );
        return saved;
    }

    public SecurityMaskingJob updateJob(UUID id, Map<String, Object> body) {
        SecurityMaskingJob job = jobRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "脱敏作业不存在"));
        CatalogDataset dataset = loadAndAuthorizeDataset(job.getSourceDatasetId());
        String authoritativeSource = resolveAuthoritativeSourceTable(dataset, null);
        job.setSourceTable(authoritativeSource);

        if (body.get("name") != null && StringUtils.hasText(String.valueOf(body.get("name")))) {
            job.setName(String.valueOf(body.get("name")).trim());
        }
        String effectiveWriteMode = body.get("writeMode") != null
            ? normalizeWriteMode(body.get("writeMode"))
            : normalizeWriteMode(job.getWriteMode());
        job.setWriteMode(effectiveWriteMode);

        String requestedTarget = body.get("targetTable") != null && StringUtils.hasText(String.valueOf(body.get("targetTable")))
            ? String.valueOf(body.get("targetTable"))
            : job.getTargetTable();
        job.setTargetTable(validateAndAuthorizeTargetTable(requestedTarget, authoritativeSource, effectiveWriteMode, dataset.getSourceId()).targetTable());
        if (body.get("columnRules") != null) {
            job.setColumnRulesJson(serializeRules(body.get("columnRules")));
        }
        job.setUpdatedAt(Instant.now());
        return jobRepo.save(job);
    }

    public void deleteJob(UUID id) {
        SecurityMaskingJob job = jobRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "脱敏作业不存在"));
        loadAndAuthorizeDataset(job.getSourceDatasetId());
        jobRepo.deleteById(id);
    }

    @Transactional(readOnly = true)
    public List<SecurityMaskingRun> listRuns(UUID jobId) {
        SecurityMaskingJob job = jobRepo
            .findById(jobId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "脱敏作业不存在"));
        loadAndAuthorizeDataset(job.getSourceDatasetId());
        return runRepo.findTop50ByJobIdOrderByStartedAtDesc(jobId);
    }

    public SecurityMaskingRun runJob(UUID jobId, String actor) {
        SecurityMaskingJob job = jobRepo
            .findById(jobId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "脱敏作业不存在"));
        CatalogDataset dataset = loadAndAuthorizeDataset(job.getSourceDatasetId());
        String sourceTable = resolveAuthoritativeSourceTable(dataset, null);
        String writeMode = normalizeWriteMode(job.getWriteMode());
        ValidatedTarget validatedTarget = validateAndAuthorizeTargetTable(job.getTargetTable(), sourceTable, writeMode, dataset.getSourceId());
        String targetTable = validatedTarget.targetTable();
        List<CatalogDataset> registeredTargets = validatedTarget.registeredTargets();

        SecurityMaskingRun run = new SecurityMaskingRun();
        run.setId(UUID.randomUUID());
        run.setJobId(jobId);
        run.setStatus("RUNNING");
        run.setTriggeredBy(actor);
        run.setStartedAt(Instant.now());
        String scope = "源数据源=" + dataset.getSourceId() + ", 目标表=" + qualifiedTable(targetTable) + "\n";
        StringBuilder logs = new StringBuilder(scope);
        logs.append("开始执行批量脱敏作业：").append(job.getName()).append("\n");
        logs
            .append("源数据集=").append(dataset.getId())
            .append(", 源表=").append(sourceTable)
            .append(", 目标表=").append(targetTable)
            .append(", 模式=").append(writeMode)
            .append("\n");

        try {
            long processed = executeForDataset(dataset, job, sourceTable, targetTable, registeredTargets, writeMode, scope, logs);
            run.setRowsProcessed(processed);
            run.setStatus("SUCCESS");
        } catch (SQLException | RuntimeException ex) {
            run.setStatus("FAILED");
            run.setErrorMessage(ex.getMessage() != null ? ex.getMessage().substring(0, Math.min(ex.getMessage().length(), 1000)) : ex.getClass().getSimpleName());
            logs.append("执行失败：").append(run.getErrorMessage()).append("\n");
        }

        run.setFinishedAt(Instant.now());
        run.setLogText(logs.toString());
        SecurityMaskingRun savedRun = runRepo.save(run);

        job.setLastRunAt(savedRun.getFinishedAt());
        job.setLastRunStatus(savedRun.getStatus());
        jobRepo.save(job);

        auditService.auditAction(
            "SECURITY_MASKING_JOB_RUN",
            "SUCCESS".equals(savedRun.getStatus()) ? AuditStage.SUCCESS : AuditStage.FAIL,
            jobId.toString(),
            Map.of("runId", savedRun.getId().toString(), "status", savedRun.getStatus(), "rowsProcessed", savedRun.getRowsProcessed())
        );
        return savedRun;
    }

    private long executeForDataset(
        CatalogDataset dataset,
        SecurityMaskingJob job,
        String sourceTable,
        String targetTable,
        List<CatalogDataset> registeredTargets,
        String writeMode,
        String scope,
        StringBuilder logs
    ) throws SQLException {
        if (dataset.getSourceId() == null) {
            if (StringUtils.hasText(dataset.getType()) && !LOCAL_DATASET_TYPES.contains(dataset.getType().trim().toLowerCase(Locale.ROOT))) {
                throw new IllegalStateException("未绑定数据源的非 PostgreSQL 数据集不支持批量脱敏");
            }
            return jdbcTemplate.execute((ConnectionCallback<Long>) connection -> {
                requirePostgres(connection);
                Savepoint beforeMasking = connection.setSavepoint();
                try {
                    long processed = applyMasking(jdbcTemplate, job, sourceTable, targetTable, registeredTargets, writeMode, scope, logs);
                    connection.releaseSavepoint(beforeMasking);
                    return processed;
                } catch (SQLException | RuntimeException ex) {
                    try {
                        connection.rollback(beforeMasking);
                        connection.releaseSavepoint(beforeMasking);
                    } catch (SQLException rollbackFailure) {
                        ex.addSuppressed(rollbackFailure);
                    }
                    throw ex;
                }
            });
        }

        InfraDataSource dataSource = dataSourceRepository.findById(dataset.getSourceId())
            .orElseThrow(() -> new IllegalStateException("数据集绑定的数据源不存在：" + dataset.getSourceId()));
        try (Connection connection = jdbcSqlExecutor.getConnection(dataSource)) {
            requirePostgres(connection);
            connection.setAutoCommit(false);
            JdbcTemplate targetJdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            try {
                long processed = applyMasking(targetJdbc, job, sourceTable, targetTable, registeredTargets, writeMode, scope, logs);
                connection.commit();
                return processed;
            } catch (SQLException | RuntimeException ex) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    ex.addSuppressed(rollbackFailure);
                }
                throw ex;
            }
        }
    }

    private static void requirePostgres(Connection connection) throws SQLException {
        String database = connection.getMetaData().getDatabaseProductName();
        if (!database.toLowerCase(Locale.ROOT).contains("postgres")) {
            throw new IllegalStateException("批量脱敏当前仅支持 PostgreSQL 数据源，实际数据库为：" + database);
        }
    }

    private long applyMasking(
        JdbcTemplate targetJdbc,
        SecurityMaskingJob job,
        String sourceTable,
        String targetTable,
        List<CatalogDataset> registeredTargets,
        String writeMode,
        String scope,
        StringBuilder logs
    ) {
        Map<String, String> rules = parseColumnRules(job.getColumnRulesJson());
        if (rules.isEmpty()) {
            throw new IllegalStateException("脱敏作业未配置任何有效的列脱敏规则，禁止执行未脱敏的数据复制");
        }
        Map<String, String> rulesLower = new LinkedHashMap<>();
        rules.forEach((k, v) -> rulesLower.put(k.toLowerCase(Locale.ROOT), v));

        List<String> sourceCols = fetchTableColumns(targetJdbc, sourceTable);
        if (sourceCols.isEmpty()) {
            throw new IllegalStateException("未在数据库中找到源表列信息：" + sourceTable);
        }

        List<String> selectExprs = new ArrayList<>();
        int matchedRuleCount = 0;
        List<String> matchedCols = new ArrayList<>();
        for (String col : sourceCols) {
            String strategy = rulesLower.get(col.toLowerCase(Locale.ROOT));
            if (strategy == null) {
                selectExprs.add(quoteIdent(col));
            } else {
                matchedRuleCount++;
                matchedCols.add(col);
                selectExprs.add(maskingSqlExpression(quoteIdent(col), strategy) + " AS " + quoteIdent(col));
            }
        }
        if (matchedRuleCount == 0) {
            throw new IllegalStateException(
                "配置的脱敏规则未匹配到源表 " + sourceTable + " 的任何字段（配置列=" + rules.keySet() + "），已中止执行以防未脱敏数据泄露"
            );
        }
        logs.append("匹配生效脱敏字段数=").append(matchedRuleCount).append(" ").append(matchedCols).append("\n");

        String selectSql = "SELECT " + String.join(", ", selectExprs) + " FROM " + quoteTable(sourceTable);
        String quotedTarget = quoteTable(qualifiedTable(targetTable));

        boolean targetExists = !fetchTableColumns(targetJdbc, targetTable).isEmpty();
        if (targetExists && registeredTargets.isEmpty()) {
            String normTarget = normalizeQualifiedTable(targetTable);
            String targetSchema = splitQualifiedTable(normTarget)[0];
            if (!DEDICATED_MASKING_SCHEMAS.contains(targetSchema) && !isOwnedByPriorRunOfJob(job.getId(), scope)) {
                throw new IllegalStateException("目标物理表已存在且未登记为授权脱敏目标，拒绝覆写或追加");
            }
        }

        long processed;
        if (!targetExists) {
            String ddl = "CREATE TABLE " + quotedTarget + " AS " + selectSql;
            logs.append("创建目标表并写入脱敏数据\n");
            targetJdbc.execute(ddl);
            Long count = targetJdbc.queryForObject("SELECT count(*) FROM " + quotedTarget, Long.class);
            processed = count != null ? count : 0L;
            logs.append("执行完成，新建目标表写入记录数=").append(processed).append("\n");
        } else if ("OVERWRITE".equalsIgnoreCase(writeMode)) {
            logs.append("清空目标表并覆写脱敏数据\n");
            targetJdbc.execute("TRUNCATE TABLE " + quotedTarget);
            int inserted = targetJdbc.update("INSERT INTO " + quotedTarget + " " + selectSql);
            processed = Math.max(0L, inserted);
            logs.append("执行完成，本次覆写写入记录数=").append(processed).append("\n");
        } else {
            logs.append("追加写入脱敏数据至目标表\n");
            int inserted = targetJdbc.update("INSERT INTO " + quotedTarget + " " + selectSql);
            processed = Math.max(0L, inserted);
            logs.append("执行完成，本次追加写入记录数=").append(processed).append("\n");
        }

        return processed;
    }

    private UUID parseRequiredDatasetId(Map<String, Object> body) {
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "sourceDatasetId 不能为空");
        }
        Object raw = body.get("sourceDatasetId");
        if (raw == null || !StringUtils.hasText(String.valueOf(raw))) {
            raw = body.get("datasetId");
        }
        if (raw == null || !StringUtils.hasText(String.valueOf(raw))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "sourceDatasetId 不能为空，批量脱敏任务必须绑定合法数据集");
        }
        try {
            return UUID.fromString(String.valueOf(raw).trim());
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "sourceDatasetId 格式不合法：" + raw);
        }
    }

    private CatalogDataset loadAndAuthorizeDataset(UUID datasetId) {
        if (datasetId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "脱敏作业未绑定合法数据集");
        }
        CatalogDataset dataset = datasetRepo
            .findById(datasetId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "绑定的源数据集不存在：" + datasetId));
        if (!accessChecker.canRead(dataset)) {
            throw new AccessDeniedException("当前用户无权访问源数据集：" + dataset.getName());
        }
        String activeDept = SecurityUtils.getCurrentUserDept().orElse(null);
        if (!accessChecker.departmentAllowedExact(dataset, activeDept)) {
            throw new AccessDeniedException("当前用户所属部门无权维护源数据集：" + dataset.getName());
        }
        return dataset;
    }

    private boolean canAccessBoundDataset(SecurityMaskingJob job) {
        if (job == null || job.getSourceDatasetId() == null) {
            return false;
        }
        CatalogDataset dataset = datasetRepo.findById(job.getSourceDatasetId()).orElse(null);
        if (dataset == null) {
            return false;
        }
        String activeDept = SecurityUtils.getCurrentUserDept().orElse(null);
        return accessChecker.canRead(dataset) && accessChecker.departmentAllowedExact(dataset, activeDept);
    }

    private String resolveAuthoritativeSourceTable(CatalogDataset dataset, String requestedSourceTable) {
        String hiveTable = dataset != null && StringUtils.hasText(dataset.getHiveTable()) ? dataset.getHiveTable().trim() : null;
        if (hiveTable == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "绑定的源数据集缺少物理表信息，无法执行脱敏");
        }
        String hiveDb = StringUtils.hasText(dataset.getHiveDatabase()) ? dataset.getHiveDatabase().trim() : "public";
        String canonical = validateTableRef(hiveDb + "." + hiveTable, "sourceTable");
        if (StringUtils.hasText(requestedSourceTable)) {
            String validatedRequested = validateTableRef(requestedSourceTable, "sourceTable");
            if (!normalizeQualifiedTable(validatedRequested).equals(normalizeQualifiedTable(canonical))) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "源表必须与已授权数据集的物理表（" + canonical + "）一致，禁止绕过数据集指定任意物理表"
                );
            }
        }
        return canonical;
    }

    private record ValidatedTarget(String targetTable, List<CatalogDataset> registeredTargets) {}

    private ValidatedTarget validateAndAuthorizeTargetTable(String rawTarget, String authoritativeSource, String writeMode, UUID dataSourceId) {
        String target = validateTableRef(rawTarget, "targetTable");
        String normSource = normalizeQualifiedTable(authoritativeSource);
        String normTarget = normalizeQualifiedTable(target);
        if (normSource.equals(normTarget)) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "批量静态脱敏（" + writeMode + "）目标表不能指向源表本身：" + target
            );
        }
        String[] sourceParts = splitQualifiedTable(normSource);
        String[] targetParts = splitQualifiedTable(normTarget);
        String targetSchema = targetParts[0];
        String targetTableName = targetParts[1];

        if (SYSTEM_SCHEMAS.contains(targetSchema) || targetSchema.startsWith("pg_")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "禁止写入系统 Schema：" + targetSchema);
        }
        for (String reservedPrefix : RESERVED_TABLE_PREFIXES) {
            if (targetTableName.equals(reservedPrefix) || targetTableName.startsWith(reservedPrefix)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "禁止写入平台受保护表：" + target);
            }
        }
        boolean allowedSchema = MANAGED_TARGET_SCHEMAS.contains(targetSchema) || targetSchema.equals(sourceParts[0]);
        if (!allowedSchema) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "目标 Schema 不在受管脱敏范围内：" + targetSchema + "（允许范围：" + MANAGED_TARGET_SCHEMAS + " 或与源表同 Schema）"
            );
        }

        List<CatalogDataset> registeredTargets = datasetRepo.findByHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(targetSchema, targetTableName)
            .stream()
            .filter(targetDataset -> Objects.equals(dataSourceId, targetDataset.getSourceId()))
            .toList();
        String activeDept = SecurityUtils.getCurrentUserDept().orElse(null);
        for (CatalogDataset targetDataset : registeredTargets) {
            if (!accessChecker.canPerform(targetDataset, AssetAction.UPDATE)) {
                throw new AccessDeniedException("当前用户无权写入目标数据集：" + targetDataset.getName());
            }
            if (!accessChecker.departmentAllowedExact(targetDataset, activeDept)) {
                throw new AccessDeniedException("当前用户所属部门无权覆写或追加目标数据集：" + targetDataset.getName());
            }
        }
        return new ValidatedTarget(target, registeredTargets);
    }

    private boolean isOwnedByPriorRunOfJob(UUID jobId, String targetScope) {
        return runRepo.findTop50ByJobIdOrderByStartedAtDesc(jobId).stream().anyMatch(run ->
            "SUCCESS".equalsIgnoreCase(run.getStatus()) && run.getLogText() != null && run.getLogText().startsWith(targetScope)
        );
    }

    private static String qualifiedTable(String tableRef) {
        String table = tableRef.trim();
        return table.contains(".") ? table : "public." + table;
    }

    private static String normalizeQualifiedTable(String tableRef) {
        return qualifiedTable(tableRef).toLowerCase(Locale.ROOT);
    }

    private static String[] splitQualifiedTable(String normalizedTableRef) {
        int dot = normalizedTableRef.indexOf('.');
        if (dot > 0) {
            return new String[] { normalizedTableRef.substring(0, dot), normalizedTableRef.substring(dot + 1) };
        }
        return new String[] { "public", normalizedTableRef };
    }

    @Transactional(readOnly = true)
    public Map<String, Object> previewMasking(String strategy, List<String> samples) {
        String normStrategy = StringUtils.hasText(strategy) ? strategy.trim().toUpperCase(Locale.ROOT) : "PARTIAL";
        List<Map<String, String>> items = new ArrayList<>();
        if (samples != null) {
            for (String s : samples) {
                items.add(Map.of("original", s != null ? s : "", "masked", applyPreviewMask(s, normStrategy)));
            }
        }
        return Map.of("strategy", normStrategy, "items", items);
    }

    public static String applyPreviewMask(String value, String strategy) {
        if (value == null || value.isEmpty()) return "";
        String upper = strategy == null ? "PARTIAL" : strategy.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "PHONE_MASK" -> value.length() >= 7
                ? value.substring(0, 3) + "****" + value.substring(value.length() - 4)
                : "****";
            case "ID_CARD_MASK" -> value.length() >= 10
                ? value.substring(0, 6) + "********" + value.substring(value.length() - 4)
                : "********";
            case "EMAIL_MASK" -> {
                int at = value.indexOf('@');
                if (at <= 1) yield "***" + (at >= 0 ? value.substring(at) : "");
                yield value.substring(0, 1) + "***" + value.substring(at);
            }
            case "HASH" -> sha256Hex(value).substring(0, 16);
            case "REDACT" -> "***";
            case "NULLIFY" -> "";
            default -> value.length() <= 2
                ? "**"
                : value.substring(0, 1) + "*".repeat(Math.max(2, value.length() - 2)) + value.substring(value.length() - 1);
        };
    }

    public static String maskingSqlExpression(String quotedCol, String strategy) {
        String upper = strategy == null ? "PARTIAL" : strategy.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "PHONE_MASK" -> "CASE WHEN " + quotedCol + " IS NULL THEN NULL ELSE left(" + quotedCol + "::text, 3) || '****' || right(" + quotedCol + "::text, 4) END";
            case "ID_CARD_MASK" -> "CASE WHEN " + quotedCol + " IS NULL THEN NULL ELSE left(" + quotedCol + "::text, 6) || '********' || right(" + quotedCol + "::text, 4) END";
            case "EMAIL_MASK" -> "CASE WHEN " + quotedCol + " IS NULL THEN NULL WHEN strpos(" + quotedCol + "::text, '@') > 1 THEN left(" + quotedCol + "::text, 1) || '***' || substring(" + quotedCol + "::text from strpos(" + quotedCol + "::text, '@')) ELSE '***' END";
            case "HASH" -> "CASE WHEN " + quotedCol + " IS NULL THEN NULL ELSE md5(" + quotedCol + "::text) END";
            case "REDACT" -> "'***'";
            case "NULLIFY" -> "NULL";
            default -> "CASE WHEN " + quotedCol + " IS NULL THEN NULL WHEN length(" + quotedCol + "::text) <= 2 THEN '**' ELSE left(" + quotedCol + "::text, 1) || '****' || right(" + quotedCol + "::text, 1) END";
        };
    }

    private List<String> fetchTableColumns(JdbcTemplate targetJdbc, String tableRef) {
        String schema = "public";
        String table = tableRef;
        int dot = tableRef.indexOf('.');
        if (dot > 0) {
            schema = tableRef.substring(0, dot);
            table = tableRef.substring(dot + 1);
        }
        return targetJdbc.queryForList(
            """
            select column_name
              from information_schema.columns
             where table_schema = ?
               and table_name = ?
             order by ordinal_position
            """,
            String.class,
            schema,
            table
        );
    }

    private Map<String, String> parseColumnRules(String json) {
        if (!StringUtils.hasText(json)) return Map.of();
        try {
            List<Map<String, Object>> list = objectMapper.readValue(json, new TypeReference<>() {});
            Map<String, String> out = new LinkedHashMap<>();
            for (Map<String, Object> item : list) {
                Object c = item.get("column");
                Object s = item.get("strategy");
                if (c != null && StringUtils.hasText(String.valueOf(c))) {
                    out.put(String.valueOf(c).trim(), s != null ? String.valueOf(s).trim().toUpperCase(Locale.ROOT) : "PARTIAL");
                }
            }
            return out;
        } catch (Exception ex) {
            try {
                Map<String, String> map = objectMapper.readValue(json, new TypeReference<>() {});
                return map != null ? map : Map.of();
            } catch (Exception ignored) {
                return Map.of();
            }
        }
    }

    private String serializeRules(Object columnRules) {
        if (columnRules == null) return "[]";
        if (columnRules instanceof String s) return s;
        try {
            return objectMapper.writeValueAsString(columnRules);
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "columnRules 序列化失败");
        }
    }

    private static String validateTableRef(String ref, String field) {
        String clean = ref.trim();
        if (!SAFE_TABLE.matcher(clean).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 表名格式不合法：" + ref);
        }
        return clean;
    }

    private static String quoteTable(String tableRef) {
        int dot = tableRef.indexOf('.');
        if (dot > 0) {
            return quoteIdent(tableRef.substring(0, dot)) + "." + quoteIdent(tableRef.substring(dot + 1));
        }
        return quoteIdent(tableRef);
    }

    private static String quoteIdent(String ident) {
        if (!SAFE_IDENT.matcher(ident).matches()) {
            throw new IllegalArgumentException("Invalid identifier: " + ident);
        }
        return "\"" + ident + "\"";
    }

    private static String normalizeWriteMode(Object raw) {
        if (raw == null) return "OVERWRITE";
        String upper = String.valueOf(raw).trim().toUpperCase(Locale.ROOT);
        return "APPEND".equals(upper) ? "APPEND" : "OVERWRITE";
    }

    private static String requiredText(Map<String, Object> body, String key) {
        if (body == null || body.get(key) == null || !StringUtils.hasText(String.valueOf(body.get(key)))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, key + " 不能为空");
        }
        return String.valueOf(body.get(key)).trim();
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            return Integer.toHexString(value.hashCode());
        }
    }
}
