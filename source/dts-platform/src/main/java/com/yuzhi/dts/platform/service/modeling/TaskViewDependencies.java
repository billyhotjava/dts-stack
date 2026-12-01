package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.StructureBuildBinding;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Pin;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Frozen view inputs of the selected writer(s), including views used by another frozen view. */
final class TaskViewDependencies {
    private final Map<UUID, Set<Pin>> byConsumer = new HashMap<>();

    TaskViewDependencies(List<FrozenDbtView> views) {
        for (var view : views) {
            for (UUID consumer : view.consumers()) {
                byConsumer.computeIfAbsent(consumer, ignored -> new LinkedHashSet<>()).add(view.pin());
            }
        }
    }

    Set<Pin> inputs(Collection<UUID> outputs) {
        var pending = new ArrayDeque<>(outputs);
        var used = new LinkedHashSet<Pin>();
        while (!pending.isEmpty()) {
            for (var pin : byConsumer.getOrDefault(pending.removeFirst(), Set.of())) {
                if (used.add(pin)) pending.addLast(pin.modelSpecId());
            }
        }
        return used;
    }

    static boolean matches(Pin input, StructureBuildBinding build) {
        return build != null && input.dbtUniqueId().equals(build.dbtUniqueId())
            && input.modelRevision() == build.modelRevision() && input.modelChecksum().equals(build.modelChecksum())
            && input.implementationRevision() == build.implementationRevision()
            && input.implementationChecksum().equals(build.implementationChecksum());
    }

    static boolean matches(PlanningViewMember member, StructureBuildBinding build) {
        return build != null && member.targetIdentifier().equals(build.targetIdentifier())
            && member.modelRevision() == build.modelRevision() && member.modelChecksum().equals(build.modelChecksum())
            && member.implementationRevision() == build.implementationRevision()
            && member.implementationChecksum().equals(build.implementationChecksum())
            && member.artifactChecksum().equals(build.artifactChecksum());
    }
}
