package com.yuzhi.dts.platform.service.modeling.imports.apply;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ModelSpecImportDraftContextFailureTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "MODEL_SPEC_DATA_MART_REFERENCE_INVALID",
        "MODEL_SPEC_SUBJECT_DOMAIN_REFERENCE_INVALID",
        "MODEL_SPEC_BUSINESS_PROCESS_REFERENCE_INVALID",
        "MODEL_SPEC_SUBJECT_DOMAIN_REQUIRES_MART",
        "MODEL_SPEC_DATA_MART_CONTEXT_INVALID",
        "MODEL_SPEC_SUBJECT_DOMAIN_CONTEXT_INVALID",
        "MODEL_SPEC_BUSINESS_PROCESS_CONTEXT_INVALID"
    })
    void unavailableBusinessReferencesHaveSafeNonRetryableValidationMessages(String code) {
        var failure = ModelSpecImportApplyService.sanitizeCandidateFailure(new ModelSpecException(
            code,
            "password=customer-secret select private from /tmp/customer.sql",
            ModelSpecException.Kind.UNPROCESSABLE,
            Map.of("internalDetail", "private-connection")
        ));
        assertThat(failure.code()).isEqualTo(code);
        assertThat(failure.category()).isEqualTo("VALIDATION");
        assertThat(failure.retryable()).isFalse();
        assertThat(failure.allowlisted()).isTrue();
        assertThat(failure.recoveryAction()).isEqualTo("REFRESH_PREVIEW");
        assertThat(failure.message()).contains("请").doesNotContain("password", "secret", "select", "/tmp", "private");
    }

    @Test
    void unknownModelSpecErrorsStillWithholdTheirInternalDetails() {
        var failure = ModelSpecImportApplyService.sanitizeCandidateFailure(new ModelSpecException(
            "MODEL_SPEC_INTERNAL_STORAGE_ERROR", "password=customer-secret", ModelSpecException.Kind.UNPROCESSABLE
        ));
        assertThat(failure.code()).isEqualTo("MODEL_IMPORT_CANDIDATE_FAILED");
        assertThat(failure.category()).isEqualTo("INTERNAL");
        assertThat(failure.allowlisted()).isFalse();
        assertThat(failure.message()).doesNotContain("password", "customer-secret");
    }

    @Test
    void permissionFailuresAreNotReclassifiedAsBusinessValidation() {
        var failure = ModelSpecImportApplyService.sanitizeCandidateFailure(new ModelSpecException(
            "MODEL_SPEC_DATA_MART_REFERENCE_INVALID", "private-object", ModelSpecException.Kind.FORBIDDEN
        ));
        assertThat(failure.code()).isEqualTo("MODEL_IMPORT_CANDIDATE_FAILED");
        assertThat(failure.allowlisted()).isFalse();
        assertThat(failure.message()).doesNotContain("private-object");
    }

    @Test
    void aDimensionDefinitionMismatchNamesItselfInsteadOfAnInternalFailure() {
        var failure = ModelSpecImportApplyService.sanitizeCandidateFailure(new ModelSpecException(
            "DIMENSION_DEFINITION_IMPORT_CONFLICT", "private-definition", ModelSpecException.Kind.CONFLICT
        ));
        assertThat(failure.code()).isEqualTo("DIMENSION_DEFINITION_IMPORT_CONFLICT");
        assertThat(failure.category()).isEqualTo("CONFLICT");
        assertThat(failure.retryable()).isFalse();
        assertThat(failure.allowlisted()).isTrue();
        assertThat(failure.message()).contains("维度定义").doesNotContain("private-definition");
    }
}
