package com.yuzhi.dts.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.PortalMenu;
import com.yuzhi.dts.admin.domain.PortalMenuVisibility;
import com.yuzhi.dts.admin.repository.PortalMenuRepository;
import com.yuzhi.dts.admin.repository.SystemConfigRepository;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

class PortalMenuDataFillingUpgradeContractTest {

    private static final String UPGRADE_03 = "config/liquibase/changelog/20261202_03_portal_menu_data_filling_upgrade.xml";
    private static final String COMPAT_04 = "config/liquibase/changelog/20261202_04_portal_menu_data_filling_compat.xml";
    private static final String MASTER = "config/liquibase/master.xml";

    private static final String CANONICAL_METADATA =
        "{\"key\":\"dataFilling\",\"sectionKey\":\"resource\",\"entryKey\":\"dataFilling\"," +
        "\"titleKey\":\"sys.nav.portal.resourceDataFilling\",\"title\":\"数据填报\"," +
        "\"icon\":\"solar:clipboard-list-bold-duotone\",\"externalLink\":\"/foundation/data-sources/filling\"}";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void masterIncludesCompatChangelogImmediatelyAfterUpgradeChangelog() throws Exception {
        String masterXml = new ClassPathResource(MASTER).getContentAsString(StandardCharsets.UTF_8);
        int idx03 = masterXml.indexOf(UPGRADE_03);
        int idx04 = masterXml.indexOf(COMPAT_04);

        assertThat(idx03).isGreaterThanOrEqualTo(0);
        assertThat(idx04).isGreaterThan(idx03);
    }

    @Test
    void upgrade03PreservesExistingChecksumCompatibilityAndSyncsSequencesBeforeInsert() throws Exception {
        String xml = readWellFormedXml(UPGRADE_03);

        assertThat(xml).contains("<validCheckSum>ANY</validCheckSum>");
        int seqSyncIdx = xml.indexOf("pg_get_serial_sequence('portal_menu', 'id')");
        int insertMenuIdx = xml.indexOf("INSERT INTO portal_menu");
        assertThat(seqSyncIdx).isGreaterThan(0);
        assertThat(insertMenuIdx).isGreaterThan(seqSyncIdx);
        assertThat(xml).contains("portal_menu_seq");
        assertThat(xml).contains("'resource/data-filling'");
        assertThat(xml).contains("'/pages/foundation/access/DataFillingPage'");
        assertThat(xml).contains(CANONICAL_METADATA);
        assertThat(xml).contains("existing.permission_code IS NOT DISTINCT FROM src.permission_code");
        assertThat(xml).contains("existing.data_level IS NOT DISTINCT FROM src.data_level");
    }

    @Test
    void compat04ReconcilesExistingRowsAlignsSiblingsAndDeduplicatesVisibilityByFullTuple() throws Exception {
        String xml = readWellFormedXml(COMPAT_04);
        String forwardSql = xml.substring(0, xml.indexOf("<rollback>"));
        String lowerForward = forwardSql.toLowerCase(Locale.ROOT);

        assertThat(xml).contains("id=\"20261202-04-portal-menu-data-filling-compat\"");
        assertThat(xml).contains("<validCheckSum>ANY</validCheckSum>");
        assertThat(forwardSql).contains("pg_get_serial_sequence('portal_menu', 'id')");
        assertThat(forwardSql).contains("portal_menu_seq");
        assertThat(forwardSql).contains("pg_get_serial_sequence('portal_menu_visibility', 'id')");
        int insertVisibilityIdx = forwardSql.lastIndexOf("INSERT INTO portal_menu_visibility");
        int visSeqSyncIdx = forwardSql.indexOf("pg_get_serial_sequence('portal_menu_visibility', 'id')");
        assertThat(insertVisibilityIdx).isGreaterThan(0);
        assertThat(visSeqSyncIdx).isGreaterThan(insertVisibilityIdx);
        assertThat(forwardSql).contains("sequence_generator");
        assertThat(forwardSql).contains("path IN ('resource/data-filling', 'data-filling')");
        assertThat(forwardSql).contains("path = 'resource/data-filling'");
        assertThat(forwardSql).contains("component = '/pages/foundation/access/DataFillingPage'");
        assertThat(forwardSql).contains("sort_order = 5");
        assertThat(forwardSql).contains(CANONICAL_METADATA);
        assertThat(forwardSql).contains("sys.nav.portal.resourceAccessDefaults");
        assertThat(forwardSql).contains("sys.nav.portal.resourceRuntime");
        assertThat(forwardSql).contains("existing.menu_id = v_filling_menu_id");
        assertThat(forwardSql).contains("existing.role_code = src.role_code");
        assertThat(forwardSql).contains("existing.permission_code IS NOT DISTINCT FROM src.permission_code");
        assertThat(forwardSql).contains("existing.data_level IS NOT DISTINCT FROM src.data_level");
        assertThat(lowerForward).doesNotContain("delete from portal_menu");
        assertThat(lowerForward).doesNotContain("delete from portal_menu_visibility");

        JsonNode parsedMeta = objectMapper.readTree(CANONICAL_METADATA);
        assertThat(parsedMeta.get("key").asText()).isEqualTo("dataFilling");
        assertThat(parsedMeta.get("sectionKey").asText()).isEqualTo("resource");
        assertThat(parsedMeta.get("entryKey").asText()).isEqualTo("dataFilling");
        assertThat(parsedMeta.get("titleKey").asText()).isEqualTo("sys.nav.portal.resourceDataFilling");
        assertThat(parsedMeta.get("externalLink").asText()).isEqualTo("/foundation/data-sources/filling");
    }

    @Test
    void portalMenuServiceResolvesCanonicalComponentAndMatchesReconciledMetadataExactly() throws Exception {
        PortalMenuRepository menuRepository = mock(PortalMenuRepository.class);
        PortalMenuService service = new PortalMenuService(
            menuRepository,
            null,
            mock(SystemConfigRepository.class),
            objectMapper,
            noOpTransactionManager()
        );

        Method resolveComponent = PortalMenuService.class.getDeclaredMethod("resolveComponent", String.class);
        resolveComponent.setAccessible(true);
        assertThat(resolveComponent.invoke(service, "resource.dataFilling"))
            .isEqualTo("/pages/foundation/access/DataFillingPage");

        // Verify writeMetadata produces the exact canonical JSON written by 20261202_03 and 20261202_04
        Class<?> menuNodeType = Class.forName("com.yuzhi.dts.admin.service.PortalMenuService$MenuNode");
        Constructor<?> nodeCtor = menuNodeType.getDeclaredConstructor(
            String.class,
            String.class,
            String.class,
            String.class,
            String.class,
            String.class,
            List.class
        );
        nodeCtor.setAccessible(true);
        Object dataFillingSeed = nodeCtor.newInstance(
            "dataFilling",
            "data-filling",
            "solar:clipboard-list-bold-duotone",
            "sys.nav.portal.resourceDataFilling",
            "数据填报",
            "/foundation/data-sources/filling",
            List.of()
        );

        Method writeMetadata = PortalMenuService.class.getDeclaredMethod(
            "writeMetadata",
            menuNodeType,
            boolean.class,
            String.class
        );
        writeMetadata.setAccessible(true);
        assertThat(writeMetadata.invoke(service, dataFillingSeed, false, "resource")).isEqualTo(CANONICAL_METADATA);

        // Verify ensureChildrenFromSeed updates legacy 20261202_03 rows cleanly without creating duplicates
        PortalMenu resource = new PortalMenu();
        resource.setId(20L);
        resource.setName("sys.nav.portal.dataIntegration");
        resource.setPath("resource");
        resource.setMetadata("{\"key\":\"resource\",\"sectionKey\":\"resource\"}");

        PortalMenu legacyFilling = new PortalMenu();
        legacyFilling.setId(901L);
        legacyFilling.setParent(resource);
        legacyFilling.setName("sys.nav.portal.resourceDataFilling");
        legacyFilling.setPath("resource/data-filling");
        legacyFilling.setComponent(null);
        legacyFilling.setMetadata(
            "{\"key\":\"dataFilling\",\"titleKey\":\"sys.nav.portal.resourceDataFilling\",\"title\":\"数据填报\"," +
            "\"externalLink\":\"/foundation/data-sources/filling\",\"icon\":\"solar:clipboard-list-bold-duotone\"}"
        );
        PortalMenuVisibility existingVis = new PortalMenuVisibility();
        existingVis.setId(1L);
        existingVis.setRoleCode("ROLE_DEPT_DATA_OWNER");
        legacyFilling.setVisibilities(new ArrayList<>(List.of(existingVis)));

        when(menuRepository.findByParentIdOrderBySortOrderAscIdAsc(20L)).thenReturn(List.of(legacyFilling));

        Method ensureChildrenFromSeed = PortalMenuService.class.getDeclaredMethod(
            "ensureChildrenFromSeed",
            PortalMenu.class,
            List.class,
            int.class,
            String.class,
            String.class
        );
        ensureChildrenFromSeed.setAccessible(true);
        ensureChildrenFromSeed.invoke(service, resource, List.of(dataFillingSeed), 1, "resource", "resource");

        verify(menuRepository).save(legacyFilling);
        assertThat(legacyFilling.getMetadata()).isEqualTo(CANONICAL_METADATA);
        assertThat(legacyFilling.getComponent()).isEqualTo("/pages/foundation/access/DataFillingPage");
        assertThat(legacyFilling.getVisibilities()).hasSize(1);
    }

    private String readWellFormedXml(String resourcePath) throws Exception {
        ClassPathResource resource = new ClassPathResource(resourcePath);
        assertThat(resource.exists()).isTrue();
        try (InputStream in = resource.getInputStream()) {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.newDocumentBuilder().parse(in);
        }
        return resource.getContentAsString(StandardCharsets.UTF_8);
    }

    private PlatformTransactionManager noOpTransactionManager() {
        return new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {}

            @Override
            public void rollback(TransactionStatus status) {}
        };
    }
}
