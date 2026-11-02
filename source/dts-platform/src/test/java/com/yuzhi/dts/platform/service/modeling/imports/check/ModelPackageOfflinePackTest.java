package com.yuzhi.dts.platform.service.modeling.imports.check;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@org.junit.jupiter.api.Timeout(120)
class ModelPackageOfflinePackTest {
    @TempDir Path workspace;

    @Test void packsOneValidatedSnapshotWithoutSecretsAndGeneratesTheInventory() throws Exception {
        Path project = project();
        Files.delete(project.resolve("package-contract.yml"));
        Files.writeString(project.resolve("profiles.yml"),"password: secret");
        Files.createDirectories(project.resolve("nested/logs"));
        Files.writeString(project.resolve("nested/profiles.yml"),"password: secret");
        Files.writeString(project.resolve("nested/logs/output.txt"),"log");
        Files.writeString(project.resolve(".env"),"TOKEN=secret");
        Files.writeString(project.resolve("target/run_results.json"),"{}");
        Path output = workspace.resolve("packed.zip");
        var result = ModelPackageOfflineCheck.pack(project,output,ModelImportLimits.defaults());
        assertThat(result.report().errors()).as(result.report().findings().toString()).isZero();
        assertThat(result.archiveSha256()).isEqualTo(ModelPackageChecksum.sha256(Files.readAllBytes(output)));
        assertThat(project.resolve("package-contract.yml")).doesNotExist();
        try(var zip = new ZipFile(output.toFile())) {
            List<String> names = zip.stream().map(ZipEntry::getName).toList();
            assertThat(names).contains("target/manifest.json","package-contract.yml");
            assertThat(names).doesNotContain("profiles.yml","nested/profiles.yml","nested/logs/output.txt",".env","target/run_results.json");
            String contract = new String(zip.getInputStream(zip.getEntry("package-contract.yml")).readAllBytes(),StandardCharsets.UTF_8);
            assertThat(contract).contains("inventory:","models: 63","dbtTests: 135");
        }
        assertThat(ModelPackageOfflineCheck.check(output).errors()).isZero();
        var repeated = ModelPackageOfflineCheck.pack(project,workspace.resolve("repeated.zip"),ModelImportLimits.defaults());
        assertThat(repeated.archiveSha256()).isEqualTo(result.archiveSha256());
    }

    @Test void refusesStaleSqlAndNeverLeavesAnOutputArchiveOnValidationFailure() throws Exception {
        Path project = project();
        var manifest = new ObjectMapper().readTree(Files.readString(project.resolve("target/manifest.json")));
        var nodes = manifest.path("nodes").elements();
        while(nodes.hasNext()) {
            var node=nodes.next();
            if(!node.path("resource_type").asText().equals("model")) continue;
            Files.writeString(project.resolve(node.path("original_file_path").asText()),"select 2 as unexpected");
            break;
        }
        Path output=workspace.resolve("invalid.zip");
        var result=ModelPackageOfflineCheck.pack(project,output,ModelImportLimits.defaults());
        assertThat(result.report().errors()).isPositive();
        assertThat(output).doesNotExist();
    }

    @Test void missingManifestPreventsPackingAndMissingCatalogIsOnlyAWarning() throws Exception {
        Path project=project();
        Files.delete(project.resolve("target/catalog.json"));
        var packed=ModelPackageOfflineCheck.pack(project,workspace.resolve("without-catalog.zip"),ModelImportLimits.defaults());
        assertThat(packed.report().errors()).as(packed.report().findings().toString()).isZero();
        assertThat(packed.report().findings()).anySatisfy(finding ->
            assertThat(finding.code()).isEqualTo("MODEL_IMPORT_PACK_CATALOG_MISSING"));
        Files.delete(project.resolve("target/manifest.json"));
        Path output=workspace.resolve("without-manifest.zip");
        var missing=ModelPackageOfflineCheck.pack(project,output,ModelImportLimits.defaults());
        assertThat(missing.report().errors()).isPositive();
        assertThat(output).doesNotExist();
    }

    @Test void doesNotReplaceAnExistingOutputFile() throws Exception {
        Path project=project(), output=workspace.resolve("existing.zip");
        Files.writeString(output,"keep");
        assertThatThrownBy(() -> ModelPackageOfflineCheck.pack(project,output,ModelImportLimits.defaults())).isInstanceOf(IOException.class);
        assertThat(Files.readString(output)).isEqualTo("keep");
    }

    @Test void packCommandEmitsOneJsonDocumentWithTheArchiveDigest() throws Exception {
        Path project=project(), output=workspace.resolve("command.zip");
        var stdout=new ByteArrayOutputStream();var stderr=new ByteArrayOutputStream();
        int code=ModelPackageOfflineCheck.run(
            new String[]{"--format","json","--pack",output.toString(),project.toString()}, Map.of(),
            new ByteArrayInputStream(new byte[0]),new PrintStream(stdout,true,StandardCharsets.UTF_8),
            new PrintStream(stderr,true,StandardCharsets.UTF_8));
        assertThat(code).as(stderr.toString(StandardCharsets.UTF_8)).isZero();
        var result=new ObjectMapper().readTree(stdout.toByteArray());
        assertThat(result.path("archiveSha256").asText()).hasSize(64);
        assertThat(result.path("report").path("errors").asInt()).isZero();
    }

    private Path project() throws Exception {
        Path fixture=Path.of("worklog/v2.2.3/s10/_tools/datagovernance/legacy-inputs/pjm/models/pjm-dbt-model-v4.zip");
        if(!Files.exists(fixture)) fixture=Path.of("../..").resolve(fixture);
        Path destination=Files.createTempDirectory(workspace,"project-");
        try(var zip=new ZipInputStream(Files.newInputStream(fixture),StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while((entry=zip.getNextEntry())!=null) {
                Path target=destination.resolve(entry.getName()).normalize();
                if(!target.startsWith(destination)) throw new IOException("Invalid trusted fixture path");
                if(entry.isDirectory()) Files.createDirectories(target);
                else {Files.createDirectories(target.getParent());Files.copy(zip,target);}
            }
        }
        try(var paths=Files.walk(destination)) {
            return paths.filter(path -> path.getFileName().toString().equals("dbt_project.yml")).findFirst().orElseThrow().getParent();
        }
    }
}
