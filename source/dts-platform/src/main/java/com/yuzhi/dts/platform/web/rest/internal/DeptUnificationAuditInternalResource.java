package com.yuzhi.dts.platform.web.rest.internal;

import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * F5/S3 read-only cross-service department code unification audit endpoint for {@code dts-platform}.
 *
 * <p>Scans core platform tables strictly read-only to report counts of non-empty department values,
 * residual legacy numeric node-ID patterns, canonical codes, and up to 20 sample legacy values per table.
 * Never mutates any database row.</p>
 */
@RestController
@RequestMapping("/api/internal/dept-unification")
@PreAuthorize(
    "hasAnyAuthority('" +
    AuthoritiesConstants.SERVICE_INTERNAL +
    "', '" +
    AuthoritiesConstants.SYS_ADMIN +
    "', '" +
    AuthoritiesConstants.ADMIN +
    "', '" +
    AuthoritiesConstants.OP_ADMIN +
    "')"
)
public class DeptUnificationAuditInternalResource {

    private static final Logger log = LoggerFactory.getLogger(DeptUnificationAuditInternalResource.class);
    private static final String SERVICE_NAME = "dts-platform";
    private static final int MAX_LEGACY_SAMPLES = 20;
    private static final Pattern LEGACY_NUMERIC_PATTERN = Pattern.compile("^[0-9]{1,18}$");
    private static final Pattern MULTI_VALUE_SPLIT = Pattern.compile("[,;\\s]+");

    private static final List<AuditTarget> AUDIT_TARGETS = List.of(
        new AuditTarget("catalog_dataset", "owner_dept", false),
        new AuditTarget("gov_rule", "owner_dept", false),
        new AuditTarget("bi_report_link", "dept_codes", true),
        new AuditTarget("fill_task", "assignee_dept", false),
        new AuditTarget("fill_form", "owner_dept", false),
        new AuditTarget("asset_ownership", "owner_dept_code", false),
        new AuditTarget("asset_grant", "extra_dept_codes", true),
        new AuditTarget("gov_indicator_definition", "owner_dept", false),
        new AuditTarget("infra_data_source", "owner_dept", false)
    );

    private final JdbcTemplate jdbcTemplate;

    public DeptUnificationAuditInternalResource(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @GetMapping("/audit-summary")
    public ResponseEntity<DeptUnificationAuditSummary> auditSummary() {
        List<TableAuditSummary> tables = new ArrayList<>(AUDIT_TARGETS.size());
        int availableTables = 0;
        long totalNonEmpty = 0L;
        long totalLegacy = 0L;
        long totalCanonical = 0L;

        for (AuditTarget target : AUDIT_TARGETS) {
            TableAuditSummary summary = scanTarget(target);
            tables.add(summary);
            if (summary.tableAvailable()) {
                availableTables++;
            }
            totalNonEmpty += summary.totalNonEmpty();
            totalLegacy += summary.legacyNumericPatternCount();
            totalCanonical += summary.canonicalCount();
        }

        return ResponseEntity.ok(
            new DeptUnificationAuditSummary(
                SERVICE_NAME,
                true,
                Instant.now(),
                AUDIT_TARGETS.size(),
                availableTables,
                totalNonEmpty,
                totalLegacy,
                totalCanonical,
                List.copyOf(tables)
            )
        );
    }

    private TableAuditSummary scanTarget(AuditTarget target) {
        if (!columnExists(target.table(), target.column())) {
            return TableAuditSummary.unavailable(target.table(), target.column(), target.multiValue());
        }
        List<String> rawValues;
        try {
            String sql = "SELECT " + target.column() + " FROM " + target.table() + " WHERE " + target.column() + " IS NOT NULL";
            rawValues = jdbcTemplate.queryForList(sql, String.class);
        } catch (DataAccessException ex) {
            log.debug("Dept unification audit skipped unavailable target {}.{}: {}", target.table(), target.column(), ex.getMessage());
            return TableAuditSummary.unavailable(target.table(), target.column(), target.multiValue());
        }

        long totalNonEmpty = 0L;
        long legacyCount = 0L;
        long canonicalCount = 0L;
        Set<String> legacySamples = new LinkedHashSet<>();

        for (String raw : rawValues) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            if (!target.multiValue()) {
                String value = raw.trim();
                totalNonEmpty++;
                if (isLegacyNumericPattern(value)) {
                    legacyCount++;
                    if (legacySamples.size() < MAX_LEGACY_SAMPLES) {
                        legacySamples.add(value);
                    }
                } else {
                    canonicalCount++;
                }
            } else {
                List<String> tokens = parseMultiValues(raw);
                if (tokens.isEmpty()) {
                    continue;
                }
                totalNonEmpty++;
                boolean rowHasLegacy = false;
                for (String token : tokens) {
                    if (isLegacyNumericPattern(token)) {
                        rowHasLegacy = true;
                        if (legacySamples.size() < MAX_LEGACY_SAMPLES) {
                            legacySamples.add(token);
                        }
                    }
                }
                if (rowHasLegacy) {
                    legacyCount++;
                } else {
                    canonicalCount++;
                }
            }
        }

        return new TableAuditSummary(
            target.table(),
            target.column(),
            target.multiValue(),
            true,
            totalNonEmpty,
            legacyCount,
            canonicalCount,
            List.copyOf(legacySamples)
        );
    }

    private boolean columnExists(String tableName, String columnName) {
        try {
            Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns WHERE LOWER(table_name) = ? AND LOWER(column_name) = ?",
                Integer.class,
                tableName.toLowerCase(Locale.ROOT),
                columnName.toLowerCase(Locale.ROOT)
            );
            return count != null && count > 0;
        } catch (DataAccessException ex) {
            log.debug("information_schema lookup failed for {}.{}: {}", tableName, columnName, ex.getMessage());
            return true;
        }
    }

    static boolean isLegacyNumericPattern(String value) {
        return value != null && LEGACY_NUMERIC_PATTERN.matcher(value.trim()).matches();
    }

    static List<String> parseMultiValues(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        String cleaned = raw.trim().replace("[", "").replace("]", "").replace("\"", "").replace("'", "");
        if (cleaned.isBlank()) {
            return List.of();
        }
        String[] parts = MULTI_VALUE_SPLIT.split(cleaned);
        List<String> tokens = new ArrayList<>();
        for (String part : parts) {
            String trimmed = part == null ? "" : part.trim();
            if (!trimmed.isEmpty()) {
                tokens.add(trimmed);
            }
        }
        return tokens;
    }

    private record AuditTarget(String table, String column, boolean multiValue) {}

    public record TableAuditSummary(
        String table,
        String column,
        boolean multiValue,
        boolean tableAvailable,
        long totalNonEmpty,
        long legacyNumericPatternCount,
        long canonicalCount,
        List<String> legacySamples
    ) {
        static TableAuditSummary unavailable(String table, String column, boolean multiValue) {
            return new TableAuditSummary(table, column, multiValue, false, 0L, 0L, 0L, List.of());
        }
    }

    public record DeptUnificationAuditSummary(
        String service,
        boolean readOnly,
        Instant scannedAt,
        int totalTables,
        int availableTables,
        long totalNonEmpty,
        long totalLegacyNumericPatternCount,
        long totalCanonicalCount,
        List<TableAuditSummary> tables
    ) {}
}
