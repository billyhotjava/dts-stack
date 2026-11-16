package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelRelationFactsRepository;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelRevisionRef;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ModelOdsConsumptionService {
    public record Consumer(UUID modelSpecId,int revision,String checksum,String name,String layer,
        boolean logicalReference,boolean implementationReference) {}
    public record Page(UUID sourceModelSpecId,int sourceRevision,String sourceChecksum,String scope,
        List<Consumer> content,int inspectedVisibleModels,UUID nextAfterModelId,Instant observedAt) {}
    private final ModelSpecApplicationService models;
    private final ModelRelationFactsRepository facts;
    private final ObjectMapper json;
    public ModelOdsConsumptionService(ModelSpecApplicationService models,ModelRelationFactsRepository facts,ObjectMapper json) {
        this.models=models; this.facts=facts; this.json=json;
    }

    @Transactional(readOnly=true,timeout=5)
    public Page read(String tenant,UUID sourceId,int revision,String checksum,UUID after,int limit) {
        if (revision<1 || checksum==null || !checksum.matches("[a-f0-9]{64}") || limit<1 || limit>100) throw invalid();
        var source=models.revision(tenant,new ModelRevisionRef(sourceId,revision));
        if (!source.checksum().equals(checksum) || source.modelType()!=ModelSpecContract.ModelType.SOURCE
            || source.layer()!=ModelSpecContract.Layer.ODS) throw invalid();
        var window=models.listForRelationshipGraph(tenant,source.planId(),after,limit+1);
        var selected=window.stream().limit(limit).toList();
        Map<UUID,ModelRelationFactsRepository.Inputs> inputs=facts.currentInputs(tenant,source.planId(),selected.stream().map(ModelSpecContract.ModelSpecView::id).toList())
            .stream().collect(Collectors.toMap(ModelRelationFactsRepository.Inputs::modelSpecId,Function.identity()));
        List<Consumer> consumers=new ArrayList<>();
        for (var model:selected) {
            boolean logical=model.dependsOn().stream().anyMatch(ref->sourceId.equals(ref.modelSpecId()) && revision==ref.revision());
            var implementation=inputs.get(model.id());
            boolean actual=false;
            if (implementation!=null && "UPSTREAM_MODEL".equals(implementation.inputMode())) {
                try {
                    var nodes=json.readTree(implementation.inputsJson());
                    if (!nodes.isArray()) throw new IllegalStateException("Stored model inputs are not an array");
                    for (var node:nodes) if (sourceId.toString().equals(node.path("modelSpecId").asText())
                        && revision==node.path("revision").asInt() && checksum.equals(node.path("checksum").asText())) actual=true;
                } catch (JsonProcessingException corrupt) { throw new IllegalStateException("Stored model inputs are unreadable",corrupt); }
            }
            if (logical || actual) consumers.add(new Consumer(model.id(),model.revision(),model.checksum(),model.name(),model.layer().name(),logical,actual));
        }
        return new Page(sourceId,revision,checksum,"VISIBLE_CURRENT_MODELS",List.copyOf(consumers),selected.size(),
            window.size()>limit ? selected.getLast().id() : null,Instant.now());
    }
    private static ModelSpecException invalid() {
        return new ModelSpecException("MODEL_ODS_CONSUMPTION_SCOPE_INVALID","请选择有效的ODS来源修订及校验值，每页1至100个可见模型",ModelSpecException.Kind.BAD_REQUEST);
    }
}
