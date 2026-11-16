package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelVersionGraphRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelVersionGraphRepository.Binding;
import com.yuzhi.dts.platform.repository.modeling.ModelVersionGraphRepository.RunChoice;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelRevisionRef;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ModelVersionGraphService {
    public record Options(List<Binding> bindings,boolean moreBindings,List<RunChoice> recentRuns) {}
    public record Node(String id,UUID modelSpecId,int modelRevision,String modelChecksum,String name,String layer,
        Integer implementationRevision,String implementationChecksum,String dbtUniqueId,String targetIdentifier,String status,
        String referenceStatus,UUID invocationId,String bundleChecksum,boolean artifactMetadataVerified,Instant observedAt) {}
    public record Edge(String source,String target,String kind) {}
    public record Graph(String scope,UUID planId,Binding binding,UUID runGroupId,boolean deploymentMatchesDesired,
        List<Node> nodes,List<Edge> edges,boolean incompleteReferences,String columnLineageStatus,String stepObservationStatus,
        String runMode,ModelRunPlanContract.DateRange outputRange,String runPlanChecksum,int selectedBindingVersion,
        String environment,String executionTargetKey,Instant observedAt) {}
    private final ModelVersionGraphRepository facts;
    private final ModelSpecApplicationService models;
    private final PlanExecutionHealthService access;
    private final ObjectMapper json;
    public ModelVersionGraphService(ModelVersionGraphRepository facts,ModelSpecApplicationService models,PlanExecutionHealthService access,ObjectMapper json) {
        this.facts=facts; this.models=models; this.access=access; this.json=json;
    }
    @Transactional(readOnly=true,timeout=5)
    public Options options(String tenant,String actor,UUID plan,UUID bindingId) {
        access.requireReadAccess(tenant,actor,plan);
        var bindings=facts.bindings(tenant,plan);
        if (bindingId!=null) requireBinding(tenant,plan,bindingId);
        return new Options(bindings.stream().limit(100).toList(),bindings.size()>100,bindingId==null ? List.of() : facts.runs(tenant,bindingId));
    }
    @Transactional(readOnly=true,timeout=5)
    public Graph read(String tenant,String actor,UUID plan,UUID bindingId,UUID runGroupId) {
        access.requireReadAccess(tenant,actor,plan);
        var binding=requireBinding(tenant,plan,bindingId);
        if (runGroupId!=null && !facts.runExists(tenant,bindingId,runGroupId)) throw missing();
        var rows=runGroupId==null ? facts.deployment(tenant,bindingId) : facts.run(tenant,bindingId,runGroupId);
        if (rows.size()>500) throw new ModelSpecException("MODEL_VERSION_GRAPH_SCOPE_EXCEEDED","当前任务超过500个模型，请拆分任务范围后查看",ModelSpecException.Kind.UNPROCESSABLE);
        var references=rows.stream().map(row->new ModelRevisionRef(row.modelId(),row.revision())).toList();
        Map<ModelRevisionRef,ModelSpecContract.ModelSpecView> visible=models.revisionsForRelationshipGraph(tenant,references,500).stream()
            .collect(Collectors.toMap(model->new ModelRevisionRef(model.id(),model.revision()),Function.identity()));
        List<Node> nodes=new ArrayList<>();
        boolean incomplete=visible.size()!=rows.size();
        for (var row:rows) {
            var model=visible.get(new ModelRevisionRef(row.modelId(),row.revision()));
            if (model==null) continue;
            boolean known=Objects.equals(model.checksum(),row.checksum()) && row.implementationRevision()!=null && row.implementationChecksum()!=null;
            String id=id(row.modelId(),row.revision(),row.checksum(),row.implementationRevision(),row.implementationChecksum());
            nodes.add(new Node(id,row.modelId(),row.revision(),row.checksum(),model.name(),model.layer().name(),row.implementationRevision(),row.implementationChecksum(),
                row.dbtUniqueId(),row.targetIdentifier(),row.status(),known ? "KNOWN" : "UNKNOWN",row.invocationId(),row.bundleChecksum(),row.artifactMetadataVerified(),row.observedAt()));
            incomplete|=!known;
        }
        var ids=nodes.stream().map(Node::id).collect(Collectors.toSet());
        List<Edge> edges=new ArrayList<>();
        for (var row:rows) {
            String target=id(row.modelId(),row.revision(),row.checksum(),row.implementationRevision(),row.implementationChecksum());
            if (!ids.contains(target)) continue;
            if (row.inputMode()==null || row.inputsJson()==null) { incomplete=true; continue; }
            if (!"UPSTREAM_MODEL".equals(row.inputMode())) continue;
            try {
                var inputs=json.readTree(row.inputsJson());
                if (!inputs.isArray()) throw new IllegalStateException("Fixed implementation inputs are not an array");
                for (var input:inputs) {
                    if (!input.path("modelSpecId").isTextual() || !input.path("checksum").isTextual()
                        || !input.path("implementationChecksum").isTextual() || !input.path("implementationRevision").canConvertToInt()) { incomplete=true; continue; }
                    String source=id(UUID.fromString(input.path("modelSpecId").asText()),input.path("revision").asInt(),input.path("checksum").asText(),
                        input.path("implementationRevision").asInt(),input.path("implementationChecksum").asText());
                    if (ids.contains(source)) edges.add(new Edge(source,target,"FIXED_IMPLEMENTATION_INPUT")); else incomplete=true;
                }
            } catch (JsonProcessingException corrupt) { throw new IllegalStateException("Fixed implementation inputs are unreadable",corrupt); }
        }
        boolean deployed="ACTIVE".equals(binding.status()) && binding.deployedChecksum()!=null && binding.deployedChecksum().equals(binding.desiredChecksum());
        var context=runGroupId==null ? null : facts.runContext(tenant,bindingId,runGroupId).orElse(null);
        ModelRunPlanContract.DateRange range=null;
        if (context!=null && context.rangeJson()!=null && !"null".equals(context.rangeJson())) {
            try { range=json.readValue(context.rangeJson(),ModelRunPlanContract.DateRange.class); }
            catch (JsonProcessingException corrupt) { throw new IllegalStateException("Stored run range is unreadable",corrupt); }
        }
        return new Graph(runGroupId==null ? "DEPLOYMENT" : "RUN",plan,binding,runGroupId,deployed,List.copyOf(nodes),List.copyOf(edges),incomplete,
            "UNCONFIRMED","NOT_COLLECTED",context==null ? null : context.mode(),range,context==null ? null : context.planChecksum(),
            context==null ? binding.version() : context.bindingVersion(),runGroupId==null ? binding.environment() : context==null ? null : context.environment(),
            runGroupId==null ? binding.targetKey() : context==null ? null : context.targetKey(),Instant.now());
    }
    private Binding requireBinding(String tenant,UUID plan,UUID binding) { return facts.binding(tenant,plan,binding).orElseThrow(ModelVersionGraphService::missing); }
    private static String id(UUID model,int revision,String checksum,Integer implementation,String implementationChecksum) {
        return model+":"+revision+":"+checksum+":"+implementation+":"+implementationChecksum;
    }
    private static ModelSpecException missing() { return new ModelSpecException("MODEL_VERSION_GRAPH_NOT_FOUND","所选任务或运行记录不存在",ModelSpecException.Kind.NOT_FOUND); }
}
