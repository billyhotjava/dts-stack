package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;

/** Runtime macro changes must preserve reviewed packages and the existing observation contract. */
class ModelOdsRuntimeCompatibilityTest {
    @Test
    void acceptsTheReviewedCurrentPlatformMacro() throws Exception {
        String macro = Files.readString(ModelingIntegratedOdsBuildTest.repositoryFile(
            "services/dts-dbt/macros/dts_platform/dts_schema_only.sql"));
        assertThat(RuntimeProvidedDbtMacros.contains(RuntimeProvidedDbtMacros.SCHEMA_PATH, macro)).isTrue();
    }

    @Test
    void previouslyDeliveredPackageRemainsAReviewedRuntimeDependency() throws Exception {
        var path = ModelingIntegratedOdsBuildTest.repositoryFile(
            "worklog/v2.2.3/s10/datagovernance/06-delivery/packages/pjm/pjm-dbt-model-20261020-r2-integrated.zip");
        try (var zip = new ZipFile(path.toFile())) {
            var entry = zip.stream().filter(e -> e.getName().endsWith("macros/dts_schema_only.sql"))
                .findFirst().orElseThrow();
            String macro = new String(zip.getInputStream(entry).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertThat(RuntimeProvidedDbtMacros.contains(RuntimeProvidedDbtMacros.SCHEMA_PATH, macro)).isTrue();
            assertThat(RuntimeProvidedDbtMacros.contains(RuntimeProvidedDbtMacros.SCHEMA_PATH,
                macro + "\n{% macro extra_execution() %}{{ run_query('select 1') }}{% endmacro %}")).isFalse();
        }
    }

    @Test
    void existingObservationAlreadyTreatsPostgresStringsAsCompatible() {
        assertThat(ModelFieldPhysicalTypeContract.postgresTypesMatch("varchar(200)", "character varying(500)")).isTrue();
        assertThat(ModelFieldPhysicalTypeContract.postgresTypesMatch("varchar(200)", "text")).isTrue();
        assertThat(ModelFieldPhysicalTypeContract.postgresTypesMatch("varchar(200)", "integer")).isFalse();
    }
}
