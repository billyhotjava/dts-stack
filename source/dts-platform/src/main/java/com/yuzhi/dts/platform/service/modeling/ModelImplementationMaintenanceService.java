package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.util.Collection;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelField;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Who maintains a model's processing logic (S106 F2-T04, sprint-106 Q1 = A).
 *
 * <p>{@code OFFLINE_DBT} models were imported from an offline dbt package: their SQL, field definitions and
 * dependencies change only by re-importing the package, while governance fields stay editable in the
 * platform. An operator may transfer such a model to {@code PLATFORM} maintenance; the transfer is one-way
 * here and audited, and a later re-import of that model surfaces as a conflict instead of overwriting it.
 */
@Service
public class ModelImplementationMaintenanceService {

    public static final String PLATFORM = "PLATFORM";
    public static final String OFFLINE_DBT = "OFFLINE_DBT";
    public static final String TRANSFER_ACTION = "MODELING_MODEL_MAINTENANCE_TRANSFER";
    public static final String RESTORE_ACTION = "MODELING_MODEL_MAINTENANCE_RESTORE";
    private static final int MAX_REASON_LENGTH = 500;

    private final JdbcTemplate jdbcTemplate;
    private final AuditService auditService;
    private final ModelSpecPlanWriteAccessPort writeAccess;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository lifecycle;

    public ModelImplementationMaintenanceService(
        JdbcTemplate jdbcTemplate,
        AuditService auditService,
        ModelSpecPlanWriteAccessPort writeAccess
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditService = auditService;
        this.writeAccess = writeAccess;
    }

    /** {@code PLATFORM} when the model has no implementation yet. */
    @Transactional(readOnly = true)
    public String maintainedBy(String tenantId, UUID modelSpecId) {
        List<String> values = jdbcTemplate.queryForList(
            """
            select maintained_by from modeling_model_implementation
             where tenant_id = ? and model_spec_id = ? and import_reset_id is null
            """,
            String.class,
            tenantId,
            modelSpecId
        );
        return values.contains(OFFLINE_DBT) ? OFFLINE_DBT : PLATFORM;
    }

    /**
     * An imported ODS structure builds its table from the column list in the package SQL, not from the platform
     * fields, so structural field edits in the platform would not reach the table even after a transfer.
     */
    @Transactional(readOnly = true)
    public boolean importedOdsStructure(String tenantId, UUID modelSpecId) {
        if (lifecycle == null) return false;
        return lifecycle.findImplementation(tenantId, modelSpecId)
            .filter(ModelSchemaOnlySupport::isSchemaOnly)
            .filter(implementation -> implementation.inputs().getFirst() instanceof ModelLifecycleContract.GeneratedInput input &&
                "DBT".equals(input.generatorType()))
            .isPresent();
    }

    /** Guards user-initiated changes of processing logic; imports do not pass through here. */
    @Transactional(readOnly = true)
    public void requirePlatformMaintained(String tenantId, UUID modelSpecId) {
        if (OFFLINE_DBT.equals(maintainedBy(tenantId, modelSpecId))) {
            throw new ModelSpecException(
                "MODEL_OFFLINE_MAINTAINED",
                "该模型由离线 dbt 工程维护，加工逻辑请在工程中修改后重新导入；如需在平台内维护，请先执行“转为平台维护”。",
                ModelSpecException.Kind.CONFLICT,
                Map.of("modelSpecId", modelSpecId, "maintainedBy", OFFLINE_DBT)
            );
        }
    }

    /**
     * An offline-maintained model's field names come from its dbt SQL, so adding, removing or renaming a field is a
     * logic change; display names, descriptions, security and other governance attributes of fields stay editable.
     */
    public static void requireSameFieldNames(UUID modelSpecId, Collection<String> current, Collection<String> next) {
        Set<String> before = fieldNames(current);
        Set<String> after = fieldNames(next);
        if (before.equals(after)) return;
        Set<String> added = new TreeSet<>(after);
        added.removeAll(before);
        Set<String> removed = new TreeSet<>(before);
        removed.removeAll(after);
        throw new ModelSpecException(
            "MODEL_OFFLINE_FIELDS_MAINTAINED",
            "该模型由离线 dbt 工程维护，字段的增删与改名请在工程中修改后重新导入；字段的业务名称、说明与密级可在平台内修改。",
            ModelSpecException.Kind.CONFLICT,
            Map.of("modelSpecId", modelSpecId, "maintainedBy", OFFLINE_DBT, "addedFields", added, "removedFields", removed)
        );
    }

    /**
     * Offline SQL owns names, physical types and nullability. Governance metadata and field order
     * remain editable. Use the existing physical type contract so equivalent spellings do not block a save.
     */
    public static void requireSameFieldStructure(UUID modelSpecId, Collection<ModelField> current, Collection<ModelField> next) {
        List<ModelField> before = current == null ? List.of() : current.stream().filter(Objects::nonNull).toList();
        List<ModelField> after = next == null ? List.of() : next.stream().filter(Objects::nonNull).toList();
        requireSameFieldNames(modelSpecId, before.stream().map(ModelField::name).toList(), after.stream().map(ModelField::name).toList());
        requireSameTypes(modelSpecId, before, after, "MODEL_OFFLINE_FIELDS_MAINTAINED",
            "该模型由离线 dbt 工程维护，字段类型与可空性请在工程中修改后重新导入；业务名称与密级仍可在平台内修改。", OFFLINE_DBT);
    }

    /** Same field structure rule for an imported ODS structure, whoever maintains it; see {@link #importedOdsStructure}. */
    public static void requireSameImportedOdsStructure(UUID modelSpecId, Collection<ModelField> current, Collection<ModelField> next) {
        List<ModelField> before = current == null ? List.of() : current.stream().filter(Objects::nonNull).toList();
        List<ModelField> after = next == null ? List.of() : next.stream().filter(Objects::nonNull).toList();
        String message = "该贴源表的表结构来自导入的模型包，在这里增删字段、改名、改类型或改是否可空都不会改变实际表；"
            + "请在模型包中修改后重新导入。字段的业务名称、说明和密级可以在这里修改。";
        Set<String> names = fieldNames(before.stream().map(ModelField::name).toList());
        Set<String> nextNames = fieldNames(after.stream().map(ModelField::name).toList());
        if (!names.equals(nextNames)) {
            Set<String> added = new TreeSet<>(nextNames);
            added.removeAll(names);
            Set<String> removed = new TreeSet<>(names);
            removed.removeAll(nextNames);
            throw new ModelSpecException("MODEL_ODS_STRUCTURE_FROM_PACKAGE", message, ModelSpecException.Kind.CONFLICT,
                Map.of("modelSpecId", modelSpecId, "maintainedBy", PLATFORM, "addedFields", added, "removedFields", removed));
        }
        requireSameTypes(modelSpecId, before, after, "MODEL_ODS_STRUCTURE_FROM_PACKAGE", message, PLATFORM);
    }

    private static void requireSameTypes(
        UUID modelSpecId, List<ModelField> before, List<ModelField> after, String code, String message, String maintainedBy) {
        Map<String, ModelField> byName = new LinkedHashMap<>();
        before.forEach(field -> byName.put(field.name(), field));
        Set<String> typeChanges = new TreeSet<>();
        Set<String> nullabilityChanges = new TreeSet<>();
        for (ModelField field : after) {
            ModelField previous = byName.get(field.name());
            if (previous == null) continue;
            if (!samePhysicalType(previous.dataType(), field.dataType())) typeChanges.add(field.name());
            if (!Objects.equals(previous.nullable(), field.nullable())) nullabilityChanges.add(field.name());
        }
        if (typeChanges.isEmpty() && nullabilityChanges.isEmpty()) return;
        throw new ModelSpecException(
            code,
            message,
            ModelSpecException.Kind.CONFLICT,
            Map.of("modelSpecId", modelSpecId, "maintainedBy", maintainedBy,
                "dataTypeChangedFields", typeChanges, "nullabilityChangedFields", nullabilityChanges)
        );
    }

    private static boolean samePhysicalType(String current, String next) {
        if (ModelFieldPhysicalTypeContract.postgresTypesMatch(current, next)) return true;
        // Existing custom SQL can carry types outside the generated-artifact type vocabulary.
        // Preserve such a type verbatim (apart from case/whitespace), without inventing aliases.
        return Objects.equals(opaqueType(current), opaqueType(next));
    }

    private static String opaqueType(String value) {
        return value == null ? null : value.trim().toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static Set<String> fieldNames(Collection<String> names) {
        return names == null ? Set.of() : names.stream().filter(Objects::nonNull).collect(Collectors.toCollection(TreeSet::new));
    }

    /**
     * S106 F5-T02: a re-import whose conflict the operator resolved with ACCEPT_INCOMING overwrote a model that had been
     * transferred to platform maintenance and returned it to offline maintenance; that reversal is audited.
     */
    public void auditRestoredOffline(String tenantId, String actorId, UUID modelSpecId, String dbtUniqueId, UUID runId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("actor", actorId);
        payload.put("tenantId", tenantId);
        payload.put("modelSpecId", modelSpecId);
        payload.put("dbtUniqueId", dbtUniqueId);
        payload.put("importRunId", runId);
        payload.put("from", PLATFORM);
        payload.put("to", OFFLINE_DBT);
        auditService.auditAction(RESTORE_ACTION, AuditStage.SUCCESS, modelSpecId.toString(), payload);
    }

    /** Lock the active implementation before import writes so a concurrent transfer cannot be overwritten. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void requireImportMaintenance(String tenantId, UUID modelSpecId, String expected) {
        List<String> values = jdbcTemplate.queryForList(
            "select maintained_by from modeling_model_implementation where tenant_id = ? and model_spec_id = ? and import_reset_id is null for update",
            String.class, tenantId, modelSpecId
        );
        if (values.size() != 1 || !java.util.Objects.equals(expected, values.getFirst())) {
            throw new ModelSpecException("MODEL_IMPORT_PREVIEW_STALE", "模型维护方已变化，请重新预览并确认后再应用", ModelSpecException.Kind.CONFLICT);
        }
    }

    /** Called inside the import candidate transaction after its implementation is saved. */
    @Transactional
    public void markOfflineMaintained(String tenantId, UUID modelSpecId) {
        jdbcTemplate.update(
            """
            update modeling_model_implementation set maintained_by = 'OFFLINE_DBT'
             where tenant_id = ? and model_spec_id = ? and import_reset_id is null and maintained_by <> 'OFFLINE_DBT'
            """,
            tenantId,
            modelSpecId
        );
    }

    @Transactional
    public String transferToPlatform(String tenantId, String actorId, UUID modelSpecId, String reason) {
        if (actorId == null || actorId.isBlank()) {
            throw new ModelSpecException("MODEL_SPEC_ACTOR_REQUIRED", "Authenticated actor is required", ModelSpecException.Kind.FORBIDDEN);
        }
        writeAccess.requireEdit(tenantId, modelSpecId, actorId);
        String trimmedReason = reason == null ? "" : reason.trim();
        if (trimmedReason.isEmpty() || trimmedReason.length() > MAX_REASON_LENGTH) {
            throw new ModelSpecException(
                "MODEL_MAINTENANCE_TRANSFER_REASON_REQUIRED",
                "请填写转为平台维护的原因（不超过 500 字）",
                ModelSpecException.Kind.BAD_REQUEST
            );
        }
        int updated = jdbcTemplate.update(
            """
            update modeling_model_implementation set maintained_by = 'PLATFORM'
             where tenant_id = ? and model_spec_id = ? and import_reset_id is null and maintained_by = 'OFFLINE_DBT'
            """,
            tenantId,
            modelSpecId
        );
        if (updated == 0) {
            throw new ModelSpecException(
                "MODEL_MAINTENANCE_TRANSFER_NOT_APPLICABLE",
                "该模型不是离线托管模型，无需转换",
                ModelSpecException.Kind.CONFLICT,
                Map.of("modelSpecId", modelSpecId)
            );
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("actor", actorId);
        payload.put("tenantId", tenantId);
        payload.put("from", OFFLINE_DBT);
        payload.put("to", PLATFORM);
        payload.put("reason", trimmedReason);
        auditService.auditAction(TRANSFER_ACTION, AuditStage.SUCCESS, modelSpecId.toString(), payload);
        return PLATFORM;
    }

    /**
     * Automatically transitions an offline-imported dbt model to platform maintenance when an authorized
     * maintainer commits online processing changes, recording an audit trail so future re-imports surface conflicts.
     */
    @Transactional
    public boolean transferToPlatformIfOffline(String tenantId, String actorId, UUID modelSpecId, String reason) {
        if (actorId == null || actorId.isBlank()) {
            throw new ModelSpecException("MODEL_SPEC_ACTOR_REQUIRED", "Authenticated actor is required", ModelSpecException.Kind.FORBIDDEN);
        }
        writeAccess.requireEdit(tenantId, modelSpecId, actorId);
        int updated = jdbcTemplate.update(
            """
            update modeling_model_implementation set maintained_by = 'PLATFORM'
             where tenant_id = ? and model_spec_id = ? and import_reset_id is null and maintained_by = 'OFFLINE_DBT'
            """,
            tenantId,
            modelSpecId
        );
        if (updated == 0) {
            return false;
        }
        String normalizedReason = (reason == null || reason.isBlank())
            ? "平台在线提交模型加工配置，自动转为平台维护"
            : reason.trim();
        if (normalizedReason.length() > MAX_REASON_LENGTH) {
            normalizedReason = normalizedReason.substring(0, MAX_REASON_LENGTH);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("actor", actorId);
        payload.put("tenantId", tenantId);
        payload.put("from", OFFLINE_DBT);
        payload.put("to", PLATFORM);
        payload.put("autoTransferred", true);
        payload.put("reason", normalizedReason);
        auditService.auditAction(TRANSFER_ACTION, AuditStage.SUCCESS, modelSpecId.toString(), payload);
        return true;
    }
}
