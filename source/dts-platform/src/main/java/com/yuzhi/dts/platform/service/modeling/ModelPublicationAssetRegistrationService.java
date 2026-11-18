package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationEvidenceRepository.PublicationEntryEvidence;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelAssetRegistrationTaskRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelAssetRegistrationTaskRepository.TaskView;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.ImplementationView;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.LifecycleEventView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.serving.CatalogModelServingService;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

/** Consumes an immutable publication snapshot through the existing asset-registration worker. */
@Service
public class ModelPublicationAssetRegistrationService {
    private static final int MAX_PAYLOAD_BYTES = 8 * 1024 * 1024;
    private final ObjectMapper mapper;
    private final ModelAssetRegistrationTaskRepository tasks;
    private final ModelRegistrationTargetService targets;
    private final CandidatePublicationRepository publications;
    private final CatalogModelServingService serving;
    private final ModelPublicationAssetObservationAdapter observations;

    public ModelPublicationAssetRegistrationService(ObjectMapper mapper, ModelAssetRegistrationTaskRepository tasks,
        ModelRegistrationTargetService targets, CandidatePublicationRepository publications,
        CatalogModelServingService serving, ModelPublicationAssetObservationAdapter observations) {
        this.mapper = mapper;
        this.tasks = tasks;
        this.targets = targets;
        this.publications = publications;
        this.serving = serving;
        this.observations = observations;
    }

    public void enqueue(CandidateView candidate, String actor, List<Publication> units, Instant now) {
        if (units.isEmpty() || units.size() > 200) throw new IllegalArgumentException("Publication scope must contain 1 to 200 models");
        Payload payload = new Payload(1, candidate, actor, List.copyOf(units), now);
        String encoded;
        try {
            encoded = mapper.writeValueAsString(payload);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Publication registration snapshot could not be serialized", failure);
        }
        if (encoded.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("Publication registration snapshot exceeds 8 MiB");
        }
        tasks.enqueuePublication(candidate.tenantId(), candidate.id(), candidate.version(), candidate.planId(),
            candidate.environment(), encoded, now);
    }

    public Payload read(TaskView task, String encoded) {
        Payload payload;
        try {
            payload = mapper.readValue(encoded, Payload.class);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Stored publication registration snapshot is invalid", failure);
        }
        if (payload.schemaVersion() != 1 ||
            !Objects.equals(task.tenantId(), payload.candidate().tenantId()) ||
            !Objects.equals(task.candidateId(), payload.candidate().id()) ||
            !Objects.equals(task.planId(), payload.candidate().planId()) ||
            !Objects.equals(task.environment(), payload.candidate().environment()) ||
            task.builtCandidateVersion() != payload.candidate().version() ||
            payload.units().isEmpty() || payload.units().size() > 200) {
            throw new IllegalStateException("Stored publication registration scope does not match its task");
        }
        return payload;
    }

    /** Caller holds the plan and attempt locks and supplies the original publisher's authorization. */
    public void register(Payload payload) {
        CandidateView candidate = payload.candidate();
        if (!publications.isLatestPublication(candidate, payload.units().stream().map(unit -> unit.release().id()).toList())) {
            throw new ModelReleaseCandidateException("MODEL_ASSET_PUBLICATION_SUPERSEDED",
                "待登记的发布版本已撤回或被新版本替代", ModelReleaseCandidateException.Kind.CONFLICT);
        }
        targets.lock(candidate, payload.units().stream().map(unit -> unit.observation().modelSpecId()).toList());
        for (Publication unit : payload.units()) {
            var target = targets.forPublication(candidate, unit.observation());
            var binding = publications.registerModel(candidate, target, unit.observation(), unit.model(),
                unit.release(), payload.actorId(), payload.publishedAt());
            observations.observePublishedAsset(candidate, target, unit.observation(), unit.model(), binding, payload.publishedAt());
            serving.projectLatestPublication(candidate, unit.model(), unit.implementation(), target, binding.physicalAssetId());
            serving.promoteSuccessfulServing(candidate, unit.model(), unit.implementation(), target, binding.physicalAssetId());
        }
    }

    public record Publication(PublicationEntryEvidence observation, ModelSpecView model,
        ImplementationView implementation, LifecycleEventView release) {}
    public record Payload(int schemaVersion, CandidateView candidate, String actorId,
        List<Publication> units, Instant publishedAt) {}
}
