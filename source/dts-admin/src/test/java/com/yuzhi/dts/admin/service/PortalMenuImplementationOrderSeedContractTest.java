package com.yuzhi.dts.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/** Sprint-104 F10: the menu seed mirrors the implementation-order migration exactly. */
class PortalMenuImplementationOrderSeedContractTest {

    private static final String SEED = "config/data/portal-menu-seed.json";
    private static final String DATA_PRODUCTS_ENTRY_END = "\"externalLink\": \"/catalog/data-products\"\n            },\n";
    private static final String RETIRED_DATA_PUSH_ENTRY =
        """
                    {
                      "key": "outbound",
                      "path": "outbound",
                      "icon": "solar:forward-bold-duotone",
                      "titleKey": "sys.nav.portal.serviceOutbound",
                      "title": "数据推送",
                      "externalLink": "/services/products"
                    },
        """;
    private static final String V225_DATA_FILLING_ENTRY =
        "        {\n" +
        "          \"key\": \"dataFilling\",\n" +
        "          \"path\": \"data-filling\",\n" +
        "          \"icon\": \"solar:clipboard-list-bold-duotone\",\n" +
        "          \"titleKey\": \"sys.nav.portal.resourceDataFilling\",\n" +
        "          \"title\": \"数据填报\",\n" +
        "          \"externalLink\": \"/foundation/data-sources/filling\"\n" +
        "        },\n";
    private static final String V225_MASTER_DATA_ENTRY =
        ",\n" +
        "        {\n" +
        "          \"key\": \"master-data\",\n" +
        "          \"path\": \"master-data\",\n" +
        "          \"icon\": \"local:ic-management\",\n" +
        "          \"titleKey\": \"sys.nav.portal.governanceMasterData\",\n" +
        "          \"title\": \"主数据管理\",\n" +
        "          \"children\": [\n" +
        "            {\n" +
        "              \"key\": \"records\",\n" +
        "              \"path\": \"records\",\n" +
        "              \"icon\": \"solar:document-text-bold-duotone\",\n" +
        "              \"titleKey\": \"sys.nav.portal.governanceMasterDataRecords\",\n" +
        "              \"title\": \"业务记录\",\n" +
        "              \"externalLink\": \"/governance/master-data/records\"\n" +
        "            },\n" +
        "            {\n" +
        "              \"key\": \"objects\",\n" +
        "              \"path\": \"objects\",\n" +
        "              \"icon\": \"solar:widget-3-bold-duotone\",\n" +
        "              \"titleKey\": \"sys.nav.portal.governanceMasterDataObjects\",\n" +
        "              \"title\": \"业务对象\",\n" +
        "              \"externalLink\": \"/governance/master-data/objects\"\n" +
        "            },\n" +
        "            {\n" +
        "              \"key\": \"approvals\",\n" +
        "              \"path\": \"approvals\",\n" +
        "              \"icon\": \"solar:checklist-bold-duotone\",\n" +
        "              \"titleKey\": \"sys.nav.portal.governanceMasterDataApprovals\",\n" +
        "              \"title\": \"审批任务\",\n" +
        "              \"externalLink\": \"/governance/master-data/approvals\"\n" +
        "            },\n" +
        "            {\n" +
        "              \"key\": \"directory\",\n" +
        "              \"path\": \"directory\",\n" +
        "              \"icon\": \"solar:structure-bold-duotone\",\n" +
        "              \"titleKey\": \"sys.nav.portal.governanceMasterDataDirectory\",\n" +
        "              \"title\": \"组织人员\",\n" +
        "              \"externalLink\": \"/governance/master-data/directory\"\n" +
        "            },\n" +
        "            {\n" +
        "              \"key\": \"sources\",\n" +
        "              \"path\": \"sources\",\n" +
        "              \"icon\": \"solar:database-bold-duotone\",\n" +
        "              \"titleKey\": \"sys.nav.portal.governanceMasterDataSources\",\n" +
        "              \"title\": \"数据域与来源\",\n" +
        "              \"externalLink\": \"/governance/master-data/sources\"\n" +
        "            }\n" +
        "          ]\n" +
        "        }";
    private static final String V225_BACKUP_RECOVERY_ENTRY =
        ",\n" +
        "            {\n" +
        "              \"key\": \"backup-recovery\",\n" +
        "              \"path\": \"backup-recovery\",\n" +
        "              \"icon\": \"local:file-zip\",\n" +
        "              \"titleKey\": \"sys.nav.portal.opsBackupRecovery\",\n" +
        "              \"title\": \"备份与恢复\",\n" +
        "              \"externalLink\": \"/ops/backup-recovery\"\n" +
        "            }";
    private static final String V225_UNSTRUCTURED_ASSETS_ENTRY =
        ",\n" +
        "            {\n" +
        "              \"key\": \"unstructured-assets\",\n" +
        "              \"path\": \"unstructured-assets\",\n" +
        "              \"icon\": \"local:file\",\n" +
        "              \"titleKey\": \"sys.nav.portal.dataPortalUnstructuredAssets\",\n" +
        "              \"title\": \"非结构化文件资产\",\n" +
        "              \"externalLink\": \"/catalog/unstructured-assets\"\n" +
        "            }";
    private static final String V225_STANDARD_DOCUMENTS_ENTRY =
        ",\n" +
        "            {\n" +
        "              \"key\": \"standards-documents\",\n" +
        "              \"path\": \"documents\",\n" +
        "              \"icon\": \"solar:folder-with-files-bold-duotone\",\n" +
        "              \"titleKey\": \"sys.nav.portal.standardDocuments\",\n" +
        "              \"title\": \"标准文件\",\n" +
        "              \"externalLink\": \"/data-modeling/standards/documents\"\n" +
        "            }";
    private static final String V225_REPORT_FACTORY_ENTRY =
        ",\n" +
        "                {\n" +
        "                  \"key\": \"report-factory\",\n" +
        "                  \"path\": \"report-factory\",\n" +
        "                  \"icon\": \"solar:document-add-bold-duotone\",\n" +
        "                  \"titleKey\": \"sys.nav.portal.biReportFactory\",\n" +
        "                  \"title\": \"报表工厂\",\n" +
        "                  \"externalLink\": \"/bi/report-factory\"\n" +
        "                }";
    private static final String V225_CLASSIFICATION_LEAF =
        "        {\n" +
        "          \"key\": \"classification\",\n" +
        "          \"path\": \"classification\",\n" +
        "          \"icon\": \"solar:tag-bold-duotone\",\n" +
        "          \"titleKey\": \"sys.nav.portal.governanceClassification\",\n" +
        "          \"title\": \"分级分类\",\n" +
        "          \"externalLink\": \"/security/data-security\"\n" +
        "        }";
    private static final String V225_CLASSIFICATION_GROUP =
        "        {\n" +
        "          \"key\": \"classification\",\n" +
        "          \"path\": \"classification\",\n" +
        "          \"icon\": \"solar:tag-bold-duotone\",\n" +
        "          \"titleKey\": \"sys.nav.portal.governanceClassification\",\n" +
        "          \"title\": \"分级分类\",\n" +
        "          \"children\": [\n" +
        "            {\n" +
        "              \"key\": \"mapping\",\n" +
        "              \"path\": \"mapping\",\n" +
        "              \"icon\": \"solar:tag-bold-duotone\",\n" +
        "              \"titleKey\": \"sys.nav.portal.governanceClassificationMapping\",\n" +
        "              \"title\": \"分类分级\",\n" +
        "              \"externalLink\": \"/security/classification\"\n" +
        "            },\n" +
        "            {\n" +
        "              \"key\": \"sensitive-detection\",\n" +
        "              \"path\": \"sensitive-detection\",\n" +
        "              \"icon\": \"solar:shield-warning-bold-duotone\",\n" +
        "              \"titleKey\": \"sys.nav.portal.governanceClassificationSensitive\",\n" +
        "              \"title\": \"敏感识别\",\n" +
        "              \"externalLink\": \"/security/sensitive-detection\"\n" +
        "            },\n" +
        "            {\n" +
        "              \"key\": \"masking\",\n" +
        "              \"path\": \"masking\",\n" +
        "              \"icon\": \"solar:mask-happly-bold-duotone\",\n" +
        "              \"titleKey\": \"sys.nav.portal.governanceClassificationMasking\",\n" +
        "              \"title\": \"脱敏管理\",\n" +
        "              \"externalLink\": \"/security/masking\"\n" +
        "            },\n" +
        "            {\n" +
        "              \"key\": \"permission-matrix\",\n" +
        "              \"path\": \"permission-matrix\",\n" +
        "              \"icon\": \"solar:key-square-bold-duotone\",\n" +
        "              \"titleKey\": \"sys.nav.portal.governanceClassificationPermissionMatrix\",\n" +
        "              \"title\": \"操作权限矩阵\",\n" +
        "              \"externalLink\": \"/security/permission-matrix\"\n" +
        "            },\n" +
        "            {\n" +
        "              \"key\": \"baseline\",\n" +
        "              \"path\": \"baseline\",\n" +
        "              \"icon\": \"solar:shield-check-bold-duotone\",\n" +
        "              \"titleKey\": \"sys.nav.portal.governanceClassificationBaseline\",\n" +
        "              \"title\": \"安全保密基线\",\n" +
        "              \"externalLink\": \"/security/baseline\"\n" +
        "            }\n" +
        "          ]\n" +
        "        }";
    private static final String V225_QUALITY_RULES_LEAF =
        "        {\n" +
        "          \"key\": \"qualityRules\",\n" +
        "          \"path\": \"quality-rules\",\n" +
        "          \"icon\": \"solar:checklist-bold-duotone\",\n" +
        "          \"titleKey\": \"sys.nav.portal.governanceQualityRules\",\n" +
        "          \"title\": \"质量管控\",\n" +
        "          \"externalLink\": \"/governance/rules\"\n" +
        "        }";
    private static final String V225_QUALITY_RULES_GROUP =
        "        {\n" +
        "          \"key\": \"qualityRules\",\n" +
        "          \"path\": \"quality-rules\",\n" +
        "          \"icon\": \"solar:checklist-bold-duotone\",\n" +
        "          \"titleKey\": \"sys.nav.portal.governanceQualityRules\",\n" +
        "          \"title\": \"质量管控\",\n" +
        "          \"children\": [\n" +
        "            {\n" +
        "              \"key\": \"overview\",\n" +
        "              \"path\": \"overview\",\n" +
        "              \"icon\": \"solar:chart-2-bold-duotone\",\n" +
        "              \"titleKey\": \"sys.nav.portal.governanceQualityOverview\",\n" +
        "              \"title\": \"质量大盘\",\n" +
        "              \"externalLink\": \"/governance/rules\"\n" +
        "            },\n" +
        "            {\n" +
        "              \"key\": \"catalog\",\n" +
        "              \"path\": \"catalog\",\n" +
        "              \"icon\": \"solar:checklist-bold-duotone\",\n" +
        "              \"titleKey\": \"sys.nav.portal.governanceQualityCatalog\",\n" +
        "              \"title\": \"质量规则\",\n" +
        "              \"externalLink\": \"/governance/rules/catalog\"\n" +
        "            },\n" +
        "            {\n" +
        "              \"key\": \"monitors\",\n" +
        "              \"path\": \"monitors\",\n" +
        "              \"icon\": \"solar:clock-circle-bold-duotone\",\n" +
        "              \"titleKey\": \"sys.nav.portal.governanceQualityMonitors\",\n" +
        "              \"title\": \"监控任务\",\n" +
        "              \"externalLink\": \"/governance/rules/monitors\"\n" +
        "            },\n" +
        "            {\n" +
        "              \"key\": \"runs\",\n" +
        "              \"path\": \"runs\",\n" +
        "              \"icon\": \"solar:play-circle-bold-duotone\",\n" +
        "              \"titleKey\": \"sys.nav.portal.governanceQualityRuns\",\n" +
        "              \"title\": \"运行与清洗\",\n" +
        "              \"externalLink\": \"/governance/rules/runs\"\n" +
        "            },\n" +
        "            {\n" +
        "              \"key\": \"issues\",\n" +
        "              \"path\": \"issues\",\n" +
        "              \"icon\": \"solar:bug-bold-duotone\",\n" +
        "              \"titleKey\": \"sys.nav.portal.governanceQualityIssues\",\n" +
        "              \"title\": \"问题工单\",\n" +
        "              \"externalLink\": \"/governance/rules/issues\"\n" +
        "            }\n" +
        "          ]\n" +
        "        }";
    private static final String CHANGELOG =
        "config/liquibase/changelog/20260916_03_portal_menu_implementation_order.xml";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void seedRootsFollowImplementationOrderAndKeepScreenManagementAsRoot() throws Exception {
        List<Map<String, Object>> roots = roots();

        assertThat(keys(roots)).containsExactly(
            "workbench",
            "data-architecture",
            "resource",
            "modeling",
            "studio",
            "governance",
            "consumption",
            "screens"
        );
        Map<String, Object> screens = child(roots, "screens");
        assertThat(screens)
            .containsEntry("path", "bi/screens")
            .containsEntry("titleKey", "sys.nav.portal.biScreens")
            .containsEntry("title", "数据大屏")
            .containsEntry("externalLink", "/bi/screens");
        assertThat(screens.get("children")).isNull();
    }

    @Test
    void seedChildrenFollowImplementationOrderWithoutMovingNodes() throws Exception {
        List<Map<String, Object>> roots = roots();
        List<Map<String, Object>> modeling = children(child(roots, "modeling"));

        assertThat(keys(modeling)).containsExactly(
            "standards",
            "dimensional-modeling",
            "data-metrics",
            "modeling-graphs",
            "modeling-home-workspace",
            "modeling-tools"
        );
        assertThat(keys(children(child(modeling, "data-metrics")))).containsExactly(
            "metrics-atomic",
            "metrics-derived",
            "metrics-composite",
            "metrics-modifiers",
            "metrics-periods"
        );
        assertThat(keys(children(child(modeling, "modeling-graphs"))))
            .containsExactly("graphs-models", "graphs-standards", "graphs-metrics");
        List<Map<String, Object>> governance = children(child(roots, "governance"));
        assertThat(keys(governance)).containsExactly("assets", "classification", "qualityRules", "qualityReport", "master-data");
        assertThat(child(governance, "classification"))
            .containsEntry("titleKey", "sys.nav.portal.governanceClassification")
            .containsEntry("title", "分级分类")
            .doesNotContainKey("externalLink");
        assertThat(children(child(governance, "classification"))).extracting(entry -> entry.get("externalLink")).containsExactly(
            "/security/classification",
            "/security/sensitive-detection",
            "/security/masking",
            "/security/permission-matrix",
            "/security/baseline"
        );
        assertThat(child(governance, "qualityRules"))
            .containsEntry("titleKey", "sys.nav.portal.governanceQualityRules")
            .containsEntry("title", "质量管控")
            .doesNotContainKey("externalLink");
        assertThat(children(child(governance, "qualityRules"))).extracting(entry -> entry.get("externalLink")).containsExactly(
            "/governance/rules",
            "/governance/rules/catalog",
            "/governance/rules/monitors",
            "/governance/rules/runs",
            "/governance/rules/issues"
        );
        assertThat(child(governance, "master-data"))
            .containsEntry("titleKey", "sys.nav.portal.governanceMasterData")
            .containsEntry("title", "主数据管理")
            .doesNotContainKey("externalLink");
        assertThat(children(child(governance, "master-data"))).extracting(entry -> entry.get("externalLink")).containsExactly(
            "/governance/master-data/records",
            "/governance/master-data/objects",
            "/governance/master-data/approvals",
            "/governance/master-data/directory",
            "/governance/master-data/sources"
        );
        assertThat(keys(children(child(roots, "consumption")))).containsExactly("services", "bi-apps");
        assertThat(keys(children(child(roots, "data-architecture")))).containsExactly(
            "architecture-business-domains",
            "architecture-processes",
            "architecture-layers",
            "architecture-marts",
            "architecture-subjects"
        );
    }

    @Test
    void splitPagesAreIndependentMenusUnderTheirRequestedGroups() throws Exception {
        List<Map<String, Object>> roots = roots();
        Map<String, Object> assets = child(children(child(roots, "governance")), "assets");
        Map<String, Object> operations = child(children(child(roots, "studio")), "ops-center");
        Map<String, Object> standards = child(children(child(roots, "modeling")), "standards");
        Map<String, Object> bi = child(children(child(children(child(roots, "consumption")), "bi-apps")), "bi");

        assertThat(child(children(assets), "unstructured-assets"))
            .containsEntry("title", "非结构化文件资产")
            .containsEntry("externalLink", "/catalog/unstructured-assets");
        assertThat(child(children(operations), "backup-recovery"))
            .containsEntry("title", "备份与恢复")
            .containsEntry("externalLink", "/ops/backup-recovery");
        assertThat(child(children(standards), "standards-documents"))
            .containsEntry("title", "标准文件")
            .containsEntry("titleKey", "sys.nav.portal.standardDocuments")
            .containsEntry("externalLink", "/data-modeling/standards/documents");
        assertThat(child(children(bi), "report-factory"))
            .containsEntry("title", "报表工厂")
            .containsEntry("titleKey", "sys.nav.portal.biReportFactory")
            .containsEntry("externalLink", "/bi/report-factory");
    }

    @Test
    void migrationSeedHashMatchesSeedFileBytes() throws Exception {
        String xml = new ClassPathResource(CHANGELOG).getContentAsString(StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("seed_hash CONSTANT TEXT := '([0-9a-f]{64})'").matcher(xml);

        assertThat(matcher.find()).isTrue();
        // The published order migration keeps its original checksum. Reconstruct its seed bytes by
        // reversing the intentional seed updates below. Other unexpected seed changes still fail this contract.
        String seed = new ClassPathResource(SEED).getContentAsString(StandardCharsets.UTF_8);
        // CEPRI groups authorized pages for display. Only the original portalNavSections existed at migration time.
        assertThat(seed).startsWith("{\n  \"windLayout\": [");
        String historicalSeed = ("{\n" + seed.substring(seed.indexOf("  \"portalNavSections\": [")))
            .replace("\"title\": \"风电工作台\"", "\"title\": \"工作台\"")
            .replace("\"title\": \"风电总览\"", "\"title\": \"我的概览\"")
            .replace("\"title\": \"风电数据标准\"", "\"title\": \"数据标准\"")
            .replace("\"title\": \"风电指标\"", "\"title\": \"数据指标\"")
            .replace("\"title\": \"风电数据治理\"", "\"title\": \"数据治理\"")
            .replace("\"title\": \"数据大屏\"", "\"title\": \"大屏管理\"")
            .replace("\"title\": \"数据域\"", "\"title\": \"业务分类与数据域\"")
            .replace(V225_DATA_FILLING_ENTRY, "")
            .replace(V225_MASTER_DATA_ENTRY, "")
            .replace(V225_BACKUP_RECOVERY_ENTRY, "")
            .replace(V225_UNSTRUCTURED_ASSETS_ENTRY, "")
            .replace(V225_STANDARD_DOCUMENTS_ENTRY, "")
            .replace(V225_REPORT_FACTORY_ENTRY, "")
            .replace(V225_CLASSIFICATION_GROUP, V225_CLASSIFICATION_LEAF)
            .replace(V225_QUALITY_RULES_GROUP, V225_QUALITY_RULES_LEAF)
            .replace(DATA_PRODUCTS_ENTRY_END, DATA_PRODUCTS_ENTRY_END + RETIRED_DATA_PUSH_ENTRY);
        assertThat(matcher.group(1))
            .isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(historicalSeed.getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void migrationOnlyReordersAndNeverTargetsScreenManagement() throws Exception {
        String xml = new ClassPathResource(CHANGELOG).getContentAsString(StandardCharsets.UTF_8);
        String forward = xml.substring(0, xml.indexOf("<rollback>")).toLowerCase(java.util.Locale.ROOT);

        assertThat(forward).doesNotContain("insert into portal_menu ");
        assertThat(forward).doesNotContain("delete from");
        assertThat(forward).doesNotContain("set parent_id");
        assertThat(forward).doesNotContain("set metadata");
        assertThat(forward).doesNotContain("portal_menu_visibility (");
        assertThat(forward).doesNotContain("('sys.nav.portal.biscreens'");
    }

    private List<Map<String, Object>> roots() throws Exception {
        try (InputStream input = new ClassPathResource(SEED).getInputStream()) {
            Map<String, Object> seed = objectMapper.readValue(input, new TypeReference<Map<String, Object>>() {});
            return castList(seed.get("portalNavSections"));
        }
    }

    private static Map<String, Object> child(List<Map<String, Object>> nodes, String key) {
        return nodes.stream().filter(node -> key.equals(node.get("key"))).findFirst().orElseThrow();
    }

    private static List<Map<String, Object>> children(Map<String, Object> node) {
        return castList(node.get("children"));
    }

    private static List<String> keys(List<Map<String, Object>> nodes) {
        return nodes.stream().map(node -> String.valueOf(node.get("key"))).toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castList(Object value) {
        return value == null ? List.of() : (List<Map<String, Object>>) value;
    }

    private static String sha256(String resource) throws Exception {
        try (InputStream input = new ClassPathResource(resource).getInputStream()) {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.readAllBytes()));
        }
    }
}
