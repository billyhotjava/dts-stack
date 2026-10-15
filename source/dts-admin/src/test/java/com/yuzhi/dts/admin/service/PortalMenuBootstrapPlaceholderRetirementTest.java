package com.yuzhi.dts.admin.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.PortalMenu;
import com.yuzhi.dts.admin.repository.PortalMenuRepository;
import com.yuzhi.dts.admin.repository.SystemConfigRepository;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * S10DC-163：Liquibase 20260922_01 写入的只含 titleKey 的占位菜单必须在种子维护时下线，
 * 否则会以原始 titleKey（如 sys.nav.portal.governanceQualityRules）和未注册路由出现在“数据治理”下。
 */
class PortalMenuBootstrapPlaceholderRetirementTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void retiresTitleKeyOnlyBootstrapPlaceholdersButKeepsSeedAndCustomMenus() throws Exception {
        PortalMenuRepository repository = mock(PortalMenuRepository.class);
        PortalMenuService service = new PortalMenuService(
            repository,
            null,
            mock(SystemConfigRepository.class),
            objectMapper,
            noOpTransactionManager()
        );

        PortalMenu governance = menu(3L, "sys.nav.portal.governanceOperations", "governance", "{\"key\":\"governance\",\"sectionKey\":\"governance\"}", "system");
        PortalMenu seeded = menu(
            1069L,
            "sys.nav.portal.governanceQualityRules",
            "governance/quality-rules",
            "{\"key\":\"qualityRules\",\"sectionKey\":\"governance\",\"entryKey\":\"qualityRules\",\"titleKey\":\"sys.nav.portal.governanceQualityRules\",\"title\":\"质量管控\"}",
            "system"
        );
        PortalMenu placeholderRules = menu(
            90016L,
            "sys.nav.portal.governanceQualityRules",
            "qualityRules",
            "{\"titleKey\":\"sys.nav.portal.governanceQualityRules\"}",
            PortalMenuService.BOOTSTRAP_PLACEHOLDER_ACTOR
        );
        PortalMenu placeholderClassification = menu(
            90015L,
            "sys.nav.portal.governanceClassification",
            "classification",
            "{\"titleKey\":\"sys.nav.portal.governanceClassification\"}",
            PortalMenuService.BOOTSTRAP_PLACEHOLDER_ACTOR
        );
        // 已被种子维护补齐 key 的 bootstrap 行属于正式菜单，不得下线。
        PortalMenu adoptedBootstrapRow = menu(
            90004L,
            "sys.nav.portal.governanceOperations",
            "governance",
            "{\"key\":\"governance\",\"sectionKey\":\"governance\",\"titleKey\":\"sys.nav.portal.governanceOperations\"}",
            PortalMenuService.BOOTSTRAP_PLACEHOLDER_ACTOR
        );
        // 管理员自建、只有 titleKey 的菜单不是 bootstrap 产物，不得误伤。
        PortalMenu customMenu = menu(5001L, "custom.report", "custom/report", "{\"titleKey\":\"custom.report\"}", "admin");
        for (PortalMenu child : List.of(seeded, placeholderRules, placeholderClassification)) {
            child.setParent(governance);
        }
        when(repository.findAll()).thenReturn(
            new ArrayList<>(List.of(governance, seeded, placeholderRules, placeholderClassification, adoptedBootstrapRow, customMenu))
        );

        Method retire = PortalMenuService.class.getDeclaredMethod("retireBootstrapPlaceholderMenus");
        retire.setAccessible(true);
        retire.invoke(service);

        assertTrue(placeholderRules.isDeleted(), "质量管控占位行必须下线");
        assertTrue(placeholderClassification.isDeleted(), "分级分类占位行必须下线");
        assertFalse(seeded.isDeleted(), "种子生成的正式菜单必须保留");
        assertFalse(governance.isDeleted(), "数据治理根菜单必须保留");
        assertFalse(adoptedBootstrapRow.isDeleted(), "已带 key 的 bootstrap 行必须保留");
        assertFalse(customMenu.isDeleted(), "非 bootstrap 写入的自定义菜单必须保留");
        verify(repository).save(placeholderRules);
        verify(repository).save(placeholderClassification);
        verify(repository).flush();

        // 幂等：已下线的占位行不再重复写库。
        PortalMenuRepository secondRepository = mock(PortalMenuRepository.class);
        PortalMenuService secondService = new PortalMenuService(
            secondRepository,
            null,
            mock(SystemConfigRepository.class),
            objectMapper,
            noOpTransactionManager()
        );
        when(secondRepository.findAll()).thenReturn(new ArrayList<>(List.of(governance, seeded, placeholderRules, placeholderClassification)));
        retire.invoke(secondService);
        verify(secondRepository, never()).save(any(PortalMenu.class));
        verify(secondRepository, never()).flush();
    }

    private static PortalMenu menu(Long id, String name, String path, String metadata, String createdBy) {
        PortalMenu menu = new PortalMenu();
        menu.setId(id);
        menu.setName(name);
        menu.setPath(path);
        menu.setMetadata(metadata);
        menu.setDeleted(false);
        menu.setCreatedBy(createdBy);
        menu.setChildren(new ArrayList<>());
        menu.setVisibilities(new ArrayList<>());
        return menu;
    }

    private static PlatformTransactionManager noOpTransactionManager() {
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
