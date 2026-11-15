package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.repository.modeling.DimensionDefinitionRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecStageGateService.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecStandardEvidencePort.StandardEvidence;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelDefinitionRulesTest {
    private final ModelSpecApplicationService models = mock(ModelSpecApplicationService.class);
    private final ModelSpecRepository repository = mock(ModelSpecRepository.class);
    private final ModelSpecStandardEvidencePort standards = mock(ModelSpecStandardEvidencePort.class);
    private final ModelLifecycleRepository lifecycle = mock(ModelLifecycleRepository.class);
    private final ModelSpecSourceValidationPort sources = mock(ModelSpecSourceValidationPort.class);
    private final DimensionDefinitionRepository dimensions = mock(DimensionDefinitionRepository.class);
    private final ModelSpecDomainReadAccessPort domains = mock(ModelSpecDomainReadAccessPort.class);
    private final ModelImplementationInputPolicy inputPolicy = mock(ModelImplementationInputPolicy.class);
    private final ModelClassificationPublishGate classification = mock(ModelClassificationPublishGate.class);
    private final ModelGovernancePolicyPort policies = mock(ModelGovernancePolicyPort.class);
    private final ModelSpecStageGateService gates = new ModelSpecStageGateService(
        models, repository, standards, lifecycle, sources, dimensions, domains, inputPolicy, classification, policies);

    @Test
    void validDefinitionsDoNotReadOrFabricateRuntimeEvidence() {
        policy(ModelGovernancePolicyPort.StandardCoverage.NONE);
        ModelSpecView model = model();
        GateView decision = gates.evaluateDefinitionRules("tenant-a", model);
        assertThat(decision.status()).isEqualTo(GateStatus.READY);
        assertThat(decision.revision()).isEqualTo(model.revision());
        assertThat(decision.checksum()).isEqualTo(model.checksum());
        assertThat(model.status()).isEqualTo(ModelStatus.DRAFT);
        verifyNoInteractions(models, repository, lifecycle, sources, inputPolicy, classification, standards, dimensions);
    }

    @Test
    void requiredBusinessContextIsStillPartOfTheDefinition() {
        policy(ModelGovernancePolicyPort.StandardCoverage.NONE);
        ModelSpecView model = spy(model());
        when(model.businessProcessId()).thenReturn(null);
        assertThat(codes(model)).contains("MODEL_SPEC_BUSINESS_PROCESS_REQUIRED")
            .noneMatch(code -> code.contains("BUILD") || code.contains("TEST") || code.contains("QUALITY") || code.contains("IMPLEMENTATION_REQUIRED"));
    }

    @Test
    void fieldAndGrainRulesRemainRequiredWithoutAnImplementation() {
        policy(ModelGovernancePolicyPort.StandardCoverage.NONE);
        ModelSpecView model = spy(model());
        when(model.grain()).thenReturn(new Grain("one row per id", List.of("missing")));
        assertThat(codes(model)).contains("MODEL_SPEC_GRAIN_KEY_MAPPING_INVALID");
        verifyNoInteractions(lifecycle, sources, inputPolicy, classification);
    }

    @Test
    void configuredStandardCoverageIsStillEnforced() {
        policy(ModelGovernancePolicyPort.StandardCoverage.ALL_FIELDS);
        assertThat(codes(model())).contains("MODEL_SPEC_STANDARD_EVIDENCE_STALE");
        verifyNoInteractions(lifecycle, sources, inputPolicy, classification);
    }

    @Test
    void declaredStandardsMustRemainValidEvenWhenCoverageIsNone() {
        policy(ModelGovernancePolicyPort.StandardCoverage.NONE);
        ModelSpecView model = withStandard();
        when(standards.evaluate("tenant-a", model)).thenReturn(StandardEvidence.STALE);
        assertThat(codes(model)).contains("MODEL_SPEC_STANDARD_EVIDENCE_STALE");
        when(standards.evaluate("tenant-a", model)).thenReturn(StandardEvidence.UNKNOWN);
        assertThat(codes(model)).contains("MODEL_SPEC_STANDARD_EVIDENCE_UNKNOWN");
        when(standards.evaluate("tenant-a", model)).thenReturn(StandardEvidence.CURRENT);
        assertThat(codes(model)).isEmpty();
    }

    @Test
    void unavailablePolicyDoesNotBecomeAnImplicitPass() {
        var configured = new com.yuzhi.dts.platform.config.GovernanceProperties();
        configured.setRelaxed(false);
        org.springframework.test.util.ReflectionTestUtils.setField(gates, "governanceProperties", configured);
        when(policies.resolve()).thenReturn(ModelGovernancePolicyPort.Policy.unavailable("UNAVAILABLE"));
        assertThat(codes(model())).contains("MODEL_GOVERNANCE_POLICY_UNAVAILABLE");
        verifyNoInteractions(lifecycle, sources, inputPolicy, classification);
    }

    @Test
    void invalidDeclaredClassificationIsDistinctFromOptionalMissingClassification() {
        policy(ModelGovernancePolicyPort.StandardCoverage.NONE);
        ModelSpecView invalid = spy(model());
        when(invalid.fields()).thenReturn(List.of(new ModelField("id", "varchar", false, null, FieldRole.KEY, "MISTYPED")));
        assertThat(codes(invalid)).contains("MODEL_DEFINITION_CLASSIFICATION_INVALID");
        ModelSpecView optional = spy(model());
        when(optional.fields()).thenReturn(List.of(new ModelField("id", "varchar", false, null, FieldRole.KEY, null)));
        assertThat(codes(optional)).isEmpty();
        ModelSpecView known = spy(model());
        when(known.fields()).thenReturn(List.of(new ModelField("id", "varchar", false, null, FieldRole.KEY, "SECRET")));
        assertThat(codes(known)).isEmpty();
        assertThat(known.fields().getFirst().securityLevel()).isEqualTo("SECRET");
        verifyNoInteractions(classification, lifecycle);
    }

    @Test
    void aRetiredDimensionDefinitionStillPreventsPublication() {
        policy(ModelGovernancePolicyPort.StandardCoverage.NONE);
        ModelSpecView model = spy(model());
        UUID definitionId = UUID.randomUUID();
        when(model.modelType()).thenReturn(ModelType.DIMENSION);
        when(model.dimensionDefinitionRef()).thenReturn(new DimensionDefinitionRef(definitionId, 1));
        when(model.dimensionProfile()).thenReturn(new DimensionProfile(
            "entity", List.of(), new ScdPolicy(ScdType.TYPE1, null, null, null), ReuseScope.PLAN));
        when(model.generationStrategy()).thenReturn(new GenerationStrategy("SEED", "entity"));
        when(dimensions.findRevision("tenant-a", definitionId, 1)).thenReturn(Optional.empty());
        assertThat(codes(model)).contains("DIMENSION_DEFINITION_NOT_CURRENT");
        verifyNoInteractions(lifecycle, sources, inputPolicy, classification);
    }

    @Test
    void relaxedPolicyStillValidatesAnExplicitStandard() {
        when(policies.resolve()).thenReturn(ModelGovernancePolicyPort.Policy.unavailable("UNAVAILABLE"));
        assertThat(codes(model())).isEmpty();
        ModelSpecView declared = withStandard();
        when(standards.evaluate("tenant-a", declared)).thenReturn(StandardEvidence.STALE);
        assertThat(codes(declared)).contains("MODEL_SPEC_STANDARD_EVIDENCE_STALE");
        verifyNoInteractions(lifecycle, sources, inputPolicy, classification);
    }

    private List<String> codes(ModelSpecView model) {
        return gates.evaluateDefinitionRules("tenant-a", model).blockers().stream().map(GateBlocker::code).toList();
    }

    private void policy(ModelGovernancePolicyPort.StandardCoverage coverage) {
        when(policies.resolve()).thenReturn(ModelGovernancePolicyPort.Policy.available(coverage, ModelGovernancePolicyPort.QualityGate.BLOCKING));
    }

    private ModelSpecView withStandard() {
        ModelSpecView model = spy(model());
        when(model.standardBindings()).thenReturn(List.of(
            new StandardBinding("id", UUID.randomUUID(), 1, null, null, null, null, "INTERNAL")));
        return model;
    }

    private ModelSpecView model() {
        return new ModelSpecView(2, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
            ModelType.FACT, Layer.DWD, "dwd_records", "Record definition", ImplementationMode.DESIGNER_GENERATED,
            "table", null, null, new Grain("one row per id", List.of("id")), null, null,
            List.of(new ModelField("id", "varchar", false, null, FieldRole.KEY, "INTERNAL")),
            List.of(), List.of(), List.of(), List.of(), List.of(), null, null, null,
            ModelStatus.DRAFT, 3, "a".repeat(64), Instant.EPOCH, Instant.EPOCH, CompatibilityMode.CANONICAL,
            null, null, null, null, "DWD", UUID.randomUUID(), null);
    }
}
