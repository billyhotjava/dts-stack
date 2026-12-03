package com.yuzhi.dts.platform.service.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogMaskingRule;
import com.yuzhi.dts.platform.repository.catalog.CatalogMaskingRuleRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;

class MaskingFunctionsAndCatalogMaskingServiceTest {

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("GAP-15/38: MaskingFunctions supports all sensitive-scan strategies and fails closed on unknown strategy")
    void supportsAllSensitiveScanStrategiesAndFailsClosedOnUnknown() {
        assertThat(MaskingFunctions.apply("13812345678", "PHONE_MASK")).isEqualTo("138****5678");
        assertThat(MaskingFunctions.apply("13812345678", "MASK_PHONE")).isEqualTo("138****5678");
        assertThat(MaskingFunctions.apply("12345", "PHONE_MASK")).isNotEqualTo("12345");

        assertThat(MaskingFunctions.apply("110101199001011234", "ID_CARD_MASK")).isEqualTo("110***********1234");
        assertThat(MaskingFunctions.apply("11010119900101123X", "MASK_ID_CARD")).isEqualTo("110***********123X");

        assertThat(MaskingFunctions.apply("alice@example.com", "EMAIL_MASK")).isEqualTo("a***@example.com");
        assertThat(MaskingFunctions.apply("alice@example.com", "MASK_EMAIL")).isEqualTo("a***@example.com");
        assertThat(MaskingFunctions.apply("a@example.com", "EMAIL_MASK")).isEqualTo("***@example.com");

        assertThat(MaskingFunctions.apply("secret-value", "NULLIFY")).isNull();
        assertThat(MaskingFunctions.apply("secret-value", "NULL")).isNull();

        assertThat(MaskingFunctions.apply("plain-value", "NONE")).isEqualTo("plain-value");
        assertThat(MaskingFunctions.apply("plain-value", "RAW")).isEqualTo("plain-value");
        assertThat(MaskingFunctions.apply("plain-value", "   ")).isEqualTo("plain-value");
        assertThat(MaskingFunctions.apply("plain-value", null)).isEqualTo("plain-value");
        assertThat(MaskingFunctions.apply(null, "PHONE_MASK")).isNull();

        assertThat(MaskingFunctions.apply("secret-value", "REDACT")).isEqualTo("***");
        assertThat(MaskingFunctions.apply("secret-value", "FIXED")).isEqualTo("***");
        assertThat(MaskingFunctions.apply("secret-value", "HASH").toString()).hasSize(64);
        assertThat(MaskingFunctions.apply("secret-value", "CUSTOM").toString()).hasSize(64);
        assertThat(MaskingFunctions.apply("secret-value", "TOKENIZE").toString()).startsWith("TK-");

        // Fail closed: any unrecognized non-blank strategy must NEVER leak plaintext
        assertThat(MaskingFunctions.apply("13812345678", "UNKNOWN_STRATEGY")).isEqualTo("***");
        assertThat(MaskingFunctions.apply("top-secret-plaintext", "CUSTOM_V2")).isEqualTo("***");
        assertThat(MaskingFunctions.apply("110101199001011234", "EXPERIMENTAL_MASK")).isEqualTo("***");
    }

    @Test
    @DisplayName("GAP-15/38: CatalogMaskingService.normalizeFunction preserves canonical functions and maps sensitive-scan aliases")
    void normalizeFunctionPreservesCanonicalNamesAndMapsAliases() {
        assertThat(CatalogMaskingService.normalizeFunction("MASK_PHONE")).isEqualTo("MASK_PHONE");
        assertThat(CatalogMaskingService.normalizeFunction("PHONE_MASK")).isEqualTo("MASK_PHONE");
        assertThat(CatalogMaskingService.normalizeFunction("MASK_EMAIL")).isEqualTo("MASK_EMAIL");
        assertThat(CatalogMaskingService.normalizeFunction("EMAIL_MASK")).isEqualTo("MASK_EMAIL");
        assertThat(CatalogMaskingService.normalizeFunction("MASK_ID_CARD")).isEqualTo("MASK_ID_CARD");
        assertThat(CatalogMaskingService.normalizeFunction("ID_CARD_MASK")).isEqualTo("MASK_ID_CARD");
        assertThat(CatalogMaskingService.normalizeFunction("NULL")).isEqualTo("NULL");
        assertThat(CatalogMaskingService.normalizeFunction("NULLIFY")).isEqualTo("NULL");
        assertThat(CatalogMaskingService.normalizeFunction("HASH")).isEqualTo("HASH");
        assertThat(CatalogMaskingService.normalizeFunction("TOKENIZE")).isEqualTo("TOKENIZE");
        assertThat(CatalogMaskingService.normalizeFunction("PARTIAL")).isEqualTo("PARTIAL");
        assertThat(CatalogMaskingService.normalizeFunction("MASK")).isEqualTo("PARTIAL");
        assertThat(CatalogMaskingService.normalizeFunction("REDACT")).isEqualTo("REDACT");
        assertThat(CatalogMaskingService.normalizeFunction("FIXED")).isEqualTo("FIXED");
        assertThat(CatalogMaskingService.normalizeFunction("CUSTOM")).isEqualTo("CUSTOM");
        assertThat(CatalogMaskingService.normalizeFunction("NONE")).isEqualTo("NONE");
        assertThat(CatalogMaskingService.normalizeFunction("RAW")).isEqualTo("NONE");
        assertThat(CatalogMaskingService.normalizeFunction(null)).isEqualTo("NONE");
    }

    @Test
    @DisplayName("GAP-15/38: CatalogMaskingService applies sensitive-scan rules without plaintext leak and handles NULLIFY preview")
    void catalogMaskingServiceMasksSensitiveScanRulesAndFailsClosedOnUnknown() {
        CatalogMaskingRuleRepository repo = mock(CatalogMaskingRuleRepository.class);
        CatalogDataset dataset = new CatalogDataset();

        CatalogMaskingRule phoneRule = rule("phone", "PHONE_MASK");
        CatalogMaskingRule idCardRule = rule("id_card", "ID_CARD_MASK");
        CatalogMaskingRule emailRule = rule("email", "EMAIL_MASK");
        CatalogMaskingRule nullifyRule = rule("secret_note", "NULLIFY");
        CatalogMaskingRule unknownRule = rule("weird_col", "FUTURE_UNKNOWN_ALGO");

        when(repo.findByDataset(dataset)).thenReturn(List.of(phoneRule, idCardRule, emailRule, nullifyRule, unknownRule));

        CatalogMaskingService service = new CatalogMaskingService(repo);
        List<String> headers = List.of("phone", "id_card", "email", "secret_note", "weird_col");
        CatalogMaskingService.Context ctx = service.resolveContext(dataset, headers);

        assertThat(ctx.columnStrategies())
            .containsEntry("phone", "MASK_PHONE")
            .containsEntry("id_card", "MASK_ID_CARD")
            .containsEntry("email", "MASK_EMAIL")
            .containsEntry("secret_note", "NULL")
            .containsEntry("weird_col", "FUTURE_UNKNOWN_ALGO");

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("phone", "13812345678");
        row.put("id_card", "110101199001011234");
        row.put("email", "alice@example.com");
        row.put("secret_note", "confidential-text");
        row.put("weird_col", "must-not-leak");
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(row);

        service.applyMasking(ctx, headers, rows);

        assertThat(row.get("phone")).isEqualTo("138****5678");
        assertThat(row.get("id_card")).isEqualTo("110***********1234");
        assertThat(row.get("email")).isEqualTo("a***@example.com");
        assertThat(row.get("secret_note")).isNull();
        assertThat(row.get("weird_col")).isEqualTo("***");

        Map<String, Object> nullifyPreview = service.preview("NULLIFY", "sensitive");
        assertThat(nullifyPreview.get("strategy")).isEqualTo("NULL");
        assertThat(nullifyPreview.get("output")).isNull();

        Map<String, Object> unknownPreview = service.preview("UNRECOGNIZED_RULE", "sensitive");
        assertThat(unknownPreview.get("output")).isEqualTo("***");
    }

    private static CatalogMaskingRule rule(String column, String function) {
        CatalogMaskingRule r = new CatalogMaskingRule();
        r.setColumn(column);
        r.setFunction(function);
        return r;
    }
}
