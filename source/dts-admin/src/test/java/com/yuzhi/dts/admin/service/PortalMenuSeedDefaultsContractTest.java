package com.yuzhi.dts.admin.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.PortalMenu;
import com.yuzhi.dts.admin.domain.PortalMenuVisibility;
import com.yuzhi.dts.admin.domain.SystemConfig;
import com.yuzhi.dts.admin.repository.PortalMenuRepository;
import com.yuzhi.dts.admin.repository.PortalMenuVisibilityRepository;
import com.yuzhi.dts.admin.repository.SystemConfigRepository;
import java.lang.reflect.Method;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

class PortalMenuSeedDefaultsContractTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @ParameterizedTest
    @CsvSource({
        "governance/assets,unstructured-assets,unstructured-assets,sys.nav.portal.dataPortalUnstructuredAssets,sys.nav.portal.dataPortalMetadataManagement,/catalog/unstructured-assets,/pages/catalog/UnstructuredAssetsPage,true",
        "governance/assets,unstructured-assets,unstructured-assets,sys.nav.portal.dataPortalUnstructuredAssets,sys.nav.portal.dataPortalMetadataManagement,/catalog/unstructured-assets,/pages/catalog/UnstructuredAssetsPage,false",
        "studio/ops-center,backup-recovery,backup-recovery,sys.nav.portal.opsBackupRecovery,sys.nav.portal.governanceClassification,/ops/backup-recovery,/pages/ops/OpsBackupRecoveryPage,true",
        "studio/ops-center,backup-recovery,backup-recovery,sys.nav.portal.opsBackupRecovery,sys.nav.portal.governanceClassification,/ops/backup-recovery,/pages/ops/OpsBackupRecoveryPage,false",
        "modeling/standards,standards-documents,documents,sys.nav.portal.standardDocuments,sys.nav.portal.standardFields,/data-modeling/standards/documents,/pages/governance/StandardDocumentsPage,true",
        "modeling/standards,standards-documents,documents,sys.nav.portal.standardDocuments,sys.nav.portal.standardFields,/data-modeling/standards/documents,/pages/governance/StandardDocumentsPage,false",
        "consumption/bi-apps/bi,report-factory,report-factory,sys.nav.portal.biReportFactory,sys.nav.portal.biDashboards,/bi/report-factory,/analytics/pages/ReportFactoryPage,true",
        "consumption/bi-apps/bi,report-factory,report-factory,sys.nav.portal.biReportFactory,sys.nav.portal.biDashboards,/bi/report-factory,/analytics/pages/ReportFactoryPage,false"
    })
    void splitMenuCopiesOnlyTheOriginalBindingOnCreation(
        String parentPath, String key, String pathSegment, String titleKey, String originalTitleKey, String route, String component, boolean originalBound
    ) throws Exception {
        PortalMenuRepository repository = mock(PortalMenuRepository.class);
        PortalMenuService service = new PortalMenuService(repository, null, mock(SystemConfigRepository.class), objectMapper, noOpTransactionManager());
        PortalMenu original = menuWithVisibility(10L, "{}");
        original.setName(originalTitleKey);
        original.setSecurityLevel("IMPORTANT");
        PortalMenuVisibility originalBinding = original.getVisibilities().getFirst();
        originalBinding.setRoleCode("ROLE_INST_DATA_OWNER");
        originalBinding.setPermissionCode("source-permission");
        originalBinding.setDataLevel("SECRET");
        if (!originalBound) {
            original.getVisibilities().clear();
        }
        PortalMenu parent = menuWithVisibility(11L, "{}");
        parent.setPath(parentPath);
        when(repository.findAllByOrderBySortOrderAscIdAsc()).thenReturn(List.of(original));

        Method synchronize = PortalMenuService.class.getDeclaredMethod("ensureChildrenFromSeed", PortalMenu.class, List.class, int.class, String.class, String.class);
        synchronize.setAccessible(true);
        Object seed = menuNode(key, pathSegment, "local:file", titleKey, key, route, List.of());
        String sectionKey = parentPath.substring(0, parentPath.indexOf('/'));
        String compositeKey = parentPath.replace('/', '.');
        synchronize.invoke(service, parent, List.of(seed), 1, compositeKey, sectionKey);

        ArgumentCaptor<PortalMenu> saved = ArgumentCaptor.forClass(PortalMenu.class);
        verify(repository).save(saved.capture());
        PortalMenu created = saved.getValue();
        assertEquals(parentPath + "/" + pathSegment, created.getPath());
        assertEquals(component, created.getComponent());
        assertEquals(original.getSecurityLevel(), created.getSecurityLevel());
        assertEquals(originalBound ? 1 : 0, created.getVisibilities().size());
        if (originalBound) {
            PortalMenuVisibility copied = created.getVisibilities().getFirst();
            assertNull(copied.getId());
            assertEquals(created, copied.getMenu());
            assertEquals(originalBinding.getRoleCode(), copied.getRoleCode());
            assertEquals(originalBinding.getPermissionCode(), copied.getPermissionCode());
            assertEquals(originalBinding.getDataLevel(), copied.getDataLevel());
        }

        created.setId(12L);
        created.setSecurityLevel("CORE");
        when(repository.findById(created.getId())).thenReturn(Optional.of(created));
        service.replaceVisibilities(created, List.of());
        assertTrue(created.getVisibilities().isEmpty(), "clearing the new menu binding must not restore the original binding");
        when(repository.findByParentIdOrderBySortOrderAscIdAsc(parent.getId())).thenReturn(List.of(created));
        synchronize.invoke(service, parent, List.of(seed), 1, compositeKey, sectionKey);
        assertTrue(created.getVisibilities().isEmpty(), "seed maintenance must respect removal of the new menu binding");
        assertEquals("CORE", created.getSecurityLevel());
    }

    @Test
    void existingUnboundMenuDoesNotAcquireParentOrSiblingRolesOnRead() throws Exception {
        PortalMenuRepository repository = mock(PortalMenuRepository.class);
        PortalMenuService service = new PortalMenuService(repository, null, mock(SystemConfigRepository.class), objectMapper, noOpTransactionManager());
        PortalMenu parent = menuWithVisibility(10L, "{\"key\":\"workbench\",\"sectionKey\":\"workbench\"}");
        parent.setPath("workbench");
        PortalMenu unbound = new PortalMenu();
        unbound.setId(11L);
        unbound.setPath("workbench/todo");
        unbound.setMetadata("{\"key\":\"todo\",\"sectionKey\":\"workbench\",\"entryKey\":\"todo\"}");
        unbound.setParent(parent);
        unbound.setChildren(new ArrayList<>());
        unbound.setVisibilities(new ArrayList<>());
        PortalMenu sibling = menuWithVisibility(12L, "{\"key\":\"overview\",\"sectionKey\":\"workbench\",\"entryKey\":\"overview\"}");
        sibling.setParent(parent);
        when(repository.findByParentIdOrderBySortOrderAscIdAsc(10L)).thenReturn(List.of(unbound, sibling));
        Method synchronize = PortalMenuService.class.getDeclaredMethod("ensureChildrenFromSeed", PortalMenu.class, List.class, int.class, String.class, String.class);
        synchronize.setAccessible(true);
        Object seed = menuNode("todo", "todo", "list", "sys.nav.portal.workbenchTodo", "待办事项", "/workbench/todo", List.of());
        synchronize.invoke(service, parent, List.of(seed), 1, "workbench", "workbench");
        assertTrue(unbound.getVisibilities().isEmpty(), "parent authorization must not expand to an existing child");
        parent.setVisibilities(new ArrayList<>());
        synchronize.invoke(service, parent, List.of(seed), 1, "workbench", "workbench");
        assertTrue(unbound.getVisibilities().isEmpty(), "sibling authorization must not expand on subsequent reads");
        assertEquals(1, sibling.getVisibilities().size(), "explicit sibling authorization must remain unchanged");
    }

    @Test
    void roleMenuDefaultsDoNotBindAnyRoles() throws Exception {
        ClassPathResource resource = new ClassPathResource("config/data/role-menu-defaults.json");
        assertTrue(resource.exists(), "role-menu-defaults.json must exist");

        List<Map<String, Object>> rules = objectMapper.readValue(
            resource.getInputStream(),
            new TypeReference<List<Map<String, Object>>>() {}
        );

        assertFalse(rules.isEmpty(), "menu default rules should still document onsite-bindable menu entries");
        for (Map<String, Object> rule : rules) {
            Object requiredRoles = rule.get("requiredRoles");
            assertNotNull(requiredRoles, () -> "requiredRoles must be explicit for " + rule.get("code"));
            assertInstanceOf(List.class, requiredRoles, () -> "requiredRoles must be a list for " + rule.get("code"));
            assertTrue(((List<?>) requiredRoles).isEmpty(), () -> "seed menu must not bind roles for " + rule.get("code"));
        }
    }

    @Test
    void masterDataMenuRequiresAnExplicitOrInheritedInstituteRoleBinding() throws Exception {
        PortalMenuRepository repository = mock(PortalMenuRepository.class);
        PortalMenuService service = new PortalMenuService(repository, null, mock(SystemConfigRepository.class), objectMapper, noOpTransactionManager());
        PortalMenu governance = menuWithVisibility(10L, "{\"key\":\"governance\",\"sectionKey\":\"governance\"}");
        governance.setPath("governance");
        for (String role : List.of("ROLE_ADMIN", "ROLE_INST_DATA_OWNER", "ROLE_INST_LEADER", "ROLE_DEPT_DATA_OWNER")) {
            PortalMenuVisibility visibility = new PortalMenuVisibility();
            visibility.setRoleCode(role);
            governance.addVisibility(visibility);
        }
        when(repository.findByParentIdOrderBySortOrderAscIdAsc(10L)).thenReturn(List.of());
        Method synchronize = PortalMenuService.class.getDeclaredMethod("ensureChildrenFromSeed", PortalMenu.class, List.class, int.class, String.class, String.class);
        synchronize.setAccessible(true);
        synchronize.invoke(service, governance, List.of(masterDataSeed()), 5, "governance", "governance");

        ArgumentCaptor<PortalMenu> saved = ArgumentCaptor.forClass(PortalMenu.class);
        verify(repository).save(saved.capture());
        PortalMenu group = saved.getValue();
        assertEquals("governance/master-data", group.getPath());
        assertEquals(null, group.getComponent());
        assertEquals(
            List.of("/pages/master-data/MasterDataRecordsPage", "/pages/master-data/MasterDataObjectsPage",
                "/pages/master-data/MasterDataApprovalsPage", "/pages/master-data/MasterDataDirectoryPage",
                "/pages/master-data/MasterDataSourcesPage"),
            group.getChildren().stream().map(PortalMenu::getComponent).toList()
        );
        assertEquals("governance/master-data/approvals", group.getChildren().get(2).getPath());
        Set<String> instituteRoles = Set.of("ROLE_ADMIN", "ROLE_OP_ADMIN", "ROLE_INST_DATA_OWNER", "ROLE_INST_LEADER");
        Method isMenuVisible = PortalMenuService.class.getDeclaredMethod("isMenuVisible", PortalMenu.class, Set.class, Set.class, String.class);
        isMenuVisible.setAccessible(true);
        for (PortalMenu menu : concat(group, group.getChildren())) {
            assertEquals(instituteRoles, Set.copyOf(menu.getVisibilities().stream().map(PortalMenuVisibility::getRoleCode).toList()));
            for (String role : instituteRoles) {
                assertTrue((boolean) isMenuVisible.invoke(service, menu, Set.of(role), Set.of(), null), role);
            }
            for (String role : List.of("ROLE_DEPT_DATA_OWNER", "ROLE_EMPLOYEE", "ROLE_SYS_ADMIN", "ROLE_AUTH_ADMIN", "ROLE_SECURITY_AUDITOR")) {
                assertFalse((boolean) isMenuVisible.invoke(service, menu, Set.of(role), Set.of(), null), role);
            }
        }
        PortalMenu records = group.getChildren().getFirst();
        records.getVisibilities().removeIf(visibility -> "ROLE_OP_ADMIN".equals(visibility.getRoleCode()));
        assertFalse((boolean) isMenuVisible.invoke(service, records, Set.of("ROLE_OP_ADMIN", "ROLE_SYS_ADMIN"), Set.of(), null));
    }

    @Test
    void upgradedMasterDataEntryGainsSubmenusThatKeepTheInstituteRoleLimit() throws Exception {
        PortalMenuRepository repository = mock(PortalMenuRepository.class);
        PortalMenuService service = new PortalMenuService(repository, null, mock(SystemConfigRepository.class), objectMapper, noOpTransactionManager());
        PortalMenu governance = menuWithVisibility(10L, "{\"key\":\"governance\",\"sectionKey\":\"governance\"}");
        governance.setPath("governance");
        PortalMenu existing = menuWithVisibility(11L,
            "{\"key\":\"master-data\",\"sectionKey\":\"governance\",\"entryKey\":\"master-data\"}");
        existing.setPath("governance/master-data");
        existing.setComponent("/pages/master-data/MasterDataPage");
        existing.setParent(governance);
        existing.getVisibilities().clear();
        for (String role : List.of("ROLE_INST_LEADER", "ROLE_DEPT_DATA_OWNER")) {
            PortalMenuVisibility visibility = new PortalMenuVisibility();
            visibility.setRoleCode(role);
            existing.addVisibility(visibility);
        }
        when(repository.findByParentIdOrderBySortOrderAscIdAsc(10L)).thenReturn(List.of(existing));
        when(repository.findByParentIdOrderBySortOrderAscIdAsc(11L)).thenReturn(List.of());
        Method synchronize = PortalMenuService.class.getDeclaredMethod("ensureChildrenFromSeed", PortalMenu.class, List.class, int.class, String.class, String.class);
        synchronize.setAccessible(true);
        synchronize.invoke(service, governance, List.of(masterDataSeed()), 5, "governance", "governance");

        ArgumentCaptor<PortalMenu> saved = ArgumentCaptor.forClass(PortalMenu.class);
        verify(repository, org.mockito.Mockito.atLeast(5)).save(saved.capture());
        List<PortalMenu> created = saved.getAllValues().stream().filter(menu -> menu != existing).toList();
        assertEquals(5, created.size());
        for (PortalMenu child : created) {
            assertEquals(Set.of("ROLE_INST_LEADER"), Set.copyOf(child.getVisibilities().stream().map(PortalMenuVisibility::getRoleCode).toList()));
        }
        Method isMenuVisible = PortalMenuService.class.getDeclaredMethod("isMenuVisible", PortalMenu.class, Set.class, Set.class, String.class);
        isMenuVisible.setAccessible(true);
        assertFalse((boolean) isMenuVisible.invoke(service, existing, Set.of("ROLE_DEPT_DATA_OWNER"), Set.of(), null));
        assertTrue((boolean) isMenuVisible.invoke(service, existing, Set.of("ROLE_INST_LEADER"), Set.of(), null));
    }

    @Test
    void upgradedClassificationAndQualityRulesGainSubmenusThatInheritParentBindings() throws Exception {
        PortalMenuRepository repository = mock(PortalMenuRepository.class);
        PortalMenuService service = new PortalMenuService(repository, null, mock(SystemConfigRepository.class), objectMapper, noOpTransactionManager());
        PortalMenu governance = menuWithVisibility(10L, "{\"key\":\"governance\",\"sectionKey\":\"governance\"}");
        governance.setPath("governance");

        PortalMenu existingClassification = menuWithVisibility(
            11L,
            "{\"key\":\"classification\",\"sectionKey\":\"governance\",\"entryKey\":\"classification\",\"externalLink\":\"/security/data-security\"}"
        );
        existingClassification.setPath("governance/classification");
        existingClassification.setComponent("/pages/security/data-security");
        existingClassification.setParent(governance);
        existingClassification.getVisibilities().getFirst().setRoleCode("ROLE_SECURITY_ADMIN");

        PortalMenu existingQuality = menuWithVisibility(
            12L,
            "{\"key\":\"qualityRules\",\"sectionKey\":\"governance\",\"entryKey\":\"qualityRules\",\"externalLink\":\"/governance/rules\"}"
        );
        existingQuality.setPath("governance/quality-rules");
        existingQuality.setComponent("/pages/governance/QualityRulesPage");
        existingQuality.setParent(governance);
        existingQuality.getVisibilities().getFirst().setRoleCode("ROLE_DEPT_DATA_OWNER");

        when(repository.findByParentIdOrderBySortOrderAscIdAsc(10L)).thenReturn(List.of(existingClassification, existingQuality));
        when(repository.findByParentIdOrderBySortOrderAscIdAsc(11L)).thenReturn(List.of());
        when(repository.findByParentIdOrderBySortOrderAscIdAsc(12L)).thenReturn(List.of());

        List<Object> classificationChildren = List.of(
            menuNode("mapping", "mapping", "tag", "sys.nav.portal.governanceClassificationMapping", "分类分级", "/security/classification", List.of()),
            menuNode("sensitive-detection", "sensitive-detection", "shield", "sys.nav.portal.governanceClassificationSensitive", "敏感识别", "/security/sensitive-detection", List.of()),
            menuNode("masking", "masking", "mask", "sys.nav.portal.governanceClassificationMasking", "脱敏管理", "/security/masking", List.of()),
            menuNode("permission-matrix", "permission-matrix", "key", "sys.nav.portal.governanceClassificationPermissionMatrix", "操作权限矩阵", "/security/permission-matrix", List.of()),
            menuNode("baseline", "baseline", "check", "sys.nav.portal.governanceClassificationBaseline", "安全保密基线", "/security/baseline", List.of())
        );
        List<Object> qualityChildren = List.of(
            menuNode("overview", "overview", "chart", "sys.nav.portal.governanceQualityOverview", "质量大盘", "/governance/rules", List.of()),
            menuNode("catalog", "catalog", "list", "sys.nav.portal.governanceQualityCatalog", "质量规则", "/governance/rules/catalog", List.of()),
            menuNode("monitors", "monitors", "clock", "sys.nav.portal.governanceQualityMonitors", "监控任务", "/governance/rules/monitors", List.of()),
            menuNode("runs", "runs", "play", "sys.nav.portal.governanceQualityRuns", "运行与清洗", "/governance/rules/runs", List.of()),
            menuNode("issues", "issues", "bug", "sys.nav.portal.governanceQualityIssues", "问题工单", "/governance/rules/issues", List.of())
        );
        Object classificationSeed = menuNode("classification", "classification", "tag", "sys.nav.portal.governanceClassification", "分级分类", null, classificationChildren);
        Object qualitySeed = menuNode("qualityRules", "quality-rules", "list", "sys.nav.portal.governanceQualityRules", "质量管控", null, qualityChildren);

        Method synchronize = PortalMenuService.class.getDeclaredMethod("ensureChildrenFromSeed", PortalMenu.class, List.class, int.class, String.class, String.class);
        synchronize.setAccessible(true);
        synchronize.invoke(service, governance, List.of(classificationSeed, qualitySeed), 2, "governance", "governance");

        ArgumentCaptor<PortalMenu> saved = ArgumentCaptor.forClass(PortalMenu.class);
        verify(repository, org.mockito.Mockito.atLeast(10)).save(saved.capture());
        List<PortalMenu> createdClassification = saved.getAllValues().stream().filter(m -> m.getParent() == existingClassification).toList();
        List<PortalMenu> createdQuality = saved.getAllValues().stream().filter(m -> m.getParent() == existingQuality).toList();
        assertEquals(5, createdClassification.size());
        assertEquals(5, createdQuality.size());
        for (PortalMenu child : createdClassification) {
            assertEquals(Set.of("ROLE_SECURITY_ADMIN"), Set.copyOf(child.getVisibilities().stream().map(PortalMenuVisibility::getRoleCode).toList()));
        }
        for (PortalMenu child : createdQuality) {
            assertEquals(Set.of("ROLE_DEPT_DATA_OWNER"), Set.copyOf(child.getVisibilities().stream().map(PortalMenuVisibility::getRoleCode).toList()));
        }
        assertFalse(existingClassification.getMetadata().contains("externalLink"));
        assertFalse(existingQuality.getMetadata().contains("externalLink"));
    }

    private Object masterDataSeed() throws Exception {
        List<Object> children = new ArrayList<>();
        for (String key : List.of("records", "objects", "approvals", "directory", "sources")) {
            children.add(menuNode(key, key, "database", "sys.nav.portal.governanceMasterData" + key, key, "/governance/master-data/" + key, List.of()));
        }
        return menuNode("master-data", "master-data", "database", "sys.nav.portal.governanceMasterData", "主数据管理", null, children);
    }

    private static List<PortalMenu> concat(PortalMenu first, List<PortalMenu> rest) {
        List<PortalMenu> all = new ArrayList<>();
        all.add(first);
        all.addAll(rest);
        return all;
    }

    @Test
    void portalMenuSeedPlacesAnalyticsUnderDataAnalysisServicesWithoutChangingRoleDefaults() throws Exception {
        ClassPathResource seedResource = new ClassPathResource("config/data/portal-menu-seed.json");
        assertTrue(seedResource.exists(), "portal-menu-seed.json must exist");

        Map<String, Object> seed = objectMapper.readValue(seedResource.getInputStream(), new TypeReference<Map<String, Object>>() {});
        List<Map<String, Object>> roots = listOfMaps(seed.get("portalNavSections"));
        assertFalse(roots.isEmpty(), "portal menu seed must define root sections");

        Map<String, Object> consumptionRoot = roots
            .stream()
            .filter(node -> "consumption".equals(node.get("key")))
            .findFirst()
            .orElse(null);
        assertNotNull(consumptionRoot, "数据分析与服务 root menu must exist");
        assertEquals("数据分析与服务", consumptionRoot.get("title"));

        Map<String, Object> screens = roots
            .stream()
            .filter(node -> "screens".equals(node.get("key")))
            .findFirst()
            .orElse(null);
        assertNotNull(screens, "数据大屏 must be a root peer of 数据分析与服务");
        assertEquals("bi/screens", screens.get("path"));
        assertEquals("sys.nav.portal.biScreens", screens.get("titleKey"));
        assertEquals("数据大屏", screens.get("title"));
        assertEquals("/bi/screens", screens.get("externalLink"));
        assertEquals(roots.indexOf(consumptionRoot) + 1, roots.indexOf(screens), "数据大屏 must follow 数据分析与服务");
        Map<String, Object> biAppsRoot = listOfMaps(consumptionRoot.get("children"))
            .stream()
            .filter(node -> "sys.nav.portal.businessIntelligenceApps".equals(node.get("titleKey")))
            .findFirst()
            .orElse(null);
        assertNotNull(biAppsRoot, "商业智能应用 menu must still exist under 数据分析与服务");
        Map<String, Object> biAnalysis = listOfMaps(biAppsRoot.get("children"))
            .stream()
            .filter(node -> "bi".equals(node.get("key")))
            .findFirst()
            .orElse(null);
        assertNotNull(biAnalysis, "商业智能应用 must expose BI 分析");

        Map<String, Object> dataPortal = listOfMaps(biAnalysis.get("children"))
            .stream()
            .filter(node -> "portal".equals(node.get("key")))
            .findFirst()
            .orElse(null);
        assertNotNull(dataPortal, "数据门户 must live under 商业智能应用 / BI 分析");
        assertEquals("portal", dataPortal.get("path"));
        assertEquals("sys.nav.portal.biPortal", dataPortal.get("titleKey"));
        assertEquals("数据门户", dataPortal.get("title"));
        assertEquals("/bi/portal", dataPortal.get("externalLink"));

        Map<String, Object> reportFactory = listOfMaps(biAnalysis.get("children"))
            .stream()
            .filter(node -> "report-factory".equals(node.get("key")))
            .findFirst()
            .orElse(null);
        assertNotNull(reportFactory, "报表工厂 must live under 商业智能应用 / BI 分析");
        assertEquals("report-factory", reportFactory.get("path"));
        assertEquals("sys.nav.portal.biReportFactory", reportFactory.get("titleKey"));
        assertEquals("报表工厂", reportFactory.get("title"));
        assertEquals("/bi/report-factory", reportFactory.get("externalLink"));

        ClassPathResource defaultsResource = new ClassPathResource("config/data/role-menu-defaults.json");
        List<Map<String, Object>> defaults = objectMapper.readValue(
            defaultsResource.getInputStream(),
            new TypeReference<List<Map<String, Object>>>() {}
        );
        Map<String, Object> screensDefault = defaults
            .stream()
            .filter(rule -> "sys.nav.portal.biScreens".equals(rule.get("code")))
            .findFirst()
            .orElse(null);
        assertNotNull(screensDefault, "数据大屏 role default entry must stay documented");
        assertEquals("数据大屏", screensDefault.get("title"));
        assertEquals("/bi/screens", screensDefault.get("route"));
        assertTrue(((List<?>) screensDefault.get("requiredRoles")).isEmpty(), "数据大屏 seed must not add default role bindings");

        Map<String, Object> portalDefault = defaults
            .stream()
            .filter(rule -> "sys.nav.portal.biPortal".equals(rule.get("code")))
            .findFirst()
            .orElse(null);
        assertNotNull(portalDefault, "数据门户 role default entry must stay documented separately");
        assertEquals("数据门户", portalDefault.get("title"));
        assertEquals("/bi/portal", portalDefault.get("route"));
        assertTrue(((List<?>) portalDefault.get("requiredRoles")).isEmpty(), "数据门户 seed must not guess onsite role bindings");
    }

    @Test
    void sprint96DataPortalMenuMigrationUpdatesExistingRowAndPreservesVisibilityBindings() throws Exception {
        String changelogFile = "20260820-01_sprint96_data_portal_menu.xml";
        ClassPathResource master = new ClassPathResource("config/liquibase/master.xml");
        assertTrue(master.getContentAsString(StandardCharsets.UTF_8).contains(changelogFile));

        ClassPathResource changelog = new ClassPathResource("config/liquibase/changelog/" + changelogFile);
        assertTrue(changelog.exists(), "Sprint-96 data portal menu changelog must exist");
        String xml = changelog.getContentAsString(StandardCharsets.UTF_8);
        assertTrue(xml.contains("sys.nav.portal.biScreens"));
        assertTrue(xml.contains("/bi/portal"));
        assertTrue(xml.contains("portal.menu.seed.hash"));
        assertTrue(xml.contains("snapshot"));

        String lowerXml = xml.toLowerCase(Locale.ROOT);
        assertFalse(lowerXml.contains("delete from portal_menu_visibility"));
        assertFalse(lowerXml.contains("delete from portal_menu "));
    }

    @Test
    void dataPortalSeparationMigrationRestoresScreenManagementAndAddsBiPortalWithoutDeletingBindings() throws Exception {
        String changelogFile = "20260830-01_separate_screen_management_and_data_portal.xml";
        ClassPathResource master = new ClassPathResource("config/liquibase/master.xml");
        assertTrue(master.getContentAsString(StandardCharsets.UTF_8).contains(changelogFile));

        ClassPathResource changelog = new ClassPathResource("config/liquibase/changelog/" + changelogFile);
        assertTrue(changelog.exists(), "screen management and data portal separation changelog must exist");
        String xml = changelog.getContentAsString(StandardCharsets.UTF_8);
        assertTrue(xml.contains("sys.nav.portal.biScreens"));
        assertTrue(xml.contains("sys.nav.portal.biPortal"));
        assertTrue(xml.contains("/bi/screens"));
        assertTrue(xml.contains("/bi/portal"));
        assertTrue(xml.contains("portal_menu_visibility"));
        assertTrue(xml.contains("portal.menu.seed.hash"));

        String upMigration = xml.substring(0, xml.indexOf("<rollback>")).toLowerCase(Locale.ROOT);
        assertFalse(upMigration.contains("delete from portal_menu_visibility"));
        assertFalse(upMigration.contains("delete from portal_menu "));
        assertTrue(xml.contains("created_by = actor"), "rollback may only remove rows created by this migration");
    }

    @Test
    void dataGovernanceKeepsSeparateCollectionAndAssetManagementEntrypoints() throws Exception {
        ClassPathResource seedResource = new ClassPathResource("config/data/portal-menu-seed.json");
        assertTrue(seedResource.exists(), "portal-menu-seed.json must exist");

        Map<String, Object> seed = objectMapper.readValue(seedResource.getInputStream(), new TypeReference<Map<String, Object>>() {});
        List<Map<String, Object>> roots = listOfMaps(seed.get("portalNavSections"));
        Map<String, Object> resourceRoot = roots.stream().filter(node -> "resource".equals(node.get("key"))).findFirst().orElse(null);
        Map<String, Object> governanceRoot = roots.stream().filter(node -> "governance".equals(node.get("key"))).findFirst().orElse(null);
        assertNotNull(resourceRoot, "数据集成 root menu must exist");
        assertNotNull(governanceRoot, "数据治理 root menu must exist");

        assertTrue(
            listOfMaps(resourceRoot.get("children")).stream().noneMatch(node -> "metadata".equals(node.get("key"))),
            "数据源结构采集 must be absorbed by the unified access workspace instead of remaining a top-level entry"
        );

        Map<String, Object> assetsGroup = listOfMaps(governanceRoot.get("children"))
            .stream()
            .filter(node -> "assets".equals(node.get("key")))
            .findFirst()
            .orElse(null);
        assertNotNull(assetsGroup, "数据治理 must expose 数据地图与资产 group");

        Map<String, Object> metadataManagement = listOfMaps(assetsGroup.get("children"))
            .stream()
            .filter(node -> "metadata-management".equals(node.get("key")))
            .findFirst()
            .orElse(null);
        assertNotNull(metadataManagement, "数据资产 must expose 元数据管理");
        assertEquals("sys.nav.portal.dataPortalMetadataManagement", metadataManagement.get("titleKey"));
        assertEquals("元数据管理", metadataManagement.get("title"));
        assertEquals("/catalog/metadata-management", metadataManagement.get("externalLink"));

        ClassPathResource defaultsResource = new ClassPathResource("config/data/role-menu-defaults.json");
        List<Map<String, Object>> defaults = objectMapper.readValue(
            defaultsResource.getInputStream(),
            new TypeReference<List<Map<String, Object>>>() {}
        );
        Map<String, Object> managementDefault = defaults
            .stream()
            .filter(rule -> "sys.nav.portal.dataPortalMetadataManagement".equals(rule.get("code")))
            .findFirst()
            .orElse(null);
        assertNotNull(managementDefault, "元数据管理 role default entry must stay documented");
        assertEquals("/catalog/metadata-management", managementDefault.get("route"));
        assertTrue(((List<?>) managementDefault.get("requiredRoles")).isEmpty(), "元数据管理 seed must not add default role bindings");
    }

    @Test
    void dataIntegrationUsesUnifiedAccessWorkspaceTree() throws Exception {
        ClassPathResource seedResource = new ClassPathResource("config/data/portal-menu-seed.json");
        Map<String, Object> seed = objectMapper.readValue(seedResource.getInputStream(), new TypeReference<Map<String, Object>>() {});
        List<Map<String, Object>> roots = listOfMaps(seed.get("portalNavSections"));
        Map<String, Object> resourceRoot = roots.stream().filter(node -> "resource".equals(node.get("key"))).findFirst().orElse(null);
        assertNotNull(resourceRoot, "数据集成 root menu must exist");

        List<Map<String, Object>> children = listOfMaps(resourceRoot.get("children"));
        assertEquals(
            List.of("accessOverview", "databaseAccess", "apiAccess", "fileAccess", "dataFilling", "accessDefaults", "runtime"),
            children.stream().map(node -> String.valueOf(node.get("key"))).toList()
        );
        assertEquals("/foundation/data-sources", children.get(0).get("externalLink"));
        assertEquals("/foundation/data-sources/database", children.get(1).get("externalLink"));
        assertEquals("/foundation/data-sources/api", children.get(2).get("externalLink"));
        assertEquals("/foundation/data-sources/files", children.get(3).get("externalLink"));
        assertEquals("/foundation/data-sources/filling", children.get(4).get("externalLink"));
        assertEquals("/foundation/data-sources/defaults", children.get(5).get("externalLink"));
        assertEquals(
            List.of("connections", "connectors", "jdbcDrivers"),
            listOfMaps(children.get(6).get("children")).stream().map(node -> String.valueOf(node.get("key"))).toList()
        );

        String resourceJson = objectMapper.writeValueAsString(resourceRoot);
        assertFalse(resourceJson.contains("/explore/etl/transform"), "legacy ingestion menu must be removed");
        assertFalse(resourceJson.contains("/foundation/access-changes"), "legacy access-change menu must be removed");
        assertFalse(resourceJson.contains("/catalog/metadata"), "legacy source-collection menu must be removed");

        ClassPathResource defaultsResource = new ClassPathResource("config/data/role-menu-defaults.json");
        List<Map<String, Object>> defaults = objectMapper.readValue(
            defaultsResource.getInputStream(),
            new TypeReference<List<Map<String, Object>>>() {}
        );
        Map<String, String> routesByCode = defaults
            .stream()
            .collect(java.util.stream.Collectors.toMap(rule -> String.valueOf(rule.get("code")), rule -> String.valueOf(rule.get("route"))));
        assertEquals("/foundation/data-sources", routesByCode.get("sys.nav.portal.resourceAccessOverview"));
        assertEquals("/foundation/data-sources/database", routesByCode.get("sys.nav.portal.resourceDatabaseAccess"));
        assertEquals("/foundation/data-sources/api", routesByCode.get("sys.nav.portal.resourceApiAccess"));
        assertEquals("/foundation/data-sources/files", routesByCode.get("sys.nav.portal.resourceFileAccess"));
        assertEquals("/foundation/data-sources/filling", routesByCode.get("sys.nav.portal.resourceDataFilling"));
        assertEquals("/foundation/data-sources/defaults", routesByCode.get("sys.nav.portal.resourceAccessDefaults"));
        assertFalse(routesByCode.containsKey("sys.nav.portal.resourceIngestion"));
        assertFalse(routesByCode.containsKey("sys.nav.portal.resourceChanges"));
        assertFalse(routesByCode.containsKey("sys.nav.portal.resourceMetadata"));
    }

    @Test
    void dataIntegrationAccessComponentsResolveToCanonicalWorkspacePages() throws Exception {
        PortalMenuService service = new PortalMenuService(null, null, null, objectMapper, noOpTransactionManager());
        Method resolveComponent = PortalMenuService.class.getDeclaredMethod("resolveComponent", String.class);
        resolveComponent.setAccessible(true);

        assertEquals(
            "/pages/foundation/access/AccessWorkspacePage",
            resolveComponent.invoke(service, "resource.accessOverview")
        );
        assertEquals(
            "/pages/foundation/access/AccessWorkspacePage",
            resolveComponent.invoke(service, "resource.databaseAccess")
        );
        assertEquals(
            "/pages/foundation/access/AccessWorkspacePage",
            resolveComponent.invoke(service, "resource.apiAccess")
        );
        assertEquals(
            "/pages/foundation/access/AccessWorkspacePage",
            resolveComponent.invoke(service, "resource.fileAccess")
        );
        assertEquals(
            "/pages/foundation/access/AccessDefaultsPage",
            resolveComponent.invoke(service, "resource.accessDefaults")
        );
        assertEquals(
            "/pages/foundation/ConnectorRegistryPage",
            resolveComponent.invoke(service, "resource.runtime.connectors")
        );
        assertEquals(
            "/pages/foundation/JdbcDriversPage",
            resolveComponent.invoke(service, "resource.runtime.jdbcDrivers")
        );
    }

    @Test
    void dataIntegrationAccessMigrationPreservesIdsBindingsAndCustomMenus() throws Exception {
        String changelogFile = "20260731-04_data_integration_access_menu_convergence.xml";
        ClassPathResource master = new ClassPathResource("config/liquibase/master.xml");
        assertTrue(master.getContentAsString(StandardCharsets.UTF_8).contains(changelogFile));

        ClassPathResource changelog = new ClassPathResource("config/liquibase/changelog/" + changelogFile);
        assertTrue(changelog.exists(), "data-integration access convergence changelog must exist");
        String xml = changelog.getContentAsString(StandardCharsets.UTF_8);
        String forwardSql = xml.substring(0, xml.indexOf("<rollback>")).toLowerCase(Locale.ROOT);
        String overviewVisibilitySql = sqlBlock(
            xml,
            "-- Overview receives only the direct Sources, Ingestion, Metadata, and Changes triples.",
            "-- If seed upsert already created a second overview"
        );
        String accessModeVisibilitySql = sqlBlock(
            xml,
            "-- Database/API/file inherit only Sources + Ingestion. Defaults never receives historical bindings.",
            "SELECT id, created_by = 'data-integration-access-menu-convergence'\n" +
            "                  INTO runtime_id, runtime_was_created"
        );
        String runtimeVisibilitySql = sqlBlock(
            xml,
            "-- Connectors and JDBC keep only their own historical triples and their canonical row ids.",
            "-- Retire only enabled legacy access rows."
        );
        String rollbackSql = xml.substring(xml.indexOf("<rollback>")).toLowerCase(Locale.ROOT);

        assertTrue(
            xml.contains("access_overview_id := COALESCE(legacy_sources_id, existing_overview_id)"),
            "legacy Sources must be preferred so its menu id survives"
        );
        assertTrue(xml.contains("WHERE id = access_overview_id"), "Sources must be updated in place");
        assertTrue(xml.contains("CASE WHEN parent_id = resource_id THEN 0 ELSE 1 END"));
        assertTrue(xml.contains("SET parent_id = runtime_id"), "legacy runtime leaves must be reparented in place");
        assertTrue(xml.contains("portal_menu_visibility_seq"));
        assertTrue(xml.contains("target.data_level IS NOT DISTINCT FROM source.data_level"));
        assertTrue(xml.contains("portal.menu.seed.hash"), "upgraded installations must not enter the destructive unseeded path");
        assertFalse(forwardSql.contains("delete from portal_menu_visibility"), "forward migration must preserve existing role bindings");
        assertFalse(forwardSql.contains("delete from portal_menu "), "system and custom menu rows must stay recoverable");
        assertTrue(
            forwardSql.contains("metadata::jsonb ->> 'key' = 'resource'"),
            "root resolution must use the exact seed metadata key"
        );
        assertTrue(
            forwardSql.contains("raise exception 'data-integration menu root metadata key resource is missing'"),
            "a populated tree with no canonical resource root must fail closed"
        );
        assertFalse(forwardSql.contains("sys.nav.portal.resourcecenter"), "legacy title guesses must not select the root");
        assertFalse(forwardSql.contains("metadata like"), "menu identity must use exact JSON metadata values");

        assertTrue(overviewVisibilitySql.contains("source_menu_ids || ingestion_menu_ids || metadata_menu_ids || changes_menu_ids"));
        assertFalse(overviewVisibilitySql.contains("resource_id"), "root visibility must not fan out to overview");
        assertTrue(
            accessModeVisibilitySql.contains("visibility.menu_id = ANY(source_menu_ids || ingestion_menu_ids)"),
            "database/API/file must map only Sources and Ingestion triples"
        );
        assertTrue(
            accessModeVisibilitySql.contains("IF desired.menu_key <> 'accessDefaults' THEN"),
            "Defaults must receive no historical visibility mapping"
        );
        assertFalse(accessModeVisibilitySql.contains("metadata_menu_ids"));
        assertFalse(accessModeVisibilitySql.contains("changes_menu_ids"));
        assertFalse(accessModeVisibilitySql.contains("resource_id)"), "parent visibility must not fan out to access modes");
        assertTrue(runtimeVisibilitySql.contains("THEN connector_menu_ids ELSE jdbc_menu_ids END"));
        assertFalse(runtimeVisibilitySql.contains("source_menu_ids"));
        assertFalse(runtimeVisibilitySql.contains("ingestion_menu_ids"));
        assertFalse(runtimeVisibilitySql.contains("resource_id, access_overview_id"));
        assertTrue(
            xml.contains("SELECT DISTINCT visibility.role_code, visibility.permission_code, visibility.data_level"),
            "visibility mappings must preserve complete source triples"
        );

        assertTrue(forwardSql.contains("and deleted = false"), "only enabled legacy rows may be retired or mapped");
        assertTrue(forwardSql.contains("data-integration-access-menu-convergence-retired-enabled"));
        assertTrue(
            forwardSql.contains("data-integration-access-menu-convergence-created"),
            "rows introduced and enabled by the migration must have a distinct rollback marker"
        );
        assertFalse(forwardSql.contains("migrated-sources-enabled"), "pre-deleted Sources must never be selected or revived");
        assertFalse(forwardSql.contains("migrated-direct-enabled"), "pre-deleted runtime leaves must never be selected or revived");
        assertTrue(
            forwardSql.contains("portal.menu.access.convergence.snapshot.20260731-04") &&
            forwardSql.contains("jsonb_build_array(to_jsonb(snapshot_menu))"),
            "forward migration must persist exact pre-update menu snapshots"
        );
        assertTrue(
            rollbackSql.contains("lateral jsonb_array_elements(config.cfg_value::jsonb) snapshot_item") &&
            rollbackSql.contains("component = snapshots.snapshot_item ->> 'component'") &&
            rollbackSql.contains("metadata = snapshots.snapshot_item ->> 'metadata'") &&
            rollbackSql.contains("parent_id = nullif(snapshots.snapshot_item ->> 'parent_id', '')::bigint") &&
            rollbackSql.contains("last_modified_date = nullif(snapshots.snapshot_item ->> 'last_modified_date', '')::timestamp"),
            "rollback must restore every overwritten field from the persisted snapshot"
        );
        assertTrue(
            rollbackSql.contains("data-integration menu convergence rollback snapshot is missing"),
            "rollback must fail closed rather than guess when the snapshot is unavailable"
        );
        assertTrue(
            rollbackSql.contains("delete from system_config") && rollbackSql.contains("where cfg_key = snapshot_key"),
            "rollback must consume its migration-owned snapshot so reapply is stable"
        );
        assertFalse(
            forwardSql.contains("metadata like '%\"key\":\"metadata\"%'") ||
            forwardSql.contains("metadata like '%\"entrykey\":\"metadata\"%'"),
            "legacy retirement must match exact system title keys instead of broad customer-defined keys"
        );
        assertTrue(
            xml.contains("WHERE created_by = 'data-integration-access-menu-convergence'"),
            "rollback may remove only visibility rows created by this migration"
        );
    }

    @Test
    void dataModelingSeedUsesPrototypeRootHierarchyOutsideStudio() throws Exception {
        ClassPathResource seedResource = new ClassPathResource("config/data/portal-menu-seed.json");
        assertTrue(seedResource.exists(), "portal-menu-seed.json must exist");

        Map<String, Object> seed = objectMapper.readValue(seedResource.getInputStream(), new TypeReference<Map<String, Object>>() {});
        List<Map<String, Object>> roots = listOfMaps(seed.get("portalNavSections"));
        Map<String, Object> studioRoot = roots.stream().filter(node -> "studio".equals(node.get("key"))).findFirst().orElse(null);
        Map<String, Object> modeling = roots.stream().filter(node -> "modeling".equals(node.get("key"))).findFirst().orElse(null);
        assertNotNull(studioRoot, "数据开发与运维 root menu must exist");
        assertEquals("数据开发与运维", studioRoot.get("title"));
        assertFalse(
            listOfMaps(studioRoot.get("children")).stream().anyMatch(node -> "modeling".equals(node.get("key"))),
            "数据开发与运维 must not retain the legacy modeling subtree"
        );
        assertNotNull(modeling, "数据建模 must be a root menu");
        assertEquals("数据建模", modeling.get("title"));

        List<Map<String, Object>> modelingChildren = listOfMaps(modeling.get("children"));
        assertEquals(6, modelingChildren.size(), "modeling must expose one overview and five capability groups");
        // Sprint-104 F10: modeling children follow the implementation order; overview and tools trail the main line.
        assertEquals("standards", modelingChildren.get(0).get("key"), "数据标准 opens the modeling line");
        assertEquals("dimensional-modeling", modelingChildren.get(1).get("key"), "维度建模 should follow 数据标准");
        assertEquals("data-metrics", modelingChildren.get(2).get("key"), "数据指标 should follow 维度建模");
        assertEquals("modeling-graphs", modelingChildren.get(3).get("key"), "关系图 should follow 数据指标");
        assertEquals("modeling-home-workspace", modelingChildren.get(4).get("key"), "建模概览 should follow 关系图");
        assertEquals("建模概览", modelingChildren.get(4).get("title"));
        assertEquals("/data-modeling/home/workspace", modelingChildren.get(4).get("externalLink"));
        assertEquals("modeling-tools", modelingChildren.get(5).get("key"), "通用工具 should be the final group");
        assertFalse(
            modelingChildren.stream().anyMatch(node -> "modeling-home".equals(node.get("key"))),
            "the redundant modeling home group must be removed"
        );

        assertFalse(modelingChildren.stream().anyMatch(node -> "planning-system".equals(node.get("key"))));
        assertFalse(modelingChildren.stream().anyMatch(node -> "warehouse-planning".equals(node.get("key"))));

        Map<String, Object> dimensionalModeling = modelingChildren
            .stream()
            .filter(node -> "dimensional-modeling".equals(node.get("key")))
            .findFirst()
            .orElse(null);
        assertNotNull(dimensionalModeling, "数据建模 root must expose 维度建模");
        List<Map<String, Object>> dimensionChildren = listOfMaps(dimensionalModeling.get("children"));
        assertEquals(2, dimensionChildren.size(), "维度建模 must expose model workbench and reverse modeling");
        assertEquals("/data-modeling/dimensions/workbench", dimensionChildren.get(0).get("externalLink"));
        assertEquals("/data-modeling/dimensions/reverse", dimensionChildren.get(1).get("externalLink"));

        Map<String, Object> dataStudio = listOfMaps(studioRoot.get("children"))
            .stream()
            .filter(node -> "data-studio".equals(node.get("key")))
            .findFirst()
            .orElse(null);
        assertNotNull(dataStudio, "数据开发与运维 must expose Data Studio");
        assertTrue(containsTitleKey(listOfMaps(dataStudio.get("children")), "sys.nav.portal.studioScripts"), "script development must stay available");
        assertFalse(
            containsTitleKey(listOfMaps(dataStudio.get("children")), "sys.nav.portal.studioOrchestration"),
            "task orchestration must stay retired until the value-added workflow product is ready"
        );

        ClassPathResource defaultsResource = new ClassPathResource("config/data/role-menu-defaults.json");
        List<Map<String, Object>> defaults = objectMapper.readValue(
            defaultsResource.getInputStream(),
            new TypeReference<List<Map<String, Object>>>() {}
        );
        assertEquals(
            26,
            defaults.stream().filter(rule -> String.valueOf(rule.get("route")).startsWith("/data-modeling/")).count(),
            "role defaults must document every prototype leaf without granting roles"
        );
        assertFalse(
            defaults
                .stream()
                .anyMatch(rule ->
                    List.of("sys.nav.portal.modelingHomeRecent", "sys.nav.portal.modelingHomeTasks").contains(rule.get("code"))
                ),
            "role defaults must not keep the retired recent/tasks menu entries"
        );
        assertFalse(
            defaults
                .stream()
                .anyMatch(rule ->
                    List
                        .of(
                            "sys.nav.portal.warehousePlans",
                            "sys.nav.portal.studioBusinessProcesses",
                            "sys.nav.portal.studioSemanticObjects",
                            "sys.nav.portal.studioSemanticModels",
                            "sys.nav.portal.studioSqlModeling",
                            "sys.nav.portal.studioMetricWorkbench",
                            "sys.nav.portal.planningSystem"
                        )
                        .contains(rule.get("code"))
                ),
            "role defaults must not keep retired modeling menu entries"
        );
        assertFalse(
            defaults.stream().anyMatch(rule -> "sys.nav.portal.studioOrchestration".equals(rule.get("code"))),
            "role defaults must not expose the retired task-orchestration entry"
        );
        assertTrue(
            defaults
                .stream()
                .filter(rule -> String.valueOf(rule.get("route")).startsWith("/data-modeling/"))
                .allMatch(rule -> ((List<?>) rule.get("requiredRoles")).isEmpty()),
            "Sprint-80 menu documentation must not create implicit role grants"
        );
    }

    @Test
    void sprint80ModelingMenuMigrationPreservesRootVisibilityAndSoftDeletesLegacyChildren() throws Exception {
        String changelogFile = "20260731-02_sprint80_prototype_modeling_menu.xml";
        ClassPathResource master = new ClassPathResource("config/liquibase/master.xml");
        assertTrue(master.getContentAsString(StandardCharsets.UTF_8).contains(changelogFile));

        ClassPathResource changelog = new ClassPathResource("config/liquibase/changelog/" + changelogFile);
        assertTrue(changelog.exists(), "Sprint-80 modeling menu migration changelog must exist");
        String xml = changelog.getContentAsString(StandardCharsets.UTF_8);
        assertTrue(xml.contains("parent_id = NULL"), "modeling must be promoted to a root node");
        assertTrue(xml.contains("/data-modeling/home/workspace"));
        assertTrue(xml.contains("/data-modeling/graphs/metrics"));
        assertTrue(xml.contains("WITH RECURSIVE descendants"));
        assertTrue(xml.contains("deleted = TRUE"));
        String forwardSql = xml.substring(0, xml.indexOf("<rollback>")).toLowerCase(Locale.ROOT);
        assertFalse(forwardSql.contains("delete from portal_menu_visibility"), "forward migration must preserve visibility rows");
        assertTrue(xml.contains("target_menu_id"), "PL/pgSQL variables must not shadow the menu_id column");
        assertTrue(xml.contains("source.menu_id = parent_menu_id"), "new descendants must inherit only from their direct parent");
        assertTrue(xml.contains("target.data_level IS NOT DISTINCT FROM source.data_level"));
        assertTrue(
            xml.contains("created_by = 'sprint80-prototype-modeling-ui'"),
            "rollback must target only rows created by Sprint-80"
        );
        assertTrue(
            xml.toLowerCase(Locale.ROOT).contains("delete from portal_menu_visibility"),
            "rollback must remove only visibility rows created by Sprint-80"
        );
        assertFalse(xml.toLowerCase(Locale.ROOT).contains("delete from portal_menu "));
    }

    @Test
    void sprint80MenuReviewPromotesOverviewAndPreservesVisibilityBindings() throws Exception {
        String changelogFile = "20260731-03_sprint80_modeling_menu_review.xml";
        ClassPathResource master = new ClassPathResource("config/liquibase/master.xml");
        assertTrue(master.getContentAsString(StandardCharsets.UTF_8).contains(changelogFile));

        ClassPathResource changelog = new ClassPathResource("config/liquibase/changelog/" + changelogFile);
        assertTrue(changelog.exists(), "Sprint-80 menu-review changelog must exist");
        String xml = changelog.getContentAsString(StandardCharsets.UTF_8);
        String forwardSql = xml.substring(0, xml.indexOf("<rollback>")).toLowerCase(Locale.ROOT);

        assertTrue(xml.contains("sys.nav.portal.modelingHomeWorkspace"));
        assertTrue(xml.contains("requires the existing modeling-home group"), "the review migration must fail closed on an invalid base tree");
        assertTrue(xml.contains("parent_id IN (home_id, modeling_id)"), "overview lookup must stay inside the modeling subtree");
        assertTrue(xml.contains("'title', '建模概览'"));
        assertTrue(xml.contains("parent_id = modeling_id"), "overview must be promoted without replacing its row");
        assertTrue(xml.contains("sys.nav.portal.modelingHomeRecent"));
        assertTrue(xml.contains("sys.nav.portal.modelingHomeTasks"));
        assertTrue(xml.contains("'title', '规划参数配置'"));
        assertTrue(xml.contains("/data-modeling/home/workspace"), "the stable overview route must be preserved");
        assertFalse(forwardSql.contains("insert into portal_menu"), "the review migration must preserve existing menu ids");
        assertFalse(forwardSql.contains("insert into portal_menu_visibility"), "the review migration must not add visibility bindings");
        assertFalse(forwardSql.contains("update portal_menu_visibility"), "the review migration must not rewrite visibility bindings");
        assertFalse(xml.toLowerCase(Locale.ROOT).contains("delete from portal_menu "));
        assertFalse(xml.toLowerCase(Locale.ROOT).contains("delete from portal_menu_visibility"));
    }

    @Test
    void genericModelingWorkbenchMigrationPreservesVisibilityBindings() throws Exception {
        String changelogFile = "20260717-01_generic_modeling_workbench_menu.xml";
        ClassPathResource master = new ClassPathResource("config/liquibase/master.xml");
        String masterXml = master.getContentAsString(StandardCharsets.UTF_8);
        assertTrue(masterXml.contains(changelogFile));

        ClassPathResource changelog = new ClassPathResource("config/liquibase/changelog/" + changelogFile);
        assertTrue(changelog.exists(), "generic modeling workbench migration changelog must exist");
        String xml = changelog.getContentAsString(StandardCharsets.UTF_8);
        assertTrue(xml.contains("sys.nav.portal.studioBusinessProcesses"));
        assertTrue(xml.contains("/modeling/workbench"));
        assertFalse(xml.toLowerCase(Locale.ROOT).contains("delete from portal_menu_visibility"));
    }

    @Test
    void sprint67ModelingMenuMigrationSoftDeletesWithoutRemovingVisibilityBindings() throws Exception {
        String changelogFile = "20260719-01_sprint67_modeling_menu_convergence.xml";
        ClassPathResource master = new ClassPathResource("config/liquibase/master.xml");
        assertTrue(master.getContentAsString(StandardCharsets.UTF_8).contains(changelogFile));

        ClassPathResource changelog = new ClassPathResource("config/liquibase/changelog/" + changelogFile);
        assertTrue(changelog.exists(), "Sprint-67 menu convergence changelog must exist");
        String xml = changelog.getContentAsString(StandardCharsets.UTF_8);
        assertTrue(xml.contains("deleted = TRUE"));
        assertTrue(xml.contains("高级建模（SQL/dbt）"));
        assertFalse(xml.toLowerCase(Locale.ROOT).contains("delete from portal_menu_visibility"));
        assertFalse(xml.toLowerCase(Locale.ROOT).contains("delete from portal_menu "));
    }

    @Test
    void sprint79ModelingMenuRestoreReactivatesOnlyConvergenceRowsAndPreservesBindings() throws Exception {
        String changelogFile = "20260731-01_sprint79_modeling_menu_restore.xml";
        ClassPathResource master = new ClassPathResource("config/liquibase/master.xml");
        assertTrue(master.getContentAsString(StandardCharsets.UTF_8).contains(changelogFile));

        ClassPathResource changelog = new ClassPathResource("config/liquibase/changelog/" + changelogFile);
        assertTrue(changelog.exists(), "Sprint-79 modeling menu restore changelog must exist");
        String xml = changelog.getContentAsString(StandardCharsets.UTF_8);
        assertTrue(xml.contains("onFail=\"HALT\""));
        assertTrue(xml.contains("columnName=\"last_modified_date\""));
        assertTrue(xml.contains("deleted = FALSE"));
        assertTrue(xml.contains("last_modified_by = 'sprint79-menu-convergence'"));
        assertTrue(xml.contains("last_modified_by = 'sprint79-menu-restore'"));
        assertFalse(xml.toLowerCase(Locale.ROOT).contains("delete from portal_menu_visibility"));
        assertFalse(xml.toLowerCase(Locale.ROOT).contains("delete from portal_menu "));
    }

    @Test
    void dataScreenRootMigrationPreservesVisibilityBindings() throws Exception {
        String changelogFile = "20260525-01_portal_menu_data_screen_root.xml";
        ClassPathResource master = new ClassPathResource("config/liquibase/master.xml");
        String masterXml = master.getContentAsString(StandardCharsets.UTF_8);
        assertTrue(masterXml.contains(changelogFile), "master.xml must include the data screen root migration");

        ClassPathResource changelog = new ClassPathResource("config/liquibase/changelog/" + changelogFile);
        assertTrue(changelog.exists(), "data screen root migration changelog must exist");

        String changelogXml = changelog.getContentAsString(StandardCharsets.UTF_8);
        assertTrue(changelogXml.contains("sys.nav.portal.biScreens"));
        assertTrue(changelogXml.contains("parent_id = NULL"));
        assertTrue(changelogXml.contains("portal.menu.seed.hash"));

        String lowerXml = changelogXml.toLowerCase(Locale.ROOT);
        assertFalse(lowerXml.contains("delete from portal_menu_visibility"));
        assertFalse(lowerXml.contains("delete tablename=\"portal_menu_visibility\""));
    }

    @Test
    void menuWithoutExplicitVisibilityIsNotVisibleToOperatorAdmin() throws Exception {
        PortalMenuService service = new PortalMenuService(null, null, null, objectMapper, noOpTransactionManager());
        PortalMenu menu = new PortalMenu();
        menu.setMetadata("{}");
        menu.setChildren(new ArrayList<>());
        menu.setVisibilities(new ArrayList<>());

        Method defaultVisibilities = PortalMenuService.class.getDeclaredMethod("defaultVisibilities", PortalMenu.class);
        defaultVisibilities.setAccessible(true);
        assertTrue(((List<?>) defaultVisibilities.invoke(service, menu)).isEmpty());

        Method isMenuVisible = PortalMenuService.class.getDeclaredMethod(
            "isMenuVisible",
            PortalMenu.class,
            Set.class,
            Set.class,
            String.class
        );
        isMenuVisible.setAccessible(true);

        boolean visible = (boolean) isMenuVisible.invoke(service, menu, Set.of("ROLE_OP_ADMIN"), Set.of(), null);

        assertFalse(visible, "unbound seed menus must stay hidden until roles are bound onsite");
    }

    @Test
    void legacyBusinessConsumptionSeedMenuIsHiddenAfterDataManagementWorkbenchMigration() throws Exception {
        PortalMenuService service = new PortalMenuService(null, null, null, objectMapper, noOpTransactionManager());
        PortalMenu menu = menuWithVisibility(
            100L,
            "{\"key\":\"consumption\",\"sectionKey\":\"services\",\"entryKey\":\"consumption\",\"titleKey\":\"sys.nav.portal.servicesConsumption\"}"
        );
        menu.setPath("services/consumption");
        menu.setChildren(new ArrayList<>());

        Method filterMenu = PortalMenuService.class.getDeclaredMethod(
            "filterMenu",
            PortalMenu.class,
            Set.class,
            Set.class,
            String.class
        );
        filterMenu.setAccessible(true);

        Object filtered = filterMenu.invoke(service, menu, Set.of("ROLE_OP_ADMIN"), Set.of(), null);

        assertEquals(null, filtered, "legacy services/consumption seed menu must be hidden while the route stays compatible");
    }

    @Test
    void seedUpsertedDataManagementWorkbenchChildKeepsParentVisibilityAndRouteComponent() throws Exception {
        PortalMenuRepository menuRepository = mock(PortalMenuRepository.class);
        PortalMenuService service = new PortalMenuService(
            menuRepository,
            null,
            mock(SystemConfigRepository.class),
            objectMapper,
            noOpTransactionManager()
        );
        PortalMenu services = menuWithVisibility(10L, "{\"key\":\"workbench\",\"sectionKey\":\"workbench\"}");
        services.setPath("workbench");
        when(menuRepository.findByParentIdOrderBySortOrderAscIdAsc(10L)).thenReturn(List.of());

        Method ensureChildrenFromSeed = PortalMenuService.class.getDeclaredMethod(
            "ensureChildrenFromSeed",
            PortalMenu.class,
            List.class,
            int.class,
            String.class,
            String.class
        );
        ensureChildrenFromSeed.setAccessible(true);
        ensureChildrenFromSeed.invoke(
            service,
            services,
            List.of(
                menuNode(
                    "data-management",
                    "data-management",
                    "monitor",
                    "sys.nav.portal.workbenchDataManagement",
                    "数据管理工作台",
                    "/workbench/data-management",
                    List.of()
                )
            ),
            1,
            "workbench",
            "workbench"
        );

        ArgumentCaptor<PortalMenu> menuCaptor = ArgumentCaptor.forClass(PortalMenu.class);
        verify(menuRepository).save(menuCaptor.capture());
        PortalMenu consumption = menuCaptor.getValue();

        assertEquals("workbench/data-management", consumption.getPath());
        assertEquals("/pages/workbench/DataManagementWorkbenchPage", consumption.getComponent());
        assertEquals(1, consumption.getVisibilities().size(), "new seed child must inherit onsite parent visibility");
        assertEquals("ROLE_OP_ADMIN", consumption.getVisibilities().get(0).getRoleCode());
    }

    @Test
    void accessDefaultsStaysUnboundAcrossRepeatedSeedSynchronization() throws Exception {
        PortalMenuRepository menuRepository = mock(PortalMenuRepository.class);
        PortalMenuService service = new PortalMenuService(
            menuRepository,
            null,
            mock(SystemConfigRepository.class),
            objectMapper,
            noOpTransactionManager()
        );
        PortalMenu resource = menuWithVisibility(
            20L,
            "{\"key\":\"resource\",\"sectionKey\":\"resource\",\"titleKey\":\"sys.nav.portal.dataIntegration\"}"
        );
        resource.setName("sys.nav.portal.dataIntegration");
        resource.setPath("resource");

        PortalMenu accessDefaults = new PortalMenu();
        accessDefaults.setId(21L);
        accessDefaults.setName("customer.alias.access-defaults");
        accessDefaults.setPath("resource/access-defaults");
        accessDefaults.setMetadata(
            "{\"key\":\"accessDefaults\",\"sectionKey\":\"resource\",\"entryKey\":\"accessDefaults\",\"titleKey\":\"sys.nav.portal.resourceAccessDefaults\"}"
        );
        accessDefaults.setParent(resource);
        accessDefaults.setChildren(new ArrayList<>());
        accessDefaults.setVisibilities(new ArrayList<>());
        PortalMenu sources = menuWithVisibility(
            22L,
            "{\"key\":\"sources\",\"sectionKey\":\"resource\",\"entryKey\":\"sources\"}"
        );
        sources.setName("sys.nav.portal.resourceSources");
        sources.setParent(resource);
        sources.getVisibilities().get(0).setRoleCode("ROLE_SOURCES");
        when(menuRepository.findByParentIdOrderBySortOrderAscIdAsc(20L)).thenReturn(List.of(accessDefaults, sources));

        Method ensureChildrenFromSeed = PortalMenuService.class.getDeclaredMethod(
            "ensureChildrenFromSeed",
            PortalMenu.class,
            List.class,
            int.class,
            String.class,
            String.class
        );
        ensureChildrenFromSeed.setAccessible(true);
        Object defaultsSeed = menuNode(
            "accessDefaults",
            "access-defaults",
            "settings",
            "sys.nav.portal.resourceAccessDefaults",
            "默认策略",
            "/foundation/data-sources/defaults",
            List.of()
        );

        ensureChildrenFromSeed.invoke(service, resource, List.of(defaultsSeed), 1, "resource", "resource");
        ensureChildrenFromSeed.invoke(service, resource, List.of(defaultsSeed), 1, "resource", "resource");

        assertTrue(
            accessDefaults.getVisibilities().isEmpty(),
            "seed sync must not fan out parent or sibling visibility to accessDefaults"
        );
    }

    @Test
    void seedUpsertedDataManagementWorkbenchChildInheritsSiblingVisibilityWhenParentIsUnbound() throws Exception {
        PortalMenuRepository menuRepository = mock(PortalMenuRepository.class);
        PortalMenuService service = new PortalMenuService(
            menuRepository,
            null,
            mock(SystemConfigRepository.class),
            objectMapper,
            noOpTransactionManager()
        );
        PortalMenu services = new PortalMenu();
        services.setId(10L);
        services.setName("sys.nav.portal.workbench");
        services.setPath("workbench");
        services.setMetadata("{\"key\":\"workbench\",\"sectionKey\":\"workbench\"}");
        services.setVisibilities(new ArrayList<>());
        PortalMenu overview = menuWithVisibility(11L, "{\"key\":\"overview\",\"sectionKey\":\"workbench\",\"entryKey\":\"overview\"}");
        overview.setPath("workbench/overview");
        overview.setParent(services);
        overview.getVisibilities().get(0).setRoleCode("ROLE_INST_DATA_OWNER");
        PortalMenu todo = menuWithVisibility(12L, "{\"key\":\"todo\",\"sectionKey\":\"workbench\",\"entryKey\":\"todo\"}");
        todo.setPath("workbench/todo");
        todo.setParent(services);
        todo.getVisibilities().get(0).setRoleCode("ROLE_INST_LEADER");
        when(menuRepository.findByParentIdOrderBySortOrderAscIdAsc(10L)).thenReturn(List.of(overview, todo));

        Method ensureChildrenFromSeed = PortalMenuService.class.getDeclaredMethod(
            "ensureChildrenFromSeed",
            PortalMenu.class,
            List.class,
            int.class,
            String.class,
            String.class
        );
        ensureChildrenFromSeed.setAccessible(true);
        ensureChildrenFromSeed.invoke(
            service,
            services,
            List.of(
                menuNode(
                    "data-management",
                    "data-management",
                    "monitor",
                    "sys.nav.portal.workbenchDataManagement",
                    "数据管理工作台",
                    "/workbench/data-management",
                    List.of()
                )
            ),
            1,
            "workbench",
            "workbench"
        );

        ArgumentCaptor<PortalMenu> menuCaptor = ArgumentCaptor.forClass(PortalMenu.class);
        verify(menuRepository).save(menuCaptor.capture());
        PortalMenu consumption = menuCaptor.getValue();

        assertEquals("workbench/data-management", consumption.getPath());
        assertEquals(
            Set.of("ROLE_INST_DATA_OWNER", "ROLE_INST_LEADER"),
            consumption.getVisibilities().stream().map(PortalMenuVisibility::getRoleCode).collect(java.util.stream.Collectors.toSet())
        );
    }

    @Test
    void seedUpsertedChildDoesNotInheritCustomSiblingVisibility() throws Exception {
        PortalMenuRepository menuRepository = mock(PortalMenuRepository.class);
        PortalMenuService service = new PortalMenuService(
            menuRepository,
            null,
            mock(SystemConfigRepository.class),
            objectMapper,
            noOpTransactionManager()
        );
        PortalMenu services = new PortalMenu();
        services.setId(10L);
        services.setName("sys.nav.portal.workbench");
        services.setPath("workbench");
        services.setMetadata("{\"key\":\"workbench\",\"sectionKey\":\"workbench\"}");
        services.setVisibilities(new ArrayList<>());
        PortalMenu custom = menuWithVisibility(11L, "{\"title\":\"自定义链接\",\"sectionKey\":\"workbench\"}");
        custom.setName("custom.link.example");
        custom.setPath("workbench/link-example");
        custom.setParent(services);
        custom.getVisibilities().get(0).setRoleCode("ROLE_CUSTOM_ONLY");
        when(menuRepository.findByParentIdOrderBySortOrderAscIdAsc(10L)).thenReturn(List.of(custom));

        Method ensureChildrenFromSeed = PortalMenuService.class.getDeclaredMethod(
            "ensureChildrenFromSeed",
            PortalMenu.class,
            List.class,
            int.class,
            String.class,
            String.class
        );
        ensureChildrenFromSeed.setAccessible(true);
        ensureChildrenFromSeed.invoke(
            service,
            services,
            List.of(
                menuNode(
                    "data-management",
                    "data-management",
                    "monitor",
                    "sys.nav.portal.workbenchDataManagement",
                    "数据管理工作台",
                    "/workbench/data-management",
                    List.of()
                )
            ),
            1,
            "workbench",
            "workbench"
        );

        ArgumentCaptor<PortalMenu> menuCaptor = ArgumentCaptor.forClass(PortalMenu.class);
        verify(menuRepository).save(menuCaptor.capture());

        assertTrue(menuCaptor.getValue().getVisibilities().isEmpty());
    }

    @Test
    void seedHashMismatchDoesNotResetExistingMenuBindings() throws Exception {
        PortalMenuRepository menuRepository = mock(PortalMenuRepository.class);
        PortalMenuVisibilityRepository visibilityRepository = mock(PortalMenuVisibilityRepository.class);
        SystemConfigRepository configRepository = mock(SystemConfigRepository.class);
        PortalMenuService service = new PortalMenuService(
            menuRepository,
            visibilityRepository,
            configRepository,
            objectMapper,
            noOpTransactionManager()
        );
        SystemConfig config = new SystemConfig();
        config.setKey("portal.menu.seed.hash");
        config.setValue("old-seed-hash");
        PortalMenu services = menuWithVisibility(10L, "{\"key\":\"services\",\"sectionKey\":\"services\"}");
        services.setPath("services");
        services.setChildren(new ArrayList<>());
        when(configRepository.findByKey("portal.menu.seed.hash")).thenReturn(Optional.of(config));
        when(menuRepository.findByDeletedFalseAndParentIsNullOrderBySortOrderAscIdAsc()).thenReturn(List.of(services));
        when(menuRepository.findByParentIdOrderBySortOrderAscIdAsc(10L)).thenReturn(List.of());
        when(menuRepository.findAll()).thenReturn(List.of(services));

        Method ensureSeedMenus = PortalMenuService.class.getDeclaredMethod("ensureSeedMenus");
        ensureSeedMenus.setAccessible(true);
        ensureSeedMenus.invoke(service);

        verify(visibilityRepository, never()).deleteAllInBatch();
        verify(menuRepository, never()).deleteAllInBatch();
    }

    @Test
    void freshInstallMigrationClearsLegacySeedVisibilityBindingsBeforeSeedHashIsStored() throws Exception {
        ClassPathResource master = new ClassPathResource("config/liquibase/master.xml");
        String masterXml = master.getContentAsString(StandardCharsets.UTF_8);
        assertTrue(masterXml.contains("20260519-01_portal_menu_seed_no_default_roles.xml"));

        ClassPathResource cleanup = new ClassPathResource(
            "config/liquibase/changelog/20260519-01_portal_menu_seed_no_default_roles.xml"
        );
        assertTrue(cleanup.exists(), "fresh-install cleanup changelog must exist");

        String cleanupXml = cleanup.getContentAsString(StandardCharsets.UTF_8);
        assertTrue(cleanupXml.contains("DELETE FROM portal_menu_visibility"));
        assertTrue(cleanupXml.contains("portal.menu.seed.hash"));
    }

    @Test
    void clearSeedMenuRoleBindingsRemovesExistingVisibilityOnlyForSeedManagedMenus() {
        PortalMenuRepository menuRepository = mock(PortalMenuRepository.class);
        PortalMenuVisibilityRepository visibilityRepository = mock(PortalMenuVisibilityRepository.class);
        PortalMenuService service = new PortalMenuService(
            menuRepository,
            visibilityRepository,
            mock(SystemConfigRepository.class),
            objectMapper,
            noOpTransactionManager()
        );
        PortalMenu seedMenu = menuWithVisibility(1L, "{\"key\":\"workbench\",\"sectionKey\":\"workbench\"}");
        PortalMenu customMenu = menuWithVisibility(2L, "{\"key\":\"custom\",\"sectionKey\":\"custom\"}");
        PortalMenuVisibility seedVisibility = seedMenu.getVisibilities().get(0);
        PortalMenuVisibility customVisibility = customMenu.getVisibilities().get(0);
        when(menuRepository.findAll()).thenReturn(List.of(seedMenu, customMenu));

        service.clearSeedMenuRoleBindings();

        assertTrue(seedMenu.getVisibilities().isEmpty(), "seed menu bindings must be removed for onsite binding");
        assertFalse(customMenu.getVisibilities().isEmpty(), "custom menu bindings must not be removed by seed cleanup");
        verify(visibilityRepository).delete(seedVisibility);
        verify(visibilityRepository, never()).delete(customVisibility);
        verify(menuRepository).flush();
    }

    private Object menuNode(
        String key,
        String path,
        String icon,
        String titleKey,
        String title,
        String externalLink,
        List<?> children
    ) throws Exception {
        Class<?> menuNodeType = Class.forName("com.yuzhi.dts.admin.service.PortalMenuService$MenuNode");
        Constructor<?> constructor = menuNodeType.getDeclaredConstructor(
            String.class,
            String.class,
            String.class,
            String.class,
            String.class,
            String.class,
            List.class
        );
        constructor.setAccessible(true);
        return constructor.newInstance(key, path, icon, titleKey, title, externalLink, children);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOfMaps(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return (List<Map<String, Object>>) (List<?>) list;
    }

    private boolean containsTitleKey(List<Map<String, Object>> nodes, String titleKey) {
        for (Map<String, Object> node : nodes) {
            if (titleKey.equals(node.get("titleKey"))) {
                return true;
            }
            if (containsTitleKey(listOfMaps(node.get("children")), titleKey)) {
                return true;
            }
        }
        return false;
    }

    private String sqlBlock(String sql, String startMarker, String endMarker) {
        int start = sql.indexOf(startMarker);
        int end = sql.indexOf(endMarker, start + startMarker.length());
        assertTrue(start >= 0, () -> "missing SQL contract marker: " + startMarker);
        assertTrue(end > start, () -> "missing SQL contract marker: " + endMarker);
        return sql.substring(start, end);
    }

    private PortalMenu menuWithVisibility(Long id, String metadata) {
        PortalMenu menu = new PortalMenu();
        menu.setId(id);
        menu.setName("menu-" + id);
        menu.setPath("menu-" + id);
        menu.setMetadata(metadata);
        PortalMenuVisibility visibility = new PortalMenuVisibility();
        visibility.setId(id);
        visibility.setRoleCode("ROLE_OP_ADMIN");
        menu.addVisibility(visibility);
        return menu;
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
