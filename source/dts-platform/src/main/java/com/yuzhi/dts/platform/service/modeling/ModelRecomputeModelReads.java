package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.ScopedProjectException;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputFact;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.SourceBatch;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.UpstreamInput;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.View;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Associates batch and upstream receipts with the fixed SQL actually read by each prior output. */
@Service
class ModelRecomputeModelReads {
    record Inputs(List<SourceBatch> sources, List<InputFact> facts, Set<UpstreamInput> upstreams, Set<UUID> inRunParents) {}
    record Evidence(Map<UUID, Inputs> byModel, Map<UUID, Set<UUID>> inTaskParents) {}

    private final ModelRunPlanRepository plans;
    private final ModelRunPlanService runPlans;

    ModelRecomputeModelReads(ModelRunPlanRepository plans, ModelRunPlanService runPlans) {
        this.plans = plans;
        this.runPlans = runPlans;
    }

    Evidence resolve(String tenant, UUID plan, UUID binding, Map<UUID, View> histories) {
        try {
            return resolveFixed(tenant, plan, binding, histories);
        } catch (ModelSpecException | ScopedProjectException unavailable) {
            // Older runs may lack a usable fixed dependency bundle. Their unassigned receipts remain advisory.
            return new Evidence(Map.of(), Map.of());
        }
    }

    private Evidence resolveFixed(String tenant, UUID plan, UUID binding, Map<UUID, View> histories) {
        var stored = plans.scope(tenant, plan, binding);
        var scope = runPlans.withInputViews(tenant, stored, runPlans.verifiedDeployment(stored.bundleChecksum()));
        Map<String, UUID> nodes = new LinkedHashMap<>();
        for (var entry : scope.entries()) nodes.put(ModelRunSelection.selector(entry), entry.modelSpecId());
        var ods = new LinkedHashMap<String, UUID>();
        runPlans.deployedOdsInputs(tenant, plan, scope.bundleChecksum()).forEach((id, ref) -> ods.put(ref.dbtRef(), id));
        var graph = ModelRunSelection.readGraph(scope, ods.keySet());
        Map<String, Set<UUID>> imported = new HashMap<>();
        ImportedDbtSourceDefinitions.storedDefinitions(scope.entries()).forEach(definition ->
            imported.computeIfAbsent(definition.key(), ignored -> new HashSet<>()).add(definition.sourceBindingId()));

        Map<UUID, Inputs> byModel = new LinkedHashMap<>();
        Map<UUID, Set<UUID>> inTaskParents = new LinkedHashMap<>();
        for (var entry : scope.entries()) {
            String node = ModelRunSelection.selector(entry);
            var reads = graph.get(node);
            var parents = new LinkedHashSet<UUID>();
            for (String ref : reads.references()) if (nodes.containsKey(ref)) parents.add(nodes.get(ref));
            inTaskParents.put(entry.modelSpecId(), Set.copyOf(parents));
            var history = histories.get(entry.modelSpecId());
            if (history != null && scope.scopeChecksum().equals(history.scopeChecksum()) && scope.bundleChecksum().equals(history.bundleChecksum())) {
                var input = forHistory(node, history, graph, nodes, ods, imported);
                if (input != null) byModel.put(entry.modelSpecId(), input);
            }
        }
        return new Evidence(Map.copyOf(byModel), Map.copyOf(inTaskParents));
    }

    private static Inputs forHistory(String root, View history, Map<String, ModelRunSelection.Reads> graph,
        Map<String, UUID> nodes, Map<String, UUID> ods, Map<String, Set<UUID>> imported) {
        if (history.inputs() == null || history.upstreams() == null || history.estimates() == null) return null;
        var computed = new HashSet<UUID>();
        for (var estimate : history.estimates()) if ("MODEL".equals(estimate.kind())) computed.add(estimate.objectId());
        if (!computed.contains(nodes.get(root))) return null;
        Map<String, Set<UUID>> aliases = new HashMap<>();
        for (var input : history.inputs()) {
            String relation = (input.schemaName() + "." + input.tableName()).toLowerCase(Locale.ROOT);
            aliases.computeIfAbsent(relation, ignored -> new HashSet<>()).add(input.sourceBindingId());
            imported.forEach((alias, ids) -> {
                if (ids.contains(input.sourceBindingId())) aliases.computeIfAbsent(alias, ignored -> new HashSet<>()).add(input.sourceBindingId());
            });
        }
        Map<String, UpstreamInput> upstream = new HashMap<>();
        for (var value : history.upstreams()) {
            if (upstream.putIfAbsent(ModelRunSelection.selector(value.pin().dbtUniqueId()), value) != null) return null;
        }

        Set<UUID> sourceIds = new HashSet<>();
        Set<UUID> parents = new HashSet<>();
        Set<UpstreamInput> upstreams = new HashSet<>();
        Set<String> seen = new HashSet<>();
        var pending = new java.util.ArrayDeque<String>();
        pending.add(root);
        while (!pending.isEmpty()) {
            var node = pending.removeFirst();
            if (!seen.add(node)) continue;
            var reads = graph.get(node);
            for (String alias : reads.sources()) {
                var candidates = aliases.get(alias);
                if (candidates == null || candidates.size() != 1) return null;
                sourceIds.add(candidates.iterator().next());
            }
            for (String ref : reads.references()) {
                UUID model = nodes.get(ref);
                if (model != null && computed.contains(model)) {
                    parents.add(model);
                    pending.add(ref);
                } else if (ods.containsKey(ref)) sourceIds.add(ods.get(ref));
                else if (upstream.containsKey(ref)) upstreams.add(upstream.get(ref));
                else return null;
            }
        }
        var sources = history.request().sources().stream().filter(source -> sourceIds.contains(source.sourceBindingId())).toList();
        var facts = history.inputs().stream().filter(fact -> sourceIds.contains(fact.sourceBindingId())).toList();
        if (sources.size() != sourceIds.size() || facts.size() != sourceIds.size()) return null;
        return new Inputs(sources, facts, Set.copyOf(upstreams), Set.copyOf(parents));
    }
}
