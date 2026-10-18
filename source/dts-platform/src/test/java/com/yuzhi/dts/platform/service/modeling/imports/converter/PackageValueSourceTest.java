package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SemanticMetadata;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PackageValueSourceTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void conventionProvenanceIsPerFieldAndDoesNotRelabelExplicitMeta() throws Exception {
        SemanticMetadata declared = DbtModelPackageConverter.semanticFrom(mapper.readTree("{\"modelType\":\"FACT\",\"domainCode\":\"FINANCE\"}"), "manifest.meta.dts");
        var rules = PackageConventionRules.parse(Map.of("rules", List.of(Map.of(
            "match", Map.of("path", "models/dwd/**"), "set", Map.of("layer", "DWD", "modelType", "DIMENSION")))));
        var result = rules.apply(declared, "models/dwd/budget.sql", "budget", List.of());
        assertThat(result.valueSource()).containsEntry("layer", "DIRECTORY_RULE").containsEntry("modelType", "PACKAGE_META");
        assertThat(result.modelType()).isEqualTo("FACT");
        assertThat(result.overrideSource()).contains("dts_project.yml#rules[1]");
    }

    @Test
    void inspectorDerivesProvenanceInsteadOfTrustingAnIncomingSourceLabel() throws Exception {
        var result = DbtModelPackageConverter.semanticFrom(mapper.readTree("{\"layer\":\"DWD\",\"valueSource\":{\"layer\":\"DIRECTORY_RULE\"}}"), "manifest.meta.dts");
        assertThat(result.valueSource()).containsEntry("layer", "PACKAGE_META");
    }

    @Test
    void compatibilityConstructorDoesNotChangeLegacyPackageSerialization() throws Exception {
        var old = new SemanticMetadata("FACT", "DWD", null, null, null, "FINANCE", List.of(), List.of(), Map.of(), null, null, "manifest.meta.dts", false);
        assertThat(old.valueSource()).isEmpty();
        assertThat(mapper.writeValueAsString(old)).doesNotContain("valueSource");
    }
}
