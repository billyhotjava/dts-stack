package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentity;
import com.yuzhi.dts.platform.service.governance.ReferenceCodeService;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** New references are checked with governance; already saved snapshots remain immutable even when governance advances. */
@Service
public class ModelReferenceCodeSnapshotService {
    private final ReferenceCodeService references;
    private final ModelSpecApplicationService models;
    private final ModelLifecycleRepository implementations;

    public ModelReferenceCodeSnapshotService(ReferenceCodeService references, ModelSpecApplicationService models,
        ModelLifecycleRepository implementations) {
        this.references = references; this.models = models; this.implementations = implementations;
    }

    public ModelReferenceCodeMapping.Snapshot select(String tenant, UUID modelId, String codeTypeId, String sourceSystem) {
        models.get(tenant, modelId);
        return current(codeTypeId, sourceSystem);
    }

    public void require(String tenant, UUID modelId, Map<String, Object> settings) {
        var incoming = ModelReferenceCodeMapping.snapshots(settings);
        if (incoming.isEmpty()) return;
        Set<String> hashes = incoming.stream().map(ModelReferenceCodeMapping.Snapshot::checksum).collect(Collectors.toSet());
        if (hashes.size() > 32) throw new ModelSpecException("MODEL_REFERENCE_CODE_BUDGET",
            "单个实现最多引用32份不同的参考码表快照", ModelSpecException.Kind.UNPROCESSABLE);
        Set<String> saved = implementations.savedReferenceCodeSnapshots(tenant, modelId, hashes);
        for (var snapshot : incoming) {
            if (saved.contains(snapshot.checksum())) continue;
            var actual = current(snapshot.codeTypeId(), snapshot.sourceSystem());
            if (!actual.equals(snapshot)) throw new ModelSpecException("MODEL_REFERENCE_CODE_CHANGED",
                "参考码表版本或映射已变化，请重新选取并确认映射快照", ModelSpecException.Kind.CONFLICT);
        }
    }

    private ModelReferenceCodeMapping.Snapshot current(String type, String source) {
        return ModelReferenceCodeMapping.snapshot(references.modelingMapping(type, source, ModelingIdentity.current().deptCode()));
    }
}
