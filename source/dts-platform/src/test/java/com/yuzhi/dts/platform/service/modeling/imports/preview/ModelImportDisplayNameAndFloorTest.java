package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationChecksumCodec;
import com.yuzhi.dts.platform.service.modeling.ModelPackageCanonicalProjector;
import com.yuzhi.dts.platform.service.modeling.ModelSpecSnapshotCodec;
import com.yuzhi.dts.platform.service.modeling.imports.ModelPackageFixtures;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.SemanticOverride;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelImportDisplayNameAndFloorTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ModelSpecImportSemanticOverrideResolver resolver = new ModelSpecImportSemanticOverrideResolver();

    @Test void packageFloorAndDisplayNameApplyEvenWithoutPerItemOverrides() throws Exception {
        var source = declared("SECRET");
        var result = resolver.resolve(source, null);
        assertThat(result.model().name()).isEqualTo("订单事实");
        assertThat(result.standardBindings()).hasSize(source.columns().size());
        assertThat(result.standardBindings()).allSatisfy(binding -> assertThat(binding.securityLevel()).isEqualTo("SECRET"));
    }

    @Test void rejectsAnExplicitFieldLevelBelowThePackageFloor() throws Exception {
        var source = declared("SECRET");
        var override = override(source, "PUBLIC", null);
        assertThatThrownBy(() -> resolver.resolve(source, override))
            .hasMessageContaining("classificationFloor");
    }

    @Test void higherConfirmationPreservesItsStandardReference() throws Exception {
        var source = declared("SECRET");
        UUID standard = UUID.randomUUID();
        var result = resolver.resolve(source, override(source, "CONFIDENTIAL", standard));
        assertThat(result.standardBindings()).singleElement().satisfies(binding -> {
            assertThat(binding.securityLevel()).isEqualTo("CONFIDENTIAL");
            assertThat(binding.standardElementId()).isEqualTo(standard);
        });
    }

    @Test void aBusinessNameNeverChangesTheImplicitTechnicalTarget() throws Exception {
        var source = ModelPackageFixtures.validPackage().models().getFirst();
        var request = mapper.createObjectNode().put("modelUniqueId", source.dbtUniqueId()).put("businessName", "订单事实");
        var resolved = resolver.resolve(source, mapper.treeToValue(request, SemanticOverride.class));
        var projector = new ModelPackageCanonicalProjector(mapper, new ModelSpecSnapshotCodec(mapper),
            new ModelImplementationChecksumCodec(mapper));
        var projected = projector.project(new ModelPackageCanonicalProjector.ProjectRequest(
            UUID.randomUUID(), UUID.randomUUID(), "pjm", resolved.model(), true, List.of(), List.of(), null, resolved.standardBindings()));
        assertThat(projected.modelSpecCommand().name()).isEqualTo("订单事实");
        assertThat(projected.implementationCommand().settings()).containsEntry("targetPhysicalName", source.name());
    }

    @Test void legacyRequestsDoNotAcquireAnImplicitPublicClassification() {
        var source = ModelPackageFixtures.validPackage().models().getFirst();
        var resolved = resolver.resolve(source, null);
        assertThat(resolved.standardBindings()).isEmpty();
        assertThat(resolved.model()).isSameAs(source);
    }

    private PackageModel declared(String floor) throws Exception {
        ObjectNode json = mapper.valueToTree(ModelPackageFixtures.validPackage().models().getFirst());
        ((ObjectNode) json.path("semantics")).put("classificationFloor", floor).put("displayName", "订单事实");
        return mapper.treeToValue(json, PackageModel.class);
    }

    private SemanticOverride override(PackageModel model, String level, UUID standard) throws Exception {
        var node = mapper.createObjectNode().put("modelUniqueId", model.dbtUniqueId());
        var binding = node.putArray("standardBindings").addObject().put("fieldName", model.columns().getFirst().name())
            .put("securityLevel", level);
        if (standard != null) binding.put("standardElementId", standard.toString()).put("standardElementVersion", 1);
        return mapper.treeToValue(node, SemanticOverride.class);
    }
}
