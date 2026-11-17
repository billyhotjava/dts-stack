package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.CreateModelSpecCommand;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DepartmentDimensionContractTest {
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @Test
    void createsDepartmentDimensionWithoutSelectingSharedDefinition() {
        ObjectNode input = mapper.createObjectNode()
            .put("planId", "10000000-0000-0000-0000-000000000001")
            .put("domainId", "20000000-0000-0000-0000-000000000001")
            .put("modelType", "DIMENSION").put("name", "部门科目维度")
            .put("idempotencyKey", "department-dimension-no-shared-definition");
        var decoded = new ModelSpecCreateRequestDecoder(mapper).decode(input);
        assertThat(decoded.issues()).isEmpty();
        assertThat(decoded.command().dimensionDefinitionRef()).isNull();
    }

    @Test
    void dimensionDesignAndPublicationRulesUseModelFieldsAndKeys() throws Exception {
        ObjectNode json = (ObjectNode) mapper.readTree(getClass().getResourceAsStream("/fixtures/modeling-v2/generic-fact.json"));
        json.put("modelType", "DIMENSION");
        json.putNull("factShape");
        json.putNull("timeSemantics");
        json.remove("dimensionDefinitionRef");
        CreateModelSpecCommand command = mapper.treeToValue(json, CreateModelSpecCommand.class);
        assertThat(ModelSpecContract.validateCreate(command)).extracting(ModelSpecContract.FieldIssue::code)
            .noneMatch(code -> code.contains("DIMENSION_DEFINITION"));
        var view = new ModelSpecSnapshotCodec(mapper).toCreatedView(UUID.randomUUID(), command, Instant.now());
        var gate = new ModelSpecStageGateService(mock(ModelSpecApplicationService.class),
            mock(ModelSpecRepository.class), mock(ModelSpecStandardEvidencePort.class));
        assertThat(gate.evaluateDefinitionRules("default", view).blockers())
            .extracting(ModelSpecStageGateService.GateBlocker::code)
            .noneMatch(code -> code.startsWith("DIMENSION_DEFINITION") || code.startsWith("DIMENSION_ATTRIBUTE"));
    }

    @Test
    void modelSaveAndReleaseServicesHaveNoSharedDimensionRepositoryDependency() {
        for (Class<?> type : new Class<?>[]{ModelSpecApplicationService.class, ModelSpecStageGateService.class}) {
            assertThat(Arrays.stream(type.getDeclaredFields()).map(field -> field.getType().getSimpleName()))
                .doesNotContain("DimensionDefinitionRepository");
            assertThat(Arrays.stream(type.getConstructors()).flatMap(c -> Arrays.stream(c.getParameterTypes()))
                .map(Class::getSimpleName)).doesNotContain("DimensionDefinitionRepository");
        }
    }
}
