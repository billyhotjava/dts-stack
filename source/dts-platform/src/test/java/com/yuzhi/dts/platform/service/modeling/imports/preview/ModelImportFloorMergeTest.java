package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.service.modeling.imports.ModelPackageFixtures;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.DriftInput;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.MappingPin;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.MergeCheckpoint;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.TechnicalPin;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportThreeWayReconciler;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ModelImportFloorMergeTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void keepingALowerPlatformValueIsBlockedUntilTheIncomingFloorIsAccepted() throws Exception {
        ObjectNode model = mapper.valueToTree(ModelPackageFixtures.validPackage().models().getFirst());
        ((ObjectNode)model.path("semantics")).put("classificationFloor", "SECRET");
        PackageModel packageModel = mapper.treeToValue(model, PackageModel.class);
        ObjectNode baseline = mapper.createObjectNode();
        baseline.putArray("fields").addObject().put("name", "budget_id").put("dataType", "varchar");
        baseline.putArray("standardBindings");
        ObjectNode current = baseline.deepCopy();
        current.putArray("standardBindings").addObject().put("fieldName", "budget_id").put("securityLevel", "PUBLIC");
        ((ObjectNode)current.path("fields").get(0)).put("securityLevel", "PUBLIC");
        ObjectNode incoming = baseline.deepCopy();
        incoming.putArray("standardBindings").addObject().put("fieldName", "budget_id").put("securityLevel", "SECRET");
        var incomingProjection = ModelImportClassificationFloor.incomingProjection(packageModel, incoming);
        assertThat(incoming.path("fields").get(0).has("securityLevel")).isFalse();
        var base = new MergeCheckpoint("t", "pjm", "model.pjm.budget", "a".repeat(64), 1, "a".repeat(64), 1,
            "c".repeat(64), ModelSpecImportThreeWayReconciler.businessSnapshot(mapper, baseline));
        var reconciler = new ModelSpecImportThreeWayReconciler(mapper);
        var kept = reconciler.evaluate(new DriftInput(base, new TechnicalPin(1, "a".repeat(64)), "b".repeat(64),
            new MappingPin(1, "c".repeat(64)), current, incomingProjection, true, Map.of()));
        assertThat(kept.fieldConflicts()).isNotEmpty();
        assertThat(ModelImportClassificationFloor.projectionIssues(packageModel, kept.proposedModelSpec()))
            .extracting(issue -> issue.code()).containsExactly("MODEL_IMPORT_CLASSIFICATION_FLOOR_REQUIRED");
        var accepted = reconciler.evaluate(new DriftInput(base, new TechnicalPin(1, "a".repeat(64)), "b".repeat(64),
            new MappingPin(1, "c".repeat(64)), current, incomingProjection, true, Map.of("fields.budget_id.securityLevel", "ACCEPT_INCOMING")));
        assertThat(ModelImportClassificationFloor.projectionIssues(packageModel, accepted.proposedModelSpec())).isEmpty();
    }
}
