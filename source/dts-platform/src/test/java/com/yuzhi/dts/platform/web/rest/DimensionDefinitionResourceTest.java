package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.platform.security.session.PortalSessionInactivityFilter;
import com.yuzhi.dts.platform.service.modeling.DimensionDefinitionApplicationService;
import com.yuzhi.dts.platform.service.modeling.DimensionDefinitionApplicationService.CreateResult;
import com.yuzhi.dts.platform.service.modeling.DimensionDefinitionContract.ReuseScope;
import com.yuzhi.dts.platform.service.modeling.DimensionDefinitionContract.Status;
import com.yuzhi.dts.platform.service.modeling.DimensionDefinitionContract.View;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import com.yuzhi.dts.platform.web.filter.AuditLoggingFilter;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.security.oauth2.client.servlet.OAuth2ClientAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(
    value = DimensionDefinitionResource.class,
    excludeAutoConfiguration = OAuth2ClientAutoConfiguration.class,
    properties = {
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.security.oauth2.client.servlet.OAuth2ClientAutoConfiguration",
        "dts.platform.modeling.default-tenant-id=server-tenant",
    }
)
@AutoConfigureMockMvc(addFilters = false)
@org.springframework.context.annotation.Import(DimensionDefinitionResourceTest.MenuSecurity.class)
@org.springframework.security.test.context.support.WithMockUser(username = "alice", roles = "EMPLOYEE")
class DimensionDefinitionResourceTest {

    @org.springframework.boot.test.context.TestConfiguration
    @org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
    static class MenuSecurity {}

    @Autowired
    private DimensionDefinitionResource securedResource;

    @MockBean
    private com.yuzhi.dts.platform.service.audit.AuditService auditService;

    @MockBean
    private com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftRejectionAudit dbtImplementationDraftRejectionAudit;

    @Test
    @org.springframework.security.test.context.support.WithAnonymousUser
    void anonymousCannotCreateBusinessDimensions() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> securedResource.create(null))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    private static final UUID DEFINITION_ID = UUID.fromString("30000000-0000-0000-0000-000000000001");
    private static final String CHECKSUM = "a".repeat(64);
    private static final String ETAG =
        "\"dimension-definition:" + DEFINITION_ID + ":1:" + CHECKSUM + "\"";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private DimensionDefinitionApplicationService service;

    @MockBean
    private WarehousePlanActorProvider actorProvider;

    @MockBean
    private PortalSessionInactivityFilter portalSessionInactivityFilter;

    @MockBean
    private AuditLoggingFilter auditLoggingFilter;

    @Test
    void sharedDefinitionCreationEditingAndConfirmationAreGone() throws Exception {
        mockMvc.perform(post("/api/modeling/dimension-definitions").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isGone()).andExpect(jsonPath("$.code").value("DIMENSION_DEFINITION_REMOVED"));
        mockMvc.perform(put("/api/modeling/dimension-definitions/{id}",DEFINITION_ID)
            .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isGone());
        mockMvc.perform(post("/api/modeling/dimension-definitions/{id}/confirm",DEFINITION_ID))
            .andExpect(status().isGone());
        org.mockito.Mockito.verifyNoInteractions(service);
    }

    @Test
    void legacyRecordsRemainReadableAndCanBeRetiredWithTheExactRevision() throws Exception {
        View current=view(Status.CURRENT,1,CHECKSUM),retired=view(Status.RETIRED,2,"b".repeat(64));
        when(actorProvider.currentActor()).thenReturn(new WarehousePlanActor("alice","department"));
        when(service.list("server-tenant",null,null,null,0,50)).thenReturn(List.of(current));
        when(service.get("server-tenant",DEFINITION_ID)).thenReturn(current);
        when(service.retire(eq("server-tenant"),eq("alice"),eq(DEFINITION_ID),any())).thenReturn(retired);
        mockMvc.perform(get("/api/modeling/dimension-definitions")).andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].id").value(DEFINITION_ID.toString()));
        mockMvc.perform(get("/api/modeling/dimension-definitions/{id}",DEFINITION_ID))
            .andExpect(status().isOk()).andExpect(header().string("ETag",ETAG));
        mockMvc.perform(post("/api/modeling/dimension-definitions/{id}/retire",DEFINITION_ID)
            .header("If-Match",ETAG)).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("RETIRED"));
        verify(service).retire(eq("server-tenant"),eq("alice"),eq(DEFINITION_ID),any());
    }

    @Test
    void legacyRetirementKeepsVersionAndPermissionFailures() throws Exception {
        when(actorProvider.currentActor()).thenReturn(new WarehousePlanActor("alice",null));
        mockMvc.perform(post("/api/modeling/dimension-definitions/{id}/retire",DEFINITION_ID))
            .andExpect(status().isPreconditionRequired());
        mockMvc.perform(post("/api/modeling/dimension-definitions/{id}/retire",DEFINITION_ID)
            .header("If-Match","invalid")).andExpect(status().isBadRequest());
        when(service.retire(eq("server-tenant"),eq("alice"),eq(DEFINITION_ID),any()))
            .thenThrow(new ModelSpecException("DIMENSION_DEFINITION_DOMAIN_FORBIDDEN","无维护权限",ModelSpecException.Kind.FORBIDDEN));
        mockMvc.perform(post("/api/modeling/dimension-definitions/{id}/retire",DEFINITION_ID)
            .header("If-Match",ETAG)).andExpect(status().isForbidden());
    }

    @Test
    @org.springframework.security.test.context.support.WithAnonymousUser
    void legacyRetirementRequiresAuthentication() {
        org.assertj.core.api.Assertions.assertThatThrownBy(()->securedResource.retire(DEFINITION_ID,ETAG))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    private static View view(Status status, int revision, String checksum) {
        Instant now = Instant.parse("2026-07-24T00:00:00Z");
        return new View(
            DEFINITION_ID,
            "dim_30000000000000000000000000000001",
            UUID.fromString("20000000-0000-0000-0000-000000000001"),
            "Customer",
            "customer",
            "Reusable customer dimension",
            "business-owner",
            ReuseScope.DOMAIN,
            List.of(),
            status,
            revision,
            checksum,
            2,
            now,
            now
        );
    }
}
