package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.check.ModelPackageOfflineCheck;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;
import org.yaml.snakeyaml.Yaml;

class PackageContractInventoryTest {
    @TempDir Path workspace;
    private final DbtModelArchiveInspectService inspector = new DbtModelArchiveInspectService(new ObjectMapper(), new SafeZipExtractor());

    @ParameterizedTest
    @ValueSource(strings={"sources","sourceColumns","models","modelColumns","dbtTests"})
    void declaredManifestCountsMustMatchTheActualArchive(String counter) throws Exception {
        byte[] bytes = withWrongCounter(counter);
        assertThatThrownBy(() -> inspector.inspect(new MockMultipartFile("file","wrong-count.zip","application/zip",bytes)))
            .isInstanceOfSatisfying(DbtModelArchiveInspectService.ArchiveInspectionException.class, failure -> {
                assertThat(failure.code()).isEqualTo("MODEL_IMPORT_PACKAGE_CONTRACT_MISMATCH");
                assertThat(failure.getMessage()).contains("inventory."+counter);
            });
    }

    @Test void offlineAndPlatformRejectTheSameInventoryMismatch() throws Exception {
        Path zip = workspace.resolve("wrong.zip");
        Files.write(zip,withWrongCounter("models"));
        var report = ModelPackageOfflineCheck.check(zip);
        assertThat(report.findings()).anySatisfy(finding ->
            assertThat(finding.code()).isEqualTo("MODEL_IMPORT_PACKAGE_CONTRACT_MISMATCH"));
        assertThat(report.errors()).isPositive();
    }

    @SuppressWarnings("unchecked")
    private byte[] withWrongCounter(String counter) throws Exception {
        Path fixture = Path.of("worklog/v2.2.3/s10/_tools/datagovernance/legacy-inputs/pjm/models/pjm-dbt-model-v4.zip");
        if(!Files.exists(fixture)) fixture = Path.of("../..").resolve(fixture);
        var bytes = new ByteArrayOutputStream();
        try(var input = new ZipInputStream(Files.newInputStream(fixture),StandardCharsets.UTF_8);
            var output = new ZipOutputStream(bytes,StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while((entry=input.getNextEntry())!=null) {
                byte[] content=input.readAllBytes();
                if(entry.getName().endsWith("package-contract.yml")) {
                    Map<String,Object> contract=new Yaml().load(new String(content,StandardCharsets.UTF_8));
                    Map<String,Object> inventory=(Map<String,Object>)contract.get("inventory");
                    inventory.put(counter,((Number)inventory.get(counter)).intValue()+1);
                    content=new Yaml().dump(contract).getBytes(StandardCharsets.UTF_8);
                }
                output.putNextEntry(new ZipEntry(entry.getName()));output.write(content);output.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
