package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockMultipartFile;

/** The exact delivered archives must pass the platform inspector, not only dbt itself. */
class ModelArchiveDeliveredPackagesTest {

    @ParameterizedTest
    @CsvSource({
        "eqp,14,4304154eb470c39c4144984f2cabbc20d8bed4810f0993de31107ee3ee71e12c",
        "pjm,53,fb0f148e529db9b394f188d287cf9f74098350230ebec5e0b5e33b5e352334e1",
        "finance,24,5ddbbbb5618fa5c7add57b026b6fe3ed38b4c5e0ff02819ca4ee72ce341cdc31"
    })
    void inspectsDeliveredIntegratedPackage(String domain, int expectedModels, String expectedChecksum) throws Exception {
        Path repository = Path.of("").toAbsolutePath().normalize();
        while (repository != null && !Files.isRegularFile(repository.resolve("imgversion.conf"))) {
            repository = repository.getParent();
        }
        assertThat(repository).as("Run acceptance tests from the complete Git repository").isNotNull();
        Path fixture = repository.resolve(
            "worklog/v2.2.3/s10/it/" + domain + "/models/" + domain + "-dbt-model-20261018-integrated.zip"
        );
        assertThat(fixture).isRegularFile();
        byte[] bytes = Files.readAllBytes(fixture);
        assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))).isEqualTo(expectedChecksum);

        var service = new DbtModelArchiveInspectService(new ObjectMapper(), new SafeZipExtractor());
        var result = service.inspect(new MockMultipartFile("archive", fixture.getFileName().toString(), "application/zip", bytes));

        assertThat(result.models()).hasSize(expectedModels);
        assertThat(result.sources()).isEmpty();
        assertThat(new DbtCompatibilityEvaluator().evaluate(result).importProjection().name()).isNotEqualTo("BLOCKED");
    }
}

