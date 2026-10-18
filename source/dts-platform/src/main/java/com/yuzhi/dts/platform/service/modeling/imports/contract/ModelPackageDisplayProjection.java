package com.yuzhi.dts.platform.service.modeling.imports.contract;

import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SqlArtifact;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.TechnicalNode;
import java.util.List;
import java.util.Map;

/**
 * Browser view of an inspected package once it is staged server-side (S106 F4-T04).
 *
 * <p>SQL text (raw, compiled and effective, about half of a package) and dbt config are dropped; checksums,
 * columns, semantics, dependencies and conversion results stay, which is all the import wizard renders.
 * The staged copy remains the authoritative package for preview and apply.
 */
public final class ModelPackageDisplayProjection {

    private ModelPackageDisplayProjection() {}

    public static ModelPackage withoutSqlText(ModelPackage modelPackage) {
        if (modelPackage == null) {
            return null;
        }
        List<PackageModel> models = modelPackage.models() == null
            ? null
            : modelPackage.models().stream().map(ModelPackageDisplayProjection::model).toList();
        List<TechnicalNode> technicalNodes = modelPackage.technicalNodes() == null
            ? null
            : modelPackage.technicalNodes().stream().map(ModelPackageDisplayProjection::technical).toList();
        return new ModelPackage(
            modelPackage.schemaVersion(),
            modelPackage.packageId(),
            modelPackage.packageChecksum(),
            modelPackage.dbt(),
            modelPackage.defaults(),
            modelPackage.sources(),
            technicalNodes,
            models,
            modelPackage.issues(),
            modelPackage.retirements()
        );
    }

    private static PackageModel model(PackageModel model) {
        return new PackageModel(
            model.dbtUniqueId(),
            model.name(),
            model.description(),
            model.resourcePath(),
            sql(model.sql()),
            model.materialization(),
            Map.of(),
            model.tags(),
            model.columns(),
            model.tests(),
            model.dependencies(),
            model.semantics(),
            model.conversion()
        );
    }

    private static TechnicalNode technical(TechnicalNode node) {
        return new TechnicalNode(
            node.dbtUniqueId(),
            node.name(),
            node.resourceType(),
            node.resourcePath(),
            sql(node.sql()),
            Map.of(),
            node.dependencies(),
            node.tags(),
            node.conversion()
        );
    }

    private static SqlArtifact sql(SqlArtifact sql) {
        return sql == null
            ? null
            : new SqlArtifact(null, sql.rawSqlChecksum(), null, sql.compiledSqlChecksum(), null, sql.effectiveSqlChecksum(), sql.effectiveSource());
    }
}
