package com.yuzhi.dts.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.admin.config.MdmGatewayProperties;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAdminClient;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAuthService;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class OrganizationServiceShortNameTest {

    @Test
    void createAndUpdatePersistAndClearShortName() {
        OrganizationRepository repository = mock(OrganizationRepository.class);
        AdminKeycloakUserRepository users = mock(AdminKeycloakUserRepository.class);
        OrganizationNode root = new OrganizationNode();
        root.setId(1L);
        root.setName("中国航天某研究院");
        root.setRoot(true);
        when(repository.findById(1L)).thenReturn(Optional.of(root));
        when(repository.save(any(OrganizationNode.class))).thenAnswer(inv -> {
            OrganizationNode saved = inv.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(2L);
            }
            return saved;
        });

        OrganizationService service = buildService(repository, users);

        OrganizationNode created = service.create("质量安全与综合管理部", "  质管部  ", 1L, "desc", false);
        assertThat(created.getShortName()).isEqualTo("质管部");

        when(repository.findById(2L)).thenReturn(Optional.of(created));

        OrganizationNode preservedByLegacyUpdate = service
            .update(2L, "质量安全与综合管理部", "updated desc", 1L, false)
            .orElseThrow();
        assertThat(preservedByLegacyUpdate.getShortName()).isEqualTo("质管部");

        OrganizationNode updated = service
            .update(2L, "质量安全与综合管理部", " 质量部 ", "updated desc", 1L, false)
            .orElseThrow();
        assertThat(updated.getShortName()).isEqualTo("质量部");

        OrganizationNode cleared = service
            .update(2L, "质量安全与综合管理部", "   ", "updated desc", 1L, false)
            .orElseThrow();
        assertThat(cleared.getShortName()).isNull();
    }

    @Test
    void syncFromMdmPopulatesBlankShortNameWithoutOverwritingExistingValue() {
        OrganizationRepository repository = mock(OrganizationRepository.class);
        AdminKeycloakUserRepository users = mock(AdminKeycloakUserRepository.class);

        OrganizationNode existing = new OrganizationNode();
        existing.setId(10L);
        existing.setDeptCode("D001");
        existing.setName("旧部门名称");
        existing.setShortName("人工简称");

        OrganizationNode blankExisting = new OrganizationNode();
        blankExisting.setId(11L);
        blankExisting.setDeptCode("D002");
        blankExisting.setName("空简称部门");
        blankExisting.setShortName("   ");

        List<OrganizationNode> savedNodes = new java.util.ArrayList<>();
        when(repository.findAll()).thenReturn(List.of(existing, blankExisting));
        when(repository.findFirstByDeptCodeIgnoreCase("D003")).thenReturn(Optional.empty());
        when(repository.save(any(OrganizationNode.class))).thenAnswer(inv -> {
            OrganizationNode saved = inv.getArgument(0);
            savedNodes.add(saved);
            return saved;
        });

        OrganizationService service = buildService(repository, users);

        int changed = service.syncFromMdm(
            List.of(
                new OrganizationService.MdmOrgRecord("D001", "ORG1", null, "质量安全与综合管理部", "院端长简称", "1", "1", "DEPT"),
                new OrganizationService.MdmOrgRecord("D002", "ORG1", null, "财务与资产管理部", " 财务部 ", "1", "2", "DEPT"),
                new OrganizationService.MdmOrgRecord("D003", "ORG1", null, "科研生产综合管理部", " 科研部 ", "1", "3", "DEPT")
            )
        );

        OrganizationNode created = savedNodes.stream().filter(n -> "D003".equals(n.getDeptCode())).findFirst().orElseThrow();
        assertThat(changed).isGreaterThanOrEqualTo(3);
        assertThat(existing.getName()).isEqualTo("质量安全与综合管理部");
        assertThat(existing.getShortName()).isEqualTo("人工简称");
        assertThat(blankExisting.getShortName()).isEqualTo("财务部");
        assertThat(created.getShortName()).isEqualTo("科研部");
    }

    @Test
    void syncFromMdmDoesNotClearExistingShortNameWhenUpstreamSendsBlank() {
        OrganizationRepository repository = mock(OrganizationRepository.class);
        AdminKeycloakUserRepository users = mock(AdminKeycloakUserRepository.class);

        OrganizationNode existing = new OrganizationNode();
        existing.setId(10L);
        existing.setDeptCode("D001");
        existing.setName("质量安全与综合管理部");
        existing.setShortName("质管部");

        when(repository.findAll()).thenReturn(List.of(existing));
        when(repository.save(any(OrganizationNode.class))).thenAnswer(inv -> inv.getArgument(0));

        OrganizationService service = buildService(repository, users);
        service.syncFromMdm(
            List.of(new OrganizationService.MdmOrgRecord("D001", "ORG1", null, "质量安全与综合管理部", "", "1", "1", "DEPT"))
        );

        assertThat(existing.getShortName()).isEqualTo("质管部");
    }

    private OrganizationService buildService(OrganizationRepository repository, AdminKeycloakUserRepository users) {
        return new OrganizationService(
            repository,
            users,
            mock(KeycloakAdminClient.class),
            mock(KeycloakAuthService.class),
            "",
            "",
            false,
            "",
            "",
            "",
            "",
            new MdmGatewayProperties()
        );
    }
}
