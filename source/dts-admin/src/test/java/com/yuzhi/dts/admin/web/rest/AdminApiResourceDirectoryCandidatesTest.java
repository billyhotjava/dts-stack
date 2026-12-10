package com.yuzhi.dts.admin.web.rest;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.service.OrganizationService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AdminApiResourceDirectoryCandidatesTest {
    @Test
    void unavailableParentRemainsDisabledOnlyWhenItHasAnAvailableDescendant() throws Exception {
        var former = node(1L, "OLD", "0");
        var child = node(2L, "CURRENT", "1");
        child.setParent(former);
        former.setChildren(List.of(child));
        MockMvc mvc = controller(List.of(former, node(3L, "REMOVED", "0")));
        mvc.perform(get("/api/admin/platform/orgs").param("availableOnly", "true"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].id").value(1))
            .andExpect(jsonPath("$.data[0].disabled").value(true))
            .andExpect(jsonPath("$.data[0].children[0].id").value(2))
            .andExpect(jsonPath("$.data[0].children[0].parentId").value(1))
            .andExpect(jsonPath("$.data[0].children[0].disabled").doesNotExist());
    }

    @Test
    void noAvailableDepartmentsIsAnOrdinaryEmptyCandidateResult() throws Exception {
        controller(List.of(node(1L, "OLD", "0"))).perform(get("/api/admin/platform/orgs").param("availableOnly", "true"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void completePlatformAndAdministrativeReadsStillIncludeUnavailableDepartments() throws Exception {
        OrganizationNode oldNode = node(1L, "OLD", "0");
        oldNode.setShortName("旧简称");
        MockMvc mvc = controller(List.of(oldNode));
        mvc.perform(get("/api/admin/platform/orgs"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].status").value("0"))
            .andExpect(jsonPath("$.data[0].shortName").value("旧简称"));
        mvc.perform(get("/api/admin/orgs"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].status").value("0"))
            .andExpect(jsonPath("$.data[0].shortName").value("旧简称"));
    }

    @Test
    void locallyCreatedUnclassifiedDepartmentsRemainSelectableButUnknownStatesDoNot() throws Exception {
        controller(List.of(node(1L, "LOCAL", null), node(2L, "UNKNOWN", "unrecognized")))
            .perform(get("/api/admin/platform/orgs").param("availableOnly", "true"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].deptCode").value("LOCAL"));
    }

    private MockMvc controller(List<OrganizationNode> roots) {
        OrganizationService organizations = mock(OrganizationService.class);
        when(organizations.findTree()).thenReturn(roots);
        AdminApiResource resource = mock(AdminApiResource.class, CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(resource, "orgService", organizations);
        return MockMvcBuilders.standaloneSetup(resource).build();
    }

    private OrganizationNode node(Long id, String code, String state) {
        var node = new OrganizationNode();
        node.setId(id); node.setDeptCode(code); node.setName(code); node.setStatus(state);
        return node;
    }
}
