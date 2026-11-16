package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository;
import com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository.ObservationWrite;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Commits observed relations and per-model success together after warehouse probing has finished. */
@Service
public class PlanOperationalRunEvidenceService {
    private final PlanOperationalRunRepository runs;
    private final PhysicalRelationObservationRepository observations;

    public PlanOperationalRunEvidenceService(PlanOperationalRunRepository runs,PhysicalRelationObservationRepository observations) {
        this.runs=runs;
        this.observations=observations;
    }

    @Transactional
    public boolean save(UUID group,UUID invocation,List<ObservationWrite> evidence,Instant now) {
        if (!runs.acceptEvidence(group)) return false;
        for (var item:evidence) {
            if (!group.equals(item.pipelineRunGroupId())) throw new IllegalArgumentException("Observation belongs to another run");
            if (item.verified() && !runs.recordVerifiedNode(group,item.pipelineRunId(),invocation,now)) {
                throw new PlanExecutionException("MODEL_DBT_RUN_IDENTITY_MISMATCH","已核验模型与运行实例不一致",PlanExecutionException.Kind.CONFLICT);
            }
        }
        observations.appendAll(evidence);
        return true;
    }
}
