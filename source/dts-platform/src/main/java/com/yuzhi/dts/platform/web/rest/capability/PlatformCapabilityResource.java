package com.yuzhi.dts.platform.web.rest.capability;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class PlatformCapabilityResource {

    private final String edition;

    public PlatformCapabilityResource(@Value("${DTS_EDITION:foundation}") String edition) {
        this.edition = edition;
    }

    @GetMapping("/capabilities")
    public Map<String, Object> capabilities() {
        Map<String, Object> capabilities = new LinkedHashMap<>();
        capabilities.put("edition", edition);
        capabilities.put("checkedAt", Instant.now().toString());
        capabilities.put("goldenPath", goldenPathCapabilities());
        capabilities.put("catalog", catalogCapabilities());
        capabilities.put("permissions", permissionCapabilities());
        capabilities.put("classification", classificationCapabilities());
        capabilities.put("audit", auditCapabilities());
        capabilities.put("dbtPublish", dbtPublishCapabilities());
        return capabilities;
    }

    private Map<String, Object> goldenPathCapabilities() {
        Map<String, Object> goldenPath = new LinkedHashMap<>();
        goldenPath.put("contractVersion", "2026-05-sprint31");
        goldenPath.put("states", List.of(
            "SOURCE",
            "ODS_READY",
            "DBT_READY",
            "CATALOG_READY",
            "SEMANTIC_READY",
            "CONSUMABLE_READY"
        ));
        goldenPath.put("requiredEvidence", List.of(
            "source-registered",
            "ods-precheck",
            "dbt-compile-test-build",
            "asset-contract",
            "schema-contract",
            "lineage-evidence",
            "permission-check",
            "consumer-publish"
        ));
        goldenPath.put("primaryRoute", "JDBC first, file/API capability-gated");
        goldenPath.put("smokeScript", "worklog/v2.2.3/sprint-31-202605/it/scripts/golden-path-smoke.sh");
        return goldenPath;
    }

    private Map<String, Object> catalogCapabilities() {
        Map<String, Object> catalog = new LinkedHashMap<>();
        catalog.put("contractVersion", "2026-05-sprint31a");
        catalog.put("assetTypes", List.of(
            "DATASET",
            "DBT_MODEL",
            "BI_DATASET",
            "SCREEN",
            "METRIC",
            "METRIC_PACK",
            "SEMANTIC_MODEL",
            "DATA_PRODUCT",
            "DATA_STANDARD",
            "GLOSSARY_TERM",
            "GOV_INDICATOR",
            "API_SERVICE"
        ));
        catalog.put("identity", "assetType + assetKey + grantAssetId");
        catalog.put(
            "lifecycleStatuses",
            List.of(
                "DISCOVERED",
                "PENDING_GOVERNANCE",
                "DRAFT_GOVERNANCE",
                "TESTING",
                "ACTIVE",
                "DEPRECATED",
                "ARCHIVED",
                "BLOCKED",
                "PENDING_REVIEW"
            )
        );
        catalog.put("governanceStatuses", List.of("GOVERNED", "PENDING_GOVERNANCE", "PENDING_CLAIM", "PENDING_CLASSIFICATION", "PENDING_DOMAIN", "DISABLED"));
        catalog.put("readEndpoints", List.of(
            "/api/catalog/assets-v2",
            "/api/catalog/assets-v2/{id}/contract",
            "/api/catalog/assets-v2/{id}/schema-contract",
            "/api/catalog/assets-v2/governance-gaps",
            "/api/catalog/assets-v2/lineage-failures",
            "/api/catalog/assets-v2/resolution-failures",
            "/api/catalog/assets-v2/migration/dry-run"
        ));
        catalog.put("migrationDryRunEndpoint", "/api/catalog/assets-v2/migration/dry-run");
        catalog.put("internalOnly", false);
        return catalog;
    }

    private Map<String, Object> permissionCapabilities() {
        Map<String, Object> permissions = new LinkedHashMap<>();
        permissions.put("source", "platform-asset-grant");
        permissions.put("actions", List.of("READ", "PREVIEW", "EDIT", "PUBLISH", "GRANT", "MANAGE"));
        permissions.put("actionMapping", Map.of(
            "READ", "READ",
            "PREVIEW", "READ",
            "EDIT", "EDIT",
            "PUBLISH", "MANAGE",
            "GRANT", "MANAGE",
            "MANAGE", "MANAGE"
        ));
        permissions.put("grantTargets", List.of("USER", "ROLE", "DEPT"));
        permissions.put("assetIdContract", "use grantAssetType/grantAssetId from catalog contract");
        return permissions;
    }

    private Map<String, Object> classificationCapabilities() {
        Map<String, Object> classification = new LinkedHashMap<>();
        classification.put("levels", com.yuzhi.dts.common.security.SecurityLevelCatalog.dataCodesInOrder());
        classification.put(
            "defaultLevel",
            com.yuzhi.dts.common.security.SecurityLevelCatalog.DEFAULT_DATA_SECURITY_LEVEL.code()
        );
        classification.put("enforcement", "platform");
        classification.put("missingClassification", "deny");
        return classification;
    }

    private Map<String, Object> auditCapabilities() {
        Map<String, Object> audit = new LinkedHashMap<>();
        audit.put("enabled", true);
        audit.put("source", "platform-audit");
        audit.put("serviceAuth", "user-session");
        return audit;
    }

    private Map<String, Object> dbtPublishCapabilities() {
        Map<String, Object> dbt = new LinkedHashMap<>();
        dbt.put("mode", "platform-gated");
        dbt.put("requiresGovernanceReady", true);
        dbt.put("governanceGapEndpoint", "/api/catalog/assets-v2/governance-gaps");
        return dbt;
    }
}
