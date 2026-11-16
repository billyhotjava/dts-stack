package com.yuzhi.dts.admin.web.rest.internal;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.admin.config.AdminInboundServiceAuthProperties;
import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator;
import com.yuzhi.dts.admin.service.openmdm.OpenMdmExportResponse;
import com.yuzhi.dts.admin.service.openmdm.OpenMdmExportService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class OpenMdmExportResourceTest {

    private static final String TOKEN = "test-only-dataservice-pairwise-token-110";
    private static final String PLATFORM_TOKEN = "test-only-platform-pairwise-token-110";

    private OpenMdmExportService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var properties = new AdminInboundServiceAuthProperties();
        properties.setTrustedServices(Map.of("dts-dataservice", TOKEN, "dts-platform", PLATFORM_TOKEN));
        properties.afterPropertiesSet();
        service = mock(OpenMdmExportService.class);
        mvc = MockMvcBuilders.standaloneSetup(new OpenMdmExportResource(new AdminInboundServiceAuthenticator(properties), service)).build();
    }

    @Test
    void dataserviceWithItsTokenGetsTheExport() throws Exception {
        when(service.exportDepts()).thenReturn(new OpenMdmExportResponse<>("v1", "2026-11-16 10:00:00", 0, List.of()));
        mvc
            .perform(signed(get("/api/internal/open-mdm/v1/depts"), "dts-dataservice", TOKEN))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.version").value("v1"))
            .andExpect(jsonPath("$.count").value(0));
    }

    @Test
    void missingWrongOrForeignCredentialsAre401WithEmptyBody() throws Exception {
        mvc.perform(get("/api/internal/open-mdm/v1/users")).andExpect(status().isUnauthorized()).andExpect(content().string(""));
        mvc
            .perform(signed(get("/api/internal/open-mdm/v1/users"), "dts-dataservice", "wrong-token-wrong-token-wrong-token"))
            .andExpect(status().isUnauthorized());
        mvc
            .perform(signed(get("/api/internal/open-mdm/v1/users"), "dts-platform", PLATFORM_TOKEN))
            .andExpect(status().isUnauthorized());
        verify(service, never()).exportUsers();
    }

    @Test
    void databaseFailureIs503WithoutDetails() throws Exception {
        when(service.exportUsers()).thenThrow(new DataAccessResourceFailureException("connection refused to dts-pg:5432"));
        mvc
            .perform(signed(get("/api/internal/open-mdm/v1/users"), "dts-dataservice", TOKEN))
            .andExpect(status().isServiceUnavailable())
            .andExpect(content().string(""));
    }

    private static MockHttpServletRequestBuilder signed(MockHttpServletRequestBuilder request, String service, String token) {
        return request.header("X-DTS-Service", service).header("X-DTS-Service-Token", token);
    }
}
