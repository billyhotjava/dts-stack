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
    }

    @Test
    void migrationSeedHashMatchesSeedFileBytes() throws Exception {
        String xml = new ClassPathResource(CHANGELOG).getContentAsString(StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("seed_hash CONSTANT TEXT := '([0-9a-f]{64})'").matcher(xml);

        assertThat(matcher.find()).isTrue();
        // The published order migration keeps its original checksum. Reconstruct its seed bytes by
        // reversing the intentional seed updates below. Other unexpected seed changes still fail this contract.
        String historicalSeed = new ClassPathResource(SEED)
            .getContentAsString(StandardCharsets.UTF_8)
            .replace("\"title\": \"数据大屏\"", "\"title\": \"大屏管理\"")
            .replace("\"title\": \"数据域\"", "\"title\": \"业务分类与数据域\"")
            .replace(V225_DATA_FILLING_ENTRY, "")
            .replace(V225_MASTER_DATA_ENTRY, "")
            .replace(V225_BACKUP_RECOVERY_ENTRY, "")
            .replace(V225_UNSTRUCTURED_ASSETS_ENTRY, "")
            .replace(V225_STANDARD_DOCUMENTS_ENTRY, "")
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
