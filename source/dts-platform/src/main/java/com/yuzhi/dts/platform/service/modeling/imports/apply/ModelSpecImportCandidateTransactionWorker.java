package com.yuzhi.dts.platform.service.modeling.imports.apply;

import com.yuzhi.dts.platform.service.modeling.ModelImplementationMaintenanceService;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.ImplementationView;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.SaveImplementationCommand;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleService;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleService.ExpectedImplementationVersion;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService.ExpectedVersion;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelStatus;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ImplementationMode;
import com.yuzhi.dts.platform.service.modeling.ModelingDbtArtifactImportService;
import com.yuzhi.dts.platform.service.modeling.ModelingDbtArtifactImportService.ImportCommand;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyCommandCodec.DecodedCandidate;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyContract.CandidateResult;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyContract.ResultStatus;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPlanContract.Candidate;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.MergeCheckpoint;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.RevisionPins;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Applies one candidate and its successful control-plane result in one independent transaction. */
@Service
public class ModelSpecImportCandidateTransactionWorker {

    private final ModelSpecApplicationService modelSpecs;
    private final ModelLifecycleService lifecycle;
    private final ModelingDbtArtifactImportService artifactImports;
    private final ModelSpecImportApplyCommandCodec commandCodec;
    private final ModelSpecImportApplyRepository applyRepository;

    private ModelImplementationMaintenanceService maintenance;
    private com.yuzhi.dts.platform.service.modeling.OdsTemplateService odsTemplates;

    @Autowired(required = false)
    void setMaintenance(ModelImplementationMaintenanceService maintenance) {
        this.maintenance = maintenance;
    }

    @Autowired(required = false)
    void setOdsTemplates(com.yuzhi.dts.platform.service.modeling.OdsTemplateService odsTemplates) {
        this.odsTemplates = odsTemplates;
    }

    public ModelSpecImportCandidateTransactionWorker(
        ModelSpecApplicationService modelSpecs,
        ModelLifecycleService lifecycle,
        ModelingDbtArtifactImportService artifactImports,
        ModelSpecImportApplyCommandCodec commandCodec,
        ModelSpecImportApplyRepository applyRepository
    ) {
        this.modelSpecs = modelSpecs;
        this.lifecycle = lifecycle;
        this.artifactImports = artifactImports;
        this.commandCodec = commandCodec;
        this.applyRepository = applyRepository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public CandidateResult execute(Execution command) {
        Candidate candidate = command.candidate();
        if (com.yuzhi.dts.platform.service.modeling.imports.OdsTemplatePackageImportSupport.isOdsTemplateCandidate(candidate)) {
            return executeOdsTemplate(command);
        }
        if (maintenance != null && "UPDATE".equals(candidate.action())) {
            maintenance.requireImportMaintenance(command.tenantId(), candidate.targetModelSpecId(), ModelImportMaintenanceExpectation.expected(candidate));
        }
        DecodedCandidate decoded = commandCodec.decode(
            candidate,
            command.applyPayloadJson(),
            command.ownedTechnicalNodeIds()
        );
        ResultStatus resultStatus;
        ModelSpecView model;
        if ("SKIP".equals(candidate.action()) || "CANCEL".equals(candidate.action())) {
            model = modelSpecs.get(command.tenantId(), candidate.targetModelSpecId());
            resultStatus = ResultStatus.SKIPPED;
        } else if ("CREATE".equals(candidate.action())) {
            ModelSpecApplicationService.CreateResult created = modelSpecs.createImported(
                command.tenantId(),
                command.actorId(),
                candidate.targetModelSpecId(),
                decoded.createCommand()
            );
            model = created.modelSpec();
            resultStatus = created.replayed() ? ResultStatus.SKIPPED : ResultStatus.CREATED;
        } else if ("UPDATE".equals(candidate.action())) {
            ExpectedVersion expected = new ExpectedVersion(
                candidate.targetModelSpecId(),
                candidate.expectedModelRevision(),
                candidate.expectedModelChecksum()
            );
            // A published model keeps serving; the import lands as its next DRAFT revision.
            model = "PUBLISHED".equals(candidate.expectedModelStatus())
                ? modelSpecs.reviseImportedPublished(
                    command.tenantId(),
                    command.actorId(),
                    candidate.targetModelSpecId(),
                    expected,
                    decoded.updateCommand()
                )
                : modelSpecs.updateImported(
                    command.tenantId(),
                    command.actorId(),
                    candidate.targetModelSpecId(),
                    expected,
                    decoded.updateCommand(),
                    decoded.createCommand().dimensionDefinitionRef()
                );
            resultStatus = ResultStatus.UPDATED;
        } else {
            throw new IllegalArgumentException("Candidate action cannot be applied: " + candidate.action());
        }
        requireExpectedModel(candidate, model);

        int artifactCount = 0;
        int implementationRevision = candidate.expectedImplementationRevision();
        String implementationChecksum = candidate.expectedImplementationChecksum();
        var implementationCommand = implementationForCandidate(
            decoded.implementationCommand(),
            command.candidateIdempotencyKey()
        );
        boolean importedDbt = implementationCommand.ownership() == ImplementationMode.DBT_MANAGED;
        if (!"SKIP".equals(candidate.action()) && !"CANCEL".equals(candidate.action())) {
            // S106 F5-T03: a declared or explicit rename moves the effective identity before saving under the new id.
            String renamedFrom = ModelImportIdentityReassociation.renamedFrom(candidate.evidenceJson());
            if (renamedFrom != null && "UPDATE".equals(candidate.action())) {
                if (identities == null) throw new IllegalStateException("Model import identity reassociation is not configured");
                identities.reassociate(command.tenantId(), command.actorId(), decoded.projectKey(), renamedFrom, candidate.dbtUniqueId(), model.id(), command.runId());
            }
            ExpectedVersion modelVersion = new ExpectedVersion(model.id(), model.revision(), model.checksum());
            ExpectedImplementationVersion expectedImplementation = new ExpectedImplementationVersion(
                model.id(),
                candidate.expectedImplementationRevision(),
                candidate.expectedImplementationChecksum()
            );
            ImplementationView implementation;
            if (importedDbt) {
                implementation = lifecycle.saveImportedDbtImplementation(
                    command.tenantId(),
                    command.actorId(),
                    model.id(),
                    modelVersion,
                    ModelStatus.DRAFT,
                    expectedImplementation,
                    decoded.projectKey(),
                    candidate.dbtUniqueId(),
                    implementationCommand
                );
            } else {
                implementation = lifecycle.saveImplementation(
                    command.tenantId(),
                    command.actorId(),
                    model.id(),
                    modelVersion,
                    expectedImplementation,
                    decoded.projectKey(),
                    candidate.dbtUniqueId(),
                    implementationCommand
                );
            }
            requireExpectedImplementation(candidate, implementation);
            if (maintenance != null) {
                // S106 Q1: models applied from an offline dbt package are maintained offline from now on.
                boolean restoring = candidate.expectedModelRevision() > 0 &&
                    ModelImplementationMaintenanceService.PLATFORM.equals(maintenance.maintainedBy(command.tenantId(), model.id()));
                maintenance.markOfflineMaintained(command.tenantId(), model.id());
                if (restoring) {
                    maintenance.auditRestoredOffline(command.tenantId(), command.actorId(), model.id(), candidate.dbtUniqueId(), command.runId());
                }
            }
            implementationRevision = implementation.implementationRevision();
            implementationChecksum = implementation.implementationChecksum();
            if (importedDbt) {
                ModelingDbtArtifactImportService.ImportResult imported = artifactImports.importArtifacts(
                    new ImportCommand(
                        command.tenantId(),
                        model.id(),
                        model.planId(),
                        model.revision(),
                        model.checksum(),
                        ModelStatus.DRAFT,
                        implementation.id(),
                        implementation.implementationRevision(),
                        implementation.implementationChecksum(),
                        decoded.projectKey(),
                        candidate.dbtUniqueId(),
                        command.candidateIdempotencyKey(),
                        decoded.artifacts()
                    )
                );
                artifactCount = imported.artifactCount();
            }
        }

        RevisionPins preAttemptPins = candidate.expectedModelRevision() > 0 &&
            candidate.expectedModelChecksum() != null &&
            candidate.expectedImplementationRevision() > 0 &&
            candidate.expectedImplementationChecksum() != null
            ? new RevisionPins(
                candidate.expectedModelRevision(),
                candidate.expectedModelChecksum(),
                candidate.expectedImplementationRevision(),
                candidate.expectedImplementationChecksum()
            )
            : null;
        MergeCheckpoint checkpoint = "CANCEL".equals(candidate.action())
            ? null
            : new MergeCheckpoint(
                command.tenantId(),
                decoded.projectKey(),
                candidate.dbtUniqueId(),
                candidate.incomingExternalChecksum(),
                implementationRevision,
                implementationChecksum,
                model.revision(),
                model.checksum(),
                acceptedBusiness(candidate.evidenceJson())
            );
        CandidateResult result = new CandidateResult(
            UUID.randomUUID(),
            command.sequence(),
            candidate.dbtUniqueId(),
            command.candidateIdempotencyKey(),
            command.candidateRequestHash(),
            resultStatus,
            model.id(),
            model.revision(),
            model.checksum(),
            implementationRevision,
            implementationChecksum,
            artifactCount,
            List.of(),
            Instant.now(),
            candidate.action(),
            decoded.projectKey(),
            checkpoint,
            preAttemptPins,
            candidate.dependencyUniqueIds()
        );
        return applyRepository.recordSuccess(
            command.tenantId(),
            command.runId(),
            command.attemptId(),
            command.ownerToken(),
            result
        );
    }

    private CandidateResult executeOdsTemplate(Execution command) {
        Candidate candidate = command.candidate();
        if (odsTemplates == null) {
            throw new IllegalStateException("OdsTemplateService is not configured");
        }
        ResultStatus status = ResultStatus.SKIPPED;
        int revision = Math.max(1, candidate.targetRevision());
        String projectKey = "default";
        if (!"CANCEL".equals(candidate.action())) {
            try {
                com.fasterxml.jackson.databind.ObjectMapper mapper = EVIDENCE_READER
                    .copy()
                    .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
                com.fasterxml.jackson.databind.JsonNode payload = mapper.readTree(command.applyPayloadJson());
                projectKey = payload.path("dbt").path("projectName").asText("default");
                com.fasterxml.jackson.databind.JsonNode evidence = candidate.evidenceJson() == null
                    ? mapper.createObjectNode()
                    : mapper.readTree(candidate.evidenceJson());
                UUID planId = parseUuid(evidence.path("planId").asText(null));
                UUID domainId = parseUuid(evidence.path("domainId").asText(null));
                String ownerDept = textOrNull(evidence.path("ownerDept").asText(null));
                String packageChecksum = textOrNull(evidence.path("packageChecksum").asText(null));
                ModelPackageContract.PackageModel matchedModel = null;
                for (com.fasterxml.jackson.databind.JsonNode node : payload.path("models")) {
                    if (candidate.dbtUniqueId().equals(node.path("dbtUniqueId").asText(null))) {
                        matchedModel = mapper.treeToValue(node, ModelPackageContract.PackageModel.class);
                        break;
                    }
                }
                if (matchedModel == null) {
                    throw new IllegalStateException("ODS template model missing from apply payload: " + candidate.dbtUniqueId());
                }
                var upsertCmd = odsTemplates.extractCommand(
                    command.tenantId(),
                    matchedModel,
                    projectKey,
                    packageChecksum,
                    null,
                    planId,
                    domainId,
                    ownerDept,
                    command.actorId()
                );
                var upserted = odsTemplates.upsert(upsertCmd);
                revision = upserted.template().revision();
                if (upserted.created()) {
                    status = ResultStatus.CREATED;
                } else if (upserted.revisionBumped()) {
                    status = ResultStatus.UPDATED;
                } else {
                    status = ResultStatus.SKIPPED;
                }
            } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
                throw new IllegalStateException("Failed to decode ODS template apply payload", ex);
            }
        }
        CandidateResult result = new CandidateResult(
            UUID.randomUUID(),
            command.sequence(),
            candidate.dbtUniqueId(),
            command.candidateIdempotencyKey(),
            command.candidateRequestHash(),
            status,
            null,
            revision,
            candidate.proposedModelSpecChecksum(),
            revision,
            candidate.proposedImplementationChecksum(),
            0,
            List.of(),
            Instant.now(),
            candidate.action(),
            projectKey,
            null,
            null,
            List.of()
        );
        return applyRepository.recordSuccess(
            command.tenantId(),
            command.runId(),
            command.attemptId(),
            command.ownerToken(),
            result
        );
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static String textOrNull(String raw) {
        return raw == null || raw.isBlank() ? null : raw.trim();
    }

    private ModelImportIdentityReassociation identities;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setIdentities(ModelImportIdentityReassociation identities) {
        this.identities = identities;
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper EVIDENCE_READER = new com.fasterxml.jackson.databind.ObjectMapper();

    /** S106 F5-T02: the package's governance values recorded by preview; absent on plans frozen before it. */
    private static com.fasterxml.jackson.databind.JsonNode acceptedBusiness(String evidenceJson) {
        if (evidenceJson == null || evidenceJson.isBlank()) return null;
        try {
            com.fasterxml.jackson.databind.JsonNode value = EVIDENCE_READER.readTree(evidenceJson).get("incomingBusiness");
            return value != null && value.isObject() ? value : null;
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
            return null;
        }
    }

    private static SaveImplementationCommand implementationForCandidate(
        SaveImplementationCommand command,
        String candidateIdempotencyKey
    ) {
        return new SaveImplementationCommand(
            command.inputMode(),
            command.inputs(),
            command.fieldMappings(),
            command.settings(),
            command.ownership(),
            command.materialization(),
            candidateIdempotencyKey + ":implementation"
        );
    }

    private static void requireExpectedModel(Candidate candidate, ModelSpecView model) {
        boolean retainCurrent = "SKIP".equals(candidate.action()) || "CANCEL".equals(candidate.action());
        boolean statusMismatch = retainCurrent
            ? !Objects.equals(model.status().name(), candidate.expectedModelStatus())
            : model.status() != ModelStatus.DRAFT;
        if (
            !Objects.equals(model.id(), candidate.targetModelSpecId()) ||
            model.revision() != candidate.targetRevision() ||
            !Objects.equals(model.checksum(), candidate.proposedModelSpecChecksum()) ||
            statusMismatch
        ) {
            throw new IllegalStateException("Applied ModelSpec does not match the frozen preview pins");
        }
    }

    private static void requireExpectedImplementation(Candidate candidate, ImplementationView implementation) {
        if (
            implementation.implementationRevision() != candidate.targetImplementationRevision() ||
            !Objects.equals(implementation.implementationChecksum(), candidate.proposedImplementationChecksum())
        ) {
            throw new IllegalStateException("Applied implementation does not match the frozen preview pins");
        }
    }

    public record Execution(
        String tenantId,
        String actorId,
        UUID runId,
        UUID attemptId,
        int sequence,
        Candidate candidate,
        String applyPayloadJson,
        String candidateIdempotencyKey,
        String candidateRequestHash,
        String ownerToken,
        Set<String> ownedTechnicalNodeIds
    ) {
        public Execution {
            ownedTechnicalNodeIds = ownedTechnicalNodeIds == null ? Set.of() : Set.copyOf(ownedTechnicalNodeIds);
        }

        public Execution(
            String tenantId,
            String actorId,
            UUID attemptId,
            int sequence,
            Candidate candidate,
            String applyPayloadJson,
            String candidateIdempotencyKey,
            String candidateRequestHash
        ) {
            this(
                tenantId,
                actorId,
                null,
                attemptId,
                sequence,
                candidate,
                applyPayloadJson,
                candidateIdempotencyKey,
                candidateRequestHash,
                null,
                Set.of()
            );
        }
    }
}
