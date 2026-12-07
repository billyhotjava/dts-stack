package com.yuzhi.dts.mdm.web;

import static com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter.BUSINESS_DOMAINS_PATH;
import static com.yuzhi.dts.mdm.web.MdmBusinessAccess.DOMAIN_HEADER;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.mdm.config.MdmProperties;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Catalog;
import com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter;
import com.yuzhi.dts.mdm.service.MdmBusinessRecordService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService.Scope;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MdmBusinessObjectResourceTest {

    private static final UUID DOMAIN_ID = UUID.fromString("502df440-f35f-4e3f-ad87-a099c831f9aa");
    private static final Scope ACCOUNT = new Scope(DOMAIN_ID, "ACCOUNT");
    private static final String DOMAIN_OBJECTS = BUSINESS_DOMAINS_PATH + "/" + DOMAIN_ID + "/objects";
    private static final String DEFINITION = DOMAIN_OBJECTS + "/ACCOUNT/definition";
    private static final String RECORDS = DOMAIN_OBJECTS + "/ACCOUNT/records";

    private final MdmObjectDefinitionService definitions = mock(MdmObjectDefinitionService.class);
    private final MdmBusinessRecordService records = mock(MdmBusinessRecordService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        MdmProperties properties = new MdmProperties();
        properties.setServiceTokens(Map.of("dts-platform", "platform-test-token", "dts-admin", "admin-test-token"));
        mvc = MockMvcBuilders.standaloneSetup(new MdmBusinessObjectResource(definitions), new MdmBusinessRecordResource(definitions, records))
            .setControllerAdvice(new MdmExceptionHandler())
            .addFilters(new ServiceTokenAuthFilter(properties, new ObjectMapper()))
            .build();
    }

    @Test
    void recordPermissionsDoNotExposeUnpublishedDefinitions() throws Exception {
        when(definitions.catalog(ACCOUNT, false)).thenReturn(new Catalog("ACCOUNT", "FINANCE", null, List.of()));

        mvc.perform(platform(get(DEFINITION), DOMAIN_ID, "READ,RECORD_EDIT,RECORD_REVIEW,RECORD_PUBLISH"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.objectCode").value("ACCOUNT"))
            .andExpect(jsonPath("$.data.permissions.edit").value(false))
            .andExpect(jsonPath("$.data.permissions.review").value(false))
            .andExpect(jsonPath("$.data.permissions.publish").value(false))
            .andExpect(jsonPath("$.data.actorId").value("directory-account"));
        verify(definitions).catalog(ACCOUNT, false);
    }

    @Test
    void registersAgainstTheUuidWithoutRequiringADomainCode() throws Exception {
        mvc.perform(platform(post(DOMAIN_OBJECTS), DOMAIN_ID, "READ,MODEL_EDIT")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"objectCode":"ACCOUNT","definition":{"name":"科目","ownerDepartmentField":"accounting_unit"}}
                """))
            .andExpect(status().isCreated());
        verify(definitions).register(eq(ACCOUNT), isNull(), any(), eq("directory-account"));
    }

    @Test
    void deniesRecordWritesForModelEditorsAndDefinitionWritesForRecordEditors() throws Exception {
        mvc.perform(platform(post(RECORDS), DOMAIN_ID, "READ,MODEL_EDIT")
            .header("X-DTS-MDM-Max-Data-Level", "CONFIDENTIAL")
            .contentType(MediaType.APPLICATION_JSON).content("""
                {"values":{"key":"VALUE"},"classification":"SECRET"}
                """))
            .andExpect(status().isForbidden());
        mvc.perform(platform(post(DEFINITION + "/versions"), DOMAIN_ID, "READ,RECORD_EDIT")
            .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
        verifyNoInteractions(definitions, records);
    }

    @Test
    void deniesRequestsWithAnotherDomainGrantOrWithoutReadPermission() throws Exception {
        mvc.perform(platform(post(DEFINITION + "/versions/2/approve"), UUID.randomUUID(), "READ,MODEL_REVIEW")
            .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":3}"))
            .andExpect(status().isForbidden());
        mvc.perform(platform(post(DEFINITION + "/versions/2/approve"), DOMAIN_ID, "MODEL_REVIEW")
            .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":3}"))
            .andExpect(status().isForbidden());
        verifyNoInteractions(definitions, records);
    }

    @Test
    void verifiesCorrectReviewerScopeAndTakesIdentityFromTrustedHeaders() throws Exception {
        String approve = DEFINITION + "/versions/2/approve";
        String input = """
            {"revision":3,"comment":"同意","actorId":"claimed-reviewer"}
            """;

        mvc.perform(platform(post(approve), DOMAIN_ID, "READ,MODEL_EDIT,MODEL_PUBLISH,RECORD_REVIEW")
            .contentType(MediaType.APPLICATION_JSON).content(input)).andExpect(status().isForbidden());
        mvc.perform(post(approve).header("X-DTS-Service", "dts-admin").header("X-DTS-Service-Token", "admin-test-token")
            .header("X-DTS-MDM-Access", "READ,MODEL_REVIEW").header(DOMAIN_HEADER, DOMAIN_ID)
            .header("X-DTS-MDM-Actor", "claimed-reviewer").contentType(MediaType.APPLICATION_JSON).content(input))
            .andExpect(status().isForbidden());
        verifyNoInteractions(definitions, records);

        mvc.perform(platform(post(approve), DOMAIN_ID, "READ,MODEL_REVIEW")
            .contentType(MediaType.APPLICATION_JSON).content(input)).andExpect(status().isOk());
        verify(definitions).approve(ACCOUNT, 2, 3L, "同意", "directory-account");
    }

    private static MockHttpServletRequestBuilder platform(MockHttpServletRequestBuilder request, UUID domainId, String scopes) {
        return request.header("X-DTS-Service", "dts-platform")
            .header("X-DTS-Service-Token", "platform-test-token")
            .header("X-DTS-MDM-Actor", "directory-account")
            .header("X-DTS-MDM-Access", scopes)
            .header(DOMAIN_HEADER, domainId);
    }
}
