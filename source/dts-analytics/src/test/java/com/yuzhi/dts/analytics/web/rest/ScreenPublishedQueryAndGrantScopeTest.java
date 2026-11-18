package com.yuzhi.dts.analytics.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenVersion;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenVersionRepository;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.DatasetQueryService;
import com.yuzhi.dts.analytics.service.MbqlToSqlService;
import com.yuzhi.dts.analytics.service.NativeQueryTemplateService;
import com.yuzhi.dts.analytics.service.PublicLinkService;
import com.yuzhi.dts.analytics.service.QueryCacheService;
import com.yuzhi.dts.analytics.service.QueryExecutionFacade;
import com.yuzhi.dts.analytics.service.QueryPermissionService;
import com.yuzhi.dts.analytics.service.ScreenComplianceService;
import com.yuzhi.dts.analytics.service.ScreenOwnershipService;
import com.yuzhi.dts.analytics.service.ScreenOwnershipService.ScreenDataScope;
import com.yuzhi.dts.analytics.service.ScreenPermissionService;
import com.yuzhi.dts.analytics.service.ScreenPermissionService.PermissionSnapshot;
import com.yuzhi.dts.analytics.service.ScreenPublishedQueryService;
import com.yuzhi.dts.analytics.service.analysis.AnalysisQueryGateway;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

class ScreenPublishedQueryAndGrantScopeTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void roleGradedGrantCapabilitiesFollowDF501Policy() {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(71L);
        screen.setCreatorId(999L);

        AnalyticsUser viewer = new AnalyticsUser();
        viewer.setId(10L);
        viewer.setSuperuser(false);

        // 1. Institute leader who is only a VIEWER on a published screen gets ALL_DEPTS
        ScreenResource.GrantCapabilities instCaps = ScreenResource.resolveGrantCapabilities(
                screen,
                true,
                viewer,
                new PlatformContext("D01", "SECRET", "ROLE_INST_LEADER"),
                PermissionSnapshot.readOnly());
        assertThat(instCaps.canManageGrants()).isTrue();
        assertThat(instCaps.canManageScreenAcl()).isTrue();
        assertThat(instCaps.canEditClassification()).isFalse();
        assertThat(instCaps.grantScopeMode()).isEqualTo("ALL_DEPTS");

        // 2. Dept leader who is only a VIEWER on a published screen gets SELF_DEPT
        ScreenResource.GrantCapabilities deptCaps = ScreenResource.resolveGrantCapabilities(
                screen,
                true,
                viewer,
                new PlatformContext("D01", "SECRET", "ROLE_DEPT_LEADER"),
                PermissionSnapshot.readOnly());
        assertThat(deptCaps.canManageGrants()).isTrue();
        assertThat(deptCaps.canManageScreenAcl()).isFalse();
        assertThat(deptCaps.grantScopeMode()).isEqualTo("SELF_DEPT");
        assertThat(deptCaps.allowedDeptCodes()).containsExactly("D01");

        // 3. Ordinary screen OWNER without leader/admin roles gets SCREEN_ONLY
        AnalyticsUser creator = new AnalyticsUser();
        creator.setId(999L);
        creator.setSuperuser(false);
        ScreenResource.GrantCapabilities ownerCaps = ScreenResource.resolveGrantCapabilities(
                screen,
                true,
                creator,
                new PlatformContext("D01", "SECRET", "ROLE_EMPLOYEE"),
                PermissionSnapshot.all());
        assertThat(ownerCaps.canManageGrants()).isTrue();
        assertThat(ownerCaps.grantScopeMode()).isEqualTo("SCREEN_ONLY");
    }

    @Test
    void publishedScreenQueryEnforcesDeptsUnionAndRejectsOutOfScopeSelection() throws Exception {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(71L);
        screen.setArchived(false);

        AnalyticsScreenVersion published = new AnalyticsScreenVersion();
        published.setScreenId(71L);
        published.setVersionNo(3);
        published.setCurrentPublished(true);
        published.setComponentsJson("""
            [
              {
                "id": "kpi-node-rate",
                "type": "number-card",
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "WITH base AS (SELECT * FROM biz_dwd_project_node_v2 d WHERE 1=1 [[AND d.dept = {{deptId}}]]) SELECT count(*) FROM base",
                    "parameterBindings": [{"name": "deptId", "variableKey": "deptId"}]
                  }
                }
              },
              {
                "id": "filter-project",
                "type": "filter-select",
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT DISTINCT d.project_no AS label, d.project_no AS value FROM biz_dwd_project_node_v2 d WHERE d.project_no IS NOT NULL ORDER BY d.project_no"
                  }
                }
              }
            ]
            """);

        AnalyticsScreenRepository screenRepo = mock(AnalyticsScreenRepository.class);
        AnalyticsScreenVersionRepository versionRepo = mock(AnalyticsScreenVersionRepository.class);
        PublicLinkService publicLinkService = mock(PublicLinkService.class);
        ScreenPermissionService permService = mock(ScreenPermissionService.class);
        ScreenOwnershipService ownershipService = mock(ScreenOwnershipService.class);
        NativeQueryTemplateService templateService = new NativeQueryTemplateService();
        QueryExecutionFacade facade = new QueryExecutionFacade(
                mock(DatasetQueryService.class),
                mock(MbqlToSqlService.class),
                templateService,
                mock(ScreenComplianceService.class));
        AnalysisQueryGateway gateway = mock(AnalysisQueryGateway.class);

        when(screenRepo.findById(71L)).thenReturn(Optional.of(screen));
        when(versionRepo.findFirstByScreenIdAndCurrentPublishedTrue(71L)).thenReturn(Optional.of(published));
        when(permService.snapshot(any(), any(), any(PlatformContext.class))).thenReturn(PermissionSnapshot.readOnly());

        ScreenDataScope deptsScope = new ScreenDataScope(
                true,
                false,
                "DEPTS",
                List.of("D02", "D01"),
                Map.of("D02", "财务部", "D01", "规划部"),
                "policy-v1",
                "department_scoped");
        when(ownershipService.resolveScreenDataScope(any(), any(), any(), any(Boolean.class))).thenReturn(deptsScope);

        QueryExecutionFacade.PreparedQuery[] capturedPrepared = new QueryExecutionFacade.PreparedQuery[1];
        when(gateway.executePreparedWithPolicy(any(), any(), any(), any(), any(Integer.class), any(), any(Boolean.class)))
                .thenAnswer(inv -> {
                    capturedPrepared[0] = inv.getArgument(1);
                    DatasetQueryService.DatasetResult ds = new DatasetQueryService.DatasetResult(
                            List.of(List.of(5)), List.of(Map.of("name", "count")), List.of(), "Asia/Shanghai");
                    AnalysisQueryGateway.AnalysisQueryResult qr = new AnalysisQueryGateway.AnalysisQueryResult(
                            "q1", List.of(Map.of("name", "count")), List.of(List.of(5)), 1, false, false, 3L, "chk");
                    return new AnalysisQueryGateway.GatewayExecution(qr, ds);
                });

        ScreenPublishedQueryService service = new ScreenPublishedQueryService(
                screenRepo, versionRepo, publicLinkService, permService, ownershipService, templateService, facade, gateway, objectMapper);

        AnalyticsUser viewer = new AnalyticsUser();
        viewer.setId(22L);
        viewer.setPlatformUsername("zhangsan");
        viewer.setActive(true);

        MockHttpServletRequest httpReq = new MockHttpServletRequest("POST", "/api/dataset");
        httpReq.addHeader("X-DTS-Dept-Code", "D02");
        httpReq.addHeader("X-DTS-Roles", "ROLE_EMPLOYEE");

        // Case 1: Empty deptId activates optional block with IN (?, ?, ?, ?) for D02 + D01
        JsonNode emptyFilterReq = objectMapper.readTree("""
            {
              "type": "screen-component",
              "parameters": [{"name": "deptId", "value": ""}],
              "queryContext": {
                "source": "screen-component",
                "componentId": "kpi-node-rate",
                "runtimeMeta": {"screenId": 71, "screenMode": "published"}
              }
            }
            """);
        var okOutcome = service.execute(viewer, emptyFilterReq, httpReq, DatasetQueryService.DatasetConstraints.defaults(), false);
        assertThat(okOutcome.succeeded()).isTrue();
        assertThat(capturedPrepared[0].sql()).contains("AND d.dept IN (?, ?, ?, ?)");
        assertThat(capturedPrepared[0].bindings()).containsExactly("D02", "D01", "财务部", "规划部");

        // Case 2: Out-of-scope deptId ("研发二部") is rejected with 403
        JsonNode tamperedDeptReq = objectMapper.readTree("""
            {
              "type": "screen-component",
              "parameters": [{"name": "deptId", "value": "研发二部"}],
              "queryContext": {
                "source": "screen-component",
                "componentId": "kpi-node-rate",
                "runtimeMeta": {"screenId": 71, "screenMode": "published"}
              }
            }
            """);
        var deniedOutcome = service.execute(viewer, tamperedDeptReq, httpReq, DatasetQueryService.DatasetConstraints.defaults(), false);
        assertThat(deniedOutcome.succeeded()).isFalse();
        assertThat(deniedOutcome.errorStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(deniedOutcome.errorCode()).isEqualTo("SEC_DEPT_OUT_OF_SCOPE");

        // Case 3: Un-parameterized project dropdown query injects AND (d.dept IN (...)) before ORDER BY
        JsonNode dropdownReq = objectMapper.readTree("""
            {
              "type": "screen-component",
              "queryContext": {
                "source": "screen-component",
                "componentId": "filter-project",
                "runtimeMeta": {"screenId": 71, "screenMode": "published"}
              }
            }
            """);
        var dropdownOutcome = service.execute(viewer, dropdownReq, httpReq, DatasetQueryService.DatasetConstraints.defaults(), false);
        assertThat(dropdownOutcome.succeeded()).isTrue();
        assertThat(capturedPrepared[0].sql()).contains("WHERE d.project_no IS NOT NULL AND (d.dept IN (?, ?, ?, ?)) ORDER BY d.project_no");
    }

    @Test
    void datasetResourceBlocksViewerRawAdhocSqlAndClientSqlInScreenComponent() throws Exception {
        AnalyticsSessionService sessionService = mock(AnalyticsSessionService.class);
        AnalyticsUser viewer = new AnalyticsUser();
        viewer.setId(22L);
        viewer.setSuperuser(false);
        viewer.setActive(true);
        when(sessionService.resolveUser(any())).thenReturn(Optional.of(viewer));

        DatasetResource resource = new DatasetResource(
                sessionService,
                mock(QueryCacheService.class),
                mock(QueryPermissionService.class),
                mock(QueryExecutionFacade.class),
                mock(AnalysisQueryGateway.class),
                mock(ScreenPublishedQueryService.class),
                mock(ScreenPermissionService.class),
                mock(AnalyticsScreenRepository.class));

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/dataset");
        req.addHeader("X-DTS-Roles", "ROLE_EMPLOYEE");
        req.addHeader("X-DTS-Dept-Code", "D02");

        JsonNode rawSql = objectMapper.readTree("""
            {"database": 2, "type": "native", "native": {"query": "SELECT * FROM biz_dwd_project_node_v2"}}
            """);
        ResponseEntity<?> adhocResp = resource.run(rawSql, req);
        assertThat(adhocResp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        JsonNode hybridTamper = objectMapper.readTree("""
            {"type": "screen-component", "native": {"query": "SELECT 1"}, "queryContext": {"componentId": "c1"}}
            """);
        ResponseEntity<?> hybridResp = resource.run(hybridTamper, req);
        assertThat(hybridResp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
}
