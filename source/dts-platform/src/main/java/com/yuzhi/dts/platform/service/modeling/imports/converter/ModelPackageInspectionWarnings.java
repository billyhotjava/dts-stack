package com.yuzhi.dts.platform.service.modeling.imports.converter;

import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelImportToolIdentity;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ImportIssue;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class ModelPackageInspectionWarnings {
    private ModelPackageInspectionWarnings() {}

    static ModelPackage append(ModelPackage modelPackage, PackageConventionRules conventions, Path root) {
        List<ImportIssue> warnings = new ArrayList<>(conventions.warnings());
        warnings.addAll(DbtPackageDependencyCheck.inspect(root));
        try (var paths = Files.find(root, 4, (path, attributes) ->
            attributes.isRegularFile() && PackageContractInventory.FILE_NAME.equals(path.getFileName().toString()))) {
            List<Path> contracts = paths.limit(2).toList();
            if (contracts.size() == 1) {
                Map<String, Object> contract = PackageContractInventory.read(contracts.getFirst().getParent());
                Object checked = contract == null ? null : contract.get("checkedBy");
                if (checked instanceof Map<?, ?> tool && "dts-model-check".equals(tool.get("name"))) {
                    String version = tool.get("platformVersion") instanceof String value ? value : null;
                    String commit = tool.get("commit") instanceof String value ? value : null;
                    if (version == null || ModelImportToolIdentity.differs(version, commit)) {
                        warnings.add(new ImportIssue("MODEL_IMPORT_CHECKER_VERSION_MISMATCH", "WARNING",
                            "package-contract.yml.checkedBy", null,
                            "此包的离线校验工具与当前平台版本不一致或未记录版本；平台已按当前规则重新检查",
                            "从当前平台重新下载离线校验工具，校验后重新打包"));
                    }
                }
            }
        } catch (IOException failure) {
            throw new DbtModelArchiveInspectService.ArchiveInspectionException("MODEL_IMPORT_PACKAGE_CONTRACT_MISMATCH",
                "无法读取离线工具版本清单");
        }
        if (warnings.isEmpty()) return modelPackage;
        List<ImportIssue> issues = new ArrayList<>(modelPackage.issues() == null ? List.of() : modelPackage.issues());
        issues.addAll(warnings);
        return ModelPackageChecksum.withChecksum(new ModelPackage(
            modelPackage.schemaVersion(), modelPackage.packageId(), null, modelPackage.dbt(), modelPackage.defaults(),
            modelPackage.sources(), modelPackage.technicalNodes(), modelPackage.models(), ModelPackageContract.boundedIssues(issues),
            modelPackage.retirements()));
    }
}
