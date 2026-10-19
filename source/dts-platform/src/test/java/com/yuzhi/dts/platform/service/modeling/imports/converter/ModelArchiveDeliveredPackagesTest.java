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
        "eqp,14,b3af90b5f09fc54f7f36788795f98830039cc67d25e5b07521b58c0666ac7cc1",
        "pjm,53,70b5dffc8a211eeed6c9e58aad315bb37216f71a6f6b115caf18d8d1da68031b",
        "finance,24,decd2c7d61be939056dfce4acb8a018163b2db6ac80033e3f3f8adae2ac8faac",
        "patent,1,06b5d4046ee3759f9e541b5b248ad8a679775256f5e11f05d29e26e5c3ebbd3a"
    })
    void inspectsDeliveredIntegratedPackage(String domain, int expectedModels, String expectedChecksum) throws Exception {
        Path repository = Path.of("").toAbsolutePath().normalize();
        while (repository != null && !Files.isRegularFile(repository.resolve("imgversion.conf"))) {
            repository = repository.getParent();
        }
        assertThat(repository).as("Run acceptance tests from the complete Git repository").isNotNull();
        Path fixture = repository.resolve(
            "worklog/v2.2.3/s10/it/" + domain + "/models/" + domain + "-dbt-model-20261020-integrated.zip"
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

