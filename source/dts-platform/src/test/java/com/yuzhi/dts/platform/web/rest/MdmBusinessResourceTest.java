package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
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
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.ClassificationUtils;
import com.yuzhi.dts.platform.security.CurrentUserDeptResolver;
import com.yuzhi.dts.platform.service.audit.AuditForwarderService;
import com.yuzhi.dts.platform.service.audit.PlatformHttpAuditCatalog;
import com.yuzhi.dts.platform.service.catalog.CatalogDomainVisibilityService;
import com.yuzhi.dts.platform.service.mdm.MdmDirectoryReferences;
import com.yuzhi.dts.platform.service.mdm.MdmBusinessClient;
import com.yuzhi.dts.platform.service.mdm.MdmBusinessClient.Scope;
import com.yuzhi.dts.platform.web.rest.errors.ExceptionTranslator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MdmBusinessResourceTest {

    private static final String BASE = "/api/master-data/business-domains";
    private static final UUID FINANCE_ID = UUID.fromString("1f8d7451-013b-4f0e-b026-05dcef556ae1");
    private static final UUID PROJECT_ID = UUID.fromString("cf6d454f-013b-4f0e-b026-05dcef556ae2");
    private static final UUID RECORD_ID = UUID.fromString("ae9359a9-06fb-4d98-b5f3-cedb96cac1e0");
    private static final String ACTOR = "directory-stable-user";
    private static final String FINANCE_PATH = BASE + "/" + FINANCE_ID + "/objects/COST_CENTER";

    private final CatalogDomainVisibilityService visibility = mock(CatalogDomainVisibilityService.class);
    private final CurrentUserDeptResolver departments = mock(CurrentUserDeptResolver.class);
    private final MdmBusinessClient client = mock(MdmBusinessClient.class);
    private final ClassificationUtils classification = new ClassificationUtils(new MockEnvironment());
    private final MdmDirectoryReferences references = mock(MdmDirectoryReferences.class);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.standaloneSetup(new MdmBusinessResource(visibility, classification, departments, client, references))
            .setControllerAdvice(new ExceptionTranslator(new MockEnvironment()))
            .build();
        when(departments.resolveCurrentUserDept()).thenReturn(Optional.of("DTS-FIN"));
    }

    @AfterEach
    void clearActor() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void listsAllVisibleActiveDomainsIncludingTheLegacyOnesWithoutCode() throws Exception {
        var finance = domain(FINANCE_ID, null, "财务域", CatalogDomainLifecycleStatus.ACTIVE);
        var project = domain(PROJECT_ID, "Domain_Prj", "项目域", CatalogDomainLifecycleStatus.ACTIVE);
        var archived = domain(UUID.randomUUID(), "ARCHIVED", "归档域", CatalogDomainLifecycleStatus.ARCHIVED);
        when(visibility.findAllVisible()).thenReturn(List.of(finance, archived, project));
        when(visibility.canMaintain(finance)).thenReturn(true);
        authenticate(AuthoritiesConstants.INST_DATA_OWNER, "ROLE_SECRET");

        mvc.perform(get(BASE)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(2))
            .andExpect(jsonPath("$.data[0].id").value(FINANCE_ID.toString()))
            .andExpect(jsonPath("$.data[0].permissions.edit").value(true))
            .andExpect(jsonPath("$.data[0].recordPermissions.edit").value(true))
            .andExpect(jsonPath("$.data[0].actorId").value(ACTOR))
            .andExpect(jsonPath("$.data[0].maxDataLevel").value("SECRET"))
            .andExpect(jsonPath("$.data[1].code").value("Domain_Prj"))
            .andExpect(jsonPath("$.data[1].permissions.edit").value(false));
    }

    @Test
    void forwardsVerifiedUuidDepartmentAndClearanceOnRecordRead() throws Exception {
        var finance = domain(FINANCE_ID, null, "财务域", CatalogDomainLifecycleStatus.ACTIVE);
        when(visibility.findVisibleById(FINANCE_ID)).thenReturn(Optional.of(finance));
        authenticate(AuthoritiesConstants.ADMIN, "ROLE_INTERNAL");
        Scope expected = new Scope(FINANCE_ID, ACTOR, "READ", "INTERNAL", "DTS-FIN", false);
        when(client.callBusiness(eq(HttpMethod.GET), eq("/COST_CENTER/records"), eq(expected), isNull(),
            eq(Map.of("page", 0, "size", 20, "keyword", ""))))
            .thenReturn(JsonNodeFactory.instance.objectNode().put("total", 0));

        mvc.perform(get(FINANCE_PATH + "/records")
            .header("X-DTS-MDM-Domain-Id", PROJECT_ID.toString())
            .header("X-DTS-MDM-Actor", "spoofed")
            .header("X-DTS-MDM-Access", "EDIT,PUBLISH")
            .header("X-DTS-MDM-Max-Data-Level", "CONFIDENTIAL")
            .header("X-Active-Dept", "DTS-OTHER")
            .header("X-DTS-MDM-Institute-Wide", "true"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(0));
    }

    @Test
    void registersWithoutDomainCodeAndDoesNotTrustAClientSuppliedCode() throws Exception {
        var finance = domain(FINANCE_ID, null, "财务域", CatalogDomainLifecycleStatus.ACTIVE);
        when(visibility.findVisibleById(FINANCE_ID)).thenReturn(Optional.of(finance));
        when(visibility.canMaintain(finance)).thenReturn(true);
        authenticate(AuthoritiesConstants.INST_DATA_OWNER);
        Scope scope = new Scope(FINANCE_ID, ACTOR, "READ,MODEL_EDIT,MODEL_PUBLISH,RECORD_EDIT,RECORD_PUBLISH", "PUBLIC", null, false);
        when(client.callBusiness(eq(HttpMethod.POST), eq(""), eq(scope),
            argThat(body -> body instanceof MdmBusinessResource.InternalRegistration registration && registration.domainCode() == null)))
            .thenReturn(JsonNodeFactory.instance.objectNode().put("version", 1));
        mvc.perform(post(BASE + "/" + FINANCE_ID + "/objects").contentType(MediaType.APPLICATION_JSON)
            .content("{\"objectCode\":\"COST_CENTER\",\"domainCode\":\"OTHER\",\"definition\":{}}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(1));
    }

    @Test
    void earlyRejectsHiddenDomainsAndWritesWithoutExplicitClearance() throws Exception {
        var finance = domain(FINANCE_ID, "FINANCE", "财务域", CatalogDomainLifecycleStatus.ACTIVE);
        when(visibility.findVisibleById(PROJECT_ID)).thenReturn(Optional.empty());
        when(visibility.findVisibleById(FINANCE_ID)).thenReturn(Optional.of(finance));
        when(visibility.canMaintain(finance)).thenReturn(true);
        authenticate(AuthoritiesConstants.INST_DATA_OWNER);

        mvc.perform(get(BASE + "/" + PROJECT_ID + "/objects")).andExpect(status().isForbidden());
        mvc.perform(post(FINANCE_PATH + "/records").contentType(MediaType.APPLICATION_JSON)
            .content("{\"values\":{},\"classification\":\"INTERNAL\",\"requestId\":\"" + RECORD_ID + "\"}"))
            .andExpect(status().isForbidden());
        verifyNoInteractions(client, references);
    }

    @Test
    void allowsRevisionOfARejectedFirstRecordWithoutAnEffectiveBaseVersion() throws Exception {
        var finance = domain(FINANCE_ID, "FINANCE", "财务域", CatalogDomainLifecycleStatus.ACTIVE);
        when(visibility.findVisibleById(FINANCE_ID)).thenReturn(Optional.of(finance));
        when(visibility.canMaintain(finance)).thenReturn(true);
        authenticate(AuthoritiesConstants.INST_DATA_OWNER, "ROLE_INTERNAL");
        Scope scope = new Scope(FINANCE_ID, ACTOR, "READ,MODEL_EDIT,MODEL_PUBLISH,RECORD_EDIT,RECORD_PUBLISH", "INTERNAL", "DTS-FIN", true);
        var definition = JsonNodeFactory.instance.objectNode().put("currentVersion", 1);
        when(client.callBusiness(HttpMethod.GET, "/COST_CENTER/definition", scope, null)).thenReturn(definition);
        when(client.callBusiness(eq(HttpMethod.POST), eq("/COST_CENTER/records/" + RECORD_ID + "/versions"), eq(scope),
            argThat(body -> body instanceof MdmBusinessResource.ReviseRecord revise && revise.baseVersion() == null)))
            .thenReturn(JsonNodeFactory.instance.objectNode().put("version", 2));

        String payload = "{\"baseVersion\":null,\"values\":{},\"classification\":\"INTERNAL\",\"requestId\":\"" + RECORD_ID + "\"}";
        mvc.perform(post(FINANCE_PATH + "/records/" + RECORD_ID + "/versions").contentType(MediaType.APPLICATION_JSON).content(payload))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(2));
    }

    @Test
    void refusesReviewWithoutReadAccessToThatDomain() throws Exception {
        var finance = domain(FINANCE_ID, "FINANCE", "财务域", CatalogDomainLifecycleStatus.ACTIVE);
        when(visibility.findVisibleById(FINANCE_ID)).thenReturn(Optional.of(finance));
        when(visibility.canRead(finance)).thenReturn(false);
        authenticate(AuthoritiesConstants.INST_LEADER, "ROLE_SECRET");
        mvc.perform(post(FINANCE_PATH + "/definition/versions/2/approve").contentType(MediaType.APPLICATION_JSON)
            .content("{\"revision\":1}"))
            .andExpect(status().isForbidden());
        verifyNoInteractions(client);
    }

    @Test
    void reviewerCannotPublishAndAuditTargetsTheRecordId() throws Exception {
        var finance = domain(FINANCE_ID, "FINANCE", "财务域", CatalogDomainLifecycleStatus.ACTIVE);
        when(visibility.findVisibleById(FINANCE_ID)).thenReturn(Optional.of(finance));
        when(visibility.canRead(finance)).thenReturn(true);
        authenticate(AuthoritiesConstants.INST_LEADER, "ROLE_SECRET");
        String path = FINANCE_PATH + "/records/" + RECORD_ID + "/versions/2/";
        Scope scope = new Scope(FINANCE_ID, ACTOR, "READ,MODEL_REVIEW,RECORD_REVIEW", "SECRET", "DTS-FIN", true);
        when(client.callBusiness(eq(HttpMethod.POST), eq("/COST_CENTER/records/" + RECORD_ID + "/versions/2/approve"),
            eq(scope), any(), eq(Map.of()))).thenReturn(JsonNodeFactory.instance.objectNode().put("status", "APPROVED"));

        mvc.perform(post(path + "approve").contentType(MediaType.APPLICATION_JSON).content("{\"revision\":1}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("APPROVED"));
        mvc.perform(post(path + "publish").contentType(MediaType.APPLICATION_JSON).content("{\"revision\":1}"))
            .andExpect(status().isForbidden());

        var audit = new AuditForwarderService.PendingAuditEvent();
        assertThat(PlatformHttpAuditCatalog.apply("POST", path + "approve", audit)).isTrue();
        assertThat(audit.resourceId).isEqualTo(RECORD_ID.toString());
        assertThat(audit.metadata).containsEntry("actionCode", "PLATFORM_MDM_RECORD_APPROVE");
    }

    @Test
    void aggregatesApprovalTicketsOnlyFromDomainsWhereTheActorMayReview() throws Exception {
        var finance = domain(FINANCE_ID, "FINANCE", "财务域", CatalogDomainLifecycleStatus.ACTIVE);
        var project = domain(PROJECT_ID, "PROJECT", "项目域", CatalogDomainLifecycleStatus.ACTIVE);
        when(visibility.findAllVisible()).thenReturn(List.of(finance, project));
        when(visibility.canRead(finance)).thenReturn(true);
        when(visibility.canRead(project)).thenReturn(false);
        authenticate(AuthoritiesConstants.INST_LEADER, "ROLE_SECRET");
        Scope scope = new Scope(FINANCE_ID, ACTOR, "READ,MODEL_REVIEW,RECORD_REVIEW", "SECRET", "DTS-FIN", true);
        var later = JsonNodeFactory.instance.objectNode().put("id", "t2").put("createdAt", "2026-12-02T00:00:00Z");
        var earlier = JsonNodeFactory.instance.objectNode().put("id", "t1").put("createdAt", "2026-12-01T00:00:00Z");
        when(client.approvals(scope, "review", null)).thenReturn(JsonNodeFactory.instance.arrayNode().add(later).add(earlier));
        when(client.approvals(scope, "review", "BUILTIN")).thenReturn(JsonNodeFactory.instance.arrayNode().add(earlier));

        mvc.perform(get(BASE + "/approvals")).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(2))
            .andExpect(jsonPath("$.data[0].id").value("t1"))
            .andExpect(jsonPath("$.data[0].domainName").value("财务域"));
        mvc.perform(get(BASE + "/approvals").param("scope", "mine")).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(0));
        mvc.perform(get(BASE + "/approvals").param("scope", "all")).andExpect(status().isBadRequest());
        mvc.perform(get(BASE + "/approvals").param("provider", "BUILTIN")).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].id").value("t1"));
        mvc.perform(get(BASE + "/approvals").param("scope", "mine").param("provider", "BUILTIN")).andExpect(status().isBadRequest());
        mvc.perform(get(BASE + "/approvals").param("provider", "EXTERNAL")).andExpect(status().isBadRequest());

        var audit = new AuditForwarderService.PendingAuditEvent();
        assertThat(PlatformHttpAuditCatalog.apply("GET", BASE + "/approvals", audit)).isTrue();
        assertThat(audit.metadata).containsEntry("actionCode", "PLATFORM_MDM_APPROVALS");
    }

    private static CatalogDomain domain(UUID id, String code, String name, CatalogDomainLifecycleStatus status) {
        var domain = new CatalogDomain();
        domain.setId(id);
        domain.setCode(code);
        domain.setName(name);
        domain.setLifecycleStatus(status);
        return domain;
    }

    private static void authenticate(String... codes) {
        List<org.springframework.security.core.GrantedAuthority> roles = java.util.Arrays.stream(codes)
            .map(SimpleGrantedAuthority::new).map(org.springframework.security.core.GrantedAuthority.class::cast).toList();
        var principal = new DefaultOAuth2AuthenticatedPrincipal("login", Map.of("directory_user_id", ACTOR), roles);
        var token = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "test-token", null, null);
        SecurityContextHolder.getContext().setAuthentication(new BearerTokenAuthentication(principal, token, roles));
    }
}
