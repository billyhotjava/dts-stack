package com.yuzhi.dts.platform.service.modeling;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Data availability cannot hide pending structural preparation or an ownership failure. */
public final class OdsDataReadiness {
    private OdsDataReadiness() {}
    public static boolean ready(OdsPreparationService.Preparation preparation) {
        return preparation.managed() && preparation.action()==OdsSchemaDiff.Action.REUSE &&
            preparation.blockers().isEmpty() &&
            Set.of("READY_CONFIRMED","READY_INGESTED","READY_EMPTY").contains(preparation.dataState());
    }

    /**
     * True when the model is an ODS that is not ready, or reads (through model inputs) from one. Shared by the
     * build-check preview and the dispatch executor so both apply the same rule.
     */
    public static boolean pending(
            UUID id,
            ModelImplementationDependencyService.PlanResolution resolution,
            Map<UUID, OdsPreparationService.Preparation> views,
            Set<UUID> visited) {
        if (!visited.add(id)) return false;
        var view = views.get(id);
        if (view != null) return !ready(view);
        var node = resolution.models().get(id);
        return node != null
                && node.dependencySnapshot().modelInputs().stream()
                        .anyMatch(input -> pending(input.modelSpecId(), resolution, views, visited));
    }

    /** The ODS tables, directly or through other models, whose data the model still waits for. */
    public static java.util.SortedSet<String> waitingFor(
            UUID id,
            ModelImplementationDependencyService.PlanResolution resolution,
            Map<UUID, OdsPreparationService.Preparation> views) {
        java.util.SortedSet<String> tables = new java.util.TreeSet<>();
        collect(id, resolution, views, new java.util.HashSet<>(), tables);
        return tables;
    }

    private static void collect(
            UUID id,
            ModelImplementationDependencyService.PlanResolution resolution,
            Map<UUID, OdsPreparationService.Preparation> views,
            Set<UUID> visited,
            Set<String> tables) {
        if (!visited.add(id)) return;
        var view = views.get(id);
        if (view != null) {
            if (!ready(view)) tables.add(view.tableName());
            return;
        }
        var node = resolution.models().get(id);
        if (node == null) return;
        for (var input : node.dependencySnapshot().modelInputs()) collect(input.modelSpecId(), resolution, views, visited, tables);
    }
}
