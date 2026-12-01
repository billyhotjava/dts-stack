package com.yuzhi.dts.platform.service.governance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.governance.GovRule;
import com.yuzhi.dts.platform.domain.governance.GovRuleBinding;
import com.yuzhi.dts.platform.domain.governance.GovRuleVersion;
import com.yuzhi.dts.platform.domain.modeling.DataStandard;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleBindingRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleVersionRepository;
import com.yuzhi.dts.platform.repository.modeling.DataStandardRepository;
import com.yuzhi.dts.platform.service.governance.dto.QualityRuleDto;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/**
 * Pure State-Pull standard-to-quality-rule generation and sync service (v2.2.5 S7/T01).
 * DataStandardService never pushes into Quality; Quality pulls DataStandard state on demand and on schedule.
 */
@Service
@Transactional
public class QualityRuleStandardSyncService {

    private static final Logger log = LoggerFactory.getLogger(QualityRuleStandardSyncService.class);
    private static final Pattern SAFE_IDENT = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");

    private final DataStandardRepository standardRepo;
    private final CatalogDatasetRepository datasetRepo;
    private final GovRuleRepository ruleRepo;
    private final GovRuleVersionRepository versionRepo;
    private final GovRuleBindingRepository bindingRepo;
    private final ObjectMapper objectMapper;

    public QualityRuleStandardSyncService(
        DataStandardRepository standardRepo,
        CatalogDatasetRepository datasetRepo,
        GovRuleRepository ruleRepo,
        GovRuleVersionRepository versionRepo,
        GovRuleBindingRepository bindingRepo,
        ObjectMapper objectMapper
    ) {
        this.standardRepo = standardRepo;
        this.datasetRepo = datasetRepo;
        this.ruleRepo = ruleRepo;
        this.versionRepo = versionRepo;
        this.bindingRepo = bindingRepo;
        this.objectMapper = objectMapper;
    }

    public QualityRuleDto generateFromStandard(
        UUID standardId,
        UUID datasetId,
        String columnName,
        Boolean autoSyncStandard,
        Boolean alertEnabled,
        String alertOwnerLogin,
        String actor
    ) {
        if (standardId == null || datasetId == null || !StringUtils.hasText(columnName)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "standardId、datasetId 与 columnName 不能为空");
        }
        String cleanCol = columnName.trim();
        if (!SAFE_IDENT.matcher(cleanCol).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "列名格式不合法：" + cleanCol);
        }
        DataStandard std = standardRepo
            .findById(standardId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据标准不存在"));
        CatalogDataset dataset = datasetRepo
            .findById(datasetId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在"));

        String tableRef = resolveTableRef(dataset);
        String sql = buildStandardCheckSql(std, tableRef, cleanCol);
        String code = "STD-" + sanitizeCode(std.getCode()) + "-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(Locale.ROOT);

        GovRule rule = new GovRule();
        rule.setCode(code);
        rule.setName("标准校验：" + std.getName() + " (" + cleanCol + ")");
        rule.setType("STANDARD_DERIVED");
        rule.setCategory(Boolean.FALSE.equals(std.getNullable()) ? "COMPLETENESS" : "CONFORMITY");
        rule.setDescription(buildDescription(std, cleanCol));
        rule.setDatasetId(datasetId);
        rule.setOwner(StringUtils.hasText(std.getOwner()) ? std.getOwner() : actor);
        rule.setOwnerDept(dataset.getOwnerDept());
        rule.setSeverity("HIGH");
        rule.setDataLevel(dataset.getClassification());
        rule.setExecutor("PG_SQL");
        rule.setEnabled(Boolean.TRUE);
        rule.setTemplate(Boolean.FALSE);
        rule.setSourceStandardId(std.getId());
        rule.setSourceStandardVersion(std.getCurrentVersion());
        rule.setAutoSyncStandard(autoSyncStandard == null || Boolean.TRUE.equals(autoSyncStandard));
        rule.setAlertEnabled(alertEnabled == null || Boolean.TRUE.equals(alertEnabled));
        rule.setAlertOwnerLogin(StringUtils.hasText(alertOwnerLogin) ? alertOwnerLogin.trim() : rule.getOwner());
        rule = ruleRepo.save(rule);

        GovRuleVersion version = new GovRuleVersion();
        version.setRule(rule);
        version.setVersion(1);
        version.setStatus("PUBLISHED");
        version.setDefinition(serializeDefinition(sql, std, cleanCol));
        version.setApprovedBy(actor);
        version.setApprovedAt(Instant.now());
        version.setNotes("由数据标准 " + std.getCode() + " (" + std.getCurrentVersion() + ") 自动生成");
        version = versionRepo.save(version);

        GovRuleBinding binding = new GovRuleBinding();
        binding.setRuleVersion(version);
        binding.setDatasetId(datasetId);
        binding.setScopeType("DATASET");
        binding.setFieldRefs(cleanCol);
        bindingRepo.save(binding);

        rule.setLatestVersion(version);
        rule = ruleRepo.save(rule);
        return GovernanceMapper.toDto(rule);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listStandardDrift() {
        List<GovRule> linked = ruleRepo
            .findAll()
            .stream()
            .filter(r -> r.getSourceStandardId() != null)
            .toList();
        List<Map<String, Object>> result = new ArrayList<>();
        for (GovRule rule : linked) {
            DataStandard std = standardRepo.findById(rule.getSourceStandardId()).orElse(null);
            String currentStdVer = std != null ? std.getCurrentVersion() : null;
            boolean drifted = std != null && !Objects.equals(rule.getSourceStandardVersion(), currentStdVer);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ruleId", rule.getId());
            m.put("ruleCode", rule.getCode());
            m.put("ruleName", rule.getName());
            m.put("sourceStandardId", rule.getSourceStandardId());
            m.put("sourceStandardCode", std != null ? std.getCode() : null);
            m.put("sourceStandardName", std != null ? std.getName() : null);
            m.put("syncedVersion", rule.getSourceStandardVersion());
            m.put("latestStandardVersion", currentStdVer);
            m.put("autoSyncStandard", Boolean.TRUE.equals(rule.getAutoSyncStandard()));
            m.put("drifted", drifted);
            result.add(m);
        }
        return result;
    }

    public Map<String, Object> syncDriftedStandards(UUID targetRuleId, boolean force, String actor) {
        List<GovRule> candidates = ruleRepo
            .findAll()
            .stream()
            .filter(r -> r.getSourceStandardId() != null)
            .filter(r -> targetRuleId == null || targetRuleId.equals(r.getId()))
            .toList();

        int checked = 0;
        int updated = 0;
        int drifted = 0;
        List<Map<String, Object>> details = new ArrayList<>();

        for (GovRule rule : candidates) {
            checked++;
            DataStandard std = standardRepo.findById(rule.getSourceStandardId()).orElse(null);
            if (std == null) continue;
            boolean versionChanged = !Objects.equals(rule.getSourceStandardVersion(), std.getCurrentVersion());
            if (versionChanged) drifted++;
            boolean shouldSync = force || (versionChanged && (targetRuleId != null || Boolean.TRUE.equals(rule.getAutoSyncStandard())));
            if (!shouldSync) continue;

            CatalogDataset dataset = rule.getDatasetId() != null ? datasetRepo.findById(rule.getDatasetId()).orElse(null) : null;
            String colName = extractColumnName(rule);
            if (dataset == null || !StringUtils.hasText(colName)) continue;

            String newSql = buildStandardCheckSql(std, resolveTableRef(dataset), colName);
            int nextVerNo = rule.getLatestVersion() != null && rule.getLatestVersion().getVersion() != null
                ? rule.getLatestVersion().getVersion() + 1
                : 1;

            GovRuleVersion newVer = new GovRuleVersion();
            newVer.setRule(rule);
            newVer.setVersion(nextVerNo);
            newVer.setStatus("PUBLISHED");
            newVer.setDefinition(serializeDefinition(newSql, std, colName));
            newVer.setApprovedBy(actor);
            newVer.setApprovedAt(Instant.now());
            newVer.setNotes("同步数据标准 " + std.getCode() + " 版本 " + rule.getSourceStandardVersion() + " -> " + std.getCurrentVersion());
            newVer = versionRepo.save(newVer);

            GovRuleBinding binding = new GovRuleBinding();
            binding.setRuleVersion(newVer);
            binding.setDatasetId(dataset.getId());
            binding.setScopeType("DATASET");
            binding.setFieldRefs(colName);
            bindingRepo.save(binding);

            String oldVer = rule.getSourceStandardVersion();
            rule.setDescription(buildDescription(std, colName));
            rule.setSourceStandardVersion(std.getCurrentVersion());
            rule.setLatestVersion(newVer);
            ruleRepo.save(rule);
            updated++;

            details.add(
                Map.of(
                    "ruleId", rule.getId().toString(),
                    "ruleCode", rule.getCode(),
                    "standardCode", std.getCode(),
                    "fromVersion", oldVer != null ? oldVer : "",
                    "toVersion", std.getCurrentVersion(),
                    "newRuleVersion", nextVerNo
                )
            );
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("checked", checked);
        summary.put("drifted", drifted);
        summary.put("updated", updated);
        summary.put("details", details);
        return summary;
    }

    @Scheduled(fixedDelayString = "${dts.governance.quality.standard-sync-ms:300000}")
    public void scheduledAutoSync() {
        try {
            syncDriftedStandards(null, false, "scheduler");
        } catch (Exception ex) {
            log.debug("Scheduled quality standard auto-sync skipped: {}", ex.getMessage());
        }
    }

    private String buildStandardCheckSql(DataStandard std, String tableRef, String colName) {
        String quotedCol = "\"" + colName + "\"";
        List<String> failureConditions = new ArrayList<>();
        if (Boolean.FALSE.equals(std.getNullable())) {
            failureConditions.add(quotedCol + " IS NULL OR trim(coalesce(" + quotedCol + "::text, '')) = ''");
        }
        if (StringUtils.hasText(std.getCodeSet())) {
            String codeSetEscaped = std.getCodeSet().trim().replace("'", "''");
            failureConditions.add(
                "(" +
                quotedCol +
                " IS NOT NULL AND " +
                quotedCol +
                "::text NOT IN (SELECT v.code_value FROM std_code_value v JOIN std_code_directory d ON d.code_type_id = v.code_type_id WHERE d.code_type_code = '" +
                codeSetEscaped +
                "' OR d.code_type_id = '" +
                codeSetEscaped +
                "'))"
            );
        }
        if (failureConditions.isEmpty()) {
            failureConditions.add(quotedCol + " IS NULL");
        }
        String whereClause = String.join(" OR ", failureConditions);
        return "SELECT count(*) AS total_count, count(*) FILTER (WHERE " + whereClause + ") AS failed_count FROM " + tableRef;
    }

    private String serializeDefinition(String sql, DataStandard std, String colName) {
        Map<String, Object> def = new LinkedHashMap<>();
        def.put("sql", sql);
        def.put("column", colName);
        def.put("standardId", std.getId().toString());
        def.put("standardCode", std.getCode());
        def.put("standardVersion", std.getCurrentVersion());
        def.put("nullable", std.getNullable());
        def.put("codeSet", std.getCodeSet());
        def.put("dataType", std.getDataType());
        try {
            return objectMapper.writeValueAsString(def);
        } catch (Exception ex) {
            return "{\"sql\":\"" + sql.replace("\"", "\\\"") + "\"}";
        }
    }

    private String extractColumnName(GovRule rule) {
        if (rule.getLatestVersion() != null) {
            List<GovRuleBinding> bindings = bindingRepo.findByRuleVersionId(rule.getLatestVersion().getId());
            for (GovRuleBinding b : bindings) {
                if (StringUtils.hasText(b.getFieldRefs())) {
                    String first = b.getFieldRefs().split(",")[0].trim();
                    if (SAFE_IDENT.matcher(first).matches()) return first;
                }
            }
            if (StringUtils.hasText(rule.getLatestVersion().getDefinition())) {
                try {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> def = objectMapper.readValue(rule.getLatestVersion().getDefinition(), Map.class);
                    if (def.get("column") != null) {
                        String c = String.valueOf(def.get("column")).trim();
                        if (SAFE_IDENT.matcher(c).matches()) return c;
                    }
                } catch (Exception ignored) {}
            }
        }
        return null;
    }

    private String resolveTableRef(CatalogDataset dataset) {
        String schema = StringUtils.hasText(dataset.getHiveDatabase()) ? dataset.getHiveDatabase().trim() : null;
        String table = StringUtils.hasText(dataset.getHiveTable()) ? dataset.getHiveTable().trim() : dataset.getName();
        if (!StringUtils.hasText(table) || !SAFE_IDENT.matcher(table).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "数据集物理表名不合法：" + table);
        }
        if (schema != null && SAFE_IDENT.matcher(schema).matches()) {
            return "\"" + schema + "\".\"" + table + "\"";
        }
        return "\"" + table + "\"";
    }

    private String buildDescription(DataStandard std, String colName) {
        return "关联数据标准 [" + std.getCode() + "] " + std.getName() + " (" + std.getCurrentVersion() + ")，校验字段 " + colName;
    }

    private static String sanitizeCode(String code) {
        if (!StringUtils.hasText(code)) return "RULE";
        String clean = code.replaceAll("[^A-Za-z0-9_]", "").toUpperCase(Locale.ROOT);
        return clean.length() > 24 ? clean.substring(0, 24) : (clean.isEmpty() ? "RULE" : clean);
    }
}
