package com.yuzhi.dts.platform.service.security;

import static org.assertj.core.api.Assertions.*;

import com.yuzhi.dts.platform.service.ops.OpsAlertRuleService;
import com.yuzhi.dts.platform.service.workbench.WorkbenchExternalTodoService;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class BatchMaskingAndOpsAlertLogicTest {

    @Test
    void previewsAllMaskingStrategies() {
        assertThat(BatchMaskingJobService.applyPreviewMask("13812345678", "PHONE_MASK")).isEqualTo("138****5678");
        assertThat(BatchMaskingJobService.applyPreviewMask("110101199001011234", "ID_CARD_MASK")).isEqualTo("110101********1234");
        assertThat(BatchMaskingJobService.applyPreviewMask("alice@example.com", "EMAIL_MASK")).isEqualTo("a***@example.com");
        assertThat(BatchMaskingJobService.applyPreviewMask("secret", "REDACT")).isEqualTo("***");
        assertThat(BatchMaskingJobService.applyPreviewMask("secret", "NULLIFY")).isEqualTo("");
        assertThat(BatchMaskingJobService.applyPreviewMask("secret", "HASH")).hasSize(16);
        assertThat(BatchMaskingJobService.maskingSqlExpression("\"phone\"", "PHONE_MASK")).contains("left(\"phone\"::text, 3)");
    }

    @Test
    void evaluatesOpsAlertThresholds() {
        assertThat(OpsAlertRuleService.matchesThreshold(85.0, "GT", 80.0)).isTrue();
        assertThat(OpsAlertRuleService.matchesThreshold(80.0, "GT", 80.0)).isFalse();
        assertThat(OpsAlertRuleService.matchesThreshold(80.0, "GTE", 80.0)).isTrue();
        assertThat(OpsAlertRuleService.matchesThreshold(5.0, "LT", 10.0)).isTrue();
        assertThat(OpsAlertRuleService.matchesThreshold(10.0, "LTE", 10.0)).isTrue();
    }

    @Test
    void validatesExternalTodoUrlsAgainstXss() {
        assertThat(WorkbenchExternalTodoService.sanitizeUrl("https://oa.internal/task/1")).isEqualTo("https://oa.internal/task/1");
        assertThat(WorkbenchExternalTodoService.sanitizeUrl("/catalog/assets")).isEqualTo("/catalog/assets");
        assertThatThrownBy(() -> WorkbenchExternalTodoService.sanitizeUrl("javascript:alert(1)"))
            .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> WorkbenchExternalTodoService.sanitizeUrl("data:text/html,<script>"))
            .isInstanceOf(ResponseStatusException.class);
    }
}
