package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryAction;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** One review decision for release commands and their visible actions. */
@Component
public class ReleaseActionPolicy {
    public enum ReviewMode { NONE, ALL }
    private final ReviewMode reviewMode;

    public ReleaseActionPolicy(@Value("${dts.modeling.release.review:NONE}") String reviewMode) {
        this.reviewMode = ReviewMode.valueOf(reviewMode);
    }

    public boolean reviewRequired() {
        return reviewMode == ReviewMode.ALL;
    }

    public List<DeliveryAction> allowedActions(CandidateView candidate, String actorId, Set<DeliveryActorRole> duties) {
        return candidate.status().allowedActions().stream()
            .filter(action -> reviewRequired()
                ? action != DeliveryAction.PUBLISH || !Set.of(DeliveryStatus.QUALITY_PASSED, DeliveryStatus.REVIEW_PENDING).contains(candidate.status())
                : !Set.of(DeliveryAction.SUBMIT_REVIEW, DeliveryAction.APPROVE, DeliveryAction.REJECT).contains(action))
            .filter(action -> duties.stream().anyMatch(role ->
                action.isAllowedFor(candidate.status(), role, actorId, candidate.audit())))
            .toList();
    }

    public void require(DeliveryAction action, CandidateView candidate, String actorId, Set<DeliveryActorRole> duties) {
        if (!allowedActions(candidate, actorId, duties).contains(action)) {
            String message;
            if (!reviewRequired() && Set.of(DeliveryAction.SUBMIT_REVIEW, DeliveryAction.APPROVE, DeliveryAction.REJECT).contains(action)) {
                message = "当前未启用发布审核，请直接发布";
            } else if (reviewRequired() && action == DeliveryAction.PUBLISH &&
                Set.of(DeliveryStatus.QUALITY_PASSED, DeliveryStatus.REVIEW_PENDING).contains(candidate.status())) {
                message = "请提交审核，由其他审核人员通过后自动发布";
            } else if (Set.of(DeliveryAction.APPROVE, DeliveryAction.REJECT).contains(action) &&
                actorId.equals(candidate.audit().submittedBy())) {
                message = "提交人不能审核自己提交的发布单";
            } else {
                message = "当前状态或发布职责不允许此操作";
            }
            throw new ModelReleaseCandidateException("MODEL_RELEASE_CANDIDATE_DUTY_FORBIDDEN",
                message, ModelReleaseCandidateException.Kind.FORBIDDEN,
                Map.of("candidateId", candidate.id(), "currentStatus", candidate.status(), "requiredDuty", action.requiredRole()));
        }
    }
}
