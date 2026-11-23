package com.yuzhi.dts.platform.service.modeling.imports.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.DriftAction;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.DriftInput;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.MappingPin;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.MergeCheckpoint;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.RenameMapping;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.TechnicalPin;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class ModelSpecImportThreeWayReconcilerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String BASE_EXTERNAL = checksum('a');
    private static final String BASE_IMPLEMENTATION = checksum('b');
    private static final String INCOMING = checksum('c');
    private static final String CURRENT = checksum('d');
    private static final String MODEL_ETAG = checksum('e');

    private final ModelSpecImportThreeWayReconciler reconciler = new ModelSpecImportThreeWayReconciler(MAPPER);

    @ParameterizedTest
    @MethodSource("matrix")
    void evaluatesTheFiveCanonicalThreeWayRows(
        String incoming,
        String current,
        DriftAction action,
        String reasonCode
    ) {
        var decision = reconciler.evaluate(input(checkpoint(), incoming, current, new MappingPin(7, MODEL_ETAG)));

        assertThat(decision.action()).isEqualTo(action);
        assertThat(decision.reasonCode()).isEqualTo(reasonCode);
    }

    private static Stream<Arguments> matrix() {
        return Stream.of(
            Arguments.of(BASE_EXTERNAL, BASE_IMPLEMENTATION, DriftAction.SKIP, "NO_CHANGE"),
            Arguments.of(BASE_EXTERNAL, CURRENT, DriftAction.SKIP, "CURRENT_ONLY_CHANGED"),
            Arguments.of(INCOMING, BASE_IMPLEMENTATION, DriftAction.UPDATE, "INCOMING_ONLY_CHANGED"),
            Arguments.of(INCOMING, INCOMING, DriftAction.SKIP, "CONVERGED_CHANGE"),
            Arguments.of(INCOMING, CURRENT, DriftAction.CONFLICT, "BOTH_CHANGED_DIVERGED")
        );
    }

    @Test
    void failsClosedWhenNoAcceptedBaseExists() {
        var decision = reconciler.evaluate(input(null, INCOMING, CURRENT, new MappingPin(7, MODEL_ETAG)));

        assertThat(decision.action()).isEqualTo(DriftAction.CONFLICT);
        assertThat(decision.reasonCode()).isEqualTo("BASE_CHECKPOINT_MISSING");
    }

    @Test
    void treatsModelEtagDriftAsMappingRevalidationAndPreservesBusinessSemantics() throws Exception {
        JsonNode currentModel = MAPPER.readTree(
            """
            {
              "name":"客户确认名称",
              "description":"客户业务定义",
              "businessActivityRef":"FIN_BUDGET",
              "consumptionScenario":"预算执行分析",
              "grain":{"statement":"一张凭证一行"},
              "standardBindings":[{"fieldName":"amount","referenceCode":"FIN_AMOUNT"}],
              "governanceBindings":{"owner":"finance"},
              "fields":[{"name":"amount","displayName":"预算金额","dataType":"decimal(18,2)","role":"MEASURE","securityLevel":"INTERNAL"}],
              "materialization":"table"
            }
            """
        );
        JsonNode incomingModel = MAPPER.readTree(
            """
            {
              "name":"dbt_model_name",
              "description":"external docs",
              "businessActivityRef":"external",
              "consumptionScenario":"external",
              "grain":{"statement":"unknown"},
              "standardBindings":[],
              "governanceBindings":{},
              "fields":[{"name":"amount","displayName":"amount","dataType":"decimal(20,4)","role":"ATTRIBUTE","securityLevel":"PUBLIC"}],
              "materialization":"incremental"
            }
            """
        );
        DriftInput input = new DriftInput(
            checkpoint(),
            new TechnicalPin(9, BASE_IMPLEMENTATION),
            INCOMING,
            new MappingPin(8, checksum('f')),
            currentModel,
            incomingModel
        );

        var decision = reconciler.evaluate(input);

        assertThat(decision.action()).isEqualTo(DriftAction.BLOCKED_REMAP);
        assertThat(decision.reasonCode()).isEqualTo("MAPPING_STALE");
        assertThat(decision.proposedModelSpec().path("name").asText()).isEqualTo("客户确认名称");
        assertThat(decision.proposedModelSpec().path("description").asText()).isEqualTo("客户业务定义");
        assertThat(decision.proposedModelSpec().path("businessActivityRef").asText()).isEqualTo("FIN_BUDGET");
        assertThat(decision.proposedModelSpec().path("consumptionScenario").asText()).isEqualTo("预算执行分析");
        assertThat(decision.proposedModelSpec().path("grain").path("statement").asText()).isEqualTo("一张凭证一行");
        assertThat(decision.proposedModelSpec().path("standardBindings")).hasSize(1);
        assertThat(decision.proposedModelSpec().path("governanceBindings").path("owner").asText()).isEqualTo("finance");
        assertThat(decision.proposedModelSpec().path("fields").get(0).path("displayName").asText()).isEqualTo("预算金额");
        assertThat(decision.proposedModelSpec().path("fields").get(0).path("role").asText()).isEqualTo("MEASURE");
        assertThat(decision.proposedModelSpec().path("fields").get(0).path("securityLevel").asText()).isEqualTo("INTERNAL");
        assertThat(decision.proposedModelSpec().path("fields").get(0).path("dataType").asText()).isEqualTo("decimal(20,4)");
        assertThat(decision.proposedModelSpec().path("materialization").asText()).isEqualTo("incremental");
    }

    @Test
    void continuesTheTechnicalMatrixAfterAnExplicitMappingRevalidation() {
        DriftInput input = new DriftInput(
            checkpoint(),
            new TechnicalPin(9, BASE_IMPLEMENTATION),
            INCOMING,
            new MappingPin(8, checksum('f')),
            MAPPER.createObjectNode(),
            MAPPER.createObjectNode(),
            true
        );

        var decision = reconciler.evaluate(input);

        assertThat(decision.action()).isEqualTo(DriftAction.UPDATE);
        assertThat(decision.reasonCode()).isEqualTo("INCOMING_ONLY_CHANGED");
        assertThat(decision.mappingRevalidationRequired()).isTrue();
    }

    @Test
    void acceptsOnlyExplicitBijectiveRenameMappings() {
        assertThat(
            reconciler.validateRenameMappings(
                List.of(
                    new RenameMapping("model.finance.old_a", "model.finance.new_a"),
                    new RenameMapping("model.finance.old_b", "model.finance.new_b")
                )
            )
        ).containsExactlyEntriesOf(
            java.util.Map.of(
                "model.finance.old_a",
                "model.finance.new_a",
                "model.finance.old_b",
                "model.finance.new_b"
            )
        );
        assertThatThrownBy(() ->
            reconciler.validateRenameMappings(
                List.of(
                    new RenameMapping("model.finance.old_a", "model.finance.new"),
                    new RenameMapping("model.finance.old_b", "model.finance.new")
                )
            )
        ).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("bijective");
    }

    @Test
    void takesIncomingGrainAndTimeFieldsWhenThePreservedOnesNameRemovedFields() throws Exception {
        JsonNode current = MAPPER.readTree(
            """
            {"description":"客户业务定义",
             "grain":{"statement":"每行一个设备","keys":["device_id"]},
             "timeSemantics":{"type":"MILESTONE_DATES","fields":["plan_date"]},
             "fields":[{"name":"device_id","role":"KEY"},{"name":"plan_date","role":"TIME"}]}
            """
        );
        JsonNode incoming = MAPPER.readTree(
            """
            {"description":"包内定义",
             "grain":{"statement":"每行一个任务","keys":["task_id"]},
             "timeSemantics":{"type":"MILESTONE_DATES","fields":["plan_finish_date"]},
             "fields":[{"name":"task_id","role":"KEY"},{"name":"plan_finish_date","role":"TIME"}]}
            """
        );

        var proposed = reconciler
            .evaluate(new DriftInput(checkpoint(), new TechnicalPin(9, BASE_IMPLEMENTATION), INCOMING, new MappingPin(7, MODEL_ETAG), current, incoming, false))
            .proposedModelSpec();

        assertThat(proposed.path("description").asText()).isEqualTo("客户业务定义");
        assertThat(proposed.path("grain").path("keys").get(0).asText()).isEqualTo("task_id");
        assertThat(proposed.path("timeSemantics").path("fields").get(0).asText()).isEqualTo("plan_finish_date");
    }

    @Test
    void keepsPreservedGrainWhileItsFieldsStillExist() throws Exception {
        JsonNode current = MAPPER.readTree(
            """
            {"grain":{"statement":"客户确认粒度","keys":["task_id"]},"fields":[{"name":"task_id","role":"KEY"}]}
            """
        );
        JsonNode incoming = MAPPER.readTree(
            """
            {"grain":{"statement":"包内粒度","keys":["task_id"]},"fields":[{"name":"task_id","role":"KEY"},{"name":"extra"}]}
            """
        );

        var proposed = reconciler
            .evaluate(new DriftInput(checkpoint(), new TechnicalPin(9, BASE_IMPLEMENTATION), INCOMING, new MappingPin(7, MODEL_ETAG), current, incoming, false))
            .proposedModelSpec();

        assertThat(proposed.path("grain").path("statement").asText()).isEqualTo("客户确认粒度");
    }

    @Test
    void mergesGovernanceFieldByFieldAgainstTheAcceptedPackageValues() throws Exception {
        JsonNode base = MAPPER.readTree(
            """
            {"description":"包内定义 v1","layer":"DWD","businessName":"预算事实",
             "fields":[{"name":"amount","displayName":"金额","securityLevel":"INTERNAL"},{"name":"owner","displayName":"负责人"}]}
            """
        );
        JsonNode current = MAPPER.readTree(
            """
            {"description":"平台修订的定义","layer":"DWD","businessName":"预算事实（平台）",
             "fields":[{"name":"amount","displayName":"金额（元）","securityLevel":"INTERNAL"},{"name":"owner","displayName":"负责人"}]}
            """
        );
        JsonNode incoming = MAPPER.readTree(
            """
            {"description":"包内定义 v1","layer":"DWS","businessName":"预算事实（包）",
             "fields":[{"name":"amount","displayName":"金额（万元）","securityLevel":"SECRET"},{"name":"owner","displayName":"负责人"}]}
            """
        );
        MergeCheckpoint checkpoint = withAcceptedBusiness(ModelSpecImportThreeWayReconciler.businessSnapshot(MAPPER, base));

        var decision = reconciler.evaluate(
            new DriftInput(checkpoint, new TechnicalPin(9, BASE_IMPLEMENTATION), INCOMING, new MappingPin(7, MODEL_ETAG), current, incoming, false)
        );

        // Only the platform changed the description; only the package changed the layer and the field's security level.
        assertThat(decision.proposedModelSpec().path("description").asText()).isEqualTo("平台修订的定义");
        assertThat(decision.proposedModelSpec().path("layer").asText()).isEqualTo("DWS");
        assertThat(decision.proposedModelSpec().path("fields").get(0).path("securityLevel").asText()).isEqualTo("SECRET");
        // Both changed the business name and the field display name: conflicts that keep the platform value by default.
        assertThat(decision.proposedModelSpec().path("businessName").asText()).isEqualTo("预算事实（平台）");
        assertThat(decision.proposedModelSpec().path("fields").get(0).path("displayName").asText()).isEqualTo("金额（元）");
        assertThat(decision.fieldConflicts())
            .extracting(conflict -> conflict.path(), conflict -> conflict.resolution())
            .containsExactly(
                org.assertj.core.groups.Tuple.tuple("businessName", "KEEP_CURRENT"),
                org.assertj.core.groups.Tuple.tuple("fields.amount.displayName", "KEEP_CURRENT")
            );

        var accepted = reconciler.evaluate(
            new DriftInput(
                checkpoint, new TechnicalPin(9, BASE_IMPLEMENTATION), INCOMING, new MappingPin(7, MODEL_ETAG), current, incoming, false,
                java.util.Map.of("fields.amount.displayName", "ACCEPT_INCOMING")
            )
        );
        assertThat(accepted.proposedModelSpec().path("fields").get(0).path("displayName").asText()).isEqualTo("金额（万元）");
        assertThat(accepted.proposedModelSpec().path("businessName").asText()).isEqualTo("预算事实（平台）");
        assertThat(accepted.fieldConflicts()).extracting(conflict -> conflict.resolution()).containsExactly("KEEP_CURRENT", "ACCEPT_INCOMING");
    }

    @Test
    void checkpointsWithoutAcceptedValuesKeepThePlatformGovernanceAsBefore() throws Exception {
        JsonNode current = MAPPER.readTree("{\"layer\":\"DWD\",\"fields\":[]}");
        JsonNode incoming = MAPPER.readTree("{\"layer\":\"DWS\",\"fields\":[]}");

        var decision = reconciler.evaluate(
            new DriftInput(checkpoint(), new TechnicalPin(9, BASE_IMPLEMENTATION), INCOMING, new MappingPin(7, MODEL_ETAG), current, incoming, false)
        );

        assertThat(decision.proposedModelSpec().path("layer").asText()).isEqualTo("DWD");
        assertThat(decision.fieldConflicts()).isEmpty();
    }

    @Test
    void omittingPlatformReferencesOnReimportNeverClearsOrConflictsWithCurrentAssignments() throws Exception {
        String processA = "68b97c01-918b-44b6-9e97-d4ca92c57cd2";
        String processB = "79c08d12-029c-55c7-af08-e5db03d68de3";
        String martA = "b850e05a-8a2d-45b0-a8c1-397a494a07c7";
        String subjectA = "c961f16b-9b3e-46c1-b9d2-4a8b505b18d8";
        JsonNode base = MAPPER.readTree(
            """
            {
              "domainId":"291a4e3e-7d45-4ac0-bd36-ae50251533bf",
              "name":"biz_dwd_budget_v2",
              "layer":"DWD",
              "businessProcessId":"%s",
              "dataMartId":"%s",
              "subjectDomainId":"%s",
              "fields":[]
            }
            """.formatted(processA, martA, subjectA)
        );
        JsonNode currentSameAsBase = base.deepCopy();
        JsonNode currentEditedOnPlatform = MAPPER.readTree(
            """
            {
              "domainId":"291a4e3e-7d45-4ac0-bd36-ae50251533bf",
              "name":"biz_dwd_budget_v2",
              "layer":"DWD",
              "businessProcessId":"%s",
              "dataMartId":"%s",
              "subjectDomainId":"%s",
              "fields":[]
            }
            """.formatted(processB, martA, subjectA)
        );
        JsonNode incomingWithoutCatalogRefs = MAPPER.readTree(
            """
            {
              "domainId":"291a4e3e-7d45-4ac0-bd36-ae50251533bf",
              "name":"biz_dwd_budget_v2",
              "layer":"DWD",
              "businessProcessId":null,
              "dataMartId":null,
              "subjectDomainId":null,
              "fields":[]
            }
            """
        );
        MergeCheckpoint checkpoint = withAcceptedBusiness(ModelSpecImportThreeWayReconciler.businessSnapshot(MAPPER, base));

        var unchangedDecision = reconciler.evaluate(
            new DriftInput(checkpoint, new TechnicalPin(5, BASE_IMPLEMENTATION), BASE_EXTERNAL, new MappingPin(7, MODEL_ETAG), currentSameAsBase, incomingWithoutCatalogRefs, false)
        );
        assertThat(unchangedDecision.action()).isEqualTo(DriftAction.SKIP);
        assertThat(unchangedDecision.fieldConflicts()).isEmpty();
        assertThat(unchangedDecision.proposedModelSpec().path("businessProcessId").asText()).isEqualTo(processA);
        assertThat(unchangedDecision.proposedModelSpec().path("dataMartId").asText()).isEqualTo(martA);
        assertThat(unchangedDecision.proposedModelSpec().path("subjectDomainId").asText()).isEqualTo(subjectA);

        var platformEditedDecision = reconciler.evaluate(
            new DriftInput(checkpoint, new TechnicalPin(5, BASE_IMPLEMENTATION), INCOMING, new MappingPin(7, MODEL_ETAG), currentEditedOnPlatform, incomingWithoutCatalogRefs, false)
        );
        assertThat(platformEditedDecision.fieldConflicts()).isEmpty();
        assertThat(platformEditedDecision.proposedModelSpec().path("businessProcessId").asText()).isEqualTo(processB);

        JsonNode incomingWithExplicitReplacement = MAPPER.readTree(
            """
            {
              "domainId":"291a4e3e-7d45-4ac0-bd36-ae50251533bf",
              "name":"biz_dwd_budget_v2",
              "layer":"DWD",
              "businessProcessId":"%s",
              "dataMartId":"%s",
              "subjectDomainId":"%s",
              "fields":[]
            }
            """.formatted(processB, martA, subjectA)
        );
        var explicitUpdateDecision = reconciler.evaluate(
            new DriftInput(checkpoint, new TechnicalPin(5, BASE_IMPLEMENTATION), INCOMING, new MappingPin(7, MODEL_ETAG), currentSameAsBase, incomingWithExplicitReplacement, false)
        );
        assertThat(explicitUpdateDecision.fieldConflicts()).isEmpty();
        assertThat(explicitUpdateDecision.proposedModelSpec().path("businessProcessId").asText()).isEqualTo(processB);
    }

    private static MergeCheckpoint withAcceptedBusiness(JsonNode acceptedBusiness) {
        MergeCheckpoint base = checkpoint();
        return new MergeCheckpoint(
            base.tenantId(), base.projectKey(), base.dbtUniqueId(), base.acceptedExternalChecksum(), base.acceptedImplementationRevision(),
            base.acceptedImplementationChecksum(), base.mappedModelSpecRevision(), base.mappedModelSpecEtag(), acceptedBusiness
        );
    }

    private static DriftInput input(
        MergeCheckpoint checkpoint,
        String incoming,
        String current,
        MappingPin mapping
    ) {
        return new DriftInput(
            checkpoint,
            new TechnicalPin(9, current),
            incoming,
            mapping,
            MAPPER.createObjectNode(),
            MAPPER.createObjectNode()
        );
    }

    private static MergeCheckpoint checkpoint() {
        return new MergeCheckpoint(
            "tenant-a",
            "finance",
            "model.finance.fact_budget",
            BASE_EXTERNAL,
            5,
            BASE_IMPLEMENTATION,
            7,
            MODEL_ETAG
        );
    }

    private static String checksum(char value) {
        return String.valueOf(value).repeat(64);
    }
}
