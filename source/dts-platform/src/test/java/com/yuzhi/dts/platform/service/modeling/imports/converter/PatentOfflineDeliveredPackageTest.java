package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/** Inspect the current formal patent delivery through the real platform import path. */
class PatentOfflineDeliveredPackageTest {

    @Test
    void inspectsCurrentPatentWarehouseWithoutBlockingImport() throws Exception {
        Path repository = Path.of("").toAbsolutePath().normalize();
        while (repository != null && !Files.isRegularFile(repository.resolve("imgversion.conf"))) {
            repository = repository.getParent();
        }
        assertThat(repository).as("Run from the complete repository").isNotNull();
        var mapper = new ObjectMapper();
        Path assets = repository.resolve("worklog/v2.2.3/s10/datagovernance");
        var delivery = mapper.readTree(assets.resolve("06-delivery/delivery-manifest.json").toFile()).path("modelPackages").path("patent");
        Path fixture = assets.resolve(delivery.path("package").asText());
        byte[] bytes = Files.readAllBytes(fixture);
        assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))
            .isEqualTo(delivery.path("sha256").asText());

        var inspector = new DbtModelArchiveInspectService(mapper, new SafeZipExtractor());
        var result = inspector.inspect(new MockMultipartFile("archive", fixture.getFileName().toString(), "application/zip", bytes));

        assertThat(delivery.path("models").asInt()).isEqualTo(7);
        assertThat(result.models()).hasSize(6);
        assertThat(result.sources()).isEmpty();
        assertThat(new DbtCompatibilityEvaluator().evaluate(result).importProjection().name()).isNotEqualTo("BLOCKED");
    }
}
