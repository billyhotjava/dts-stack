package com.yuzhi.dts.platform.service.security;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.catalog.CatalogColumnSchema;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogMaskingRule;
import com.yuzhi.dts.platform.domain.catalog.CatalogTableSchema;
import com.yuzhi.dts.platform.domain.security.SecuritySensitiveFinding;
import com.yuzhi.dts.platform.domain.security.SecuritySensitiveRule;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.catalog.CatalogColumnSchemaRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMaskingRuleRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.repository.security.SecuritySensitiveFindingRepository;
import com.yuzhi.dts.platform.repository.security.SecuritySensitiveRuleRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.sql.JdbcSqlExecutor;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional
public class SensitiveScanService {

    private static final Logger log = LoggerFactory.getLogger(SensitiveScanService.class);
    private static final Pattern SAFE_IDENT = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final int SAMPLE_QUERY_TIMEOUT_SECONDS = 15;

    private final SecuritySensitiveRuleRepository ruleRepo;
    private final SecuritySensitiveFindingRepository findingRepo;
    private final CatalogDatasetRepository datasetRepo;
    private final CatalogTableSchemaRepository tableSchemaRepo;
    private final CatalogColumnSchemaRepository columnSchemaRepo;
    private final CatalogMaskingRuleRepository maskingRuleRepo;
    private final JdbcTemplate jdbcTemplate;
    private final AuditService auditService;
    @Nullable
    private final InfraDataSourceRepository infraDataSourceRepo;
    @Nullable
    private final JdbcSqlExecutor jdbcSqlExecutor;

    public SensitiveScanService(
        SecuritySensitiveRuleRepository ruleRepo,
        SecuritySensitiveFindingRepository findingRepo,
        CatalogDatasetRepository datasetRepo,
        CatalogTableSchemaRepository tableSchemaRepo,
        CatalogColumnSchemaRepository columnSchemaRepo,
        CatalogMaskingRuleRepository maskingRuleRepo,
        JdbcTemplate jdbcTemplate,
        AuditService auditService
    ) {
        this(
            ruleRepo,
            findingRepo,
            datasetRepo,
            tableSchemaRepo,
            columnSchemaRepo,
            maskingRuleRepo,
            jdbcTemplate,
            auditService,
            null,
            null
        );
    }

    @Autowired
    public SensitiveScanService(
        SecuritySensitiveRuleRepository ruleRepo,
        SecuritySensitiveFindingRepository findingRepo,
        CatalogDatasetRepository datasetRepo,
        CatalogTableSchemaRepository tableSchemaRepo,
        CatalogColumnSchemaRepository columnSchemaRepo,
        CatalogMaskingRuleRepository maskingRuleRepo,
        JdbcTemplate jdbcTemplate,
        AuditService auditService,
        @Nullable InfraDataSourceRepository infraDataSourceRepo,
        @Nullable JdbcSqlExecutor jdbcSqlExecutor
    ) {
        this.ruleRepo = ruleRepo;
        this.findingRepo = findingRepo;
        this.datasetRepo = datasetRepo;
        this.tableSchemaRepo = tableSchemaRepo;
        this.columnSchemaRepo = columnSchemaRepo;
        this.maskingRuleRepo = maskingRuleRepo;
        this.jdbcTemplate = jdbcTemplate;
        this.auditService = auditService;
        this.infraDataSourceRepo = infraDataSourceRepo;
        this.jdbcSqlExecutor = jdbcSqlExecutor;
    }

    @Transactional(readOnly = true)
    public List<SecuritySensitiveRule> listRules() {
        return ruleRepo.findAll().stream().sorted(Comparator.comparing(SecuritySensitiveRule::getCode)).toList();
    }

    public SecuritySensitiveRule createRule(SecuritySensitiveRule req) {
        if (req == null || !StringUtils.hasText(req.getCode()) || !StringUtils.hasText(req.getName())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "规则编码与名称不能为空");
        }
        String code = req.getCode().trim().toUpperCase(Locale.ROOT);
        if (ruleRepo.findByCodeIgnoreCase(code).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "规则编码已存在：" + code);
        }
        validateRegex(req.getColumnNamePattern(), "columnNamePattern");
        validateRegex(req.getValueRegex(), "valueRegex");

        req.setId(UUID.randomUUID());
        req.setCode(code);
        req.setName(req.getName().trim());
        req.setCategory(StringUtils.hasText(req.getCategory()) ? req.getCategory().trim().toUpperCase(Locale.ROOT) : "CUSTOM");
        req.setDataLevel(StringUtils.hasText(req.getDataLevel()) ? req.getDataLevel().trim().toUpperCase(Locale.ROOT) : "INTERNAL");
        req.setDefaultMaskingStrategy(
            StringUtils.hasText(req.getDefaultMaskingStrategy()) ? req.getDefaultMaskingStrategy().trim().toUpperCase(Locale.ROOT) : "PARTIAL"
        );
        if (req.getEnabled() == null) req.setEnabled(Boolean.TRUE);
        SecuritySensitiveRule saved = ruleRepo.save(req);
        auditService.auditAction("SECURITY_SENSITIVE_RULE_CREATE", AuditStage.SUCCESS, saved.getId().toString(), Map.of("code", code));
        return saved;
    }

    public SecuritySensitiveRule updateRule(UUID id, SecuritySensitiveRule patch) {
        SecuritySensitiveRule existing = ruleRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "敏感识别规则不存在"));
        if (patch == null) return existing;
        validateRegex(patch.getColumnNamePattern(), "columnNamePattern");
        validateRegex(patch.getValueRegex(), "valueRegex");
        if (StringUtils.hasText(patch.getName())) existing.setName(patch.getName().trim());
        if (StringUtils.hasText(patch.getCategory())) existing.setCategory(patch.getCategory().trim().toUpperCase(Locale.ROOT));
        if (patch.getColumnNamePattern() != null) existing.setColumnNamePattern(trimToNull(patch.getColumnNamePattern()));
        if (patch.getValueRegex() != null) existing.setValueRegex(trimToNull(patch.getValueRegex()));
        if (StringUtils.hasText(patch.getDataLevel())) existing.setDataLevel(patch.getDataLevel().trim().toUpperCase(Locale.ROOT));
        if (StringUtils.hasText(patch.getDefaultMaskingStrategy())) {
            existing.setDefaultMaskingStrategy(patch.getDefaultMaskingStrategy().trim().toUpperCase(Locale.ROOT));
        }
        if (patch.getEnabled() != null) existing.setEnabled(patch.getEnabled());
        if (patch.getDescription() != null) existing.setDescription(trimToNull(patch.getDescription()));
        existing.setUpdatedAt(Instant.now());
        return ruleRepo.save(existing);
    }

    public void deleteRule(UUID id) {
        ruleRepo.deleteById(id);
    }

    public Map<String, Object> scanDataset(UUID datasetId, Integer sampleSizeReq, String actor) {
        if (datasetId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "datasetId 不能为空");
        }
        CatalogDataset dataset = datasetRepo
            .findById(datasetId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在"));

        int sampleSize = sampleSizeReq == null ? 50 : Math.max(10, Math.min(sampleSizeReq, 200));
        List<SecuritySensitiveRule> rules = ruleRepo.findByEnabledTrueOrderByCodeAsc();
        List<CatalogTableSchema> tables = tableSchemaRepo.findByDataset(dataset);
        List<CatalogColumnSchema> columns = tables.isEmpty() ? List.of() : columnSchemaRepo.findByTableIn(tables);

        SampleResult sampleResult = loadSampleRows(dataset, sampleSize);
        List<Map<String, Object>> sampleRows = sampleResult.rows();

        // Replace unconfirmed findings from earlier scans of this dataset
        findingRepo.deleteByDatasetIdAndStatus(datasetId, "DETECTED");

        List<SecuritySensitiveFinding> findings = new ArrayList<>();
        Set<String> seenColumns = new LinkedHashSet<>();

        for (CatalogColumnSchema col : columns) {
            if (col == null || !StringUtils.hasText(col.getName())) continue;
            String colName = col.getName().trim();
            if (!seenColumns.add(colName.toLowerCase(Locale.ROOT))) continue;

            for (SecuritySensitiveRule rule : rules) {
                boolean nameMatch = matchesPattern(rule.getColumnNamePattern(), colName) ||
                    matchesPattern(rule.getColumnNamePattern(), col.getComment());
                int hits = 0;
                int nonNullTotal = 0;
                if (StringUtils.hasText(rule.getValueRegex()) && !sampleRows.isEmpty()) {
                    Pattern vp = compileSafe(rule.getValueRegex());
                    if (vp != null) {
                        for (Map<String, Object> row : sampleRows) {
                            Object v = findColumnValue(row, colName);
                            if (v == null) continue;
                            String sv = String.valueOf(v).trim();
                            if (sv.isEmpty()) continue;
                            nonNullTotal++;
                            if (vp.matcher(sv).find()) {
                                hits++;
                            }
                        }
                    }
                }
                boolean valueMatch = nonNullTotal > 0 && hits > 0 && (hits * 100 / nonNullTotal) >= 30;
                if (!nameMatch && !valueMatch) {
                    continue;
                }
                int confidence;
                if (nameMatch && valueMatch) {
                    confidence = Math.min(99, 85 + (hits * 15 / Math.max(1, nonNullTotal)));
                } else if (valueMatch) {
                    confidence = Math.min(95, 65 + (hits * 30 / Math.max(1, nonNullTotal)));
                } else {
                    confidence = 75;
                }

                SecuritySensitiveFinding finding = new SecuritySensitiveFinding();
                finding.setId(UUID.randomUUID());
                finding.setDatasetId(datasetId);
                finding.setDatasetName(dataset.getName());
                finding.setColumnName(colName);
                finding.setRuleId(rule.getId());
                finding.setRuleCode(rule.getCode());
                finding.setRuleName(rule.getName());
                finding.setCategory(rule.getCategory());
                finding.setConfidence(confidence);
                finding.setSampleHits(hits);
                finding.setSampleTotal(nonNullTotal);
                finding.setRecommendedStrategy(rule.getDefaultMaskingStrategy());
                finding.setStatus("DETECTED");
                finding.setScannedBy(actor);
                finding.setScannedAt(Instant.now());
                findings.add(findingRepo.save(finding));
                break; // First highest-priority rule match per column
            }
        }

        Map<String, Object> auditDetails = new LinkedHashMap<>();
        auditDetails.put("summary", "敏感数据识别扫描：" + dataset.getName());
        auditDetails.put("columnsScanned", seenColumns.size());
        auditDetails.put("sampleRows", sampleRows.size());
        auditDetails.put("sampleStatus", sampleResult.sampleStatus());
        if (StringUtils.hasText(sampleResult.sampleMessage())) {
            auditDetails.put("sampleMessage", sampleResult.sampleMessage());
        }
        auditDetails.put("findingsCount", findings.size());
        auditService.auditAction(
            "SECURITY_SENSITIVE_SCAN",
            AuditStage.SUCCESS,
            datasetId.toString(),
            auditDetails
        );

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("datasetId", datasetId.toString());
        result.put("datasetName", dataset.getName());
        result.put("columnsScanned", seenColumns.size());
        result.put("sampleRows", sampleRows.size());
        result.put("sampleStatus", sampleResult.sampleStatus());
        result.put("sampleMessage", sampleResult.sampleMessage());
        result.put("findingsCount", findings.size());
        result.put("findings", findings);
        return result;
    }

    @Transactional(readOnly = true)
    public List<SecuritySensitiveFinding> listFindings(UUID datasetId, String status, String category) {
        List<SecuritySensitiveFinding> list = datasetId != null
            ? findingRepo.findByDatasetIdOrderByScannedAtDesc(datasetId)
            : findingRepo.findAllByOrderByScannedAtDesc();
        String normStatus = trimToNull(status);
        String normCat = trimToNull(category);
        return list
            .stream()
            .filter(f -> normStatus == null || normStatus.equalsIgnoreCase(f.getStatus()))
            .filter(f -> normCat == null || normCat.equalsIgnoreCase(f.getCategory()))
            .toList();
    }

    public SecuritySensitiveFinding confirmFinding(UUID id, boolean applyMasking, String strategyOverride, String actor) {
        SecuritySensitiveFinding finding = findingRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "敏感识别结果不存在"));
        String strategy = StringUtils.hasText(strategyOverride)
            ? strategyOverride.trim().toUpperCase(Locale.ROOT)
            : finding.getRecommendedStrategy();
        finding.setStatus("CONFIRMED");
        finding.setRecommendedStrategy(strategy);
        finding.setConfirmedBy(actor);
        finding.setConfirmedAt(Instant.now());
        SecuritySensitiveFinding saved = findingRepo.save(finding);

        if (applyMasking && finding.getDatasetId() != null) {
            datasetRepo.findById(finding.getDatasetId()).ifPresent(dataset -> {
                CatalogMaskingRule rule = new CatalogMaskingRule();
                rule.setDataset(dataset);
                rule.setColumn(finding.getColumnName());
                rule.setFunction(StringUtils.hasText(strategy) ? strategy : "PARTIAL");
                rule.setArgs(finding.getCategory());
                maskingRuleRepo.save(rule);
            });
        }
        return saved;
    }

    public SecuritySensitiveFinding ignoreFinding(UUID id, String actor) {
        SecuritySensitiveFinding finding = findingRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "敏感识别结果不存在"));
        finding.setStatus("IGNORED");
        finding.setConfirmedBy(actor);
        finding.setConfirmedAt(Instant.now());
        return findingRepo.save(finding);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> monitorSummary() {
        List<SecuritySensitiveRule> rules = ruleRepo.findAll();
        List<SecuritySensitiveFinding> findings = findingRepo.findAll();
        Set<UUID> datasets = new LinkedHashSet<>();
        Map<String, Long> byCategory = new LinkedHashMap<>();
        Map<String, Long> byStatus = new LinkedHashMap<>();
        for (SecuritySensitiveFinding f : findings) {
            if (f.getDatasetId() != null) datasets.add(f.getDatasetId());
            byCategory.merge(f.getCategory() != null ? f.getCategory() : "OTHER", 1L, Long::sum);
            byStatus.merge(f.getStatus() != null ? f.getStatus() : "DETECTED", 1L, Long::sum);
        }
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("totalRules", rules.size());
        resp.put("enabledRules", rules.stream().filter(r -> Boolean.TRUE.equals(r.getEnabled())).count());
        resp.put("scannedDatasets", datasets.size());
        resp.put("totalFindings", findings.size());
        resp.put("byCategory", byCategory);
        resp.put("byStatus", byStatus);
        return resp;
    }

    record SampleResult(List<Map<String, Object>> rows, String sampleStatus, @Nullable String sampleMessage) {}

    private SampleResult loadSampleRows(CatalogDataset dataset, int limit) {
        String schema = trimToNull(dataset.getHiveDatabase());
        String table = trimToNull(dataset.getHiveTable());
        if (table == null) table = trimToNull(dataset.getName());
        if (table == null || !SAFE_IDENT.matcher(table).matches()) {
            return new SampleResult(List.of(), "SKIPPED", "数据集缺少合法表名，已跳过数据抽样");
        }
        if (schema != null && !SAFE_IDENT.matcher(schema).matches()) {
            return new SampleResult(List.of(), "SKIPPED", "数据集 Schema 名称不合法，已跳过数据抽样");
        }

        if (dataset.getSourceId() != null) {
            if (infraDataSourceRepo == null || jdbcSqlExecutor == null) {
                log.warn(
                    "Sensitive scan skipped bound-datasource sampling for dataset={} sourceId={}: executor/repository not wired",
                    dataset.getId(),
                    dataset.getSourceId()
                );
                return new SampleResult(List.of(), "SKIPPED", "绑定数据源采样执行器未装配，已跳过数据抽样");
            }
            return sampleFromBoundDataSource(dataset, schema, table, limit);
        }

        String qualified = quoteQualifiedTable(schema, table, null);
        if (jdbcTemplate == null) {
            return new SampleResult(List.of(), "SKIPPED", "默认 JdbcTemplate 不可用，已跳过数据抽样");
        }
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT * FROM " + qualified + " LIMIT " + limit);
            return new SampleResult(rows != null ? rows : List.of(), "SAMPLED", null);
        } catch (Exception ex) {
            String errMsg = StringUtils.hasText(ex.getMessage()) ? ex.getMessage() : ex.getClass().getSimpleName();
            log.warn("Sensitive scan default-datasource sampling failed for dataset={} table={}: {}", dataset.getId(), qualified, errMsg);
            return new SampleResult(List.of(), "FAILED", errMsg);
        }
    }

    private SampleResult sampleFromBoundDataSource(CatalogDataset dataset, @Nullable String schema, String table, int limit) {
        UUID sourceId = dataset.getSourceId();
        Optional<InfraDataSource> dsOpt = infraDataSourceRepo.findById(sourceId);
        if (dsOpt.isEmpty()) {
            String msg = "绑定的数据源不存在：" + sourceId;
            log.warn("Sensitive scan bound-datasource sampling failed for dataset={} sourceId={}: {}", dataset.getId(), sourceId, msg);
            return new SampleResult(List.of(), "FAILED", msg);
        }
        InfraDataSource ds = dsOpt.orElseThrow();
        String qualified = quoteQualifiedTable(schema, table, ds);
        String sql = buildSampleQuery(schema, table, limit, ds);
        try (Connection conn = jdbcSqlExecutor.getConnection(ds)) {
            try {
                conn.setReadOnly(true);
            } catch (SQLFeatureNotSupportedException ignored) {
                log.debug("Datasource {} does not support readOnly mode; continuing with SELECT sampling", sourceId);
            }
            try (Statement stmt = conn.createStatement()) {
                stmt.setMaxRows(limit);
                try {
                    stmt.setQueryTimeout(SAMPLE_QUERY_TIMEOUT_SECONDS);
                } catch (SQLException ignored) {
                    log.debug("Datasource {} does not support queryTimeout; continuing", sourceId);
                }
                try (ResultSet rs = stmt.executeQuery(sql)) {
                    ResultSetMetaData meta = rs.getMetaData();
                    int colCount = meta.getColumnCount();
                    List<String> colNames = new ArrayList<>(colCount);
                    for (int i = 1; i <= colCount; i++) {
                        String label = trimToNull(meta.getColumnLabel(i));
                        if (label == null) {
                            label = trimToNull(meta.getColumnName(i));
                        }
                        colNames.add(label != null ? label : ("col_" + i));
                    }
                    List<Map<String, Object>> rows = new ArrayList<>();
                    while (rows.size() < limit && rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        for (int i = 1; i <= colCount; i++) {
                            row.put(colNames.get(i - 1), rs.getObject(i));
                        }
                        rows.add(row);
                    }
                    return new SampleResult(rows, "SAMPLED", null);
                }
            }
        } catch (Exception ex) {
            String errMsg = StringUtils.hasText(ex.getMessage()) ? ex.getMessage() : ex.getClass().getSimpleName();
            log.warn(
                "Sensitive scan bound-datasource sampling failed for dataset={} sourceId={} table={}: {}",
                dataset.getId(),
                sourceId,
                qualified,
                errMsg
            );
            return new SampleResult(List.of(), "FAILED", errMsg);
        }
    }

    private static String buildSampleQuery(@Nullable String schema, String table, int limit, @Nullable InfraDataSource ds) {
        String qualified = quoteQualifiedTable(schema, table, ds);
        if (isOracleDialect(ds)) {
            return "SELECT * FROM " + qualified + " FETCH FIRST " + limit + " ROWS ONLY";
        }
        if (isSqlServerDialect(ds)) {
            return "SELECT TOP " + limit + " * FROM " + qualified;
        }
        return "SELECT * FROM " + qualified + " LIMIT " + limit;
    }

    private static String quoteQualifiedTable(@Nullable String schema, String table, @Nullable InfraDataSource ds) {
        if (isSqlServerDialect(ds)) {
            String quotedTable = "[" + table.replace("]", "]]") + "]";
            if (schema != null) {
                return "[" + schema.replace("]", "]]") + "]." + quotedTable;
            }
            return quotedTable;
        }
        String q = isBacktickDialect(ds) ? "`" : "\"";
        return schema != null ? q + schema + q + "." + q + table + q : q + table + q;
    }

    private static boolean isOracleDialect(@Nullable InfraDataSource ds) {
        if (ds == null) {
            return false;
        }
        String type = ds.getType() != null ? ds.getType().trim().toLowerCase(Locale.ROOT) : "";
        String url = ds.getJdbcUrl() != null ? ds.getJdbcUrl().trim().toLowerCase(Locale.ROOT) : "";
        return type.contains("oracle") || url.startsWith("jdbc:oracle:");
    }

    private static boolean isSqlServerDialect(@Nullable InfraDataSource ds) {
        if (ds == null) {
            return false;
        }
        String type = ds.getType() != null ? ds.getType().trim().toLowerCase(Locale.ROOT) : "";
        String url = ds.getJdbcUrl() != null ? ds.getJdbcUrl().trim().toLowerCase(Locale.ROOT) : "";
        return (
            type.contains("sqlserver") ||
            type.contains("mssql") ||
            type.contains("sql_server") ||
            url.startsWith("jdbc:sqlserver:")
        );
    }

    private static boolean isBacktickDialect(@Nullable InfraDataSource ds) {
        if (ds == null) {
            return false;
        }
        String type = ds.getType() != null ? ds.getType().trim().toLowerCase(Locale.ROOT) : "";
        String url = ds.getJdbcUrl() != null ? ds.getJdbcUrl().trim().toLowerCase(Locale.ROOT) : "";
        return (
            type.contains("mysql") ||
            type.contains("mariadb") ||
            type.contains("hive") ||
            type.contains("doris") ||
            type.contains("starrocks") ||
            url.startsWith("jdbc:mysql:") ||
            url.startsWith("jdbc:mariadb:") ||
            url.startsWith("jdbc:hive2:")
        );
    }

    private static Object findColumnValue(Map<String, Object> row, String colName) {
        if (row.containsKey(colName)) return row.get(colName);
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(colName)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static boolean matchesPattern(String regex, String target) {
        if (!StringUtils.hasText(regex) || !StringUtils.hasText(target)) return false;
        Pattern p = compileSafe(regex);
        return p != null && p.matcher(target).find();
    }

    private static Pattern compileSafe(String regex) {
        try {
            return Pattern.compile(regex);
        } catch (PatternSyntaxException ex) {
            return null;
        }
    }

    private static void validateRegex(String regex, String field) {
        if (!StringUtils.hasText(regex)) return;
        try {
            Pattern.compile(regex);
        } catch (PatternSyntaxException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 正则表达式语法无效：" + ex.getDescription());
        }
    }

    private static String trimToNull(String v) {
        if (!StringUtils.hasText(v)) return null;
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }
}
