package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelRevisionRef;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Pin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Fixed model references for partial deployments of generated implementations. */
@Service
public class GeneratedModelDependencyPins {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DEPLOYMENT_FILE = ".dts-generated-dependencies.json";
    private static final String PINS = """
        jsonb_to_recordset(?::jsonb) as requested(
            "modelSpecId" uuid, "modelRevision" int, "modelChecksum" varchar,
            "implementationRevision" int, "implementationChecksum" varchar,
            "candidateId" uuid)
        """;

    private final JdbcTemplate jdbc;
    private final OdsTemplateRepository odsTemplates;
    private final ModelingSourceScopeGuard access;

    public GeneratedModelDependencyPins(JdbcTemplate jdbc, OdsTemplateRepository odsTemplates, ModelingSourceScopeGuard access) {
        this.jdbc = jdbc;
        this.odsTemplates = odsTemplates;
        this.access = access;
    }

    public List<Pin> freeze(String tenant, UUID plan, String environment, String targetKey, List<CandidateArtifactEntry> roots,
        Map<UUID, UUID> candidateIds) {
        return freeze(tenant, plan, environment, targetKey, roots, candidateIds, new LinkedHashMap<>(), new LinkedHashMap<>(), Set.of());
    }

    private List<Pin> freeze(String tenant, UUID plan, String environment, String targetKey, List<CandidateArtifactEntry> roots,
        Map<UUID, UUID> candidateIds, Map<UUID, Set<UUID>> consumers, Map<UUID, FrozenDbtView.Inputs> viewInputs, Set<UUID> expandedViews) {
        Map<UUID, CandidateArtifactEntry> selected = new LinkedHashMap<>();
        roots.forEach(root -> selected.put(root.modelSpecId(), root));
        if (selected.isEmpty()) return List.of();
        String request = encode(roots.stream().map(root -> new Root(root.modelSpecId(), root.modelRevision(), root.modelChecksum(),
            root.implementationRevision(), root.implementationChecksum(), candidateIds.get(root.modelSpecId()))).toList());
        List<FrozenRoot> inputs = jdbc.query("""
            select requested."modelSpecId", revision.input_mode, revision.inputs_json::text, definition.snapshot_json::text
              from %s
              join modeling_model_spec_revision definition
                on definition.tenant_id=? and definition.model_spec_id=requested."modelSpecId"
               and definition.revision=requested."modelRevision" and definition.content_checksum=requested."modelChecksum"
               and definition.contract_version=2
              join modeling_model_implementation implementation
                on implementation.tenant_id=definition.tenant_id and implementation.plan_id=?
               and implementation.model_spec_id=definition.model_spec_id
              join modeling_model_implementation_revision revision
                on revision.tenant_id=definition.tenant_id and revision.implementation_id=implementation.id
               and revision.revision=requested."implementationRevision" and revision.content_checksum=requested."implementationChecksum"
            """.formatted(PINS), (row, index) -> new FrozenRoot(row.getObject(1, UUID.class), row.getString(2),
                parse(row.getString(3)), parse(row.getString(4))), request, tenant, plan);
        if (inputs.size() != selected.size() || inputs.stream().map(FrozenRoot::modelSpecId).distinct().count() != selected.size()) {
            throw invalid("任务缺少唯一的固定模型版本");
        }
        List<Declared> declared = new ArrayList<>();
        for (FrozenRoot input : inputs) {
            if (expandedViews.contains(input.modelSpecId())) {
                var sourceRefs = input.definition().get("sourceRefs");
                viewInputs.put(input.modelSpecId(), new FrozenDbtView.Inputs(input.mode(), input.inputs().toString(),
                    sourceRefs == null || sourceRefs.isNull() ? null : sourceRefs.toString()));
            }
            if ("UPSTREAM_MODEL".equals(input.mode())) {
                for (var row : input.inputs()) {
                    var ref = reference(row);
                    var pin = inputPin(ref, row);
                    declared.add(new Declared(input.modelSpecId(), ref, pin, true));
                }
            }
            if (!"GENERATED".equals(input.mode())) continue;
            var owner = selected.get(input.modelSpecId());
            Map<ModelRevisionRef, Pin> generated = generatedPins(owner, input.inputs());
            var references = new java.util.LinkedHashSet<ModelRevisionRef>();
            addRefs(references, input.definition().path("dependsOn"));
            addRefs(references, input.definition().path("dimensionRefs"));
            references.addAll(generated.keySet());
            for (var ref : references) declared.add(new Declared(owner.modelSpecId(), ref, generated.get(ref), false));
        }
        if (declared.isEmpty()) return List.of();
        var retired = odsTemplates.findRetiredModelTables(tenant, declared.stream().map(d -> d.ref().modelSpecId()).distinct().toList());
        Map<UUID, Pin> result = new LinkedHashMap<>();
        List<Declared> legacy = new ArrayList<>();
        for (Declared dependency : declared) {
            var ref = dependency.ref();
            if (!dependency.explicit() && retired.containsKey(ref)) continue;
            consumers.computeIfAbsent(ref.modelSpecId(), ignored -> new LinkedHashSet<>()).add(dependency.owner());
            var inside = selected.get(ref.modelSpecId());
            if (inside != null) {
                if (inside.modelRevision() != ref.revision() || dependency.pin() != null && !dependency.pin().equals(pin(inside))) {
                    throw invalid("所选上游模型版本与固定依赖不一致");
                }
                if (dependency.pin() == null && expandedViews.contains(ref.modelSpecId())) legacy.add(dependency);
            } else if (dependency.pin() == null) {
                legacy.add(dependency);
            } else {
                addPin(result, dependency.pin());
            }
        }
        if (!legacy.isEmpty()) {
            var evidence = legacyEvidence(request, tenant, plan, environment, targetKey);
            for (Declared dependency : legacy) {
                var matches = evidence.stream().filter(item -> item.owner().equals(dependency.owner())
                    && dependency.ref().equals(new ModelRevisionRef(item.pin().modelSpecId(), item.pin().modelRevision())))
                    .map(Evidence::pin).distinct().toList();
                if (matches.size() != 1) throw invalid("外部上游缺少唯一的历史构建版本，请重新提交加工配置后部署");
                var match = matches.getFirst();
                var inside = selected.get(match.modelSpecId());
                if (inside == null) addPin(result, match);
                else if (!match.equals(pin(inside))) throw invalid("所选视图与历史构建的实现版本不一致");
            }
        }
        if (result.size() > 100) throw invalid("一次任务最多引用 100 个外部上游模型");
        if (!result.isEmpty()) access.requireModels(tenant, plan, result.keySet());
        return result.values().stream().sorted(Comparator.comparing(Pin::modelSpecId)).toList();
    }

    public DbtScopedProjectService.ScopedCandidateProject prepareDeployment(String tenant, UUID plan, String environment,
        String target, List<CandidateArtifactEntry> outputs, Map<UUID, UUID> candidates,
        PlanExecutionDeploymentRepository deployments, DbtScopedProjectService projects) {

        return prepareDeployment(tenant, plan, environment, target, outputs, candidates, deployments, projects, List.of());
    }

    public DbtScopedProjectService.ScopedCandidateProject prepareDeployment(String tenant, UUID plan, String environment,
        String target, List<CandidateArtifactEntry> outputs, Map<UUID, UUID> candidates,
        PlanExecutionDeploymentRepository deployments, DbtScopedProjectService projects, List<PlanningViewMember> members) {
        var scope = new ArrayList<>(outputs);
        var origins = new LinkedHashMap<>(candidates);
        var definitions = new LinkedHashMap<Pin, CandidateArtifactEntry>();
        Set<UUID> expandedViews = new LinkedHashSet<>();
        Map<UUID, FrozenDbtView.Inputs> viewInputs = new LinkedHashMap<>();
        Map<UUID, Set<UUID>> consumers = new LinkedHashMap<>();
        var taskViews = members.stream().collect(java.util.stream.Collectors.toMap(PlanningViewMember::modelSpecId, view -> view));
        List<Pin> pins;
        while (true) {
            consumers.clear();
            pins = freeze(tenant, plan, environment, target, scope, origins, consumers, viewInputs, expandedViews);
            for (var pin : pins) {
                var member = taskViews.get(pin.modelSpecId());
                if (member == null) continue;
                if (pin.modelRevision() != member.modelRevision() || !pin.modelChecksum().equals(member.modelChecksum())
                    || pin.implementationRevision() != member.implementationRevision()
                    || !pin.implementationChecksum().equals(member.implementationChecksum())) {
                    var readers = scope.stream().filter(entry -> consumers.getOrDefault(pin.modelSpecId(), Set.of()).contains(entry.modelSpecId()))
                        .map(entry -> ModelRunSelection.selector(entry.dbtUniqueId())).sorted().toList();
                    throw new PlanExecutionException("MODEL_PLAN_VIEW_DEPENDENCY_STALE",
                        "下游模型 " + String.join("、", readers) + " 引用的视图 " + member.name()
                            + " 版本与本次任务范围不一致，请更新下游加工配置并重新构建后再部署", PlanExecutionException.Kind.CONFLICT);
                }
            }
            if (pins.isEmpty()) break;
            var verified = deployments.verifiedInputViews(tenant, plan, environment, target, encode(pins));
            if (verified.isEmpty()) break;
            if (definitions.size() + verified.size() > 100) throw invalid("一次任务最多展开100个上游视图");
            var selected = pins.stream().filter(verified::containsKey).toList();
            var refs = selected.stream().map(pin -> new PlanExecutionDeploymentRepository.PinnedArtifactRef(pin.modelSpecId(),
                pin.modelRevision(), pin.modelChecksum(), pin.implementationRevision(), pin.implementationChecksum(), pin.dbtUniqueId())).toList();
            var entries = deployments.artifactsForPins(tenant, plan, refs);
            var byId = entries.stream().collect(java.util.stream.Collectors.toMap(CandidateArtifactEntry::modelSpecId, entry -> entry));
            for (var pin : selected) {
                var entry = byId.get(pin.modelSpecId());
                if (entry == null || !pin.equals(pin(entry)) || definitions.putIfAbsent(pin, entry) != null) {
                    throw invalid("上游视图缺少唯一的固定版本");
                }
                expandedViews.add(pin.modelSpecId());
                scope.add(entry);
                origins.put(pin.modelSpecId(), verified.get(pin));
            }
        }
        var externalInputs = pins.stream().map(Pin::modelSpecId).collect(java.util.stream.Collectors.toSet());
        for (var member : members) {
            if (externalInputs.contains(member.modelSpecId())) {
                throw invalid("任务视图 " + member.name() + " 被下游用作外部数据结果，当前加工配置无法固定其输入。"
                    + "请核对下游的来源和加工配置，重新构建后再部署");
            }
        }
        if (definitions.isEmpty() && members.isEmpty()) return projects.prepareDeployment(outputs, pins);
        var views = definitions.entrySet().stream().map(item -> FrozenDbtView.from(item.getKey(),
            consumers.get(item.getKey().modelSpecId()), item.getValue(), viewInputs.get(item.getKey().modelSpecId()))).toList();
        return members.isEmpty() ? projects.prepareDeployment(outputs, pins, views) : projects.prepareDeployment(outputs, pins, views, members);
    }

    private List<Evidence> legacyEvidence(String request, String tenant, UUID plan, String environment, String targetKey) {
        return jdbc.query("""
            select distinct owner.model_spec_id, sibling.model_spec_id, sibling.model_revision, sibling.model_checksum,
                   sibling.implementation_revision, sibling.implementation_checksum, node.dbt_unique_id
              from %s
              join modeling_model_release_candidate candidate
                on candidate.tenant_id=? and candidate.plan_id=? and candidate.environment=? and candidate.execution_target_key=?
               and (requested."candidateId" is null or candidate.id=requested."candidateId")
              join modeling_materialization_dispatch dispatched
                on dispatched.tenant_id=candidate.tenant_id and dispatched.candidate_id=candidate.id
               and dispatched.execution_target_key=candidate.execution_target_key
              join modeling_pipeline_run owner
                on owner.tenant_id=candidate.tenant_id and owner.pipeline_run_group_id=dispatched.id
               and owner.plan_id=candidate.plan_id and owner.environment=candidate.environment and owner.run_purpose='RELEASE_BUILD'
               and owner.release_candidate_id=candidate.id and owner.release_candidate_version=dispatched.candidate_version
               and owner.scoped_bundle_checksum=dispatched.scoped_bundle_checksum
               and owner.model_spec_id=requested."modelSpecId" and owner.model_revision=requested."modelRevision"
               and owner.model_checksum=requested."modelChecksum" and owner.implementation_revision=requested."implementationRevision"
               and owner.implementation_checksum=requested."implementationChecksum"
              join modeling_pipeline_run sibling
                on sibling.tenant_id=owner.tenant_id and sibling.pipeline_run_group_id=owner.pipeline_run_group_id
               and sibling.plan_id=owner.plan_id and sibling.environment=owner.environment and sibling.run_purpose='RELEASE_BUILD'
               and sibling.model_spec_id<>owner.model_spec_id and sibling.release_candidate_id=owner.release_candidate_id
               and sibling.release_candidate_version=owner.release_candidate_version and sibling.scoped_bundle_checksum=owner.scoped_bundle_checksum
              join modeling_model_release_candidate_entry node
                on node.tenant_id=candidate.tenant_id and node.candidate_id=candidate.id
               and node.model_spec_id=sibling.model_spec_id and node.revision=sibling.model_revision
               and node.checksum=sibling.model_checksum and node.implementation_revision=sibling.implementation_revision
               and node.implementation_checksum=sibling.implementation_checksum
               and node.id=sibling.release_candidate_entry_id
             where ((dispatched.status='COMPLETED' and owner.status='BUILT' and sibling.status='BUILT')
                 or (candidate.origin='STRUCTURE_BUILD' and candidate.status='STRUCTURE_FAILED'
                     and dispatched.status='FAILED' and owner.status='DBT_SUCCEEDED' and sibling.status='DBT_SUCCEEDED'))
               and not exists (
                   select 1 from (values (owner.id, owner.dbt_invocation_id, owner.model_spec_id, owner.model_revision, owner.model_checksum,
                                      owner.implementation_revision, owner.implementation_checksum, owner.target),
                                         (sibling.id, sibling.dbt_invocation_id, sibling.model_spec_id, sibling.model_revision, sibling.model_checksum,
                                      sibling.implementation_revision, sibling.implementation_checksum, sibling.target))
                       run(id, invocation, model_id, model_revision, model_checksum, implementation_revision, implementation_checksum, target)
                   left join lateral (
                      select o.* from modeling_physical_relation_observation o
                       where o.tenant_id=candidate.tenant_id and o.pipeline_run_id=run.id
                       order by o.observation_attempt desc, o.created_date desc, o.id desc limit 1
                   ) observation on true
                   where (observation.release_candidate_id=candidate.id and observation.pipeline_run_group_id=dispatched.id
                      and observation.release_candidate_version=dispatched.candidate_version
                      and observation.scoped_bundle_checksum=dispatched.scoped_bundle_checksum
                      and observation.dbt_invocation_id=run.invocation and observation.run_purpose='RELEASE_BUILD'
                      and observation.model_spec_id=run.model_id and observation.model_revision=run.model_revision
                      and observation.model_checksum=run.model_checksum and observation.implementation_revision=run.implementation_revision
                      and observation.implementation_checksum=run.implementation_checksum and observation.identifier=run.target
                      and observation.adapter=candidate.adapter and observation.verified and observation.relation_exists
                      and observation.metadata_checksum is not null) is not true
               )
            """.formatted(PINS), (row, index) -> new Evidence(row.getObject(1, UUID.class),
                new Pin(row.getObject(2, UUID.class), row.getInt(3), row.getString(4), row.getInt(5), row.getString(6), row.getString(7))),
            request, tenant, plan, environment, targetKey);
    }

    private static Map<ModelRevisionRef, Pin> generatedPins(CandidateArtifactEntry owner, JsonNode inputs) {
        Map<ModelRevisionRef, Pin> result = new LinkedHashMap<>();
        if (!inputs.isArray()) throw invalid("固定加工版本缺少输入定义");
        for (var input : inputs) {
            var config = input.path("config");
            var snapshot = config.get("dependencySnapshot");
            if (snapshot == null || snapshot.isNull()) continue;
            if (!owner.modelSpecId().toString().equals(snapshot.path("modelSpecId").asText())
                || owner.modelRevision() != snapshot.path("modelRevision").asInt()
                || !owner.modelChecksum().equals(snapshot.path("modelChecksum").asText())
                || !checksum(config.path("dependencyChecksum").asText())
                || !config.path("dependencyChecksum").asText().equals(snapshot.path("dependencyChecksum").asText())
                || !snapshot.path("modelInputs").isArray()) throw invalid("加工版本的依赖定义与固定模型不一致");
            for (var row : snapshot.path("modelInputs")) {
                var ref = reference(row);
                var value = inputPin(ref, row);
                var old = result.putIfAbsent(ref, value);
                if (old != null && !old.equals(value)) throw invalid("外部上游包含冲突的固定版本");
            }
        }
        return result;
    }

    private static void addRefs(java.util.Set<ModelRevisionRef> target, JsonNode values) {
        if (values.isMissingNode() || values.isNull()) return;
        if (!values.isArray()) throw invalid("模型依赖定义不完整");
        for (var row : values) target.add(reference(row));
    }

    private static ModelRevisionRef reference(JsonNode row) {
        String id = row.path("modelSpecId").asText();
        int revision = row.path("revision").asInt();
        if (!id.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
            || revision < 1) throw invalid("模型依赖版本不完整");
        return new ModelRevisionRef(UUID.fromString(id), revision);
    }

    private static Pin pin(CandidateArtifactEntry entry) {
        return new Pin(entry.modelSpecId(), entry.modelRevision(), entry.modelChecksum(), entry.implementationRevision(),
            entry.implementationChecksum(), entry.dbtUniqueId());
    }

    private static Pin inputPin(ModelRevisionRef ref, JsonNode row) {
        var pin = new Pin(ref.modelSpecId(), ref.revision(), row.path("checksum").asText(), row.path("implementationRevision").asInt(),
            row.path("implementationChecksum").asText(), row.path("dbtUniqueId").asText());
        validate(pin);
        return pin;
    }

    private static void addPin(Map<UUID, Pin> target, Pin pin) {
        validate(pin);
        var previous = target.putIfAbsent(pin.modelSpecId(), pin);
        if (previous != null && !previous.equals(pin)) throw invalid("外部上游包含冲突的固定版本");
    }

    private static void validate(Pin pin) {
        if (pin.modelSpecId() == null || pin.modelRevision() < 1 || pin.implementationRevision() < 1
            || !checksum(pin.modelChecksum()) || !checksum(pin.implementationChecksum()) || pin.dbtUniqueId() == null
            || !pin.dbtUniqueId().matches("model\\.[A-Za-z_][A-Za-z_0-9]*\\.[A-Za-z_][A-Za-z_0-9]*")) {
            throw invalid("外部上游版本记录不完整");
        }
    }

    private static boolean checksum(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    public static List<CandidateArtifact> deploymentPlaceholders(List<Pin> pins) {
        String sql = "{{ config(materialized='ephemeral') }}\nselect 1 as _dts_dependency_placeholder where false\n";
        return pins.stream().map(pin -> {
            validate(pin);
            String selector = pin.dbtUniqueId().substring(pin.dbtUniqueId().lastIndexOf('.') + 1);
            return new CandidateArtifact("models/.dts-pinned-dependencies/" + selector + ".sql",
                ModelRunPlanSqlCompiler.sha256(sql), sql, "EPHEMERAL", "ephemeral");
        }).toList();
    }

    public static List<CandidateArtifactEntry> attachDeploymentPlaceholders(
        List<CandidateArtifactEntry> roots, List<CandidateArtifact> placeholders) {
        return OperationalModelDependencies.attach(roots, placeholders);
    }

    public static void writeDeployment(Path directory, List<Pin> pins) throws IOException {
        if (!pins.isEmpty()) Files.writeString(directory.resolve(DEPLOYMENT_FILE), encode(pins));
    }

    static List<Pin> readDeployment(Path directory) {
        Path path = directory.resolve(DEPLOYMENT_FILE);
        if (Files.notExists(path)) return List.of();
        try {
            List<Pin> pins = JSON.readValue(Files.readString(path), new TypeReference<>() {});
            Map<UUID, Pin> result = new LinkedHashMap<>();
            if (pins == null || pins.size() > 100) throw invalid("任务的固定上游记录不完整");
            for (Pin pin : pins) addPin(result, pin);
            if (result.size() != pins.size()) throw invalid("任务的固定上游记录重复");
            return List.copyOf(result.values());
        } catch (IOException malformed) {
            var failure = invalid("无法读取任务的固定上游记录");
            failure.initCause(malformed);
            throw failure;
        }
    }

    private static JsonNode parse(String value) {
        try {
            return JSON.readTree(value);
        } catch (JsonProcessingException malformed) {
            var failure = invalid("无法读取固定模型的加工或依赖定义");
            failure.initCause(malformed);
            throw failure;
        }
    }

    private static String encode(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException malformed) {
            throw new IllegalStateException("Unable to encode fixed model dependencies", malformed);
        }
    }

    private static PlanExecutionException invalid(String message) {
        return new PlanExecutionException("MODEL_OPERATIONAL_UPSTREAM_UNAVAILABLE", message, PlanExecutionException.Kind.CONFLICT);
    }

    private record Root(UUID modelSpecId, int modelRevision, String modelChecksum, int implementationRevision,
        String implementationChecksum, UUID candidateId) {}
    private record FrozenRoot(UUID modelSpecId, String mode, JsonNode inputs, JsonNode definition) {}
    private record Declared(UUID owner, ModelRevisionRef ref, Pin pin, boolean explicit) {}
    private record Evidence(UUID owner, Pin pin) {}
}
