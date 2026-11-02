package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CreateCandidateCommand;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.PreviewCommand;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Strategy;
import java.util.Set;
import java.util.UUID;

/** Pure scope conversion shared without adding preparation logic to the application facade. */
final class ModelMaterializationScopeSupport {
    private ModelMaterializationScopeSupport() {}
    static Set<UUID> candidateRoots(CandidateView candidate) {
        Set<UUID> explicit = candidate
            .entries()
            .stream()
            .filter(entry -> "MATERIALIZATION_ROOT".equals(entry.selectedReason()))
            .map(ModelReleaseCandidateContract.EntryView::modelSpecId)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (!explicit.isEmpty()) return explicit;
        return candidate
            .entries()
            .stream()
            .filter(entry -> !"AUTO_DEPENDENCY".equals(entry.selectedReason()))
            .map(ModelReleaseCandidateContract.EntryView::modelSpecId)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    static PreviewCommand materializationCommand(
        UUID planId,
        CreateCandidateCommand command,
        Strategy strategy
    ) {
        return new PreviewCommand(
            planId,
            command.environment(),
            command
                .entries()
                .stream()
                .map(ModelReleaseCandidateContract.ScopeEntryCommand::modelSpecId)
                .toList(),
            strategy
        );
    }

}
