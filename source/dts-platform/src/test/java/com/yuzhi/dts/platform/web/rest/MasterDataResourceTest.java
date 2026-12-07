package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.PlatformOutboundAdminProperties;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayException;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayTransport;
import com.yuzhi.dts.platform.service.audit.AuditForwarderService.PendingAuditEvent;
import com.yuzhi.dts.platform.service.audit.PlatformHttpAuditCatalog;
import com.yuzhi.dts.platform.web.rest.MasterDataResource.Organization;
import com.yuzhi.dts.platform.web.rest.MasterDataResource.PeoplePage;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

class MasterDataResourceTest {

    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    private final AdminGatewayTransport transport = mock(AdminGatewayTransport.class);
    private final PlatformOutboundAdminProperties adminProperties = new PlatformOutboundAdminProperties();
    private AnnotationConfigApplicationContext context;
    private MasterDataResource resource;

    @BeforeEach
    void setup() {
        context = new AnnotationConfigApplicationContext();
        context.registerBean(AdminGatewayTransport.class, () -> transport);
        context.registerBean(PlatformOutboundAdminProperties.class, () -> adminProperties);
        context.register(MethodSecurity.class, MasterDataResource.class);
        context.refresh();
        resource = context.getBean(MasterDataResource.class);
    }

    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_ADMIN", "ROLE_OP_ADMIN", "ROLE_INST_DATA_OWNER", "ROLE_INST_LEADER"})
    void institutionalRolesCanReadOrganizations(String role) {
        authenticate(role);
        var organizations = List.of(new Organization("1", null, null, "研究所", true));
        when(transport.currentDirectory(eq("/platform/directory/master-data/organizations"), any())).thenReturn(organizations);
        assertThat(resource.organizations(false).getData()).isEqualTo(organizations);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_EMPLOYEE", "ROLE_DEPT_DATA_OWNER", "ROLE_DEPT_LEADER", "ROLE_SYS_ADMIN", "ROLE_SERVICE_INTERNAL"})
    void rolesOutsideTheInstitutionalScopeCannotReadEitherEndpoint(String role) {
        authenticate(role);
        assertThatThrownBy(() -> resource.organizations(false)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> resource.people("", null, 0, 10, false)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(transport);
    }

    @Test
    void sendsLiteralSearchAndPagingAndPreservesAnEmptyResult() {
        authenticate("ROLE_INST_DATA_OWNER");
        var empty = new PeoplePage(List.of(), 0);
        when(transport.currentDirectory(
            eq("/platform/directory/master-data/people?keyword=%E7%94%B2%26%2B&orgId=45&page=1&size=20"), any()
        )).thenReturn(empty);
        assertThat(resource.people(" 甲&+ ", 45L, 1, 20, false).getData()).isEqualTo(empty);
    }

    @Test
    void forwardsTheReferenceFilterAlongsideSearchAndPaging() {
        authenticate("ROLE_INST_DATA_OWNER");
        var selectable = List.of(new Organization("2", "1", "DTS-ORG", "可引用部门", true));
        var empty = new PeoplePage(List.of(), 0);
        when(transport.currentDirectory(eq("/platform/directory/master-data/organizations?referenceOnly=true"), any())).thenReturn(selectable);
        when(transport.currentDirectory(
            eq("/platform/directory/master-data/people?keyword=%E7%94%B2%26%2B&orgId=45&page=1&size=20&referenceOnly=true"), any()
        )).thenReturn(empty);
        assertThat(resource.organizations(true).getData()).isEqualTo(selectable);
        assertThat(resource.people(" 甲&+ ", 45L, 1, 20, true).getData()).isEqualTo(empty);
    }

    @Test
    void reportsUpstreamFailureInsteadOfReturningAnEmptyDirectory() {
        authenticate("ROLE_OP_ADMIN");
        var unavailable = new AdminGatewayException("upstream failure");
        when(transport.currentDirectory(any(), any())).thenThrow(unavailable);
        assertThatThrownBy(() -> resource.organizations(false)).isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
            assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(ex.getCause()).isSameAs(unavailable);
        });
    }

    @Test
    void honorsDisabledAdminGateway() {
        authenticate("ROLE_OP_ADMIN");
        adminProperties.setEnabled(false);
        assertThatThrownBy(() -> resource.organizations(false)).isInstanceOfSatisfying(ResponseStatusException.class, ex ->
            assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
        );
        verifyNoInteractions(transport);
    }

    @ParameterizedTest
    @CsvSource({
        "organizations, PLATFORM_MASTER_DATA_ORGANIZATIONS, directory.organization",
        "people, PLATFORM_MASTER_DATA_PEOPLE, directory.user"
    })
    void directoryReadsAreAuditedUnderMasterData(String endpoint, String action, String resourceType) {
        var event = new PendingAuditEvent();
        assertThat(PlatformHttpAuditCatalog.apply("GET", "/api/master-data/" + endpoint, event)).isTrue();
        assertThat(event.metadata).containsEntry("actionCode", action);
        assertThat(event.module).isEqualTo("governance.master-data");
        assertThat(event.resourceType).isEqualTo(resourceType);
    }

    private void authenticate(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            "reader", null, AuthorityUtils.createAuthorityList(role)
        ));
    }
}
