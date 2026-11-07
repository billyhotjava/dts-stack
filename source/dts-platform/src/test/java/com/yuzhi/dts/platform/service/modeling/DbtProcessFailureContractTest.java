package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationRunArtifactService.FinalizeCommand;
import org.junit.jupiter.api.Test;

class DbtProcessFailureContractTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void acceptsTheExistingOutcomeOnlyCallback() throws Exception {
        FinalizeCommand command = mapper.readValue("{\"outcome\":\"FAILED\"}", FinalizeCommand.class);
        assertThat(command.outcome()).isEqualTo("FAILED");
        assertThat(command.dbtFailure()).isNull();
    }

    @Test
    void readsTheCredentialFreeAirflowFailurePayload() throws Exception {
        FinalizeCommand command = mapper.readValue("""
            {"outcome":"FAILED","dbtFailure":{
              "pipelineRunGroupId":"10000000-0000-4000-8000-000000000001",
              "projectBundleChecksum":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
              "exitCode":64,"errorCode":"DBT_RUNTIME_VERIFIER_UNAVAILABLE"}}
            """, FinalizeCommand.class);
        assertThat(command.dbtFailure().exitCode()).isEqualTo(64);
        assertThat(command.dbtFailure().errorCode()).isEqualTo("DBT_RUNTIME_VERIFIER_UNAVAILABLE");
    }

    @Test
    void ignoresMalformedOptionalJsonWhileKeepingTheMandatoryFailedOutcome() throws Exception {
        String valid = """
            {"pipelineRunGroupId":"10000000-0000-4000-8000-000000000001",
             "projectBundleChecksum":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
             "exitCode":64,"errorCode":"DBT_RUNTIME_VERIFIER_UNAVAILABLE"}
            """;
        for (String receipt : java.util.List.of("[]", "{}", "\"password=private\"",
            valid.replace("DBT_RUNTIME_VERIFIER_UNAVAILABLE", "password=private"),
            valid.replace("10000000-0000-4000-8000-000000000001", "not-a-uuid"),
            valid.replace("64", "1.5"), valid.replace("64", "\"64\""), valid.replace("64", "0"),
            valid.replace("64", "9999999999999999999999"))) {
            FinalizeCommand command = mapper.readValue("{\"outcome\":\"FAILED\",\"dbtFailure\":" + receipt + "}", FinalizeCommand.class);
            assertThat(command.outcome()).isEqualTo("FAILED");
            assertThat(command.dbtFailure()).isNull();
        }
    }

    @Test
    void rejectsArbitraryErrorTextAndSuccessWithFailureEvidence() {
        assertThatThrownBy(() -> new ModelMaterializationRunArtifactService.DbtProcessFailure(
            java.util.UUID.randomUUID(), "a".repeat(64), 64, "password=private"))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid dbt process failure receipt");
        var receipt = new ModelMaterializationRunArtifactService.DbtProcessFailure(
            java.util.UUID.randomUUID(), "a".repeat(64), 64, "DBT_RUNTIME_VERIFIER_UNAVAILABLE");
        assertThatThrownBy(() -> new FinalizeCommand("SUCCEEDED", receipt)).isInstanceOf(IllegalArgumentException.class);
    }
}
