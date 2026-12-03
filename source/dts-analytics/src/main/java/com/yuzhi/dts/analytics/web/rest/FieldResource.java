package com.yuzhi.dts.analytics.web.rest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsDatabase;
import com.yuzhi.dts.analytics.domain.AnalyticsField;
import com.yuzhi.dts.analytics.domain.AnalyticsTable;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsDatabaseRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsFieldRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsTableRepository;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.ExternalDatabaseDataSourceRegistry;
import com.yuzhi.dts.analytics.service.PlatformPermissionClient;
import com.yuzhi.dts.analytics.service.ScreenComplianceService;
import com.yuzhi.dts.analytics.service.SqlDialectHelper;
import com.yuzhi.dts.analytics.web.support.MetabaseAuth;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.Nullable;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/field")
public class FieldResource {

    private static final DateTimeFormatter METABASE_TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS");
    private static final long JS_SAFE_INTEGER_MAX = 9_007_199_254_740_991L;

    private final AnalyticsSessionService sessionService;
    private final AnalyticsFieldRepository fieldRepository;
    private final AnalyticsTableRepository tableRepository;
    private final ExternalDatabaseDataSourceRegistry dataSourceRegistry;
    private final ObjectMapper objectMapper;
    private final PlatformPermissionClient platformPermissionClient;
    private final AnalyticsDatabaseRepository databaseRepository;
    private final ScreenComplianceService screenComplianceService;
    private final boolean platformSourceEnabled;

    public FieldResource(
            AnalyticsSessionService sessionService,
            AnalyticsFieldRepository fieldRepository,
            AnalyticsTableRepository tableRepository,
            ExternalDatabaseDataSourceRegistry dataSourceRegistry,
            ObjectMapper objectMapper) {
        this(
                sessionService,
                fieldRepository,
                tableRepository,
                dataSourceRegistry,
                objectMapper,
                null,
                null,
                null,
                false);
    }

    @Autowired
    public FieldResource(
            AnalyticsSessionService sessionService,
            AnalyticsFieldRepository fieldRepository,
            AnalyticsTableRepository tableRepository,
            ExternalDatabaseDataSourceRegistry dataSourceRegistry,
            ObjectMapper objectMapper,
            @Nullable PlatformPermissionClient platformPermissionClient,
            @Nullable AnalyticsDatabaseRepository databaseRepository,
            @Nullable ScreenComplianceService screenComplianceService,
            @Value("${dts.analytics.screen-permission.platform-source-enabled:true}") boolean platformSourceEnabled) {
        this.sessionService = sessionService;
        this.fieldRepository = fieldRepository;
        this.tableRepository = tableRepository;
        this.dataSourceRegistry = dataSourceRegistry;
        this.objectMapper = objectMapper;
        this.platformPermissionClient = platformPermissionClient;
        this.databaseRepository = databaseRepository;
        this.screenComplianceService = screenComplianceService;
        this.platformSourceEnabled = platformSourceEnabled;
    }

    @GetMapping(path = "/{fieldId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> get(@PathVariable("fieldId") long fieldId, HttpServletRequest request) {
        Optional<ResponseEntity<String>> auth = MetabaseAuth.requireUser(sessionService, request);
        if (auth.isPresent()) {
            return auth.get();
        }
        return fieldRepository.findById(fieldId).<ResponseEntity<?>>map(field -> ResponseEntity.ok(toField(field))).orElseGet(
                () -> ResponseEntity.notFound().build());
    }

    @PutMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> update(@PathVariable("id") long id, @RequestBody Map<String, Object> body, HttpServletRequest request) {
        Optional<ResponseEntity<String>> auth = MetabaseAuth.requireSuperuser(sessionService, request);
        if (auth.isPresent()) {
            return auth.get();
        }
        Optional<AnalyticsField> fieldOpt = fieldRepository.findById(id);
        if (fieldOpt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        AnalyticsField field = fieldOpt.get();
        if (body != null) {
            Object displayName = body.get("display_name");
            if (displayName instanceof String s) {
                field.setDisplayName(s);
            }
            Object semanticType = body.get("semantic_type");
            if (semanticType instanceof String s) {
                field.setSemanticType(s);
            }
            Object visibilityType = body.get("visibility_type");
            if (visibilityType instanceof String s) {
                field.setVisibilityType(s);
            }
            Object active = body.get("active");
            if (active instanceof Boolean b) {
                field.setActive(b);
            }
            fieldRepository.save(field);
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping(path = "/{fieldId}/values", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> values(@PathVariable("fieldId") long fieldId, HttpServletRequest request) {
        Optional<AnalyticsUser> userOpt = MetabaseAuth.currentUser(sessionService, request);
        if (userOpt.isEmpty()) {
            return ResponseEntity.status(401).contentType(MediaType.TEXT_PLAIN).body("Unauthenticated");
        }
        AnalyticsField field = fieldRepository.findById(fieldId).orElse(null);
        if (field == null) {
            return ResponseEntity.notFound().build();
        }
        AnalyticsTable table = tableRepository.findById(field.getTableId()).orElse(null);
        if (table == null || table.getDatabaseId() == null || !table.getDatabaseId().equals(field.getDatabaseId())) {
            return ResponseEntity.notFound().build();
        }

        AnalyticsDatabase database = databaseRepository == null
                ? null
                : databaseRepository.findById(field.getDatabaseId()).orElse(null);
        String engine = database == null ? null : database.getEngine();

        List<String> rlsPredicates = List.of();
        String maskingStrategy = null;
        if (platformSourceEnabled) {
            String username = resolveUsername(request, userOpt.get());
            if (platformPermissionClient == null || username == null) {
                return ResponseEntity.status(403)
                        .body(Map.of("error", "Access denied by platform dataset policy"));
            }
            PlatformContext platformContext = PlatformContext.from(request);
            UUID platformSourceId = database == null ? null : database.getPlatformDataSourceId();
            PlatformPermissionClient.SourcePolicy policy = pullPolicyForTable(
                    username,
                    platformContext,
                    platformSourceId,
                    table.getSchemaName(),
                    table.getName());
            if (policy == null || !policy.authorized()) {
                return ResponseEntity.status(403)
                        .body(Map.of("error", "Access denied by platform dataset policy"));
            }
            if (!policy.bypassed() && policy.applyRls() && !policy.predicates().isEmpty()) {
                List<String> safePredicates = new ArrayList<>();
                for (String predicate : policy.predicates()) {
                    if (predicate == null || predicate.isBlank()) {
                        continue;
                    }
                    String safe = sanitizePredicate(predicate);
                    if (safe == null) {
                        return ResponseEntity.status(403)
                                .body(Map.of("error", "Unsafe RLS predicate rejected"));
                    }
                    safePredicates.add(safe);
                }
                rlsPredicates = safePredicates;
            }
            maskingStrategy = ScreenComplianceService.resolvePlatformStrategy(
                    policy, field.getName(), field.getDisplayName());
            if ("NULL".equals(maskingStrategy)) {
                return ResponseEntity.ok(Map.of("field_id", fieldId, "values", List.of(), "has_more_values", false));
            }
        }

        int limit = 1000;
        LinkedHashSet<Object> distinctValues = new LinkedHashSet<>();
        boolean hasMore = false;

        String column = quoteIdentifier(field.getName());
        String from = qualifyTable(table.getSchemaName(), table.getName());
        StringBuilder sqlBuilder = new StringBuilder();
        sqlBuilder.append("SELECT DISTINCT ").append(column).append(" AS val FROM ").append(from)
                .append(" WHERE ").append(column).append(" IS NOT NULL");
        if (!rlsPredicates.isEmpty()) {
            sqlBuilder.append(" AND (").append(String.join(") AND (", rlsPredicates)).append(")");
        }
        sqlBuilder.append(" ORDER BY 1");
        String sql = SqlDialectHelper.applyLimit(sqlBuilder.toString(), engine, limit + 1, 0, true);

        try (Connection connection = dataSourceRegistry.get(field.getDatabaseId()).getConnection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    Object normalized = normalizeValue(rs.getObject(1));
                    Object effective = maskingStrategy == null
                            ? normalized
                            : (screenComplianceService != null
                                    ? screenComplianceService.applyPlatformStrategy(normalized, maskingStrategy)
                                    : ScreenComplianceService.maskPlatformValue(normalized, maskingStrategy));
                    if (maskingStrategy != null && effective == null) {
                        continue;
                    }
                    distinctValues.add(effective);
                    if (distinctValues.size() > limit) {
                        hasMore = true;
                        break;
                    }
                }
            }
        } catch (SQLException e) {
            return ResponseEntity.accepted().body(Map.of("error", "Error loading field values: " + e.getMessage()));
        }

        List<Object> values = new ArrayList<>(distinctValues);
        if (values.size() > limit) {
            values = new ArrayList<>(values.subList(0, limit));
        }

        return ResponseEntity.ok(Map.of("field_id", fieldId, "values", values, "has_more_values", hasMore));
    }

    @PostMapping(path = "/{fieldId}/values", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> valuesUpdate(@PathVariable("fieldId") long fieldId, @RequestBody Object ignored, HttpServletRequest request) {
        Optional<ResponseEntity<String>> auth = MetabaseAuth.requireSuperuser(sessionService, request);
        if (auth.isPresent()) {
            return auth.get();
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping(path = "/{fieldId}/dimension", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> updateDimension(@PathVariable("fieldId") long fieldId, @RequestBody Object ignored, HttpServletRequest request) {
        Optional<ResponseEntity<String>> auth = MetabaseAuth.requireSuperuser(sessionService, request);
        if (auth.isPresent()) {
            return auth.get();
        }
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping(path = "/{fieldId}/dimension")
    public ResponseEntity<?> deleteDimension(@PathVariable("fieldId") long fieldId, HttpServletRequest request) {
        Optional<ResponseEntity<String>> auth = MetabaseAuth.requireSuperuser(sessionService, request);
        if (auth.isPresent()) {
            return auth.get();
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping(path = "/{fieldId}/rescan_values")
    public ResponseEntity<?> rescan(@PathVariable("fieldId") long fieldId, HttpServletRequest request) {
        Optional<ResponseEntity<String>> auth = MetabaseAuth.requireSuperuser(sessionService, request);
        if (auth.isPresent()) {
            return auth.get();
        }
        return ResponseEntity.ok().build();
    }

    @PostMapping(path = "/{fieldId}/discard_values")
    public ResponseEntity<?> discard(@PathVariable("fieldId") long fieldId, HttpServletRequest request) {
        Optional<ResponseEntity<String>> auth = MetabaseAuth.requireSuperuser(sessionService, request);
        if (auth.isPresent()) {
            return auth.get();
        }
        return ResponseEntity.ok().build();
    }

    @GetMapping(path = "/{fieldId}/search/{searchFieldId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> search(
            @PathVariable("fieldId") long fieldId,
            @PathVariable("searchFieldId") long searchFieldId,
            HttpServletRequest request) {
        Optional<ResponseEntity<String>> auth = MetabaseAuth.requireUser(sessionService, request);
        if (auth.isPresent()) {
            return auth.get();
        }
        return ResponseEntity.ok(List.of());
    }

    @GetMapping(path = "/{fieldId}/remapping/{remappedFieldId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> remapping(
            @PathVariable("fieldId") long fieldId,
            @PathVariable("remappedFieldId") long remappedFieldId,
            HttpServletRequest request) {
        Optional<ResponseEntity<String>> auth = MetabaseAuth.requireUser(sessionService, request);
        if (auth.isPresent()) {
            return auth.get();
        }
        return ResponseEntity.ok(new java.util.LinkedHashMap<>());
    }

    private Map<String, Object> toField(AnalyticsField field) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("id", field.getId());
        json.put("name", field.getName());
        json.put("display_name", Optional.ofNullable(field.getDisplayName()).orElse(field.getName()));
        json.put("description", null);
        json.put("table_id", field.getTableId());
        json.put("db_id", field.getDatabaseId());
        json.put("base_type", field.getBaseType());
        json.put("effective_type", Optional.ofNullable(field.getEffectiveType()).orElse(field.getBaseType()));
        json.put("semantic_type", field.getSemanticType());
        json.put("has_field_values", "list");
        json.put("active", field.isActive());
        json.put("position", field.getPosition());
        json.put("visibility_type", Optional.ofNullable(field.getVisibilityType()).orElse("normal"));
        json.put("fingerprint", parseFingerprint(field.getFingerprintJson()));
        json.put("created_at", formatTimestamp(field.getCreatedAt()));
        json.put("updated_at", formatTimestamp(field.getUpdatedAt()));
        return json;
    }

    private Object parseFingerprint(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (IOException ignored) {
            return null;
        }
    }

    private String formatTimestamp(java.time.Instant instant) {
        if (instant == null) {
            return null;
        }
        return METABASE_TIMESTAMP.format(instant.atZone(ZoneId.systemDefault()).toLocalDateTime());
    }

    private PlatformPermissionClient.SourcePolicy pullPolicyForTable(
            String username,
            PlatformContext platformContext,
            @Nullable UUID platformSourceId,
            @Nullable String schema,
            String tableName) {
        if (platformSourceId != null && schema != null && !schema.isBlank()) {
            String canonicalKey = "source:" + platformSourceId
                    + "/schema:" + normalizeAssetSegment(schema)
                    + "/table:" + normalizeAssetSegment(tableName);
            PlatformPermissionClient.SourcePolicy policy = platformPermissionClient.sourceReadPolicy(
                    username,
                    platformContext.roles(),
                    platformContext.dept(),
                    platformContext.classification(),
                    canonicalKey,
                    null);
            if (policy != null && !"NOT_RESOLVED".equals(policy.status())) {
                return policy;
            }
        }
        return platformPermissionClient.sourceReadPolicy(
                username,
                platformContext.roles(),
                platformContext.dept(),
                platformContext.classification(),
                tableName,
                null);
    }

    private static String resolveUsername(HttpServletRequest request, AnalyticsUser user) {
        if (request != null) {
            String headerUser = trimToNull(request.getHeader("X-DTS-User"));
            if (headerUser != null) {
                return headerUser;
            }
        }
        if (user != null) {
            String platformUsername = trimToNull(user.getPlatformUsername());
            if (platformUsername != null) {
                return platformUsername;
            }
            String email = trimToNull(user.getEmail());
            if (email != null) {
                return email;
            }
        }
        return null;
    }

    private static String sanitizePredicate(@Nullable String expression) {
        if (expression == null || expression.isBlank()) {
            return null;
        }
        String trimmed = expression.trim();
        if (trimmed.contains(";") || trimmed.contains("--") || trimmed.contains("/*") || trimmed.contains("*/")) {
            return null;
        }
        return trimmed;
    }

    private static String normalizeAssetSegment(String value) {
        return value.trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_.:-]+", "_")
                .replaceAll("_+", "_")
                .replaceAll("^_+|_+$", "");
    }

    private static String trimToNull(@Nullable String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String qualifyTable(String schema, String name) {
        String tableName = quoteIdentifier(name);
        if (schema == null || schema.isBlank()) {
            return tableName;
        }
        return quoteIdentifier(schema) + "." + tableName;
    }

    private static String quoteIdentifier(String identifier) {
        if (identifier == null) {
            throw new IllegalArgumentException("Identifier cannot be null");
        }
        String escaped = identifier.replace("\"", "\"\"");
        return "\"" + escaped + "\"";
    }

    private static Object normalizeValue(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Integer || raw instanceof Short || raw instanceof Byte) {
            return raw;
        }
        if (raw instanceof Long value) {
            if (Math.abs(value) > JS_SAFE_INTEGER_MAX) {
                return Long.toString(value);
            }
            return value;
        }
        if (raw instanceof BigInteger value) {
            try {
                long asLong = value.longValueExact();
                if (Math.abs(asLong) > JS_SAFE_INTEGER_MAX) {
                    return value.toString();
                }
                return asLong;
            } catch (ArithmeticException ignore) {
                return value.toString();
            }
        }
        if (raw instanceof java.sql.Date date) {
            LocalDate localDate = date.toLocalDate();
            return localDate.toString();
        }
        if (raw instanceof Timestamp timestamp) {
            Instant instant = timestamp.toInstant();
            return java.time.format.DateTimeFormatter.ISO_INSTANT.format(instant);
        }
        if (raw instanceof Time time) {
            return time.toLocalTime().toString();
        }
        if (raw instanceof Boolean) {
            return raw;
        }
        return raw.toString();
    }
}
