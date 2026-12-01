package com.yuzhi.dts.platform.service.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.security.SecurityMaskingJob;
import com.yuzhi.dts.platform.domain.security.SecurityMaskingRun;
import com.yuzhi.dts.platform.repository.security.SecurityMaskingJobRepository;
import com.yuzhi.dts.platform.repository.security.SecurityMaskingRunRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional
public class BatchMaskingJobService {

    private static final Pattern SAFE_TABLE = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?$");
    private static final Pattern SAFE_IDENT = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");

    private final SecurityMaskingJobRepository jobRepo;
    private final SecurityMaskingRunRepository runRepo;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final AuditService auditService;

    public BatchMaskingJobService(
        SecurityMaskingJobRepository jobRepo,
        SecurityMaskingRunRepository runRepo,
        JdbcTemplate jdbcTemplate,
        ObjectMapper objectMapper,
        AuditService auditService
    ) {
        this.jobRepo = jobRepo;
        this.runRepo = runRepo;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public List<SecurityMaskingJob> listJobs() {
        return jobRepo.findAllByOrderByUpdatedAtDesc();
    }

    public SecurityMaskingJob createJob(Map<String, Object> body, String actor) {
        String name = requiredText(body, "name");
        UUID sourceDatasetId = UUID.fromString(requiredText(body, "sourceDatasetId"));
        String sourceTable = validateTableRef(requiredText(body, "sourceTable"), "sourceTable");
        String targetTable = validateTableRef(requiredText(body, "targetTable"), "targetTable");
        if (sourceTable.equalsIgnoreCase(targetTable)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "批量静态脱敏目标表不能与源表同名，避免覆盖原始数据");
        }
        String writeMode = normalizeWriteMode(body.get("writeMode"));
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
            Map.of("name", name, "sourceTable", sourceTable, "targetTable", targetTable)
        );
        return saved;
    }

    public SecurityMaskingJob updateJob(UUID id, Map<String, Object> body) {
        SecurityMaskingJob job = jobRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "脱敏作业不存在"));
        if (body.get("name") != null && StringUtils.hasText(String.valueOf(body.get("name")))) {
            job.setName(String.valueOf(body.get("name")).trim());
        }
        if (body.get("targetTable") != null && StringUtils.hasText(String.valueOf(body.get("targetTable")))) {
            String target = validateTableRef(String.valueOf(body.get("targetTable")), "targetTable");
            if (target.equalsIgnoreCase(job.getSourceTable())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "目标表不能与源表同名");
            }
            job.setTargetTable(target);
        }
        if (body.get("writeMode") != null) {
            job.setWriteMode(normalizeWriteMode(body.get("writeMode")));
        }
        if (body.get("columnRules") != null) {
            job.setColumnRulesJson(serializeRules(body.get("columnRules")));
        }
        job.setUpdatedAt(Instant.now());
        return jobRepo.save(job);
    }

    public void deleteJob(UUID id) {
        jobRepo.deleteById(id);
    }

    @Transactional(readOnly = true)
    public List<SecurityMaskingRun> listRuns(UUID jobId) {
        return runRepo.findTop50ByJobIdOrderByStartedAtDesc(jobId);
    }

    public SecurityMaskingRun runJob(UUID jobId, String actor) {
        SecurityMaskingJob job = jobRepo
            .findById(jobId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "脱敏作业不存在"));
        String sourceTable = validateTableRef(job.getSourceTable(), "sourceTable");
        String targetTable = validateTableRef(job.getTargetTable(), "targetTable");
        if (sourceTable.equalsIgnoreCase(targetTable)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "目标表不能与源表同名");
        }

        SecurityMaskingRun run = new SecurityMaskingRun();
        run.setId(UUID.randomUUID());
        run.setJobId(jobId);
        run.setStatus("RUNNING");
        run.setTriggeredBy(actor);
        run.setStartedAt(Instant.now());
        StringBuilder logs = new StringBuilder();
        logs.append("开始执行批量脱敏作业：").append(job.getName()).append("\n");
        logs.append("源表=").append(sourceTable).append(", 目标表=").append(targetTable).append(", 模式=").append(job.getWriteMode()).append("\n");

        try {
            Map<String, String> rules = parseColumnRules(job.getColumnRulesJson());
            List<String> sourceCols = fetchTableColumns(sourceTable);
            if (sourceCols.isEmpty()) {
                throw new IllegalStateException("未在数据库中找到源表列信息：" + sourceTable);
            }

            List<String> selectExprs = new ArrayList<>();
            for (String col : sourceCols) {
                String strategy = rules.get(col);
                if (strategy == null) {
                    selectExprs.add(quoteIdent(col));
                } else {
                    selectExprs.add(maskingSqlExpression(quoteIdent(col), strategy) + " AS " + quoteIdent(col));
                }
            }
            String selectSql = "SELECT " + String.join(", ", selectExprs) + " FROM " + quoteTable(sourceTable);
            String quotedTarget = quoteTable(targetTable);

            boolean targetExists = !fetchTableColumns(targetTable).isEmpty();
            if (!targetExists) {
                String ddl = "CREATE TABLE " + quotedTarget + " AS " + selectSql;
                logs.append("创建目标表并写入脱敏数据\n");
                jdbcTemplate.execute(ddl);
            } else if ("OVERWRITE".equalsIgnoreCase(job.getWriteMode())) {
                logs.append("清空目标表并覆写脱敏数据\n");
                jdbcTemplate.execute("TRUNCATE TABLE " + quotedTarget);
                jdbcTemplate.execute("INSERT INTO " + quotedTarget + " " + selectSql);
            } else {
                logs.append("追加写入脱敏数据至目标表\n");
                jdbcTemplate.execute("INSERT INTO " + quotedTarget + " " + selectSql);
            }

            Long count = jdbcTemplate.queryForObject("SELECT count(*) FROM " + quotedTarget, Long.class);
            long processed = count != null ? count : 0L;
            run.setRowsProcessed(processed);
            run.setStatus("SUCCESS");
            logs.append("执行完成，目标表记录数=").append(processed).append("\n");
        } catch (Exception ex) {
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

    private List<String> fetchTableColumns(String tableRef) {
        String schema = "public";
        String table = tableRef;
        int dot = tableRef.indexOf('.');
        if (dot > 0) {
            schema = tableRef.substring(0, dot);
            table = tableRef.substring(dot + 1);
        }
        return jdbcTemplate.queryForList(
            """
            select column_name
              from information_schema.columns
             where lower(table_schema) = lower(?)
               and lower(table_name) = lower(?)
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
