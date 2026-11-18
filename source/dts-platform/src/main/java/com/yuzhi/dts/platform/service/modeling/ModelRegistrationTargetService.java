package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationEvidenceRepository.PublicationEntryEvidence;
import com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository;
import com.yuzhi.dts.platform.service.modeling.ModelExecutionTargetCatalogResolver.ResolvedCatalogTarget;
import com.yuzhi.dts.platform.service.modeling.ModelModuleFactsContract.ModelRef;
import com.yuzhi.dts.platform.service.modeling.ModelModuleFactsContract.Scope;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Resolves a catalog write against the same latest physical observation as the model output page. */
@Service
public class ModelRegistrationTargetService {
    private final ModelModuleFactsRepository facts;

    public ModelRegistrationTargetService(ModelModuleFactsRepository facts) {
        this.facts = facts;
    }

    public void lock(CandidateView candidate, List<UUID> modelIds) {
        facts.lockOutputModels(candidate.tenantId(), modelIds);
    }

    public ResolvedCatalogTarget forDiscovery(CandidateView candidate, PublicationEntryEvidence receipt, UUID observationId) {
        return resolve(candidate, receipt, observationId, true);
    }

    public ResolvedCatalogTarget forPublication(CandidateView candidate, PublicationEntryEvidence receipt) {
        return resolve(candidate, receipt, null, false);
    }

    private ResolvedCatalogTarget resolve(CandidateView candidate, PublicationEntryEvidence receipt, UUID observationId, boolean currentHead) {
        var model = new ModelRef(receipt.modelSpecId(), receipt.modelRevision(), receipt.modelChecksum());
        var scope = new Scope(model, candidate.environment(), candidate.executionTargetKey(), null);
        var physical = facts.registrationTarget(candidate.tenantId(), scope, currentHead, receipt, observationId)
            .orElseThrow(() -> new ModelReleaseCandidateException("MODEL_DATA_REGISTRATION_STALE",
                "产出已变化或缺少物理身份，请重新核验模型产出后刷新登记。", ModelReleaseCandidateException.Kind.CONFLICT));
        return new ResolvedCatalogTarget(candidate.executionTargetKey(), physical.dataSourceId(), receipt.adapter());
    }
}
