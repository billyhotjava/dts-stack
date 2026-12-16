package com.yuzhi.dts.ingestion.web.rest;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.ingestion.security.ForwardedUserPrincipal;
import com.yuzhi.dts.ingestion.service.etl.ResSeriesQueryService;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

@WebMvcTest(ResSeriesResource.class)
@TestPropertySource(properties = "dts.ingestion.trusted-service-tokens.dts-platform=platform-to-ingestion-test-token")
@Import(ResSeriesResourceTest.MethodSecurity.class)
class ResSeriesResourceTest {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {}

    @Autowired MockMvc mvc;
    @MockBean ResSeriesQueryService service;
    private static final String PATH = "/api/ingestion/wind/res/series/";
    private final TestingAuthenticationToken user = new TestingAuthenticationToken(
        new ForwardedUserPrincipal("tester", "dts-platform"), null, "ROLE_ADMIN", "ROLE_SERVICE_DTS_PLATFORM");

    @Test
    @WithMockUser(authorities = {"ROLE_ADMIN", "ROLE_SERVICE_DTS_PLATFORM"})
    void bothEndpointsRequireForwardedIdentity() throws Exception {
        for (String operation : new String[]{"query", "export"}) {
            mvc.perform(post(PATH + operation).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }

    @Test
    void csvResponseUncachedAndAuthorizedAsUser() throws Exception {
        when(service.export(any(), eq("tester"))).thenReturn(new ResSeriesQueryService.Export("res.csv", "Time(s)\r\n50.0", 1));
        mvc.perform(post(PATH + "export").with(csrf()).with(authentication(user)).contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", containsString("no-store")))
            .andExpect(jsonPath("$.csv").value("Time(s)\r\n50.0"))
            .andExpect(jsonPath("$.rowCount").value(1));
    }

    @Test
    void reportsOnlySafeChannelNamesAndRedactsSqlFailures() throws Exception {
        when(service.query(any(), eq("tester")))
            .thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "UNKNOWN_VARIABLE: HydroFxi"))
            .thenThrow(new SQLException("internal target name", "42501"));
        mvc.perform(post(PATH + "query").with(csrf()).with(authentication(user)).contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("UNKNOWN_VARIABLE"))
            .andExpect(jsonPath("$.message").value("UNKNOWN_VARIABLE: HydroFxi"));
        mvc.perform(post(PATH + "query").with(csrf()).with(authentication(user)).contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value("RES 目标表查询失败"));
    }
}
