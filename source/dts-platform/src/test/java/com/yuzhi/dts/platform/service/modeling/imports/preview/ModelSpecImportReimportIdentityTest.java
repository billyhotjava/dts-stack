package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.DbtMetadata;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ImportIssue;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SqlArtifact;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.TechnicalNode;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.PlanSnapshot;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ModelSpecImportReimportIdentityTest {

    private static final PlanSnapshot PLAN = new PlanSnapshot(UUID.fromString("77c33cca-1df6-4d57-a0fc-9a4c59d93dfc"), "default", "p", "p", null, null, null, null, null, null, 1, 1, 1);
    private static final PackageModel MODEL = new PackageModel("model.pjm.budget", "budget", null, "models/budget.sql", null, "table", Map.of(), List.of(), List.of(), List.of(), List.of(), null, null);

    @Test
    void firstGenerationKeepsTheExistingDeterministicIdAndResetsStartNewOnes() {
        ModelPackage pkg = packageWith(List.of());
        UUID legacy = UUID.nameUUIDFromBytes("default:77c33cca-1df6-4d57-a0fc-9a4c59d93dfc:pjm:model.pjm.budget".getBytes(StandardCharsets.UTF_8));
        assertThat(ModelSpecImportPreviewService.targetModelSpecId(PLAN, pkg, MODEL, null, 0)).isEqualTo(legacy);
        UUID second = ModelSpecImportPreviewService.targetModelSpecId(PLAN, pkg, MODEL, null, 1);
        UUID third = ModelSpecImportPreviewService.targetModelSpecId(PLAN, pkg, MODEL, null, 2);
        assertThat(second).isNotEqualTo(legacy);
        assertThat(third).isNotIn(legacy, second);
    }

    @Test
    void technicalClosureChecksumFollowsStgAndMacroSqlButNotOrder() {
        ModelPackage original = packageWith(List.of(node("model.pjm.stg_budget", "a"), node("macro.pjm.clean", "b")));
        ModelPackage stgChanged = packageWith(List.of(node("model.pjm.stg_budget", "c"), node("macro.pjm.clean", "b")));
        String first = ModelSpecImportPreviewService.technicalClosureChecksum(original, List.of("model.pjm.stg_budget", "macro.pjm.clean"));
        assertThat(ModelSpecImportPreviewService.technicalClosureChecksum(original, List.of("macro.pjm.clean", "model.pjm.stg_budget"))).isEqualTo(first);
        assertThat(ModelSpecImportPreviewService.technicalClosureChecksum(stgChanged, List.of("model.pjm.stg_budget", "macro.pjm.clean"))).isNotEqualTo(first);
        // Models without STG or macros keep the implementation checksum they had before this field existed.
        assertThat(ModelSpecImportPreviewService.technicalClosureChecksum(original, List.of())).isNull();
    }

    @Test
    void packageIssuesAreBoundedToWhatPreviewAcceptsWithoutHidingErrors() {
        List<ImportIssue> warnings = new ArrayList<>(IntStream.range(0, 250).mapToObj(i -> issue("W" + i, "WARNING")).toList());
        warnings.add(issue("E", "ERROR"));
        List<ImportIssue> bounded = ModelPackageContract.boundedIssues(warnings);
        assertThat(bounded).hasSize(ModelPackageContract.MAX_PACKAGE_ISSUES);
        assertThat(bounded.getFirst().code()).isEqualTo("E");
        assertThat(bounded.getLast().code()).isEqualTo(ModelPackageContract.PACKAGE_ISSUES_TRUNCATED_CODE);
        assertThat(bounded.getLast().severity()).isEqualTo("WARNING");
        List<ImportIssue> manyErrors = IntStream.range(0, 230).mapToObj(i -> issue("E" + i, "ERROR")).toList();
        assertThat(ModelPackageContract.boundedIssues(manyErrors).getLast().severity()).isEqualTo("ERROR");
        List<ImportIssue> few = IntStream.range(0, 48).mapToObj(i -> issue("W" + i, "WARNING")).toList();
        assertThat(ModelPackageContract.boundedIssues(few)).isEqualTo(few);
        assertThat(com.yuzhi.dts.platform.web.rest.ModelSpecImportPreviewRequestParser.MAX_PACKAGE_ISSUES).isEqualTo(ModelPackageContract.MAX_PACKAGE_ISSUES);
    }

    private static ModelPackage packageWith(List<TechnicalNode> nodes) {
        return new ModelPackage("v", "pkg", null, new DbtMetadata("pjm", "1", "v12", "postgres"), null, List.of(), nodes, List.of(MODEL), List.of());
    }

    private static TechnicalNode node(String id, String checksum) {
        return new TechnicalNode(id, id, "model", "models/" + id + ".sql", new SqlArtifact(null, null, null, null, "select 1", checksum, "raw"), Map.of(), List.of(), List.of(), null);
    }

    private static ImportIssue issue(String code, String severity) {
        return new ImportIssue(code, severity, "$", null, code, null);
    }
}
