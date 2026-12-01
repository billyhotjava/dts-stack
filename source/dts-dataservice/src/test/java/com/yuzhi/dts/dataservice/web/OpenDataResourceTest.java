package com.yuzhi.dts.dataservice.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.dataservice.access.AccessCache.AppAccess;
import com.yuzhi.dts.dataservice.access.AccessModels.TokenAccess;
import com.yuzhi.dts.dataservice.access.OpenApiAccessFilter;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient.QueryOutcome;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient.Rejection;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Sprint110 F6 T04: forwarding and error mapping of {@code /openapi/data/v1/<code>}. */
class OpenDataResourceTest {

    private PlatformDataApiClient platform;
    private MockMvc mvc;
    private final AppAccess access = new AppAccess(
        new TokenAccess(UUID.randomUUID(), UUID.randomUUID(), "oa", "办公系统", "ACTIVE", null, "INTERNAL", Instant.MAX, false),
        List.of(),
        Set.of("data.contract.summary"), List.of()
    );

    @BeforeEach
    void setUp() {
        platform = mock(PlatformDataApiClient.class);
        mvc = MockMvcBuilders.standaloneSetup(new OpenDataResource(platform, new ObjectMapper()))
            .setControllerAdvice(new ApiExceptionHandler())
            .build();
    }

    @Test
    void successIsWrappedInTheStandardEnvelopeWithTheAppsLevel() throws Exception {
        when(platform.query(eq("contract.summary"), eq(false), eq("oa"), eq("INTERNAL"), any())).thenReturn(
            new QueryOutcome(Map.of("code", "contract.summary", "rows", List.of(Map.of("name", "甲"))), null)
        );

        mvc
            .perform(call("/openapi/data/v1/contract.summary", "{\"limit\":5}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value(200))
            .andExpect(jsonPath("$.data.rows[0].name").value("甲"));
    }

    @Test
    void xmlIsReturnedWhenAsked() throws Exception {
        when(platform.query(any(), anyBoolean(), any(), any(), any())).thenReturn(
            new QueryOutcome(Map.of("code", "c", "name", "合同", "rows", List.of(Map.of("name", "<甲>"))), null)
        );

        mvc
            .perform(call("/openapi/data/v1/c", "{}").accept(MediaType.APPLICATION_XML))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("<col name=\"name\">&lt;甲&gt;</col>")));
    }

    @Test
    void platformAnswersMapToOpenApiErrors() throws Exception {
        expectError(new Rejection(404, "API_NOT_FOUND"), 404, "NOT_FOUND");
        expectError(new Rejection(403, "LEVEL_NOT_ALLOWED"), 403, "LEVEL_NOT_ALLOWED");
        expectError(new Rejection(409, "API_NOT_READY"), 409, "API_NOT_READY");
        expectError(new Rejection(400, "BAD_REQUEST"), 400, "PARAM_INVALID");
    }

    @Test
    void platformDownIs503WithoutDetails() throws Exception {
        when(platform.query(any(), anyBoolean(), any(), any(), any())).thenThrow(
            new PlatformDataApiClient.PlatformUnavailable("TRANSPORT_ConnectException")
        );

        mvc
            .perform(call("/openapi/data/v1/c/batch", "[]"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"))
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Connect"))));
    }

    @Test
    void bodyShapeIsCheckedBeforeForwarding() throws Exception {
        mvc.perform(call("/openapi/data/v1/c", "[]")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PARAM_INVALID"));
        mvc.perform(call("/openapi/data/v1/c/batch", "{}")).andExpect(status().isBadRequest());
        mvc.perform(call("/openapi/data/v1/c", "not json")).andExpect(status().isBadRequest());
        mvc.perform(call("/openapi/data/v1/c?format=yaml", "{}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PARAM_INVALID"));
        verify(platform, never()).query(any(), anyBoolean(), any(), any(), any());
    }

    @Test
    void csvAndXmlFormatsWorkViaAcceptAndQueryParamOnSingleAndBatch() throws Exception {
        java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("name", "甲,乙");
        row.put("note", "引号\"换行\n测试");
        row.put("empty", null);
        when(platform.query(eq("contract.summary"), eq(false), eq("oa"), eq("INTERNAL"), any())).thenReturn(
            new QueryOutcome(Map.of("code", "contract.summary", "headers", List.of("name", "note", "empty"), "rows", List.of(row)), null)
        );

        byte[] csvBytes = mvc
            .perform(call("/openapi/data/v1/contract.summary?format=csv", "{}"))
            .andExpect(status().isOk())
            .andExpect(content().contentType("text/csv;charset=UTF-8"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Content-Disposition", "inline; filename=\"contract.summary.csv\""))
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
        org.assertj.core.api.Assertions.assertThat(csvBytes).startsWith((byte) 0xEF, (byte) 0xBB, (byte) 0xBF);
        String csv = new String(csvBytes, java.nio.charset.StandardCharsets.UTF_8);
        org.assertj.core.api.Assertions.assertThat(csv).contains("\"甲,乙\",\"引号\"\"换行\n测试\",");

        when(platform.query(eq("contract.summary"), eq(true), eq("oa"), eq("INTERNAL"), any())).thenReturn(
            new QueryOutcome(
                Map.of(
                    "count",
                    1,
                    "results",
                    List.of(Map.of("index", 0, "data", Map.of("code", "contract.summary", "name", "合同", "rows", List.of(Map.of("k", "a&b")))))
                ),
                null
            )
        );
        mvc
            .perform(call("/openapi/data/v1/contract.summary/batch", "[]").accept(MediaType.APPLICATION_XML))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("<result index=\"0\">")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("<col name=\"k\">a&amp;b</col>")));
        mvc
            .perform(call("/openapi/data/v1/contract.summary/batch", "[]").accept("text/csv"))
            .andExpect(status().isOk())
            .andExpect(content().contentType("text/csv;charset=UTF-8"))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("_batchIndex,k\r\n0,a&b\r\n")));
    }

    @Test
    void writeRequiresAllowWriteGrantAndValidPayload() throws Exception {
        mvc
            .perform(call("/openapi/data/v1/contract.summary/write", "{\"mode\":\"INSERT\",\"row\":{\"id\":1}}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        verify(platform, never()).write(any(), any(), any(), any());

        AppAccess writable = new AppAccess(
            access.token(),
            access.cidrs(),
            access.grants(),
            access.products(),
            Set.of("data.contract.summary")
        );
        mvc
            .perform(
                post("/openapi/data/v1/contract.summary/write")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"mode\":\"INSERT\"}")
                    .requestAttr(OpenApiAccessFilter.ACCESS_ATTRIBUTE, writable)
            )
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("PARAM_INVALID"));

        when(platform.write(eq("contract.summary"), eq("oa"), eq("INTERNAL"), any())).thenReturn(
            new QueryOutcome(Map.of("code", "contract.summary", "mode", "INSERT", "affectedRows", 1), null)
        );
        mvc
            .perform(
                post("/openapi/data/v1/contract.summary/write")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"mode\":\"INSERT\",\"row\":{\"id\":1,\"name\":\"测试\"}}")
                    .requestAttr(OpenApiAccessFilter.ACCESS_ATTRIBUTE, writable)
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value(200))
            .andExpect(jsonPath("$.data.affectedRows").value(1));
    }

    private void expectError(Rejection rejection, int status, String code) throws Exception {
        when(platform.query(any(), anyBoolean(), any(), any(), any())).thenReturn(new QueryOutcome(null, rejection));
        mvc.perform(call("/openapi/data/v1/c", "{}")).andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code));
    }

    private MockHttpServletRequestBuilder call(String path, String body) {
        return post(path)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body)
            .requestAttr(OpenApiAccessFilter.ACCESS_ATTRIBUTE, access);
    }
}
