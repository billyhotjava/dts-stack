package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationEvidenceRepository;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationEvidenceRepository.PublicationEntryEvidence;
import com.yuzhi.dts.platform.repository.modeling.ModelAssetRegistrationTaskRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelModuleFactsContract.ModelRef;
import com.yuzhi.dts.platform.service.modeling.ModelModuleFactsContract.PhysicalTarget;
import com.yuzhi.dts.platform.service.modeling.ModelModuleFactsContract.Scope;
import com.yuzhi.dts.platform.service.modeling.ModelModuleFactsContract.Structure;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelType;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Model-owned output evidence for Catalog. Legacy batch details are resolved here for old observations. */
@Service
public class ModelCatalogOutputEvidenceService {
    private final ModelSpecApplicationService models;
    private final ModelModuleFactsRepository facts;
    private final ModelSpecPlanWriteAccessPort access;
    private final ModelMaterializationProperties properties;
    private final ModelReleaseCandidateRepository candidates;
    private final CandidatePublicationEvidenceRepository legacyEvidence;
    private final ModelExecutionTargetCatalogResolver legacyTarget;
    private final ModelAssetRegistrationTaskRepository tasks;

    public ModelCatalogOutputEvidenceService(ModelSpecApplicationService models, ModelModuleFactsRepository facts,
        ModelSpecPlanWriteAccessPort access, ModelMaterializationProperties properties,
        ModelReleaseCandidateRepository candidates, CandidatePublicationEvidenceRepository legacyEvidence,
        ModelExecutionTargetCatalogResolver legacyTarget, ModelAssetRegistrationTaskRepository tasks) {
        this.models = models;
        this.facts = facts;
        this.access = access;
        this.properties = properties;
        this.candidates = candidates;
        this.legacyEvidence = legacyEvidence;
        this.legacyTarget = legacyTarget;
        this.tasks = tasks;
    }

    public Evidence current(String tenant, String actor, UUID modelId, String environment, UUID candidateHint) {
        if (environment == null || !environment.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new ModelSpecException("MODEL_ASSET_OUTPUT_ENVIRONMENT_INVALID", "请选择有效的模型产出环境",
                ModelSpecException.Kind.BAD_REQUEST);
        }
        ModelSpecView model = models.get(tenant, modelId);
        Scope scope = new Scope(new ModelRef(modelId, model.revision(), model.checksum()), environment,
            properties.getExecutionTargetKey(), null);
        Structure structure = facts.structure(tenant, scope).orElse(null);
        if (structure == null || !structure.verified() || !structure.relationExists() || !structure.matchesRequestedDefinition()) {
            return result(model, environment, false, null, null, null);
        }
        var implementation = facts.implementation(tenant, scope).orElse(null);
        if (implementation == null || implementation.reference().revision() != structure.implementation().revision()
            || !implementation.reference().checksum().equals(structure.implementation().checksum())) {
            return result(model, environment, false, null, null, null);
        }

        var physical = structure.physicalTarget();
        if (physical != null && physical.objectId() != null) {
            return result(model, environment, true, physical, null, null);
        }
        return legacyEvidence(model, scope, tenant, actor, structure, candidateHint);
    }

    private Evidence legacyEvidence(ModelSpecView model, Scope scope, String tenant, String actor, Structure structure,
        UUID candidateHint) {
        // A legacy link may name a build. Use it only when it is the build of the selected output.
        UUID candidateId = structure.deploymentId();
        if (candidateId == null) {
            return result(model, scope.environment(), true, null, null, null);
        }
        if (candidateHint != null && !candidateHint.equals(candidateId)) {
            return result(model, scope.environment(), false, null, null, null);
        }
        CandidateView candidate = candidates.find(tenant, candidateId)
            .filter(item -> item.planId().equals(model.planId()) && item.environment().equals(scope.environment())
                && item.executionTargetKey().equals(scope.executionTargetKey()))
            .filter(item -> item.entries().stream().anyMatch(entry -> entry.modelSpecId().equals(model.id())
                && entry.revision() == model.revision() && entry.checksum().equals(model.checksum())))
            .orElse(null);
        if (candidate == null) return result(model, scope.environment(), true, null, null, null);

        var task = tasks.findByCandidate(tenant, candidate.id()).orElse(null);
        boolean canMaintain = actor != null && access.canEdit(tenant, model.id(), actor)
            && access.canMaintain(tenant, model.planId(), actor);
        RegistrationTask taskView = task == null ? null : new RegistrationTask(task.id(), task.builtCandidateVersion(),
            task.state().name(), task.attempts(), task.lastErrorCode(), task.lastErrorMessage(),
            canMaintain && !"MODEL_ASSET_PUBLICATION_SUPERSEDED".equals(task.lastErrorCode()));
        PhysicalTarget target;
        try {
            PublicationEntryEvidence output = legacyEvidence.requireRegistrationOutput(candidate, model.id());
            if (!output.pipelineRunGroupId().equals(structure.pipelineRunGroupId())
                || output.implementationRevision() != structure.implementation().revision()
                || !output.implementationChecksum().equals(structure.implementation().checksum())) {
                return result(model, scope.environment(), true, null, taskView, null);
            }
            target = PhysicalTarget.observed(tenant, scope.environment(), output.adapter(), legacyTarget.resolve(candidate).sourceId(),
                output.databaseName(), output.schemaName(), output.identifier(), null);
        } catch (ModelReleaseCandidateException failure) {
            if (!"MODEL_RELEASE_CURRENT_PHYSICAL_OBSERVATION_REQUIRED".equals(failure.code())
                && !"MODEL_RELEASE_CATALOG_SOURCE_UNAVAILABLE".equals(failure.code())
                && !"MODEL_RELEASE_EXECUTION_TARGET_NOT_CURRENT".equals(failure.code())) throw failure;
            return result(model, scope.environment(), true, null, taskView, null);
        }
        LegacyRegistration command = target != null && task == null && canMaintain
            && (candidate.status() == DeliveryStatus.BUILT || candidate.status() == DeliveryStatus.QUALITY_RUNNING)
            ? new LegacyRegistration(candidate.id(), candidate.version(), model.revision(), model.checksum()) : null;
        return result(model, scope.environment(), true, target, taskView, command);
    }

    private static Evidence result(ModelSpecView model, String environment, boolean verified, PhysicalTarget target,
        RegistrationTask task, LegacyRegistration registration) {
        return new Evidence(model.id(), model.revision(), model.checksum(), model.name(), model.modelType() == ModelType.SOURCE,
            environment, verified, target, task, registration);
    }

    public record RegistrationTask(UUID id, int buildVersion, String state, int attempts, String errorCode,
        String errorMessage, boolean canRetry) {}
    public record LegacyRegistration(UUID candidateId, int candidateVersion, int modelRevision, String modelChecksum) {}
    public record Evidence(UUID modelSpecId, int modelRevision, String modelChecksum, String modelName, boolean sourceModel,
        String environment, boolean verified, PhysicalTarget target, RegistrationTask task,
        LegacyRegistration registration) {}
}
