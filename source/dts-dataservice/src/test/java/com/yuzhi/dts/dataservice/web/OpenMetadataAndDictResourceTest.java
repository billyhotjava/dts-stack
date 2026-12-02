package com.yuzhi.dts.dataservice.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.dataservice.access.AccessCache.AppAccess;
import com.yuzhi.dts.dataservice.access.AccessModels.TokenAccess;
import com.yuzhi.dts.dataservice.access.ApiCodes;
import com.yuzhi.dts.dataservice.access.OpenApiAccessFilter;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient.QueryOutcome;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Sprint113 S8/T02 & S8/T03: open metadata and data dictionary controllers. */
class OpenMetadataAndDictResourceTest {

    private PlatformDataApiClient platform;
    private MockMvc mvc;
    private final AppAccess access = new AppAccess(
        new TokenAccess(UUID.randomUUID(), UUID.randomUUID(), "oa", "办公系统", "ACTIVE", null, "INTERNAL", Instant.MAX, false),
        List.of(),
        Set.of(ApiCodes.METADATA_ASSETS, ApiCodes.METADATA_COLUMNS, ApiCodes.DICT_CODES, ApiCodes.DICT_ITEMS),
        List.of()
    );

    @BeforeEach
    void setUp() {
        platform = mock(PlatformDataApiClient.class);
        mvc = MockMvcBuilders.standaloneSetup(new OpenMetadataResource(platform), new OpenDictResource(platform))
            .setControllerAdvice(new ApiExceptionHandler())
            .build();
    }

    @Test
    void metadataAssetsAndColumnsEnforceMaxLevelAndSupportFormats() throws Exception {
        Map<String, Object> asset = new LinkedHashMap<>();
        asset.put("id", "asset-1");
        asset.put("name", "合同表");
        when(platform.metadataAssets(eq("合同"), isNull(), isNull(), eq("INTERNAL"), eq(0), eq(10), eq("oa"))).thenReturn(
            new QueryOutcome(Map.of("items", List.of(asset), "total", 1), null)
        );
        mvc
            .perform(
                get("/openapi/metadata/v1/assets?keyword=合同&page=0&size=10")
                    .requestAttr(OpenApiAccessFilter.ACCESS_ATTRIBUTE, access)
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value(200))
            .andExpect(jsonPath("$.data.items[0].id").value("asset-1"));

        mvc
            .perform(
                get("/openapi/metadata/v1/assets?maxLevel=SECRET")
                    .requestAttr(OpenApiAccessFilter.ACCESS_ATTRIBUTE, access)
            )
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("LEVEL_NOT_ALLOWED"));

        String assetId = "11111111-1111-1111-1111-111111111111";
        Map<String, Object> col = new LinkedHashMap<>();
        col.put("name", "amount");
        col.put("type", "decimal");
        when(platform.metadataColumns(eq(assetId), eq("PUBLIC"), eq("oa"))).thenReturn(
            new QueryOutcome(Map.of("assetId", assetId, "items", List.of(col)), null)
        );
        mvc
            .perform(
                get("/openapi/metadata/v1/assets/" + assetId + "/columns?maxLevel=PUBLIC&format=csv")
                    .requestAttr(OpenApiAccessFilter.ACCESS_ATTRIBUTE, access)
            )
            .andExpect(status().isOk())
            .andExpect(content().contentType("text/csv;charset=UTF-8"))
            .andExpect(header().string("Content-Disposition", "inline; filename=\"metadata-columns-" + assetId + ".csv\""))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("name,type\r\namount,decimal\r\n")));
    }

    @Test
    void metadataValidatesAssetUuidAndCapsPageSizeAt200() throws Exception {
        mvc
            .perform(
                get("/openapi/metadata/v1/assets/not-a-uuid/columns")
                    .requestAttr(OpenApiAccessFilter.ACCESS_ATTRIBUTE, access)
            )
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("PARAM_INVALID"));
        verify(platform, never()).metadataColumns(any(), any(), any());

        mvc
            .perform(
                get("/openapi/metadata/v1/assets?size=201")
                    .requestAttr(OpenApiAccessFilter.ACCESS_ATTRIBUTE, access)
            )
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("PARAM_INVALID"));
        verify(platform, never()).metadataAssets(any(), any(), any(), any(), any(), eq(201), any());

        when(platform.metadataAssets(isNull(), isNull(), isNull(), eq("INTERNAL"), isNull(), eq(200), eq("oa"))).thenReturn(
            new QueryOutcome(Map.of("items", List.of(), "total", 0), null)
        );
        mvc
            .perform(
                get("/openapi/metadata/v1/assets?size=200")
                    .requestAttr(OpenApiAccessFilter.ACCESS_ATTRIBUTE, access)
            )
            .andExpect(status().isOk());
    }

    @Test
    void dictCodesAndItemsSupportJsonXmlAndCsv() throws Exception {
        Map<String, Object> code = new LinkedHashMap<>();
        code.put("code", "gender");
        code.put("name", "性别");
        when(platform.dictCodes(isNull(), eq("oa"))).thenReturn(new QueryOutcome(Map.of("items", List.of(code)), null));
        mvc
            .perform(
                get("/openapi/dict/v1/codes")
                    .accept(MediaType.APPLICATION_XML)
                    .requestAttr(OpenApiAccessFilter.ACCESS_ATTRIBUTE, access)
            )
            .andExpect(status().isOk())
            .andExpect(content().contentType("application/xml;charset=UTF-8"))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("<code>gender</code>")));

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("value", "1");
        item.put("label", "男");
        when(platform.dictItems(eq("gender"), eq(true), eq("oa"))).thenReturn(
            new QueryOutcome(Map.of("code", "gender", "items", List.of(item)), null)
        );
        mvc
            .perform(
                get("/openapi/dict/v1/codes/gender/items?includeDisabled=true&format=csv")
                    .requestAttr(OpenApiAccessFilter.ACCESS_ATTRIBUTE, access)
            )
            .andExpect(status().isOk())
            .andExpect(content().contentType("text/csv;charset=UTF-8"))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("value,label\r\n1,男\r\n")));

        mvc
            .perform(
                get("/openapi/dict/v1/codes?format=bad")
                    .requestAttr(OpenApiAccessFilter.ACCESS_ATTRIBUTE, access)
            )
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("PARAM_INVALID"));
        verify(platform, never()).dictCodes(eq("never"), any());
    }
}
