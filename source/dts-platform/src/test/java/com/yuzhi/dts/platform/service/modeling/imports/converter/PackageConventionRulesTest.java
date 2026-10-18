package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SemanticMetadata;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService.ArchiveInspectionException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/** S106 F2-T02: directory and naming conventions fill semantics that meta.dts leaves empty. */
class PackageConventionRulesTest {

    private static final Object RULES = Map.of(
        "rules",
        List.of(
            Map.of("match", Map.of("path", "models/dwd/finance/**"), "set", Map.of("layer", "dwd", "domainCode", "FINANCE")),
            Map.of("match", Map.of("namePrefix", "biz_dwd_"), "set", Map.of("modelType", "FACT", "domainCode", "OTHER", "businessProcessKey", "BUDGET")),
            Map.of("match", Map.of("tag", "mart"), "set", Map.of("dataMartKey", "PM"))
        )
    );

    @Test
    void firstMatchingRuleWinsPerFieldAndMetaDtsIsNeverOverwritten() {
        PackageConventionRules rules = PackageConventionRules.parse(RULES);

        SemanticMetadata filled = rules.apply(null, "models/dwd/finance/biz_dwd_budget.sql", "biz_dwd_budget", List.of("mart"));
        assertThat(filled.layer()).isEqualTo("DWD");
        assertThat(filled.modelType()).isEqualTo("FACT");
        assertThat(filled.domainCode()).isEqualTo("FINANCE");
        assertThat(filled.groupKeys().businessProcessKey()).isEqualTo("BUDGET");
        assertThat(filled.groupKeys().dataMartKey()).isEqualTo("PM");
        assertThat(filled.overrideSource()).contains("dts_project.yml#rules[1, 2, 3]");

        SemanticMetadata declared = new SemanticMetadata(
            "DIMENSION", "DWD", null, null, null, "QUALITY", List.of(), List.of(), Map.of(), null, null, "manifest.meta.dts", false
        );
        SemanticMetadata kept = rules.apply(declared, "models/dwd/finance/biz_dwd_budget.sql", "biz_dwd_budget", List.of());
        assertThat(kept.modelType()).isEqualTo("DIMENSION");
        assertThat(kept.domainCode()).isEqualTo("QUALITY");
        assertThat(kept.groupKeys().businessProcessKey()).isEqualTo("BUDGET");

        assertThat(rules.apply(declared, "models/ads/x.sql", "x", List.of())).isSameAs(declared);
    }

    @Test
    void rejectsUnsupportedConditionsFieldsAndEmptyRules() {
        assertThatThrownBy(() -> PackageConventionRules.parse(Map.of("rules", List.of(Map.of("match", Map.of("regex", "^a"), "set", Map.of("layer", "DWD"))))))
            .isInstanceOfSatisfying(ArchiveInspectionException.class, error -> assertThat(error.code()).isEqualTo("MODEL_IMPORT_ARCHIVE_CONVENTION_INVALID"));
        assertThatThrownBy(() -> PackageConventionRules.parse(Map.of("rules", List.of(Map.of("match", Map.of("tag", "x"), "set", Map.of("sql", "drop"))))))
            .isInstanceOf(ArchiveInspectionException.class);
        assertThatThrownBy(() -> PackageConventionRules.parse(Map.of("rules", List.of(Map.of("match", Map.of(), "set", Map.of("layer", "DWD"))))))
            .isInstanceOf(ArchiveInspectionException.class);
    }

    @Test
    void sourceOnlyProjectOrganisedByDirectoryGetsLayerAndDomainFromConventions() throws Exception {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("dbt_project.yml", "name: conv\nmodel-paths: [models]\n");
        files.put(
            "dts_project.yml",
            """
            version: 1
            rules:
              - match: { path: "models/dwd/**" }
                set: { layer: DWD, domainCode: FINANCE }
            """
        );
        files.put("models/dwd/orders.sql", "select 1 as id");
        files.put("models/stg/raw_orders.sql", "select 1 as id");

        ModelPackage result = new DbtModelArchiveInspectService(new ObjectMapper(), new SafeZipExtractor()).inspect(zip(files));

        PackageModel orders = result.models().stream().filter(model -> model.dbtUniqueId().equals("model.conv.orders")).findFirst().orElseThrow();
        assertThat(orders.semantics().layer()).isEqualTo("DWD");
        assertThat(orders.semantics().domainCode()).isEqualTo("FINANCE");
        assertThat(result.models().stream().filter(model -> model.dbtUniqueId().equals("model.conv.raw_orders")))
            .allSatisfy(model -> assertThat(model.semantics().domainCode()).isNull());
    }

    private static MockMultipartFile zip(Map<String, String> files) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream output = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            for (Map.Entry<String, String> entry : files.entrySet()) {
                output.putNextEntry(new ZipEntry(entry.getKey()));
                output.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                output.closeEntry();
            }
        }
        return new MockMultipartFile("archive", "conv.zip", "application/zip", bytes.toByteArray());
    }
}
