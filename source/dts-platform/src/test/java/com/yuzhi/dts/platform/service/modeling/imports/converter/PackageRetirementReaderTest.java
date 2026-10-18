package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageRetirement;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService.ArchiveInspectionException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PackageRetirementReaderTest {

    @TempDir
    Path root;

    @Test
    void readsDeclaredRetirementsFromTheProjectRootInBothSpellings() throws Exception {
        Path project = Files.createDirectories(root.resolve("pm_project"));
        Files.writeString(
            project.resolve("dts_retire.yml"),
            """
            version: 1
            retire:
              - unique_id: model.pm.biz_dwd_old
                reason: 已合并到 biz_dwd_budget_v2
              - model: model.pm.biz_ads_unused
              - unique_id: model.pm.biz_dwd_old
            """
        );

        assertThat(PackageRetirementReader.read(root)).containsExactly(
            new PackageRetirement("model.pm.biz_dwd_old", "已合并到 biz_dwd_budget_v2"),
            new PackageRetirement("model.pm.biz_ads_unused", null)
        );
    }

    @Test
    void absentDeclarationMeansNoRetirement() {
        assertThat(PackageRetirementReader.read(root)).isEmpty();
    }

    @Test
    void rejectsNonModelIdsAndMalformedDocuments() {
        assertThatThrownBy(() -> PackageRetirementReader.parse(Map.of("retire", List.of(Map.of("unique_id", "source.pm.ods")))))
            .isInstanceOfSatisfying(ArchiveInspectionException.class, error ->
                assertThat(error.code()).isEqualTo("MODEL_IMPORT_ARCHIVE_RETIREMENT_INVALID")
            );
        assertThatThrownBy(() -> PackageRetirementReader.parse(Map.of("models", List.of()))).isInstanceOf(ArchiveInspectionException.class);
        assertThatThrownBy(() -> PackageRetirementReader.parse(List.of("x"))).isInstanceOf(ArchiveInspectionException.class);
    }
}
