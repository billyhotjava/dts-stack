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
        "eqp,14,04ea7db4e94131e6e81385a5b1ec0d4909929aed084536afb2c49ad6158f47b3",
        "pjm,53,6870a52309ebd5f43a4cf050b60652610d891cdcd218f9988ca26f7019811395",
        "finance,24,7c9530b028d574c8e3872806527213fa3b2d1464ae21f33036aca918e817927e",
        "patent,1,5a1d4d5367bca7865e99d309aac83f386672bda84d40e77b41beb613dc3cca42"
    })
    void inspectsDeliveredIntegratedPackage(String domain, int expectedModels, String expectedChecksum) throws Exception {
        Path repository = Path.of("").toAbsolutePath().normalize();
        while (repository != null && !Files.isRegularFile(repository.resolve("imgversion.conf"))) {
            repository = repository.getParent();
        }
        assertThat(repository).as("Run acceptance tests from the complete Git repository").isNotNull();
        Path fixture = repository.resolve(
            "worklog/v2.2.3/s10/_tools/datagovernance/legacy-inputs/" + domain + "/models/" + domain + "-dbt-model-20261020-r2-integrated.zip"
        );
        if (!Files.isRegularFile(fixture)) {
            fixture = repository.resolve("worklog/v2.2.3/s10/datagovernance/06-delivery/packages/" + domain + "/" + domain + "-dbt-model-20261020-r2-integrated.zip");
        }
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

