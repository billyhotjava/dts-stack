package com.yuzhi.dts.platform.service.modeling.imports.preview;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.RenameMapping;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Stable REST and persistence projections for the model-package preview control plane. */
public final class ModelSpecImportPreviewContract {

    public static final String PREVIEW_RULES_VERSION = "model-spec-import-preview/v1";

    private ModelSpecImportPreviewContract() {}

    public enum Action {
        CREATE,
        UPDATE,
        SKIP,
        CONFLICT,
        BLOCKED,
    }

    public enum ConversionMode {
        DESIGNER_GENERATED,
        DBT_BACKED,
        BLOCKED,
    }

    public enum RunStatus {
        PREVIEWED,
        BLOCKED,
        EXPIRED,
    }

    public enum Severity {
        ERROR,
        WARNING,
        INFO,
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    /** KEEP_CURRENT or ACCEPT_INCOMING for one governance field path of one model (S106 F5-T02). */
    public record FieldResolution(String dbtUniqueId, String path, String resolution) {}

    public record PreviewRequest(
        @JsonProperty("package") JsonNode modelPackage,
        String inspectionProof,
        PreviewContext context,
        List<String> selectedUniqueIds,
        List<SemanticOverride> semanticOverrides,
        List<RenameMapping> renameMappings,
        UUID stagedPackageId,
        /** Choices for governance fields that both the platform and the package changed (S106 F5-T02). */
        List<FieldResolution> fieldResolutions,
        /** Repreview an authorized, unexpired server-held run; only field choices may accompany this reference. */
        @JsonInclude(JsonInclude.Include.NON_NULL) UUID repreviewRunId,
        @JsonInclude(JsonInclude.Include.NON_NULL) ConfigurationReference configuration
    ) {
        public PreviewRequest(
            JsonNode modelPackage, String inspectionProof, PreviewContext context,
            List<String> selectedUniqueIds, List<SemanticOverride> semanticOverrides,
            List<RenameMapping> renameMappings, UUID stagedPackageId,
            List<FieldResolution> fieldResolutions, UUID repreviewRunId
        ) {
            this(modelPackage, inspectionProof, context, selectedUniqueIds, semanticOverrides, renameMappings,
                stagedPackageId, fieldResolutions, repreviewRunId, null);
        }
        public PreviewRequest {
            selectedUniqueIds = selectedUniqueIds == null ? List.of() : List.copyOf(selectedUniqueIds);
            semanticOverrides = semanticOverrides == null ? List.of() : List.copyOf(semanticOverrides);
            renameMappings = renameMappings == null ? List.of() : List.copyOf(renameMappings);
            fieldResolutions = fieldResolutions == null ? List.of() : List.copyOf(fieldResolutions);
        }

        public PreviewRequest(
            JsonNode modelPackage, String inspectionProof, PreviewContext context,
            List<String> selectedUniqueIds, List<SemanticOverride> semanticOverrides,
            List<RenameMapping> renameMappings, UUID stagedPackageId, List<FieldResolution> fieldResolutions
        ) {
            this(modelPackage, inspectionProof, context, selectedUniqueIds, semanticOverrides, renameMappings,
                stagedPackageId, fieldResolutions, null);
        }

        public PreviewRequest(
            JsonNode modelPackage,
            String inspectionProof,
            PreviewContext context,
            List<String> selectedUniqueIds,
            List<SemanticOverride> semanticOverrides,
            List<RenameMapping> renameMappings,
            UUID stagedPackageId
        ) {
            this(modelPackage, inspectionProof, context, selectedUniqueIds, semanticOverrides, renameMappings, stagedPackageId, List.of());
        }

        /** Requests that echo the inspected package from the browser (before S106 F4-T01 staging). */
        public PreviewRequest(
            JsonNode modelPackage,
            String inspectionProof,
            PreviewContext context,
            List<String> selectedUniqueIds,
            List<SemanticOverride> semanticOverrides,
            List<RenameMapping> renameMappings
        ) {
            this(modelPackage, inspectionProof, context, selectedUniqueIds, semanticOverrides, renameMappings, null);
        }

        /** The same request with the server-staged package resolved in place of its id. */
        public PreviewRequest withStagedPackage(JsonNode stagedPackage) {
            return new PreviewRequest(stagedPackage, inspectionProof, context, selectedUniqueIds, semanticOverrides, renameMappings,
                stagedPackageId, fieldResolutions, repreviewRunId, configuration);
        }

        /** Compatibility constructor for requests created before explicit rename decisions. */
        public PreviewRequest(
            JsonNode modelPackage,
            String inspectionProof,
            PreviewContext context,
            List<String> selectedUniqueIds,
            List<SemanticOverride> semanticOverrides
        ) {
            this(modelPackage, inspectionProof, context, selectedUniqueIds, semanticOverrides, List.of());
        }

        /** Compatibility constructor for trusted internal callers created before D13. */
        public PreviewRequest(JsonNode modelPackage, PreviewContext context, List<String> selectedUniqueIds) {
            this(modelPackage, null, context, selectedUniqueIds, List.of(), List.of());
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record ConfigurationReference(UUID stagedPackageId, String hash) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record PreviewContext(
        UUID planId,
        Map<String, String> domainMappings,
        Map<String, String> sourceMappings,
        /** Explicit package-key selections by type (BUSINESS_PROCESS, DATA_MART, SUBJECT_DOMAIN), S106 F2-T01. */
        Map<String, Map<String, String>> keyMappings
    ) {
        public PreviewContext(UUID planId, Map<String, String> domainMappings, Map<String, String> sourceMappings) {
            this(planId, domainMappings, sourceMappings, null);
        }
    }

    /** Target-environment business metadata; technical dbt facts are deliberately absent. */
    @JsonIgnoreProperties(ignoreUnknown = false)
    public record SemanticOverride(
        String modelUniqueId,
        String modelType,
        String layer,
        String businessName,
        String businessDefinition,
        SemanticGrainOverride grain,
        Map<String, String> fieldRoles,
        List<String> businessKeys,
        List<SemanticStandardBindingOverride> standardBindings,
        List<String> consumptionScenarios,
        UUID businessProcessId,
        UUID dataMartId,
        UUID subjectDomainId,
        UUID domainId,
        UUID dimensionDefinitionId
    ) {
        public SemanticOverride(
            String modelUniqueId, String modelType, String layer, String businessName, String businessDefinition,
            SemanticGrainOverride grain, Map<String, String> fieldRoles, List<String> businessKeys,
            List<SemanticStandardBindingOverride> standardBindings, List<String> consumptionScenarios,
            UUID businessProcessId, UUID dataMartId, UUID subjectDomainId
        ) {
            this(modelUniqueId, modelType, layer, businessName, businessDefinition, grain, fieldRoles, businessKeys,
                standardBindings, consumptionScenarios, businessProcessId, dataMartId, subjectDomainId, null, null);
        }

        /** Compatibility constructor for requests created before stable business-context overrides. */
        public SemanticOverride(
            String modelUniqueId,
            String modelType,
            String layer,
            String businessName,
            String businessDefinition,
            SemanticGrainOverride grain,
            Map<String, String> fieldRoles,
            List<String> businessKeys,
            List<SemanticStandardBindingOverride> standardBindings,
            List<String> consumptionScenarios
        ) {
            this(
                modelUniqueId,
                modelType,
                layer,
                businessName,
                businessDefinition,
                grain,
                fieldRoles,
                businessKeys,
                standardBindings,
                consumptionScenarios,
                null,
                null,
                null
            );
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record SemanticGrainOverride(String statement, List<String> keys) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record SemanticStandardBindingOverride(
        String fieldName,
        UUID standardElementId,
        Integer standardElementVersion,
        String referenceCode,
        Integer referenceCodeVersion,
        UUID measurementUnitId,
        Integer measurementUnitVersion,
        String securityLevel
    ) {}

    public record PreviewIssue(
        String code,
        Severity severity,
        String fieldPath,
        String modelUniqueId,
        String message,
        String recoveryAction
    ) {}

    public record PreviewSummary(
        int total,
        int ready,
        int blocked,
        int create,
        int update,
        int skip,
        int conflict,
        /**
         * Models this dbt project previously imported into the plan that the package no longer contains
         * (S106 F5-T01, Q4 = A): reported only, never retired implicitly.
         */
        List<String> notIncluded,
        /**
         * Previously imported models the package declares in dts_retire.yml (S106 F5-T03). They are retired
         * only by a separate, confirmed retirement, never by apply.
         */
        List<String> retireDeclared
    ) {
        public PreviewSummary {
            notIncluded = notIncluded == null ? List.of() : List.copyOf(notIncluded);
            retireDeclared = retireDeclared == null ? List.of() : List.copyOf(retireDeclared);
        }

        public PreviewSummary(int total, int ready, int blocked, int create, int update, int skip, int conflict) {
            this(total, ready, blocked, create, update, skip, conflict, List.of(), List.of());
        }

        public PreviewSummary withPackageAbsences(List<String> notIncludedValues, List<String> retireDeclaredValues) {
            return new PreviewSummary(total, ready, blocked, create, update, skip, conflict, notIncludedValues, retireDeclaredValues);
        }
    }

    public record PreviewItem(
        String dbtUniqueId,
        Action action,
        ConversionMode conversionMode,
        JsonNode proposedModelSpec,
        JsonNode proposedImplementation,
        List<PreviewIssue> issues,
        /** Attribute and field changes against the current revision for re-imported models (S106 F5-T01). */
        @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode changeSummary
    ) {
        public PreviewItem(
            String dbtUniqueId,
            Action action,
            ConversionMode conversionMode,
            JsonNode proposedModelSpec,
            JsonNode proposedImplementation,
            List<PreviewIssue> issues
        ) {
            this(dbtUniqueId, action, conversionMode, proposedModelSpec, proposedImplementation, issues, null);
        }
    }

    public record PreviewResponse(
        UUID runId,
        String previewHash,
        String applyPayloadChecksum,
        RunStatus status,
        Instant expiresAt,
        PreviewSummary summary,
        List<PreviewItem> items
    ) {}

    public record PreviewRunResponse(
        UUID runId,
        UUID planId,
        String previewHash,
        String applyPayloadChecksum,
        RunStatus status,
        Instant expiresAt,
        PreviewSummary summary,
        List<PreviewItem> items
    ) {}

    public static final class ModelSpecImportPreviewException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final String code;
        private final Kind kind;
        private final transient Object details;

        public ModelSpecImportPreviewException(String code, String message, Kind kind, Object details) {
            super(message);
            this.code = code;
            this.kind = kind;
            this.details = details;
        }

        public String code() {
            return code;
        }

        public Kind kind() {
            return kind;
        }

        public Object details() {
            return details;
        }
    }

    public enum Kind {
        BAD_REQUEST,
        UNPROCESSABLE,
        FORBIDDEN,
        NOT_FOUND,
        GONE,
        RATE_LIMITED,
    }
}
