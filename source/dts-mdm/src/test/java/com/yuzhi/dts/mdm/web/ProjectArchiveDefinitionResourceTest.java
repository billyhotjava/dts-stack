package com.yuzhi.dts.mdm.web;

import static com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter.PROJECT_DEFINITION_PATH;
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
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService.Scope;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ProjectArchiveDefinitionResourceTest {

    private static final Scope PROJECT = new Scope(null, "Domain_Prj", "PROJECT_ARCHIVE");

    private final MdmObjectDefinitionService definitions = mock(MdmObjectDefinitionService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        MdmProperties properties = new MdmProperties();
        properties.setServiceTokens(Map.of("dts-platform", "platform-test-token", "dts-admin", "admin-test-token"));
        mvc = MockMvcBuilders.standaloneSetup(new ProjectArchiveDefinitionResource(definitions))
            .setControllerAdvice(new MdmExceptionHandler())
            .addFilters(new ServiceTokenAuthFilter(properties, new ObjectMapper()))
            .build();
    }

    @Test
    void publishedCatalogAndTemplateHaveDifferentPermissions() throws Exception {
        when(definitions.catalog(PROJECT, false)).thenReturn(new Catalog("PROJECT_ARCHIVE", "Domain_Prj", null, List.of()));

        mvc.perform(platform(get(PROJECT_DEFINITION_PATH)).header("X-DTS-MDM-Access", "READ"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.objectCode").value("PROJECT_ARCHIVE"))
            .andExpect(jsonPath("$.data.permissions.edit").value(false))
            .andExpect(jsonPath("$.data.actorId").value("directory-account"));
        mvc.perform(platform(get(PROJECT_DEFINITION_PATH + "/template")).header("X-DTS-MDM-Access", "READ"))
            .andExpect(status().isForbidden());
        verify(definitions).catalog(PROJECT, false);
    }

    @Test
    void ignoresRequestBodyIdentityAndRequiresTheReviewerScope() throws Exception {
        String approve = PROJECT_DEFINITION_PATH + "/versions/2/approve";
        String input = """
            {"revision":3,"comment":"同意","actorId":"claimed-reviewer"}
            """;

        mvc.perform(platform(post(approve)).header("X-DTS-MDM-Access", "READ,EDIT,PUBLISH")
            .contentType(MediaType.APPLICATION_JSON).content(input)).andExpect(status().isForbidden());
        mvc.perform(post(approve).header("X-DTS-Service", "dts-admin").header("X-DTS-Service-Token", "admin-test-token")
            .header("X-DTS-MDM-Access", "READ,REVIEW").header("X-DTS-MDM-Actor", "claimed-reviewer")
            .contentType(MediaType.APPLICATION_JSON).content(input)).andExpect(status().isForbidden());
        verifyNoInteractions(definitions);

        mvc.perform(platform(post(approve)).header("X-DTS-MDM-Access", "READ,REVIEW")
            .contentType(MediaType.APPLICATION_JSON).content(input)).andExpect(status().isOk());
        verify(definitions).approve(PROJECT, 2, 3L, "同意", "directory-account");
    }

    private static MockHttpServletRequestBuilder platform(MockHttpServletRequestBuilder request) {
        return request.header("X-DTS-Service", "dts-platform")
            .header("X-DTS-Service-Token", "platform-test-token")
            .header("X-DTS-MDM-Actor", "directory-account");
    }
}
