package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.yuzhi.dts.platform.domain.catalog.CatalogDomain;
import com.yuzhi.dts.platform.domain.catalog.CatalogDomainLifecycleStatus;
import com.yuzhi.dts.platform.repository.catalog.CatalogDomainRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.audit.AuditForwarderService;
import com.yuzhi.dts.platform.service.audit.PlatformHttpAuditCatalog;
import com.yuzhi.dts.platform.service.catalog.CatalogDomainVisibilityService;
import com.yuzhi.dts.platform.service.mdm.ProjectArchiveMdmClient;
import com.yuzhi.dts.platform.service.mdm.ProjectArchiveMdmClient.Scope;
import com.yuzhi.dts.platform.web.rest.errors.ExceptionTranslator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ProjectArchiveObjectResourceTest {

    private static final String PATH = "/api/master-data/object-definitions/project-archive";
    private static final String ACTOR = "9d3920a9-26f4-4115-8055-6975ac745de9";
    private static final String PROJECT_CODE = "Domain_Prj";
    private final CatalogDomainRepository domains = mock(CatalogDomainRepository.class);
    private final CatalogDomainVisibilityService visibility = mock(CatalogDomainVisibilityService.class);
    private final ProjectArchiveMdmClient client = mock(ProjectArchiveMdmClient.class);
    private AnnotationConfigApplicationContext context;
    private ProjectArchiveObjectResource resource;
    private MockMvc mvc;

    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    @BeforeEach
    void setup() {
        context = new AnnotationConfigApplicationContext();
        context.registerBean(CatalogDomainRepository.class, () -> domains);
        context.registerBean(CatalogDomainVisibilityService.class, () -> visibility);
        context.registerBean(ProjectArchiveMdmClient.class, () -> client);
        context.register(MethodSecurity.class, ProjectArchiveObjectResource.class);
        context.refresh();
        resource = context.getBean(ProjectArchiveObjectResource.class);
        mvc = MockMvcBuilders.standaloneSetup(resource).setControllerAdvice(new ExceptionTranslator(new MockEnvironment())).build();
    }

    @AfterEach
    void close() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    @Test
    void derivesOwnerAbilitiesAndIdentityFromTheTrustedSession() throws Exception {
        authenticate(AuthoritiesConstants.INST_DATA_OWNER, ACTOR);
        CatalogDomain domain = givenVisibleProjectDomain();
        when(visibility.canMaintain(domain)).thenReturn(true);
        var response = JsonNodeFactory.instance.objectNode().put("objectCode", "PROJECT_ARCHIVE").put("actorId", ACTOR);
        response.putObject("permissions").put("edit", true).put("review", false).put("publish", true);
        when(client.call(HttpMethod.GET, "", new Scope(domain.getId(), ACTOR, "READ,EDIT,PUBLISH", null, null, false), null)).thenReturn(response);
        mvc.perform(get(PATH).header("X-DTS-MDM-Actor", "spoofed").header("X-DTS-MDM-Access", "REVIEW"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value(200))
            .andExpect(jsonPath("$.data.actorId").value(ACTOR))
            .andExpect(jsonPath("$.data.permissions.edit").value(true))
            .andExpect(jsonPath("$.data.permissions.review").value(false))
            .andExpect(jsonPath("$.data.permissions.publish").value(true));
    }

    @Test
    void ownerWithoutDomainMaintenanceAndOtherRolesCannotCreateDrafts() {
        authenticate(AuthoritiesConstants.INST_DATA_OWNER, ACTOR);
        givenVisibleProjectDomain();
        assertThatThrownBy(resource::template).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> resource.create(JsonNodeFactory.instance.objectNode())).isInstanceOf(AccessDeniedException.class);
        authenticate(AuthoritiesConstants.EMPLOYEE, ACTOR);
        assertThatThrownBy(resource::catalogue).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(client);
    }

    @Test
    void inactiveAmbiguousAndHiddenProjectDomainsAreUnavailableToTheGateway() throws Exception {
        authenticate(AuthoritiesConstants.INST_LEADER, ACTOR);
        CatalogDomain domain = givenVisibleProjectDomain();
        when(visibility.findVisibleById(domain.getId())).thenReturn(Optional.empty());
        mvc.perform(get(PATH)).andExpect(status().isForbidden());
        when(domains.findIdsByNormalizedCode(PROJECT_CODE)).thenReturn(List.of(domain.getId(), UUID.randomUUID()));
        mvc.perform(get(PATH)).andExpect(status().isForbidden());
        when(domains.findIdsByNormalizedCode(PROJECT_CODE)).thenReturn(List.of(domain.getId()));
        when(visibility.findVisibleById(domain.getId())).thenReturn(Optional.of(domain));
        domain.setLifecycleStatus(CatalogDomainLifecycleStatus.ARCHIVED);
        mvc.perform(get(PATH)).andExpect(status().isForbidden());
        verifyNoInteractions(client);
    }

    @Test
    void reviewerCanApproveButCannotPublish() throws Exception {
        authenticate(AuthoritiesConstants.INST_LEADER, ACTOR);
        CatalogDomain domain = givenVisibleProjectDomain();
        when(client.call(eq(HttpMethod.POST), eq("/versions/2/approve"),
            eq(new Scope(domain.getId(), ACTOR, "READ,REVIEW", null, null, false)), any()))
            .thenReturn(JsonNodeFactory.instance.objectNode().put("state", "APPROVED"));
        mvc.perform(post(PATH + "/versions/2/approve").contentType(MediaType.APPLICATION_JSON).content("{\"revision\":1}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("APPROVED"));
        mvc.perform(post(PATH + "/versions/2/publish").contentType(MediaType.APPLICATION_JSON).content("{\"revision\":1}"))
            .andExpect(status().isForbidden());
    }

    @Test
    void sessionWithoutDirectoryIdentityCannotEnterTheWorkflow() throws Exception {
        authenticate(AuthoritiesConstants.INST_DATA_OWNER, null);
        givenVisibleProjectDomain();
        mvc.perform(get(PATH)).andExpect(status().isForbidden());
        verifyNoInteractions(client);
    }

    @ParameterizedTest
    @CsvSource({
        "GET, '', DEFINITION_VIEW, QUERY,",
        "GET, /template, TEMPLATE_VIEW, QUERY,",
        "POST, /versions, DRAFT_CREATE, CREATE,",
        "PUT, /versions/3, DRAFT_UPDATE, UPDATE, 3",
        "POST, /versions/3/submit, SUBMIT, UPDATE, 3",
        "POST, /versions/3/approve, APPROVE, APPROVE, 3",
        "POST, /versions/3/reject, REJECT, REJECT, 3",
        "POST, /versions/3/publish, PUBLISH, PUBLISH, 3"
    })
    void givesProjectObjectActionsTheirOwnAuditableOperation(String method, String path, String code, String kind, String version) {
        var event = new AuditForwarderService.PendingAuditEvent();
        assertThat(PlatformHttpAuditCatalog.apply(method, PATH + path, event)).isTrue();
        assertThat(event.metadata).containsEntry("actionCode", "PLATFORM_MDM_PROJECT_" + code);
        assertThat(event.module).isEqualTo("governance.master-data");
        assertThat(event.operationType).isEqualTo(kind);
        assertThat(event.resourceType).isEqualTo("mdm.project-archive-definition");
        assertThat(event.resourceId).isEqualTo(version);
    }

    private CatalogDomain givenVisibleProjectDomain() {
        var domain = new CatalogDomain();
        domain.setId(UUID.randomUUID());
        domain.setCode("Domain_Prj");
        domain.setLifecycleStatus(CatalogDomainLifecycleStatus.ACTIVE);
        when(domains.findIdsByNormalizedCode(PROJECT_CODE)).thenReturn(List.of(domain.getId()));
        when(visibility.findVisibleById(domain.getId())).thenReturn(Optional.of(domain));
        return domain;
    }

    private void authenticate(String role, String directoryId) {
        List<GrantedAuthority> roles = List.of(new SimpleGrantedAuthority(role));
        Map<String, Object> attributes = directoryId == null
            ? Map.of("sub", "project-user")
            : Map.of("sub", "project-user", "directory_user_id", directoryId);
        var principal = new DefaultOAuth2AuthenticatedPrincipal(attributes, roles);
        var accessToken = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "token", null, null);
        SecurityContextHolder.getContext().setAuthentication(new BearerTokenAuthentication(principal, accessToken, roles));
    }
}
