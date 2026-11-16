package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelDefinitionPublicationRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository;
import com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.EventType;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Existing lifecycle ledger owns this metadata operation; no fake pipeline run or data-success receipt is created. */
@Service
public class ModelStructureConfirmationCommitService {
    private final ModelDefinitionPublicationRepository locks;
    private final ModelLifecycleRepository events;
    private final PhysicalRelationObservationRepository observations;
    private final ModelSpecApplicationService models;
    private final ModelSpecPlanWriteAccessPort access;
    private final ReleaseDutyResolver duties;
    public ModelStructureConfirmationCommitService(ModelDefinitionPublicationRepository locks,ModelLifecycleRepository events,
        PhysicalRelationObservationRepository observations,ModelSpecApplicationService models,ModelSpecPlanWriteAccessPort access,ReleaseDutyResolver duties) {
        this.locks=locks; this.events=events; this.observations=observations; this.models=models; this.access=access; this.duties=duties;
    }
    @Transactional(timeout=10)
    public ModelStructureConfirmationService.Result commit(String tenant,String actor,UUID plan,
        ModelStructureConfirmationService.Command command,ModelStructureChangePlanService.Plan preview,
        ModelStructureChangePlanService.Entry entry,String payloadHash) {
        ModelStructureConfirmationService.requireOperator(tenant,actor,plan,access,duties);
        var locked=locks.lockModel(tenant,command.modelSpecId()).orElseThrow(ModelStructureConfirmationService::stale);
        if ("ARCHIVED".equals(locked.status())) throw ModelStructureConfirmationService.stale();
        if (locks.withdrawn(tenant,command.modelSpecId(),entry.publicationId())) throw ModelStructureConfirmationService.stale();
        var replay=events.findEvent(tenant,command.modelSpecId(),EventType.STRUCTURE_CONFIRMATION,command.idempotencyKey());
        if (replay.isPresent()) return ModelStructureConfirmationService.receipt(replay.orElseThrow(),payloadHash,true);
        var model=models.revision(tenant,new ModelSpecContract.ModelRevisionRef(command.modelSpecId(),entry.definition().revision()));
        if (!plan.equals(model.planId()) || !entry.definition().checksum().equals(model.checksum())) throw ModelStructureConfirmationService.stale();
        var identity=observations.latestIdentities(tenant,preview.environment(),preview.executionTargetKey(),List.of(model.id())).get(model.id());
        if (identity==null || !identity.observationId().equals(entry.sourceObservationId())) throw ModelStructureConfirmationService.stale();
        var details=new LinkedHashMap<String,Object>();
        details.put("scope","PHYSICAL_STRUCTURE_OWNERSHIP"); details.put("payloadHash",payloadHash);
        details.put("sourceObservationId",entry.sourceObservationId()); details.put("target",entry.target());
        details.put("environment",preview.environment()); details.put("executionTargetKey",preview.executionTargetKey());
        details.put("structureFingerprint",entry.expectedFingerprint()); details.put("retainedJobs",entry.retainedJobs());
        details.put("implementationRevision",entry.implementationRevision()); details.put("implementationChecksum",entry.implementationChecksum());
        var event=events.recordEvent(tenant,actor,model,EventType.STRUCTURE_CONFIRMATION,"CONFIRMED",command.idempotencyKey(),
            command.comment().trim(),entry.sourceObservationId().toString(),details,null,Instant.now());
        return ModelStructureConfirmationService.receipt(event,payloadHash,false);
    }
}
