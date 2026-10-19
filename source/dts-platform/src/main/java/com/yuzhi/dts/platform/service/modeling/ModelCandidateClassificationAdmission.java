package com.yuzhi.dts.platform.service.modeling;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException.Kind;
import java.util.List;
import java.util.Map;

/** Existing per-model classification admission shared by candidate publication. */
final class ModelCandidateClassificationAdmission {
    private ModelCandidateClassificationAdmission() {}
    public static void require(ModelClassificationPublishGate classificationGate, String tenantId, CandidateView candidate, String triggerRef) {
        List<Map<String, Object>> blocked = candidate
            .entries()
            .stream()
            .map(entry ->
                classificationGate.admitAndSeal(
                    tenantId,
                    entry.modelSpecId(),
                    entry.revision(),
                    entry.checksum(),
                    triggerRef
                )
            )
            .filter(decision -> !decision.ready())
            .map(decision ->
                Map.<String, Object>of(
                    "modelSpecId",
                    decision.modelSpecId(),
                    "revision",
                    decision.revision(),
                    "blockers",
                    decision.blockers()
                )
            )
            .toList();
        if (!blocked.isEmpty()) {
            throw new ModelReleaseCandidateException(
                "MODEL_RELEASE_CLASSIFICATION_BLOCKED",
                "Release candidate classification evidence is incomplete",
                Kind.UNPROCESSABLE,
                Map.of("candidateId", candidate.id(), "models", blocked)
            );
        }
    }

}
