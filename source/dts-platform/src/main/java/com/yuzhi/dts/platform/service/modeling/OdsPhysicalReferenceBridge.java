package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.util.StringUtils;

/**
 * Renders read-only dbt ephemeral bridge nodes for ODS physical tables (F3/S16/T02).
 * Downstream {@code stg_*.sql} keeps {@code {{ ref('ods_xxx') }}} and its checksum untouched;
 * at dbt project assembly time this bridge redirects the ref to {@code "<schema>"."<tableName>"}
 * in the runtime target data lake without issuing any DDL on the ODS table.
 */
public final class OdsPhysicalReferenceBridge {

    public static final String BRIDGE_DIR = "models/.dts-ods-bridges/";
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,62}$");
    private static final Pattern BRIDGE_SQL_PATTERN = Pattern.compile(
        "^\\{\\{\\s*config\\(materialized='ephemeral',\\s*tags=\\['dts-ods-bridge']\\)\\s*}}\\s*"
            + "SELECT\\s+\\*\\s+FROM\\s+\"([A-Za-z_][A-Za-z0-9_]{0,62})\"\\.\"([A-Za-z_][A-Za-z0-9_]{0,62})\"\\s*$",
        Pattern.CASE_INSENSITIVE
    );

    private OdsPhysicalReferenceBridge() {}

    public record BridgeTarget(String schemaName, String tableName) {
        public BridgeTarget {
            schemaName = validateIdentifier(StringUtils.hasText(schemaName) ? schemaName : "public", "schemaName");
            tableName = validateIdentifier(tableName, "tableName");
        }

        public String qualifiedName() {
            return schemaName + "." + tableName;
        }
    }

    public static String bridgePath(String tableName) {
        String normalized = validateIdentifier(tableName, "tableName");
        return BRIDGE_DIR + normalized + ".sql";
    }

    public static String renderSql(String schemaName, String tableName) {
        BridgeTarget target = new BridgeTarget(schemaName, tableName);
        return "{{ config(materialized='ephemeral', tags=['dts-ods-bridge']) }}\n"
            + "SELECT * FROM \"" + target.schemaName() + "\".\"" + target.tableName() + "\"\n";
    }

    public static CandidateArtifact renderArtifact(String schemaName, String tableName) {
        BridgeTarget target = new BridgeTarget(schemaName, tableName);
        String sql = renderSql(target.schemaName(), target.tableName());
        return new CandidateArtifact(
            bridgePath(target.tableName()),
            ModelPackageChecksum.sha256Text(sql),
            sql,
            "EPHEMERAL",
            "ephemeral"
        );
    }

    public static boolean isBridgePath(String path) {
        return path != null && path.replace('\\', '/').startsWith(BRIDGE_DIR) && path.endsWith(".sql");
    }

    /** Reads the ODS refs from the already checksum-verified deployment project. */
    static Map<String, String> deployedTargets(Path project) {
        Path directory = project.resolve(BRIDGE_DIR);
        if (Files.notExists(directory)) return Map.of();
        try (var files = Files.list(directory)) {
            Map<String, String> targets = new TreeMap<>();
            for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".sql")).toList()) {
                String filename = file.getFileName().toString();
                String target = extractVerifiedPhysicalTarget(BRIDGE_DIR + filename, Files.readString(file));
                if (target == null) {
                    throw new ModelSpecException("MODEL_RUN_ODS_BRIDGE_INVALID", "已部署任务的 ODS 来源定义无效",
                        ModelSpecException.Kind.CONFLICT);
                }
                targets.put(filename.substring(0, filename.length() - 4), target);
            }
            return java.util.Collections.unmodifiableMap(targets);
        } catch (IOException failure) {
            var error = new ModelSpecException("MODEL_RUN_ODS_BRIDGE_UNAVAILABLE", "无法读取已部署任务的 ODS 来源定义",
                ModelSpecException.Kind.CONFLICT);
            error.initCause(failure);
            throw error;
        }
    }

    /**
     * Parses a server-generated bridge SQL artifact and returns its canonical {@code schema.table} target,
     * or {@code null} if the artifact does not strictly match the generated bridge template.
     */
    public static String extractVerifiedPhysicalTarget(String path, String sql) {
        if (!isBridgePath(path) || !StringUtils.hasText(sql)) {
            return null;
        }
        Matcher matcher = BRIDGE_SQL_PATTERN.matcher(sql.trim());
        if (!matcher.matches()) {
            return null;
        }
        String schema = matcher.group(1).toLowerCase(Locale.ROOT);
        String table = matcher.group(2).toLowerCase(Locale.ROOT);
        String expectedPath = bridgePath(table);
        if (!expectedPath.equalsIgnoreCase(path.replace('\\', '/'))) {
            return null;
        }
        return schema + "." + table;
    }

    public static String validateIdentifier(String raw, String field) {
        if (!StringUtils.hasText(raw)) {
            throw new IllegalArgumentException("Invalid ODS bridge " + field);
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (!SAFE_IDENTIFIER.matcher(normalized).matches()) {
            throw new IllegalArgumentException("Invalid ODS bridge " + field + ": " + raw);
        }
        return normalized;
    }
}
