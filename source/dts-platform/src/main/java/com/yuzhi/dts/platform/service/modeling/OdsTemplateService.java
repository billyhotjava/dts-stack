package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository;
import com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository.StoredTemplate;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentity;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.ColumnChange;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateColumn;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateDiff;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateRevisionView;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateView;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.ParsedType;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.UpsertCommand;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.UpsertResult;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class OdsTemplateService {

    private static final Pattern ALIAS_CONFIG = Pattern.compile("\\balias\\s*=\\s*['\"]([A-Za-z_][A-Za-z0-9_]*)['\"]");
    private static final Pattern SCHEMA_CONFIG = Pattern.compile("\\bschema\\s*=\\s*['\"]([A-Za-z_][A-Za-z0-9_]*)['\"]");
    private static final Pattern PK_CONFIG = Pattern.compile("\\bdts_primary_keys\\s*=\\s*\\[([^]]*)]");
    private static final Pattern QUOTED = Pattern.compile("['\"]([^'\"]+)['\"]");

    private final OdsTemplateRepository repository;
    private final ObjectMapper objectMapper;
    private final String defaultTenantId;
    private DbtConfigService dbtConfigService;

    @Autowired
    public OdsTemplateService(
        OdsTemplateRepository repository,
        ObjectMapper objectMapper,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String defaultTenantId
    ) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.defaultTenantId = StringUtils.hasText(defaultTenantId) ? defaultTenantId.trim() : "default";
    }

    @Autowired(required = false)
    void setDbtConfigService(DbtConfigService dbtConfigService) {
        this.dbtConfigService = dbtConfigService;
    }

    @Transactional(readOnly = true)
    public List<OdsTemplateView> listForCurrentUser(String keyword, UUID domainId, String packageKey) {
        AccessScope scope = resolveCurrentUserScope();
        return repository.list(defaultTenantId, keyword, domainId, packageKey, scope.globalAccess(), scope.deptCode());
    }

    @Transactional(readOnly = true)
    public OdsTemplateView getForCurrentUser(String idOrCode) {
        StoredTemplate stored = repository.findByCodeOrTableName(defaultTenantId, idOrCode)
            .orElseThrow(() -> notFound(idOrCode));
        AccessScope scope = resolveCurrentUserScope();
        if (!scope.globalAccess() && !repository.canDepartmentRead(defaultTenantId, stored.view(), scope.deptCode())) {
            throw notFound(idOrCode);
        }
        return stored.view();
    }

    @Transactional(readOnly = true)
    public List<OdsTemplateRevisionView> listRevisionsForCurrentUser(String idOrCode) {
        OdsTemplateView view = getForCurrentUser(idOrCode);
        return repository.listRevisions(defaultTenantId, view.id());
    }

    @Transactional(readOnly = true)
    public OdsTemplateDiff diffForCurrentUser(String idOrCode, Integer fromRevision, Integer toRevision) {
        OdsTemplateView view = getForCurrentUser(idOrCode);
        return diffByTemplateId(view.id(), fromRevision, toRevision, view.revision());
    }

    @Transactional(readOnly = true)
    public List<OdsTemplateView> listInternal(String keyword, UUID domainId, String packageKey) {
        return repository.list(defaultTenantId, keyword, domainId, packageKey, true, null);
    }

    @Transactional(readOnly = true)
    public OdsTemplateView getInternal(String codeOrTableName, Integer revision) {
        StoredTemplate stored = repository.findByCodeOrTableName(defaultTenantId, codeOrTableName)
            .orElseThrow(() -> notFound(codeOrTableName));
        if (revision == null || revision == stored.view().revision()) {
            return stored.view();
        }
        OdsTemplateRevisionView rev = repository.findRevision(defaultTenantId, stored.view().id(), revision)
            .orElseThrow(() -> notFound(codeOrTableName + "@" + revision));
        OdsTemplateView base = stored.view();
        return new OdsTemplateView(
            base.id(),
            base.code(),
            base.packageKey(),
            rev.schemaName(),
            rev.tableName(),
            rev.displayName(),
            rev.description(),
            base.domainId(),
            base.domainCode(),
            base.planId(),
            base.ownerDept(),
            rev.revision(),
            rev.columns(),
            rev.primaryKeys(),
            base.tags(),
            rev.sourceOrigin(),
            rev.sourcePackageChecksum(),
            rev.sourcePackageDate(),
            rev.createdAt()
        );
    }

    @Transactional(readOnly = true)
    public OdsTemplateDiff diffInternal(String codeOrTableName, Integer fromRevision, Integer toRevision) {
        StoredTemplate stored = repository.findByCodeOrTableName(defaultTenantId, codeOrTableName)
            .orElseThrow(() -> notFound(codeOrTableName));
        return diffByTemplateId(stored.view().id(), fromRevision, toRevision, stored.view().revision());
    }

    @Transactional(readOnly = true)
    public Map<String, OdsTemplateView> findByTableNames(String tenantId, Set<String> tableNames) {
        String effectiveTenant = StringUtils.hasText(tenantId) ? tenantId : defaultTenantId;
        Map<String, OdsTemplateView> result = new LinkedHashMap<>();
        for (OdsTemplateView view : repository.findByTableNames(effectiveTenant, tableNames)) {
            result.putIfAbsent(view.tableName().toLowerCase(Locale.ROOT), view);
        }
        return result;
    }

    @Transactional
    public UpsertResult upsert(UpsertCommand command) {
        String tenantId = StringUtils.hasText(command.tenantId()) ? command.tenantId().trim() : defaultTenantId;
        String packageKey = normalizePackageKey(command.packageKey());
        String tableName = normalizeIdentifier(command.tableName(), "tableName");
        String schemaName = StringUtils.hasText(command.schemaName())
            ? command.schemaName().trim().toLowerCase(Locale.ROOT)
            : resolveRuntimeDefaultSchema();
        String code = buildTemplateCode(packageKey, tableName);
        String displayName = StringUtils.hasText(command.displayName()) ? command.displayName().trim() : tableName;
        String description = StringUtils.hasText(command.description()) ? command.description().trim() : null;
        List<OdsTemplateColumn> columns = command.columns() == null ? List.of() : List.copyOf(command.columns());
        List<String> primaryKeys = command.primaryKeys() == null ? List.of() : List.copyOf(command.primaryKeys());
        List<String> tags = command.tags() == null ? List.of() : List.copyOf(command.tags());
        String sourceOrigin = StringUtils.hasText(command.sourceOrigin()) ? command.sourceOrigin().trim() : "PACKAGE_IMPORT";
        String checksum = computeContentChecksum(schemaName, tableName, displayName, description, columns, primaryKeys);
        Instant now = Instant.now();

        Optional<StoredTemplate> existingOpt = repository.findByPackageAndTable(tenantId, packageKey, tableName);
        if (existingOpt.isEmpty()) {
            UUID id = UUID.randomUUID();
            repository.insertTemplate(
                id,
                tenantId,
                code,
                packageKey,
                schemaName,
                tableName,
                displayName,
                description,
                command.domainId(),
                command.domainCode(),
                command.planId(),
                command.ownerDept(),
                tags,
                columns,
                primaryKeys,
                1,
                checksum,
                sourceOrigin,
                command.sourcePackageChecksum(),
                command.sourcePackageDate(),
                command.sourceDbtUniqueId(),
                command.actor(),
                now
            );
            repository.insertRevision(
                UUID.randomUUID(),
                tenantId,
                id,
                1,
                checksum,
                schemaName,
                tableName,
                displayName,
                description,
                columns,
                primaryKeys,
                null,
                sourceOrigin,
                command.sourcePackageChecksum(),
                command.sourcePackageDate(),
                command.actor(),
                now
            );
            OdsTemplateView created = repository.findById(tenantId, id).orElseThrow().view();
            return new UpsertResult(created, true, true, null);
        }

        StoredTemplate existing = existingOpt.orElseThrow();
        OdsTemplateView current = existing.view();
        if (checksum.equals(existing.contentChecksum())) {
            return new UpsertResult(current, false, false, new OdsTemplateDiff(
                current.revision(),
                current.revision(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of()
            ));
        }

        int nextRevision = current.revision() + 1;
        OdsTemplateDiff diff = computeDiff(current.revision(), current.columns(), nextRevision, columns);
        repository.updateTemplate(
            current.id(),
            tenantId,
            schemaName,
            displayName,
            description,
            command.domainId(),
            command.domainCode(),
            command.planId(),
            command.ownerDept(),
            tags,
            columns,
            primaryKeys,
            nextRevision,
            checksum,
            sourceOrigin,
            command.sourcePackageChecksum(),
            command.sourcePackageDate(),
            command.sourceDbtUniqueId(),
            command.actor(),
            now
        );
        repository.insertRevision(
            UUID.randomUUID(),
            tenantId,
            current.id(),
            nextRevision,
            checksum,
            schemaName,
            tableName,
            displayName,
            description,
            columns,
            primaryKeys,
            diff,
            sourceOrigin,
            command.sourcePackageChecksum(),
            command.sourcePackageDate(),
            command.actor(),
            now
        );
        OdsTemplateView updated = repository.findById(tenantId, current.id()).orElseThrow().view();
        return new UpsertResult(updated, false, true, diff);
    }

    public UpsertCommand extractCommand(
        String tenantId,
        PackageModel model,
        String packageKey,
        String packageChecksum,
        String packageDate,
        UUID planId,
        UUID domainId,
        String ownerDept,
        String actor
    ) {
        String sql = model.sql() == null ? null : model.sql().effectiveSql();
        Map<String, Object> config = model.config() == null ? Map.of() : model.config();
        String tableName = resolveTableName(model, config, sql);
        String schemaName = resolveSchemaName(config, sql);
        Set<String> primaryKeys = resolvePrimaryKeys(config, sql, model);
        List<OdsTemplateColumn> columns = resolveColumns(model, config, sql, primaryKeys);
        String displayName = model.semantics() != null && StringUtils.hasText(model.semantics().displayName())
            ? model.semantics().displayName().trim()
            : (StringUtils.hasText(model.description()) ? firstLine(model.description()) : tableName);
        String domainCode = model.semantics() == null ? null : model.semantics().domainCode();
        List<String> tags = model.tags() == null ? List.of() : List.copyOf(model.tags());
        return new UpsertCommand(
            tenantId,
            packageKey,
            schemaName,
            tableName,
            displayName,
            model.description(),
            domainId,
            domainCode,
            planId,
            ownerDept,
            columns,
            List.copyOf(primaryKeys),
            tags,
            "PACKAGE_IMPORT",
            packageChecksum,
            packageDate,
            model.dbtUniqueId(),
            actor
        );
    }

    public OdsTemplateDiff previewDiffAgainstStored(
        String tenantId,
        PackageModel model,
        String packageKey,
        UUID planId,
        UUID domainId,
        String ownerDept
    ) {
        UpsertCommand cmd = extractCommand(tenantId, model, packageKey, null, null, planId, domainId, ownerDept, "preview");
        Optional<StoredTemplate> existing = repository.findByPackageAndTable(
            StringUtils.hasText(tenantId) ? tenantId : defaultTenantId,
            normalizePackageKey(packageKey),
            cmd.tableName()
        );
        if (existing.isEmpty()) {
            return new OdsTemplateDiff(0, 1, cmd.columns(), List.of(), List.of(), List.of(), List.of());
        }
        OdsTemplateView current = existing.orElseThrow().view();
        String nextChecksum = computeContentChecksum(
            cmd.schemaName(),
            cmd.tableName(),
            cmd.displayName(),
            cmd.description(),
            cmd.columns(),
            cmd.primaryKeys()
        );
        if (nextChecksum.equals(existing.orElseThrow().contentChecksum())) {
            return new OdsTemplateDiff(current.revision(), current.revision(), List.of(), List.of(), List.of(), List.of(), List.of());
        }
        return computeDiff(current.revision(), current.columns(), current.revision() + 1, cmd.columns());
    }

    public static OdsTemplateDiff computeDiff(
        int fromRevision,
        List<OdsTemplateColumn> beforeColumns,
        int toRevision,
        List<OdsTemplateColumn> afterColumns
    ) {
        Map<String, OdsTemplateColumn> beforeMap = new LinkedHashMap<>();
        if (beforeColumns != null) {
            for (OdsTemplateColumn col : beforeColumns) {
                if (col != null && StringUtils.hasText(col.name())) {
                    beforeMap.put(col.name().toLowerCase(Locale.ROOT), col);
                }
            }
        }
        Map<String, OdsTemplateColumn> afterMap = new LinkedHashMap<>();
        if (afterColumns != null) {
            for (OdsTemplateColumn col : afterColumns) {
                if (col != null && StringUtils.hasText(col.name())) {
                    afterMap.put(col.name().toLowerCase(Locale.ROOT), col);
                }
            }
        }
        List<OdsTemplateColumn> added = new ArrayList<>();
        List<ColumnChange> widened = new ArrayList<>();
        List<OdsTemplateColumn> removed = new ArrayList<>();
        List<ColumnChange> narrowed = new ArrayList<>();
        List<ColumnChange> other = new ArrayList<>();

        for (Map.Entry<String, OdsTemplateColumn> entry : afterMap.entrySet()) {
            OdsTemplateColumn before = beforeMap.get(entry.getKey());
            OdsTemplateColumn after = entry.getValue();
            if (before == null) {
                added.add(after);
                continue;
            }
            boolean typeSame = canonicalTypeForCompare(before.dataType()).equals(canonicalTypeForCompare(after.dataType()));
            boolean nullableSame = before.nullable() == after.nullable();
            if (typeSame && nullableSame) {
                continue;
            }
            if (!typeSame) {
                if (isTypeWidened(before.dataType(), after.dataType())) {
                    widened.add(new ColumnChange(after.name(), before.dataType(), after.dataType(), before.nullable(), after.nullable(), "WIDENED"));
                } else if (isTypeWidened(after.dataType(), before.dataType())) {
                    narrowed.add(new ColumnChange(after.name(), before.dataType(), after.dataType(), before.nullable(), after.nullable(), "NARROWED"));
                } else {
                    narrowed.add(new ColumnChange(after.name(), before.dataType(), after.dataType(), before.nullable(), after.nullable(), "INCOMPATIBLE_TYPE"));
                }
            } else if (!before.nullable() && after.nullable()) {
                widened.add(new ColumnChange(after.name(), before.dataType(), after.dataType(), before.nullable(), after.nullable(), "NULLABLE_WIDENED"));
            } else if (before.nullable() && !after.nullable()) {
                narrowed.add(new ColumnChange(after.name(), before.dataType(), after.dataType(), before.nullable(), after.nullable(), "NULLABLE_NARROWED"));
            } else {
                other.add(new ColumnChange(after.name(), before.dataType(), after.dataType(), before.nullable(), after.nullable(), "MODIFIED"));
            }
        }
        for (Map.Entry<String, OdsTemplateColumn> entry : beforeMap.entrySet()) {
            if (!afterMap.containsKey(entry.getKey())) {
                removed.add(entry.getValue());
            }
        }
        return new OdsTemplateDiff(fromRevision, toRevision, added, widened, removed, narrowed, other);
    }

    /**
     * Checks whether {@code targetType} is compatible with or strictly wider than {@code sourceType}.
     * Used for both template revision diffing and downstream physical-table compatibility checks.
     */
    public static boolean isTypeCompatibleOrWider(String expectedType, String actualType) {
        String e = canonicalTypeForCompare(expectedType);
        String a = canonicalTypeForCompare(actualType);
        if (e.equals(a)) {
            return true;
        }
        return isTypeWidened(e, a);
    }

    public static boolean isTypeWidened(String fromRaw, String toRaw) {
        String from = canonicalTypeForCompare(fromRaw);
        String to = canonicalTypeForCompare(toRaw);
        if (from.equals(to)) {
            return false;
        }
        // Any character type widened to text or longer varchar
        if (isStringType(from) && "text".equals(to)) {
            return true;
        }
        if (isStringType(from) && isStringType(to)) {
            ParsedType pFrom = OdsTemplateContract.parseType(from);
            ParsedType pTo = OdsTemplateContract.parseType(to);
            if (pTo.length() == null) {
                return true;
            }
            if (pFrom.length() != null && pTo.length() > pFrom.length()) {
                return true;
            }
        }
        // Integer widening: smallint -> integer -> bigint -> numeric / double precision / text
        int fromIntRank = integerRank(from);
        int toIntRank = integerRank(to);
        if (fromIntRank > 0 && toIntRank > fromIntRank) {
            return true;
        }
        if (fromIntRank > 0 && (to.startsWith("numeric") || to.equals("double precision") || "text".equals(to))) {
            return true;
        }
        // Floating widening
        if ("real".equals(from) && ("double precision".equals(to) || to.startsWith("numeric"))) {
            return true;
        }
        // Numeric precision/scale widening
        if (from.startsWith("numeric") && to.startsWith("numeric")) {
            ParsedType pFrom = OdsTemplateContract.parseType(from);
            ParsedType pTo = OdsTemplateContract.parseType(to);
            if (pTo.precision() == null) {
                return true;
            }
            if (pFrom.precision() != null && pTo.precision() != null) {
                int sFrom = pFrom.scale() == null ? 0 : pFrom.scale();
                int sTo = pTo.scale() == null ? 0 : pTo.scale();
                int intFrom = pFrom.precision() - sFrom;
                int intTo = pTo.precision() - sTo;
                return intTo >= intFrom && sTo >= sFrom && (pTo.precision() > pFrom.precision() || sTo > sFrom);
            }
        }
        // Date/time widening
        if ("date".equals(from) && (to.startsWith("timestamp"))) {
            return true;
        }
        if ("timestamp without time zone".equals(from) && "timestamp with time zone".equals(to)) {
            return true;
        }
        return false;
    }

    public static String canonicalTypeForCompare(String raw) {
        if (raw == null || raw.isBlank()) {
            return "text";
        }
        String s = raw.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (s.equals("int") || s.equals("int4")) return "integer";
        if (s.equals("int2")) return "smallint";
        if (s.equals("int8")) return "bigint";
        if (s.equals("bool")) return "boolean";
        if (s.equals("float4")) return "real";
        if (s.equals("float8") || s.equals("double")) return "double precision";
        if (s.equals("timestamp")) return "timestamp without time zone";
        if (s.equals("timestamptz")) return "timestamp with time zone";
        if (s.startsWith("character varying")) {
            return s.replaceFirst("^character varying", "varchar");
        }
        if (s.startsWith("decimal")) {
            return s.replaceFirst("^decimal", "numeric");
        }
        if (s.equals("varchar") || s.equals("string")) {
            return "text";
        }
        return s;
    }

    private static boolean isStringType(String canonical) {
        return "text".equals(canonical) || canonical.startsWith("varchar") || canonical.startsWith("char");
    }

    private static int integerRank(String canonical) {
        return switch (canonical) {
            case "smallint" -> 1;
            case "integer" -> 2;
            case "bigint" -> 3;
            default -> 0;
        };
    }

    private OdsTemplateDiff diffByTemplateId(UUID templateId, Integer fromRevision, Integer toRevision, int latestRevision) {
        int to = toRevision == null ? latestRevision : toRevision;
        int from = fromRevision == null ? Math.max(1, to - 1) : fromRevision;
        OdsTemplateRevisionView fromRev = repository.findRevision(defaultTenantId, templateId, from)
            .orElseThrow(() -> notFound(templateId + "@" + from));
        OdsTemplateRevisionView toRev = repository.findRevision(defaultTenantId, templateId, to)
            .orElseThrow(() -> notFound(templateId + "@" + to));
        return computeDiff(from, fromRev.columns(), to, toRev.columns());
    }

    private String resolveRuntimeDefaultSchema() {
        if (dbtConfigService != null) {
            try {
                var cfg = dbtConfigService.loadRuntimeConfig();
                if (cfg != null && StringUtils.hasText(cfg.schema())) {
                    return cfg.schema().trim().toLowerCase(Locale.ROOT);
                }
            } catch (RuntimeException ignored) {}
        }
        return "public";
    }

    private String resolveTableName(PackageModel model, Map<String, Object> config, String sql) {
        if (config.get("alias") instanceof String alias && StringUtils.hasText(alias)) {
            return alias.trim().toLowerCase(Locale.ROOT);
        }
        if (StringUtils.hasText(sql)) {
            Matcher m = ALIAS_CONFIG.matcher(sql);
            if (m.find()) {
                return m.group(1).trim().toLowerCase(Locale.ROOT);
            }
        }
        return normalizeIdentifier(model.name(), "tableName");
    }

    private String resolveSchemaName(Map<String, Object> config, String sql) {
        if (config.get("schema") instanceof String schema && StringUtils.hasText(schema)) {
            return schema.trim().toLowerCase(Locale.ROOT);
        }
        if (StringUtils.hasText(sql)) {
            Matcher m = SCHEMA_CONFIG.matcher(sql);
            if (m.find()) {
                return m.group(1).trim().toLowerCase(Locale.ROOT);
            }
        }
        return resolveRuntimeDefaultSchema();
    }

    private Set<String> resolvePrimaryKeys(Map<String, Object> config, String sql, PackageModel model) {
        Set<String> keys = new LinkedHashSet<>();
        if (config.get("dts_primary_keys") instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && StringUtils.hasText(String.valueOf(item))) {
                    keys.add(String.valueOf(item).trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        if (keys.isEmpty() && StringUtils.hasText(sql)) {
            Matcher m = PK_CONFIG.matcher(sql);
            if (m.find()) {
                Matcher q = QUOTED.matcher(m.group(1));
                while (q.find()) {
                    keys.add(q.group(1).trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        if (keys.isEmpty() && model.semantics() != null && model.semantics().grain() != null && model.semantics().grain().keys() != null) {
            for (String k : model.semantics().grain().keys()) {
                if (StringUtils.hasText(k)) {
                    keys.add(k.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        return keys;
    }

    private List<OdsTemplateColumn> resolveColumns(
        PackageModel model,
        Map<String, Object> config,
        String sql,
        Set<String> primaryKeys
    ) {
        Map<String, ModelPackageContract.Column> ymlColumns = new LinkedHashMap<>();
        if (model.columns() != null) {
            for (ModelPackageContract.Column c : model.columns()) {
                if (c != null && StringUtils.hasText(c.name())) {
                    ymlColumns.put(c.name().trim().toLowerCase(Locale.ROOT), c);
                }
            }
        }

        List<Map<String, Object>> declared = extractDeclaredDtsColumns(config, sql);
        List<OdsTemplateColumn> result = new ArrayList<>();
        if (!declared.isEmpty()) {
            for (Map<String, Object> col : declared) {
                String name = String.valueOf(col.getOrDefault("name", "")).trim().toLowerCase(Locale.ROOT);
                if (name.isEmpty()) continue;
                ModelPackageContract.Column yml = ymlColumns.get(name);
                String dataType = col.get("data_type") != null
                    ? String.valueOf(col.get("data_type"))
                    : (yml != null && StringUtils.hasText(yml.dataType()) ? yml.dataType() : "text");
                boolean nullable = !Boolean.FALSE.equals(col.get("nullable"));
                boolean identity = Boolean.TRUE.equals(col.get("identity"));
                boolean pk = primaryKeys.contains(name) || identity;
                if (pk) nullable = false;
                String defaultValue = col.get("default") == null ? null : String.valueOf(col.get("default"));
                String description = yml == null ? null : yml.description();
                String label = StringUtils.hasText(description) ? firstLine(description) : name;
                result.add(OdsTemplateColumn.of(name, label, dataType, nullable, pk, identity, defaultValue, description));
            }
            return List.copyOf(result);
        }

        if (model.columns() != null) {
            for (ModelPackageContract.Column c : model.columns()) {
                if (c == null || !StringUtils.hasText(c.name())) continue;
                String name = c.name().trim().toLowerCase(Locale.ROOT);
                boolean notNull = c.tests() != null && c.tests().stream().anyMatch(t -> "not_null".equals(t) || (t != null && t.startsWith("not_null_")));
                boolean pk = primaryKeys.contains(name) || "KEY".equalsIgnoreCase(c.role());
                String desc = c.description();
                String label = StringUtils.hasText(desc) ? firstLine(desc) : name;
                result.add(OdsTemplateColumn.of(name, label, c.dataType(), !notNull && !pk, pk, false, null, desc));
            }
        }
        return List.copyOf(result);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> extractDeclaredDtsColumns(Map<String, Object> config, String sql) {
        if (config != null && config.get("dts_columns") instanceof List<?> rawList && !rawList.isEmpty()) {
            List<Map<String, Object>> list = new ArrayList<>();
            for (Object item : rawList) {
                if (item instanceof Map<?, ?> map) {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    map.forEach((k, v) -> {
                        if (k != null) entry.put(String.valueOf(k), v);
                    });
                    list.add(entry);
                }
            }
            if (!list.isEmpty()) return list;
        }
        if (StringUtils.hasText(sql) && sql.contains("dts_columns")) {
            try {
                return OdsDeclaredColumns.fromModelSql(sql);
            } catch (IllegalArgumentException ignored) {}
        }
        return List.of();
    }

    private String computeContentChecksum(
        String schemaName,
        String tableName,
        String displayName,
        String description,
        List<OdsTemplateColumn> columns,
        List<String> primaryKeys
    ) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("schemaName", schemaName);
        canonical.put("tableName", tableName);
        canonical.put("displayName", displayName);
        canonical.put("description", description);
        canonical.put("columns", columns);
        canonical.put("primaryKeys", primaryKeys);
        try {
            return ModelPackageChecksum.sha256Text(objectMapper.writeValueAsString(canonical));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to hash ODS template content", ex);
        }
    }

    private AccessScope resolveCurrentUserScope() {
        var modelingUser = ModelingIdentity.optional();
        if (modelingUser.isPresent()) {
            var user = modelingUser.orElseThrow();
            return new AccessScope(ModelingIdentity.institute(user), user.deptCode());
        }
        boolean global = SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES);
        String dept = SecurityUtils.getCurrentUserDept().orElse(null);
        return new AccessScope(global, dept);
    }

    private record AccessScope(boolean globalAccess, String deptCode) {}

    private static String buildTemplateCode(String packageKey, String tableName) {
        if (!StringUtils.hasText(packageKey) || "default".equalsIgnoreCase(packageKey)) {
            return tableName;
        }
        return packageKey + ":" + tableName;
    }

    private static String normalizePackageKey(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "default";
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String normalizeIdentifier(String raw, String field) {
        if (!StringUtils.hasText(raw)) {
            throw new ModelSpecException("ODS_TEMPLATE_INVALID", field + " 不能为空", ModelSpecException.Kind.BAD_REQUEST);
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String firstLine(String text) {
        if (text == null) return null;
        String trimmed = text.trim();
        int idx = trimmed.indexOf('\n');
        String line = idx >= 0 ? trimmed.substring(0, idx).trim() : trimmed;
        return line.length() > 120 ? line.substring(0, 120) : line;
    }

    private static ModelSpecException notFound(String key) {
        return new ModelSpecException("ODS_TEMPLATE_NOT_FOUND", "ODS 模板不存在或无权访问: " + key, ModelSpecException.Kind.NOT_FOUND);
    }
}
