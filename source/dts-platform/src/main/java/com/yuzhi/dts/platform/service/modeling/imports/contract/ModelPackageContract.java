package com.yuzhi.dts.platform.service.modeling.imports.contract;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Cross-environment contract for a single, self-contained DTS model package.
 *
 * <p>Tenant-owned UUIDs deliberately do not appear here. Stable dbt identifiers and
 * explicit business semantics are resolved against the target environment during preview.
 */
public final class ModelPackageContract {

    public static final String SCHEMA_VERSION = "dts.model-package/v1";
    public static final Pattern DIMENSION_DEFINITION_CODE = Pattern.compile("^dim_[0-9a-f]{32}$");
    public static final int IMPORTED_DIMENSION_DEFINITION_CURRENT_REVISION = 2;

    private ModelPackageContract() {}

    public enum ConversionMode {
        DESIGNER_GENERATED,
        DBT_BACKED,
        BLOCKED,
        TECHNICAL_ONLY,
    }

    public record ModelPackage(
        String schemaVersion,
        String packageId,
        String packageChecksum,
        DbtMetadata dbt,
        Defaults defaults,
        List<SourceNode> sources,
        List<TechnicalNode> technicalNodes,
        List<PackageModel> models,
        List<ImportIssue> issues,
        /** Explicit retirements declared in the package's dts_retire.yml (S106 F5-T03); omitted when none. */
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<PackageRetirement> retirements
    ) {
        public ModelPackage {
            retirements = retirements == null ? List.of() : List.copyOf(retirements);
        }

        public ModelPackage(
            String schemaVersion,
            String packageId,
            String packageChecksum,
            DbtMetadata dbt,
            Defaults defaults,
            List<SourceNode> sources,
            List<TechnicalNode> technicalNodes,
            List<PackageModel> models,
            List<ImportIssue> issues
        ) {
            this(schemaVersion, packageId, packageChecksum, dbt, defaults, sources, technicalNodes, models, issues, List.of());
        }

        public ModelPackage withRetirements(List<PackageRetirement> values) {
            return new ModelPackage(schemaVersion, packageId, packageChecksum, dbt, defaults, sources, technicalNodes, models, issues, values);
        }
    }

    /** A model the package author retires explicitly; never inferred from absence (sprint-106 Q4). */
    public record PackageRetirement(String dbtUniqueId, String reason) {}

    public record DbtMetadata(String projectName, String projectVersion, String manifestVersion, String adapterType) {}

    public record Defaults(String planRef, String domainRef) {}

    public record SourceNode(
        String dbtUniqueId,
        String name,
        String resourcePath,
        List<Column> columns,
        /** Platform asset id from an offline kit's sources.yml (meta.dts.asset_key, S106 F3-T01); exact match key. */
        @JsonInclude(JsonInclude.Include.NON_NULL) String assetKey
    ) {
        public SourceNode(String dbtUniqueId, String name, String resourcePath, List<Column> columns) {
            this(dbtUniqueId, name, resourcePath, columns, null);
        }
    }

    public record TechnicalNode(
        String dbtUniqueId,
        String name,
        String resourceType,
        String resourcePath,
        SqlArtifact sql,
        Map<String, Object> config,
        List<String> dependencies,
        List<String> tags,
        ConversionResult conversion
    ) {}

    public record PackageModel(
        String dbtUniqueId,
        String name,
        String description,
        String resourcePath,
        SqlArtifact sql,
        String materialization,
        Map<String, Object> config,
        List<String> tags,
        List<Column> columns,
        List<String> tests,
        List<String> dependencies,
        SemanticMetadata semantics,
        ConversionResult conversion
    ) {}

    /**
     * SQL text is embedded because v1 is one JSON document rather than a directory or ZIP.
     * Each representation has its own checksum and the selected effective representation is explicit.
     */
    public record SqlArtifact(
        String rawSql,
        String rawSqlChecksum,
        String compiledSql,
        String compiledSqlChecksum,
        String effectiveSql,
        String effectiveSqlChecksum,
        String effectiveSource
    ) {}

    public record Column(
        String name,
        String description,
        String dataType,
        String role,
        String dimensionAttributeCode,
        List<String> tests
    ) {
        /** Compatibility constructor for packages produced before explicit dimension attribute mapping. */
        public Column(String name, String description, String dataType, String role, List<String> tests) {
            this(name, description, dataType, role, null, tests);
        }
    }

    /**
     * Package-local grouping keys (S106 F2-T01). Like {@code domainCode} they are codes inside the package,
     * not target-environment ids: the operator maps each key to a target object explicitly at import time.
     */
    public record PackageGroupKeys(String businessProcessKey, String dataMartKey, String subjectDomainKey) {
        public static PackageGroupKeys of(String businessProcessKey, String dataMartKey, String subjectDomainKey) {
            return businessProcessKey == null && dataMartKey == null && subjectDomainKey == null
                ? null
                : new PackageGroupKeys(businessProcessKey, dataMartKey, subjectDomainKey);
        }
    }

    public record SemanticMetadata(
        String modelType,
        String layer,
        Grain grain,
        String factShape,
        TimeSemantics timeSemantics,
        String domainCode,
        List<SourceRef> sourceRefs,
        List<String> consumptionScenarios,
        Map<String, String> fieldRoles,
        String dimensionStrategy,
        String dimensionDefinitionCode,
        DimensionDefinitionBlueprint dimensionDefinition,
        String overrideSource,
        boolean technicalOnly,
        @JsonInclude(JsonInclude.Include.NON_NULL) PackageGroupKeys groupKeys,
        /** Former dbt unique ids of this model (meta.dts.previousKeys, S106 F5-T03); a declared rename. */
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> previousKeys,
        /** Informational per-field provenance derived during inspection; never an authorization input. */
        @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, String> valueSource,
        @JsonInclude(JsonInclude.Include.NON_NULL) String displayName,
        @JsonInclude(JsonInclude.Include.NON_NULL) String classificationFloor
    ) {
        public SemanticMetadata {
            previousKeys = previousKeys == null ? List.of() : List.copyOf(previousKeys);
            valueSource = valueSource == null ? Map.of() : Map.copyOf(valueSource);
        }

        /** Compatibility constructor: optional package defaults do not change legacy JSON/checksums. */
        public SemanticMetadata(
            String modelType, String layer, Grain grain, String factShape, TimeSemantics timeSemantics,
            String domainCode, List<SourceRef> sourceRefs, List<String> consumptionScenarios,
            Map<String, String> fieldRoles, String dimensionStrategy, String dimensionDefinitionCode,
            DimensionDefinitionBlueprint dimensionDefinition, String overrideSource, boolean technicalOnly,
            PackageGroupKeys groupKeys, List<String> previousKeys, Map<String, String> valueSource
        ) {
            this(modelType, layer, grain, factShape, timeSemantics, domainCode, sourceRefs, consumptionScenarios,
                fieldRoles, dimensionStrategy, dimensionDefinitionCode, dimensionDefinition, overrideSource,
                technicalOnly, groupKeys, previousKeys, valueSource, null, null);
        }

        /** Preserve the serialized shape of packages produced before per-field provenance. */
        public SemanticMetadata(
            String modelType, String layer, Grain grain, String factShape, TimeSemantics timeSemantics,
            String domainCode, List<SourceRef> sourceRefs, List<String> consumptionScenarios,
            Map<String, String> fieldRoles, String dimensionStrategy, String dimensionDefinitionCode,
            DimensionDefinitionBlueprint dimensionDefinition, String overrideSource, boolean technicalOnly,
            PackageGroupKeys groupKeys, List<String> previousKeys
        ) {
            this(modelType, layer, grain, factShape, timeSemantics, domainCode, sourceRefs, consumptionScenarios,
                fieldRoles, dimensionStrategy, dimensionDefinitionCode, dimensionDefinition, overrideSource,
                technicalOnly, groupKeys, previousKeys, Map.of());
        }

        public SemanticMetadata(
            String modelType,
            String layer,
            Grain grain,
            String factShape,
            TimeSemantics timeSemantics,
            String domainCode,
            List<SourceRef> sourceRefs,
            List<String> consumptionScenarios,
            Map<String, String> fieldRoles,
            String dimensionStrategy,
            String dimensionDefinitionCode,
            DimensionDefinitionBlueprint dimensionDefinition,
            String overrideSource,
            boolean technicalOnly,
            PackageGroupKeys groupKeys
        ) {
            this(
                modelType, layer, grain, factShape, timeSemantics, domainCode, sourceRefs, consumptionScenarios, fieldRoles,
                dimensionStrategy, dimensionDefinitionCode, dimensionDefinition, overrideSource, technicalOnly, groupKeys, List.of()
            );
        }

        /** Compatibility constructor for packages produced before package-local group keys (S106 F2-T01). */
        public SemanticMetadata(
            String modelType,
            String layer,
            Grain grain,
            String factShape,
            TimeSemantics timeSemantics,
            String domainCode,
            List<SourceRef> sourceRefs,
            List<String> consumptionScenarios,
            Map<String, String> fieldRoles,
            String dimensionStrategy,
            String dimensionDefinitionCode,
            DimensionDefinitionBlueprint dimensionDefinition,
            String overrideSource,
            boolean technicalOnly
        ) {
            this(
                modelType,
                layer,
                grain,
                factShape,
                timeSemantics,
                domainCode,
                sourceRefs,
                consumptionScenarios,
                fieldRoles,
                dimensionStrategy,
                dimensionDefinitionCode,
                dimensionDefinition,
                overrideSource,
                technicalOnly,
                null
            );
        }

        /** Compatibility constructor for packages produced before embedded dimension definitions. */
        public SemanticMetadata(
            String modelType,
            String layer,
            Grain grain,
            String factShape,
            TimeSemantics timeSemantics,
            String domainCode,
            List<SourceRef> sourceRefs,
            List<String> consumptionScenarios,
            Map<String, String> fieldRoles,
            String dimensionStrategy,
            String dimensionDefinitionCode,
            String overrideSource,
            boolean technicalOnly
        ) {
            this(
                modelType,
                layer,
                grain,
                factShape,
                timeSemantics,
                domainCode,
                sourceRefs,
                consumptionScenarios,
                fieldRoles,
                dimensionStrategy,
                dimensionDefinitionCode,
                null,
                overrideSource,
                technicalOnly
            );
        }

        /** Compatibility constructor for packages produced before stable dimension references. */
        public SemanticMetadata(
            String modelType,
            String layer,
            Grain grain,
            String factShape,
            TimeSemantics timeSemantics,
            String domainCode,
            List<SourceRef> sourceRefs,
            List<String> consumptionScenarios,
            Map<String, String> fieldRoles,
            String dimensionStrategy,
            String overrideSource,
            boolean technicalOnly
        ) {
            this(
                modelType,
                layer,
                grain,
                factShape,
                timeSemantics,
                domainCode,
                sourceRefs,
                consumptionScenarios,
                fieldRoles,
                dimensionStrategy,
                null,
                null,
                overrideSource,
                technicalOnly
            );
        }
    }

    public record DimensionDefinitionBlueprint(
        String name,
        String abbreviation,
        String definition,
        List<DimensionAttributeBlueprint> attributes
    ) {
        public DimensionDefinitionBlueprint {
            attributes = attributes == null ? List.of() : List.copyOf(attributes);
        }
    }

    public record DimensionAttributeBlueprint(
        String code,
        String name,
        String definition,
        boolean primaryKey,
        String standardRef,
        String standardVersion,
        int order
    ) {}

    public record Grain(String statement, List<String> keys) {}

    public record TimeSemantics(String type, List<String> fields) {}

    public record SourceRef(String kind, String ref, String layer) {}

    public record ConversionResult(ConversionMode mode, List<String> reasonCodes) {}

    public record ImportIssue(
        String code,
        String severity,
        String fieldPath,
        String modelUniqueId,
        String message,
        String recoveryAction
    ) {}

    /** Package issues kept by inspection; preview accepts exactly this many so an inspected package always previews. */
    public static final int MAX_PACKAGE_ISSUES = 200;
    public static final String PACKAGE_ISSUES_TRUNCATED_CODE = "MODEL_PACKAGE_ISSUES_TRUNCATED";

    /**
     * Bounds package issues to {@link #MAX_PACKAGE_ISSUES}. Errors are kept before warnings so truncation never hides
     * a blocking problem, and the closing marker carries the most severe level among the dropped issues.
     */
    public static java.util.List<ImportIssue> boundedIssues(java.util.List<ImportIssue> issues) {
        if (issues == null || issues.size() <= MAX_PACKAGE_ISSUES) return issues == null ? java.util.List.of() : java.util.List.copyOf(issues);
        java.util.List<ImportIssue> ordered = new java.util.ArrayList<>(issues);
        ordered.sort(java.util.Comparator.comparing(issue -> "ERROR".equals(issue.severity()) ? 0 : 1));
        java.util.List<ImportIssue> kept = new java.util.ArrayList<>(ordered.subList(0, MAX_PACKAGE_ISSUES - 1));
        boolean droppedError = ordered.subList(MAX_PACKAGE_ISSUES - 1, ordered.size()).stream().anyMatch(issue -> "ERROR".equals(issue.severity()));
        kept.add(new ImportIssue(
            PACKAGE_ISSUES_TRUNCATED_CODE,
            droppedError ? "ERROR" : "WARNING",
            "$.issues",
            null,
            "模型包问题共 " + issues.size() + " 条，超过 " + MAX_PACKAGE_ISSUES + " 条，后续问题已截断",
            "先修复已返回的问题，再重新检查模型包"
        ));
        return java.util.List.copyOf(kept);
    }

    public static boolean isDimensionDefinitionCode(String value) {
        return value != null && DIMENSION_DEFINITION_CODE.matcher(value).matches();
    }

    public static Optional<UUID> dimensionDefinitionId(String value) {
        if (!isDimensionDefinitionCode(value)) {
            return Optional.empty();
        }
        String hexadecimal = value.substring("dim_".length());
        return Optional.of(
            UUID.fromString(
                hexadecimal.substring(0, 8) +
                "-" +
                hexadecimal.substring(8, 12) +
                "-" +
                hexadecimal.substring(12, 16) +
                "-" +
                hexadecimal.substring(16, 20) +
                "-" +
                hexadecimal.substring(20)
            )
        );
    }

    public static String dimensionDefinitionCode(UUID id) {
        if (id == null) {
            throw new IllegalArgumentException("dimensionDefinitionId is required");
        }
        return "dim_" + id.toString().replace("-", "").toLowerCase(java.util.Locale.ROOT);
    }
}
