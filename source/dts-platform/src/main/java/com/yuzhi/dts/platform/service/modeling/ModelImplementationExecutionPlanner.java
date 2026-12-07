package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.InputMode;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.SaveImplementationCommand;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.FieldRole;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelType;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Canonical, side-effect-free execution capability planner for ordinary ModelImplementation.
 *
 * <p>The API validator, lifecycle gate and compiler all consume this decision. Unsupported
 * settings therefore cannot be saved successfully and then fail later under a different
 * interpretation in the compiler.
 */
public final class ModelImplementationExecutionPlanner {

    public static final String DEFAULT_ADAPTER = "postgres";
    public static final String SYSTEM_MANAGED_PROJECT_KEY = "dts";

    private static final Pattern TARGET_IDENTIFIER = Pattern.compile("^[a-z][a-z0-9_]{0,62}$");
    private static final Pattern DBT_RESOURCE_IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");
    private static final Set<String> SUPPORTED_ADAPTERS = Set.of(DEFAULT_ADAPTER);
    private static final List<String> SUPPORTED_LOAD_STRATEGIES = List.of("FULL", "INCREMENTAL");
    private static final boolean PARTITION_FIELDS_SUPPORTED = false;
    private static final boolean INCREMENTAL_KEY_REQUIRED = true;
    private static final Map<String, List<String>> SUPPORTED_MATERIALIZATIONS = Map.of(
        "FULL", List.of("table", "view"),
        "INCREMENTAL", List.of("incremental")
    );

    private ModelImplementationExecutionPlanner() {}

    /** Public UI capability contract derived from the same rules used by {@link #plan}. */
    public static ImplementationCapabilities capabilities() {
        return new ImplementationCapabilities(
            DEFAULT_ADAPTER,
            ModelImplementationInputPolicy.supportedInputModesByModelType(),
            SUPPORTED_LOAD_STRATEGIES,
            SUPPORTED_MATERIALIZATIONS,
            ModelLifecycleContract.IMPLEMENTATION_SETTING_KEYS.stream().sorted().toList(),
            PARTITION_FIELDS_SUPPORTED,
            INCREMENTAL_KEY_REQUIRED,
            ModelFieldExpressionSupport.functions()
        );
    }

    public static ValidationResult plan(
        ModelSpecView owner,
        SaveImplementationCommand command,
        String dbtUniqueId
    ) {
        if (owner != null && command != null) {
            if (command.settings().containsKey("pipeline")) {
                Object rawPipeline = command.settings().get("pipeline");
                boolean sourceFreeOrchestration = ModelImplementationInputPolicy.isPipelineOrchestration(command.inputMode(), command.inputs())
                    && ModelTransformPipeline.isOrchestrationPipeline(rawPipeline);
                if (!command.fieldMappings().isEmpty() || (command.inputMode() == InputMode.GENERATED && !sourceFreeOrchestration)) {
                    return invalid("IMPLEMENTATION_PIPELINE_INPUT_CONFIGURATION", "settings.pipeline",
                        "多步骤加工使用步骤内字段映射，且需要已固定的实际来源或独立编排起点（独立查询/批量加载/脚本节点）", "UPDATE_PIPELINE");
                }
                if (ModelTransformPipeline.isOrchestrationPipeline(rawPipeline)) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> orchestrationPipeline = (Map<String, Object>) rawPipeline;
                    ModelTransformPipeline.validateOrchestrationSourceCoverage(
                        orchestrationPipeline,
                        sourceFreeOrchestration ? 0 : command.inputs().size()
                    );
                } else {
                    var pipeline = ModelTransformPipeline.read(rawPipeline);
                    ModelTransformPipeline.validateSourceCoverage(pipeline, command.inputs().size());
                    ModelTransformPipeline.validateOutput(pipeline, owner.fields().stream().map(field ->
                        new ModelSpecCompilerProjection.CompilerField(field.name(), field.dataType(), field.nullable())).toList());
                }
            }
            List<String> fields = owner.fields().stream().map(ModelSpecContract.ModelField::name).toList();
            if (ModelDeduplicationSettings.unknownField(command.settings(), fields) != null) {
                return invalid("IMPLEMENTATION_DEDUPLICATION_FIELD_UNKNOWN", "settings.deduplication",
                    "去重规则引用了不存在的目标字段", "UPDATE_DEDUPLICATION_FIELDS");
            }
            if (ModelFieldExpressionSupport.unknownTarget(command.settings(), fields) != null) {
                return invalid("IMPLEMENTATION_FIELD_EXPRESSION_TARGET_UNKNOWN", "settings.fieldExpressions",
                    "清洗规则引用了不存在的目标字段", "UPDATE_FIELD_EXPRESSIONS");
            }
            if (command.settings().containsKey("fieldExpressions") && command.inputMode() == InputMode.GENERATED) {
                return invalid("IMPLEMENTATION_FIELD_EXPRESSION_GENERATED_UNSUPPORTED", "settings.fieldExpressions",
                    "生成类输入暂不支持字段清洗", "REMOVE_FIELD_EXPRESSIONS");
            }
        }
        if (owner != null && command != null) {
            Map<String, String> fieldTypes = new java.util.HashMap<>();
            owner.fields().forEach(field -> fieldTypes.put(field.name(), field.dataType()));
            var issue = ModelDateTextParser.targetIssue(ModelFieldExpressionSupport.expressions(command.settings()), fieldTypes,
                command.settings().get("casts"), command.fieldMappings());
            if (issue != null) {
                return invalid(issue.code(), "settings.fieldExpressions",
                    "字段 " + issue.targetField() + " 的日期解析需要文本、日期或不带时区的时间类型及对应转换", "UPDATE_FIELD_EXPRESSIONS");
            }
            var timestampIssue = ModelTimestampTextParser.targetIssue(ModelFieldExpressionSupport.expressions(command.settings()), fieldTypes,
                command.settings().get("casts"), command.fieldMappings());
            if (timestampIssue != null) {
                return invalid(timestampIssue.code(), "settings.fieldExpressions",
                    "字段 " + timestampIssue.targetField() + " 的日期时间格式、目标时区类型与转换不一致", "UPDATE_FIELD_EXPRESSIONS");
            }
            var decimalIssue = ModelDecimalTextParser.targetIssue(ModelFieldExpressionSupport.expressions(command.settings()), fieldTypes,
                command.settings().get("casts"), command.fieldMappings());
            if (decimalIssue != null) {
                return invalid(decimalIssue.code(), "settings.fieldExpressions",
                    "字段 " + decimalIssue.targetField() + " 的金额解析需要文本或十进制数值类型及对应转换", "UPDATE_FIELD_EXPRESSIONS");
            }
            var referenceIssue = ModelReferenceCodeMapping.targetIssue(ModelFieldExpressionSupport.expressions(command.settings()),
                fieldTypes, command.settings().get("casts"), command.fieldMappings());
            if (referenceIssue != null) return invalid(referenceIssue.code(), "settings.fieldExpressions",
                "字段 " + referenceIssue.targetField() + " 的标准编码须保存为文本，避免丢失前导零", "UPDATE_FIELD_EXPRESSIONS");
        }
        List<String> keyFields = owner == null || owner.fields() == null
            ? List.of()
            : owner
                .fields()
                .stream()
                .filter(Objects::nonNull)
                .filter(field -> field.role() == FieldRole.KEY)
                .map(ModelSpecContract.ModelField::name)
                .filter(ModelImplementationExecutionPlanner::notBlank)
                .distinct()
                .toList();
        return command == null
            ? invalid(
                "MODEL_IMPLEMENTATION_INPUT_REQUIRED",
                "implementation",
                "Implementation input is required",
                "CONFIGURE_IMPLEMENTATION"
            )
            : plan(
                keyFields,
                command.settings(),
                command.materialization(),
                dbtUniqueId,
                DEFAULT_ADAPTER
            );
    }

    public static String systemManagedDbtUniqueId(ModelSpecView owner) {
        if (owner == null || owner.id() == null || owner.planId() == null) return "";
        String nodeName = "model_" + owner.id().toString().replace("-", "_");
        return "model." + systemManagedDbtProjectKey(owner) + "." + nodeName;
    }

    public static String systemManagedDbtProjectKey(ModelSpecView owner) {
        if (owner == null || owner.planId() == null) return "";
        return SYSTEM_MANAGED_PROJECT_KEY;
    }

    public static ValidationResult plan(
        List<String> keyFields,
        Map<String, Object> settings,
        String materialization,
        String dbtUniqueId,
        String adapter
    ) {
        Map<String, Object> safeSettings = settings == null ? Map.of() : settings;
        if (!ModelLifecycleContract.IMPLEMENTATION_SETTING_KEYS.containsAll(safeSettings.keySet())) {
            return invalid(
                "IMPLEMENTATION_SETTING_NOT_ALLOWED",
                "settings",
                "Implementation settings contain an unsupported key",
                "REMOVE_UNSUPPORTED_SETTING"
            );
        }
        String effectiveAdapter = text(adapter).toLowerCase();
        if (!SUPPORTED_ADAPTERS.contains(effectiveAdapter)) {
            return invalid(
                "IMPLEMENTATION_ADAPTER_UNSUPPORTED",
                "adapter",
                "The selected adapter has not passed the materialization capability gate",
                "SELECT_SUPPORTED_EXECUTION_TARGET"
            );
        }
        String targetIdentifier = text(safeSettings.get("targetPhysicalName"));
        if (targetIdentifier.isEmpty()) {
            return invalid(
                "IMPLEMENTATION_TARGET_REQUIRED",
                "settings.targetPhysicalName",
                "A target relation name is required",
                "SET_TARGET_IDENTIFIER"
            );
        }
        if (!TARGET_IDENTIFIER.matcher(targetIdentifier).matches()) {
            return invalid(
                "IMPLEMENTATION_TARGET_IDENTIFIER_INVALID",
                "settings.targetPhysicalName",
                "The target relation name must use lower-case snake_case",
                "SET_TARGET_IDENTIFIER"
            );
        }
        String loadStrategy = text(safeSettings.get("loadStrategy")).toUpperCase();
        if (loadStrategy.isEmpty()) {
            return invalid(
                "IMPLEMENTATION_LOAD_STRATEGY_REQUIRED",
                "settings.loadStrategy",
                "A load strategy is required",
                "SELECT_LOAD_STRATEGY"
            );
        }
        if ("SNAPSHOT".equals(loadStrategy)) {
            return invalid(
                "IMPLEMENTATION_SNAPSHOT_STRATEGY_REQUIRED",
                "settings.loadStrategy",
                "Snapshot execution is not supported by the current materialization contract",
                "USE_FULL_OR_INCREMENTAL"
            );
        }
        if (!SUPPORTED_LOAD_STRATEGIES.contains(loadStrategy)) {
            return invalid(
                "IMPLEMENTATION_LOAD_STRATEGY_UNSUPPORTED",
                "settings.loadStrategy",
                "The selected load strategy is not supported",
                "SELECT_SUPPORTED_LOAD_STRATEGY"
            );
        }
        List<String> partitionFields = stringList(safeSettings.get("partitionFields"));
        if (!PARTITION_FIELDS_SUPPORTED && !partitionFields.isEmpty()) {
            return invalid(
                "IMPLEMENTATION_PARTITION_UNSUPPORTED",
                "settings.partitionFields",
                "The PostgreSQL dbt adapter contract does not translate partition fields",
                "REMOVE_PARTITION_FIELDS"
            );
        }
        String requestedMaterialization = text(materialization).toLowerCase();
        boolean incremental = "INCREMENTAL".equals(loadStrategy);
        if (!SUPPORTED_MATERIALIZATIONS.getOrDefault(loadStrategy, List.of()).contains(requestedMaterialization)) {
            return invalid(
                "IMPLEMENTATION_MATERIALIZATION_CONFLICT",
                "materialization",
                "Materialization and load strategy must describe the same execution behavior",
                "ALIGN_MATERIALIZATION_AND_LOAD_STRATEGY"
            );
        }
        List<String> uniqueKey = keyFields == null
            ? List.of()
            : keyFields.stream().filter(ModelImplementationExecutionPlanner::notBlank).distinct().toList();
        if (INCREMENTAL_KEY_REQUIRED && incremental && uniqueKey.isEmpty()) {
            return invalid(
                "IMPLEMENTATION_INCREMENTAL_KEY_REQUIRED",
                "fields",
                "Incremental materialization requires at least one canonical KEY field",
                "ADD_KEY_FIELD"
            );
        }
        String nodeUniqueId = text(dbtUniqueId);
        String selector = resourceName(nodeUniqueId);
        if (selector == null) {
            return invalid(
                "IMPLEMENTATION_DBT_UNIQUE_ID_INVALID",
                "dbtUniqueId",
                "The system-managed dbt node identity is invalid",
                "REFRESH_IMPLEMENTATION_IDENTITY"
            );
        }
        String capability = incremental
            ? "INCREMENTAL_UNIQUE_KEY"
            : "view".equals(requestedMaterialization) ? "FULL_VIEW" : "FULL_TABLE";
        return new ValidationResult(
            true,
            "MODEL_IMPLEMENTATION_VALID",
            List.of(),
            new ExecutionPlan(
                "DBT",
                effectiveAdapter,
                nodeUniqueId,
                selector,
                targetIdentifier,
                requestedMaterialization,
                true,
                uniqueKey,
                List.of(capability, "RELATION_PROBE")
            )
        );
    }

    private static ValidationResult invalid(
        String code,
        String field,
        String message,
        String repairAction
    ) {
        return new ValidationResult(
            false,
            code,
            List.of(new Blocker(code, field, message, repairAction)),
            null
        );
    }

    private static String resourceName(String dbtUniqueId) {
        if (dbtUniqueId == null || dbtUniqueId.isBlank()) return null;
        String[] parts = dbtUniqueId.split("\\.", -1);
        if (
            parts.length != 3 ||
            !"model".equals(parts[0]) ||
            !DBT_RESOURCE_IDENTIFIER.matcher(parts[1]).matches() ||
            !DBT_RESOURCE_IDENTIFIER.matcher(parts[2]).matches()
        ) {
            return null;
        }
        return parts[2];
    }

    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> values)) return List.of();
        return values.stream().filter(Objects::nonNull).map(Object::toString).map(String::trim).filter(
            ModelImplementationExecutionPlanner::notBlank
        ).toList();
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    public record Blocker(String code, String field, String message, String repairAction) {}

    public record ExecutionPlan(
        String engine,
        String adapter,
        String nodeUniqueId,
        String selector,
        String targetIdentifier,
        String effectiveMaterialization,
        boolean physicalExpected,
        List<String> uniqueKey,
        List<String> capabilityCodes
    ) {
        public ExecutionPlan {
            uniqueKey = uniqueKey == null ? List.of() : List.copyOf(uniqueKey);
            capabilityCodes = capabilityCodes == null ? List.of() : List.copyOf(capabilityCodes);
        }
    }

    public record ValidationResult(
        boolean valid,
        String code,
        List<Blocker> blockers,
        ExecutionPlan executionPlan
    ) {
        public ValidationResult {
            blockers = blockers == null ? List.of() : List.copyOf(blockers);
        }
    }

    public record ImplementationCapabilities(
        String adapter,
        Map<ModelType, List<InputMode>> inputModesByModelType,
        List<String> loadStrategies,
        Map<String, List<String>> materializationsByLoadStrategy,
        List<String> settingKeys,
        boolean partitionFieldsSupported,
        boolean incrementalKeyRequired,
        List<ModelFieldExpressionSupport.FunctionDefinition> fieldExpressionFunctions
    ) {
        public ImplementationCapabilities(String adapter, Map<ModelType, List<InputMode>> inputModesByModelType,
            List<String> loadStrategies, Map<String, List<String>> materializationsByLoadStrategy,
            List<String> settingKeys, boolean partitionFieldsSupported, boolean incrementalKeyRequired) {
            this(adapter, inputModesByModelType, loadStrategies, materializationsByLoadStrategy, settingKeys,
                partitionFieldsSupported, incrementalKeyRequired, List.of());
        }
        public ImplementationCapabilities {
            inputModesByModelType = Map.copyOf(inputModesByModelType);
            loadStrategies = List.copyOf(loadStrategies);
            materializationsByLoadStrategy = Map.copyOf(materializationsByLoadStrategy);
            settingKeys = List.copyOf(settingKeys);
            fieldExpressionFunctions = List.copyOf(fieldExpressionFunctions);
        }
    }
}
