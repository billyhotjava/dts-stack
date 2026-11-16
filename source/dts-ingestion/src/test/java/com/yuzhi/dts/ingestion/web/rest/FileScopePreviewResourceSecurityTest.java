package com.yuzhi.dts.ingestion.web.rest;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.ingestion.service.etl.FileScopePreviewService;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(FileScopePreviewResource.class)
@TestPropertySource(properties = "dts.ingestion.trusted-service-tokens.dts-platform=platform-to-ingestion-test-token")
@Import(FileScopePreviewResourceSecurityTest.MethodSecurity.class)
class FileScopePreviewResourceSecurityTest {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}
    @Autowired MockMvc mvc;
    @MockBean FileScopePreviewService service;
    private static final String REQUEST = """
        {"dataSourceId":"240c2161-0d3e-4905-b998-155d2e248941","targetTable":"public.ods_file",
         "scopeCode":"department-a","periodCode":"2026-11"}
        """;

    @Test
    @WithMockUser(authorities = {"ROLE_INST_DATA_OWNER", "ROLE_SERVICE_DTS_PLATFORM"}, username = "operator")
    void acceptsTheUserForwardedAfterPlatformAuthorization() throws Exception {
        when(service.preview(any())).thenReturn(new FileScopePreviewService.Preview(null, null, 0, false, null, Instant.now()));
        mvc.perform(post("/api/ingestion/file-scope-preview").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(REQUEST))
            .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(authorities = "ROLE_ADMIN")
    void directUserCannotBypassPlatformDataSourceAuthorization() throws Exception {
        mvc.perform(post("/api/ingestion/file-scope-preview").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(REQUEST))
            .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    @WithMockUser(authorities = {"ROLE_OP_ADMIN", "ROLE_SERVICE_DTS_PLATFORM"}, username = "service:dts-platform")
    void machinePrincipalCannotSupplyAnArbitraryDataSource() throws Exception {
        mvc.perform(post("/api/ingestion/file-scope-preview").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(REQUEST))
            .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }
}
