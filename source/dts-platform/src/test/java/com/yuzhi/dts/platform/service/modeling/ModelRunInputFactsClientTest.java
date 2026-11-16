package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelRunInputFactsClientTest {
    private final ObjectMapper json=new ObjectMapper();
    private final ModelRunPlanContract.SourceBatch selected=new ModelRunPlanContract.SourceBatch(UUID.randomUUID(),"v1",7,"committed-11",11,null);
    private ObjectNode facts() throws Exception {
        return (ObjectNode)json.readTree("""
            {"schemaVersion":1,"taskId":7,"latestAttempt":{"id":12,"status":"failed"},
             "lastCommittedBatch":{"referenceStatus":"KNOWN","coverageStatus":"UNSPECIFIED", "qualityWorkflowStatus":"FAILED",
              "execution":{"id":11,"status":"success","batchId":"committed-11","rowsWritten":5,"endTime":"2026-11-16T10:00:00Z"},
              "target":{"dataSourceId":"10000000-0000-0000-0000-000000000001","schemaName":"ods","tableName":"payments","environment":"prod"}}}
            """);
    }
    @Test void committedInputRemainsReadableWhenTheLatestAttemptOrQualityCheckFails() throws Exception {
        var value=ModelRunInputFactsClient.requireCommitted(facts(),selected,"prod");
        assertThat(value.executionId()).isEqualTo(11);
        assertThat(value.committedRows()).isEqualTo(5);
        assertThat(value.coverageStatus()).isEqualTo(ModelRunPlanContract.InputCoverage.UNSPECIFIED);
    }
    @Test void anUncommittedOrSupersededBatchIsNeverReplacedByLatestAttempt() throws Exception {
        var document=facts();((ObjectNode)document.path("lastCommittedBatch").path("execution")).put("batchId","new-13");
        assertThatThrownBy(() -> ModelRunInputFactsClient.requireCommitted(document,selected,"prod"))
            .isInstanceOf(ModelSpecException.class).extracting("code").isEqualTo("MODEL_RUN_INPUT_BATCH_CHANGED");
    }
    @Test void unknownRowCountOrDifferentEnvironmentIsNotAnEmptySuccessfulInput() throws Exception {
        var document=facts();((ObjectNode)document.path("lastCommittedBatch").path("execution")).remove("rowsWritten");
        assertThatThrownBy(() -> ModelRunInputFactsClient.requireCommitted(document,selected,"prod")).isInstanceOf(ModelSpecException.class);
        assertThatThrownBy(() -> ModelRunInputFactsClient.requireCommitted(facts(),selected,"test")).isInstanceOf(ModelSpecException.class);
    }
    @Test void anExplicitlyCommittedEmptyBatchIsAllowed() throws Exception {
        var document=facts();((ObjectNode)document.path("lastCommittedBatch").path("execution")).put("rowsWritten",0);
        assertThat(ModelRunInputFactsClient.requireCommitted(document,selected,"prod").committedRows()).isZero();
    }
    @Test void physicalObjectIdentityIsPinnedWhenKnownAndNeverInventedWhenMissing() throws Exception {
        var document=facts();
        assertThat(ModelRunInputFactsClient.requireCommitted(document,selected,"prod").objectId()).isNull();
        var target=(ObjectNode)document.path("lastCommittedBatch").path("target");
        target.put("objectId",42);
        assertThat(ModelRunInputFactsClient.requireCommitted(document,selected,"prod").objectId()).isEqualTo(42);
        target.put("objectId",0);
        assertThatThrownBy(() -> ModelRunInputFactsClient.requireCommitted(document,selected,"prod"))
            .isInstanceOf(ModelSpecException.class).extracting("code").isEqualTo("MODEL_RUN_INPUT_FACTS_UNAVAILABLE");
    }
    @Test void coverageDeclarationsDoNotBecomeContinuousHistoryOrDefaultToComplete() throws Exception {
        var document=facts();
        var committed=(ObjectNode)document.path("lastCommittedBatch");
        committed.put("coverageStatus","AS_OF");
        assertThat(ModelRunInputFactsClient.requireCommitted(document,selected,"prod").coverageStatus())
            .isEqualTo(ModelRunPlanContract.InputCoverage.AS_OF);
        committed.put("coverageStatus","RANGE");
        assertThat(ModelRunInputFactsClient.requireCommitted(document,selected,"prod").coverageStatus())
            .isEqualTo(ModelRunPlanContract.InputCoverage.RANGE);
        committed.remove("coverageStatus");
        assertThat(ModelRunInputFactsClient.requireCommitted(document,selected,"prod").coverageStatus())
            .isEqualTo(ModelRunPlanContract.InputCoverage.UNKNOWN);
    }
}
