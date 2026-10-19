package com.yuzhi.dts.platform.service.modeling.imports.check;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ModelPackageKitComparisonTest {
    private final ObjectMapper mapper = new ObjectMapper();
    @Test void matchesOnlyExplicitAssetIdentityAndUsesTheSharedTypeAliases() throws Exception {
        var source = source("source.demo.ods.orders", "asset-1", "int");
        var findings = ModelPackageKitComparison.check(pack(List.of(source)), mapper.readTree("""
            {"sources":[{"assetKey":"asset-1","namespace":"renamed","name":"renamed",
             "columns":[{"name":"id","dataType":"integer"}]}]}
            """));
        assertThat(findings).isEmpty();
    }
    @Test void missingColumnsBlockAndTypeDifferencesRemainVisible() throws Exception {
        var findings = ModelPackageKitComparison.check(pack(List.of(source("source.demo.ods.orders", "asset-1", "integer"))),
            mapper.readTree("{\"sources\":[{\"assetKey\":\"asset-1\",\"columns\":[{\"name\":\"other\",\"dataType\":\"integer\"}]}]}"));
        assertThat(findings).anySatisfy(f -> { assertThat(f.code()).isEqualTo("MODEL_IMPORT_KIT_COLUMN_MISSING"); assertThat(f.severity()).isEqualTo("ERROR"); });
    }
    @Test void duplicateAssetIdentitiesCannotPickTheFirstMatch() throws Exception {
        var findings = ModelPackageKitComparison.check(pack(List.of(source("source.demo.ods.orders", "asset-1", "integer"))),
            mapper.readTree("{\"sources\":[{\"assetKey\":\"asset-1\"},{\"assetKey\":\"asset-1\"}]}"));
        assertThat(findings).extracting(ModelPackageOfflineCheck.Finding::code).contains("MODEL_IMPORT_KIT_SOURCE_UNRESOLVED");
    }
    @Test void truncatingOnlyWarningsDoesNotFailTheCheck() throws Exception {
        var sources = new ArrayList<SourceNode>();
        for (int i = 0; i < 205; i++) sources.add(source("source.demo.ods.t" + i, "asset-" + i, "integer"));
        var findings = ModelPackageKitComparison.check(pack(sources), mapper.readTree("{\"sources\":[]}"));
        assertThat(findings).hasSizeLessThanOrEqualTo(200);
        assertThat(findings).noneMatch(f -> f.severity().equals("ERROR"));
        assertThat(findings).anySatisfy(f -> { assertThat(f.code()).isEqualTo("MODEL_IMPORT_KIT_FINDINGS_TRUNCATED"); assertThat(f.severity()).isEqualTo("WARNING"); });
    }
    @Test void truncationCannotHideABlockingSourceBeyondTheLimit() throws Exception {
        var sources = new ArrayList<SourceNode>();
        for (int i = 0; i < 205; i++) sources.add(source("source.demo.ods.t" + i, "asset-" + i, "integer"));
        var findings = ModelPackageKitComparison.check(pack(sources), mapper.readTree("""
            {"sources":[{"assetKey":"asset-204","namespace":"ods","name":"t204","columns":[{"name":"other","dataType":"integer"}]}]}"""));
        assertThat(findings).hasSizeLessThanOrEqualTo(200);
        assertThat(findings).noneMatch(f -> f.code().equals("MODEL_IMPORT_KIT_COLUMN_MISSING"));
        assertThat(findings).anySatisfy(f -> { assertThat(f.code()).isEqualTo("MODEL_IMPORT_KIT_FINDINGS_TRUNCATED"); assertThat(f.severity()).isEqualTo("ERROR"); });
    }
    @Test void legacyKitExplicitlyReportsThatItCannotCompareTheSnapshot() throws Exception {
        assertThat(ModelPackageKitComparison.check(pack(List.of()), mapper.readTree("{}")))
            .extracting(ModelPackageOfflineCheck.Finding::code).containsExactly("MODEL_IMPORT_KIT_SNAPSHOT_UNAVAILABLE");
    }
    private static ModelPackage pack(List<SourceNode> sources) { return new ModelPackage("1", "demo", "a".repeat(64), null, null, sources, List.of(), List.of(), List.of()); }
    private static SourceNode source(String id, String asset, String type) {
        return new SourceNode(id, id.substring(id.lastIndexOf('.') + 1), "models/sources.yml", List.of(new Column("id", null, type, null, List.of())), asset);
    }
}
