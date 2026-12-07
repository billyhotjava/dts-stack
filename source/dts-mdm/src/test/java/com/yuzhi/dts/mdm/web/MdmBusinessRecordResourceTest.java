package com.yuzhi.dts.mdm.web;

import static com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter.BUSINESS_DOMAINS_PATH;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.mdm.config.MdmProperties;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Actor;
import com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter;
import com.yuzhi.dts.mdm.service.MdmBusinessRecordService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService.Scope;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MdmBusinessRecordResourceTest {

    private static final UUID DOMAIN_ID = UUID.fromString("434ddcf6-a55d-4be1-850c-be14e088b61a");
    private static final UUID REQUEST_ID = UUID.fromString("95c27685-ae66-496d-841d-8bcbdc04001e");
    private static final String PATH = BUSINESS_DOMAINS_PATH + "/" + DOMAIN_ID + "/objects/COST_CENTER/records";
    private final ObjectMapper mapper = new ObjectMapper();
    private final MdmObjectDefinitionService definitions = mock(MdmObjectDefinitionService.class);
    private final MdmBusinessRecordService records = mock(MdmBusinessRecordService.class);
    private MockMvc mvc;

    @BeforeEach
    void configure() {
        MdmProperties properties = new MdmProperties();
        properties.setServiceTokens(Map.of("dts-platform", "platform-test-token", "dts-admin", "admin-test-token"));
        mvc = MockMvcBuilders.standaloneSetup(new MdmBusinessRecordResource(definitions, records))
            .setControllerAdvice(new MdmExceptionHandler())
            .addFilters(new ServiceTokenAuthFilter(properties, mapper))
            .build();
    }

    @Test
    void rejectsOtherServiceTokensAndRecordWritesWithoutClearance() throws Exception {
        mvc.perform(get(PATH).header("X-DTS-Service", "dts-admin").header("X-DTS-Service-Token", "admin-test-token"))
            .andExpect(status().isForbidden());
        mvc.perform(platform(post(PATH)).header("X-DTS-MDM-Access", "READ,RECORD_EDIT")
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
        verifyNoInteractions(definitions, records);
    }

    @Test
    void forwardsTheVerifiedDomainAndActorToAnAuthorizedRecordWrite() throws Exception {
        var scope = new Scope(DOMAIN_ID, "COST_CENTER");
        var values = mapper.readTree("{\"cost_center_code\":\"FC-01\"}");
        when(definitions.recordWriteDomain(scope)).thenReturn(DOMAIN_ID);
        String payload = """
            {"values":{"cost_center_code":"FC-01"},"classification":"INTERNAL","actorId":"spoofed",
             "requestId":"95c27685-ae66-496d-841d-8bcbdc04001e"}
            """;

        mvc.perform(platform(post(PATH)).header("X-DTS-MDM-Access", "READ,RECORD_EDIT,RECORD_PUBLISH,MODEL_REVIEW")
                .header("X-DTS-MDM-Max-Data-Level", "SECRET").header("X-DTS-MDM-Department", "FIN-1")
                .header("X-DTS-MDM-Institute-Wide", "true").contentType(MediaType.APPLICATION_JSON).content(payload))
            .andExpect(status().isCreated());

        verify(definitions).recordWriteDomain(scope);
        verify(records).create(DOMAIN_ID, "COST_CENTER", values, "INTERNAL", REQUEST_ID, new Actor(
            "directory-owner", true, false, true, "SECRET", "FIN-1", true
        ));
    }

    private static MockHttpServletRequestBuilder platform(MockHttpServletRequestBuilder request) {
        return request.header("X-DTS-Service", "dts-platform")
            .header("X-DTS-Service-Token", "platform-test-token")
            .header("X-DTS-MDM-Actor", "directory-owner")
            .header("X-DTS-MDM-Domain-Id", DOMAIN_ID.toString());
    }
}
