package com.yuzhi.dts.analytics.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenAccess;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenVersion;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenAccessRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenVersionRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsUserRepository;
import com.yuzhi.dts.analytics.service.AnalyticsConsumerClassificationService;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.DatasetQueryService;
import com.yuzhi.dts.analytics.service.MbqlToSqlService;
import com.yuzhi.dts.analytics.service.NativeQueryTemplateService;
import com.yuzhi.dts.analytics.service.ProjectCockpitService;
import com.yuzhi.dts.analytics.service.ProjectCockpitSettingsService;
import com.yuzhi.dts.analytics.service.PublicLinkService;
import com.yuzhi.dts.analytics.service.QueryCacheService;
import com.yuzhi.dts.analytics.service.QueryExecutionFacade;
import com.yuzhi.dts.analytics.service.QueryPermissionService;
import com.yuzhi.dts.analytics.service.ScreenAiGenerationService;
import com.yuzhi.dts.analytics.service.ScreenAuditService;
import com.yuzhi.dts.analytics.service.ScreenComplianceService;
import com.yuzhi.dts.analytics.service.ScreenEditLockService;
import com.yuzhi.dts.analytics.service.ScreenImportService;
import com.yuzhi.dts.analytics.service.ScreenOwnershipService;
import com.yuzhi.dts.analytics.service.ScreenOwnershipService.ScreenDataScope;
import com.yuzhi.dts.analytics.service.ScreenPermissionService;
import com.yuzhi.dts.analytics.service.ScreenPermissionService.PermissionSnapshot;
import com.yuzhi.dts.analytics.service.ScreenPublishedQueryService;
import com.yuzhi.dts.analytics.service.ScreenServerRenderExportService;
import com.yuzhi.dts.analytics.service.ScreenSpecValidator;
import com.yuzhi.dts.analytics.service.ScreenWarmupService;
import com.yuzhi.dts.analytics.service.analysis.AnalysisQueryGateway;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import java.util.LinkedHashMap;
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

    @Test
    void publishedScreenQueryCoversLeadDeptFilterDeptAliasedDropdownsAndDerivedSubqueries() throws Exception {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(19L);
        screen.setArchived(false);

        AnalyticsScreenVersion published = new AnalyticsScreenVersion();
        published.setScreenId(19L);
        published.setVersionNo(2);
        published.setCurrentPublished(true);
        published.setComponentsJson("""
            [
              {
                "id": "risk-kpi-total",
                "type": "number-card",
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT count(*) AS v FROM public.biz_ads_eqp_risk_board b WHERE 1=1 [[AND b.lead_dept = {{leadDept}}]]",
                    "parameterBindings": [{"name": "leadDept", "variableKey": "leadDept"}]
                  }
                }
              },
              {
                "id": "eqp-filter-unit",
                "type": "filter-select",
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT DISTINCT resp_unit AS label, resp_unit AS value FROM public.biz_ads_eqp_tracking_board WHERE resp_unit IS NOT NULL ORDER BY resp_unit"
                  }
                }
              },
              {
                "id": "pat-filter-patentType",
                "type": "filter-select",
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT patent_type_name AS label, patent_type_code AS value FROM public.dim_patent_type WHERE patent_type_code IN (SELECT patent_type_code FROM public.biz_ads_patent_board) ORDER BY type_order"
                  }
                }
              },
              {
                "id": "fr-filter-filterYear",
                "type": "filter-select",
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": "{{DATABASE_ID}}",
                    "query": "SELECT y::text AS label, y::text AS value FROM (SELECT DISTINCT GENERATE_SERIES(EXTRACT(YEAR FROM d.cycle_start_date)::int, EXTRACT(YEAR FROM d.cycle_end_date)::int) AS y FROM public.biz_ads_research_fund_status d WHERE d.cycle_start_date IS NOT NULL AND d.cycle_end_date IS NOT NULL) years ORDER BY y DESC"
                  }
                }
              },
              {
                "id": "unscoped-inst-kpi",
                "type": "number-card",
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT COALESCE(SUM(q.new_issue_cnt), 0) AS v FROM biz_ads_quality_kpi_v2 q"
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

        when(screenRepo.findById(19L)).thenReturn(Optional.of(screen));
        when(versionRepo.findFirstByScreenIdAndCurrentPublishedTrue(19L)).thenReturn(Optional.of(published));
        when(permService.snapshot(any(), any(), any(PlatformContext.class))).thenReturn(PermissionSnapshot.readOnly());

        ScreenDataScope deptsScope = new ScreenDataScope(
                true,
                false,
                "DEPTS",
                List.of("1202", "2201"),
                Map.of("1202", "财务部", "2201", "动力室"),
                "policy-v2",
                "department_scoped");
        when(ownershipService.resolveScreenDataScope(any(), any(), any(), any(Boolean.class))).thenReturn(deptsScope);

        QueryExecutionFacade.PreparedQuery[] capturedPrepared = new QueryExecutionFacade.PreparedQuery[1];
        when(gateway.executePreparedWithPolicy(any(), any(), any(), any(), any(Integer.class), any(), any(Boolean.class)))
                .thenAnswer(inv -> {
                    capturedPrepared[0] = inv.getArgument(1);
                    DatasetQueryService.DatasetResult ds = new DatasetQueryService.DatasetResult(
                            List.of(List.of(3)), List.of(Map.of("name", "v")), List.of(), "Asia/Shanghai");
                    AnalysisQueryGateway.AnalysisQueryResult qr = new AnalysisQueryGateway.AnalysisQueryResult(
                            "q2", List.of(Map.of("name", "v")), List.of(List.of(3)), 1, false, false, 2L, "chk");
                    return new AnalysisQueryGateway.GatewayExecution(qr, ds);
                });

        ScreenPublishedQueryService service = new ScreenPublishedQueryService(
                screenRepo, versionRepo, publicLinkService, permService, ownershipService, templateService, facade, gateway, objectMapper);

        AnalyticsUser viewer = new AnalyticsUser();
        viewer.setId(23L);
        viewer.setPlatformUsername("test1");
        viewer.setActive(true);

        MockHttpServletRequest httpReq = new MockHttpServletRequest("POST", "/api/dataset");
        httpReq.addHeader("X-DTS-Dept-Code", "1202");
        httpReq.addHeader("X-DTS-Roles", "ROLE_EMPLOYEE");

        // 1. Screen 19 leadDept optional block is recognized and expanded to IN (?, ?, ?, ?)
        JsonNode leadDeptReq = objectMapper.readTree("""
            {
              "type": "screen-component",
              "queryContext": {
                "source": "screen-component",
                "componentId": "risk-kpi-total",
                "globalVariables": {"leadDept": ""},
                "runtimeMeta": {"screenId": 19, "screenMode": "published"}
              }
            }
            """);
        var leadOutcome = service.execute(viewer, leadDeptReq, httpReq, DatasetQueryService.DatasetConstraints.defaults(), false);
        assertThat(leadOutcome.succeeded()).isTrue();
        assertThat(capturedPrepared[0].sql()).contains("AND b.lead_dept IN (?, ?, ?, ?)");
        assertThat(capturedPrepared[0].bindings()).containsExactly("1202", "2201", "财务部", "动力室");

        // 2. Screen 17 resp_unit AS label/value dropdown injects WHERE predicate before ORDER BY (no _dts_scoped alias error)
        JsonNode unitDropdownReq = objectMapper.readTree("""
            {
              "type": "screen-component",
              "queryContext": {
                "source": "screen-component",
                "componentId": "eqp-filter-unit",
                "runtimeMeta": {"screenId": 19, "screenMode": "published"}
              }
            }
            """);
        var unitOutcome = service.execute(viewer, unitDropdownReq, httpReq, DatasetQueryService.DatasetConstraints.defaults(), false);
        assertThat(unitOutcome.succeeded()).isTrue();
        assertThat(capturedPrepared[0].sql())
                .contains("WHERE resp_unit IS NOT NULL AND (resp_unit IN (?, ?, ?, ?)) ORDER BY resp_unit")
                .doesNotContain("_dts_scoped");

        // 3. Screen 53 dim_patent_type dictionary lookup with IN subquery is allowed
        JsonNode dictReq = objectMapper.readTree("""
            {
              "type": "screen-component",
              "queryContext": {
                "source": "screen-component",
                "componentId": "pat-filter-patentType",
                "runtimeMeta": {"screenId": 19, "screenMode": "published"}
              }
            }
            """);
        var dictOutcome = service.execute(viewer, dictReq, httpReq, DatasetQueryService.DatasetConstraints.defaults(), false);
        assertThat(dictOutcome.succeeded()).isTrue();

        // 4. Screen 48 {{DATABASE_ID}} placeholder + EXTRACT(YEAR FROM ...) inside derived subquery scopes via bridge table
        JsonNode yearReq = objectMapper.readTree("""
            {
              "type": "screen-component",
              "queryContext": {
                "source": "screen-component",
                "componentId": "fr-filter-filterYear",
                "runtimeMeta": {"screenId": 19, "screenMode": "published"}
              }
            }
            """);
        var yearOutcome = service.execute(viewer, yearReq, httpReq, DatasetQueryService.DatasetConstraints.defaults(), false);
        assertThat(yearOutcome.succeeded()).isTrue();
        assertThat(capturedPrepared[0].databaseId()).isEqualTo(2L);
        assertThat(capturedPrepared[0].sql())
                .contains("EXTRACT(YEAR FROM d.cycle_start_date)")
                .contains(
                        "FROM (SELECT * FROM public.biz_ads_research_fund_status _dts_base WHERE EXISTS "
                                + "(SELECT 1 FROM public.biz_ads_research_fund_department _dts_dept WHERE "
                                + "_dts_dept.research_fund_id = _dts_base.research_fund_id AND "
                                + "_dts_dept.dept_name IN (?, ?, ?, ?))) d");

        // 5. Unscoped summary table without department column fails closed for DEPTS viewer
        JsonNode unscopedReq = objectMapper.readTree("""
            {
              "type": "screen-component",
              "queryContext": {
                "source": "screen-component",
                "componentId": "unscoped-inst-kpi",
                "runtimeMeta": {"screenId": 19, "screenMode": "published"}
              }
            }
            """);
        var unscopedOutcome = service.execute(viewer, unscopedReq, httpReq, DatasetQueryService.DatasetConstraints.defaults(), false);
        assertThat(unscopedOutcome.succeeded()).isFalse();
        assertThat(unscopedOutcome.errorStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(unscopedOutcome.errorCode()).isEqualTo("SEC_SCOPE_COLUMN_UNRESOLVED");
    }

    @Test
    void projectCockpitIsolatesStandaloneEndpointsAndRequiresPublishedComponentBindingForScreenScope() {
        AnalyticsUser deptLeader = new AnalyticsUser();
        deptLeader.setId(42L);
        deptLeader.setPlatformUsername("leader01");
        deptLeader.setActive(true);
        deptLeader.setSuperuser(false);

        AnalyticsSessionService sessionService = mock(AnalyticsSessionService.class);
        when(sessionService.resolveUser(any())).thenReturn(Optional.of(deptLeader));

        // Screen 10: Finance SQL screen (does NOT contain any /project-cockpit/screen/* component)
        AnalyticsScreen financeScreen = new AnalyticsScreen();
        financeScreen.setId(10L);
        financeScreen.setArchived(false);

        AnalyticsScreenVersion financePublished = new AnalyticsScreenVersion();
        financePublished.setScreenId(10L);
        financePublished.setVersionNo(1);
        financePublished.setCurrentPublished(true);
        financePublished.setComponentsJson("""
            [{"id":"fin-kpi","type":"number-card","dataSource":{"sourceType":"sql","sqlConfig":{"databaseId":2,"query":"SELECT 1"}}}]
            """);

        // Screen 21: Project Management Command Center screen (published page binds /bi/api/project-cockpit/screen/overview)
        AnalyticsScreen projectScreen = new AnalyticsScreen();
        projectScreen.setId(21L);
        projectScreen.setArchived(false);

        AnalyticsScreenVersion projectPublished = new AnalyticsScreenVersion();
        projectPublished.setScreenId(21L);
        projectPublished.setVersionNo(2);
        projectPublished.setCurrentPublished(true);
        projectPublished.setComponentsJson("[]");
        projectPublished.setPagesJson("""
            [
              {
                "id": "page-overview",
                "components": [
                  {
                    "id": "proj-overview-card",
                    "type": "number-card",
                    "dataSource": {
                      "sourceType": "api",
                      "apiConfig": { "url": "/bi/api/project-cockpit/screen/overview" }
                    }
                  }
                ]
              }
            ]
            """);

        AnalyticsScreenRepository screenRepo = mock(AnalyticsScreenRepository.class);
        AnalyticsScreenVersionRepository versionRepo = mock(AnalyticsScreenVersionRepository.class);
        ScreenPermissionService permService = mock(ScreenPermissionService.class);
        ScreenOwnershipService ownershipService = mock(ScreenOwnershipService.class);
        ProjectCockpitService cockpitService = mock(ProjectCockpitService.class);

        when(screenRepo.findById(10L)).thenReturn(Optional.of(financeScreen));
        when(screenRepo.findById(21L)).thenReturn(Optional.of(projectScreen));
        when(versionRepo.findFirstByScreenIdAndCurrentPublishedTrue(10L)).thenReturn(Optional.of(financePublished));
        when(versionRepo.findFirstByScreenIdAndCurrentPublishedTrue(21L)).thenReturn(Optional.of(projectPublished));
        when(permService.snapshot(any(), any(), any(PlatformContext.class))).thenReturn(PermissionSnapshot.readOnly());

        ScreenDataScope allScreenScope = new ScreenDataScope(
                true, false, "ALL", List.of(), Map.of(), "pv-all", "screen_all_depts_grant");
        when(ownershipService.resolveScreenDataScope(any(), any(), any(), any(Boolean.class))).thenReturn(allScreenScope);

        ProjectCockpitService.Filters[] capturedFilters = new ProjectCockpitService.Filters[1];
        when(cockpitService.summary(any())).thenAnswer(inv -> {
            capturedFilters[0] = inv.getArgument(0);
            return objectMapper.createObjectNode().put("ok", true);
        });
        when(cockpitService.drillDetail(any(), any(), any(), any())).thenAnswer(inv -> {
            capturedFilters[0] = inv.getArgument(1);
            return objectMapper.createObjectNode().put("ok", true);
        });
        when(cockpitService.screenOverview(any())).thenAnswer(inv -> {
            capturedFilters[0] = inv.getArgument(0);
            return objectMapper.createObjectNode().put("ok", true);
        });

        ProjectCockpitResource resource = new ProjectCockpitResource(
                sessionService,
                cockpitService,
                mock(ProjectCockpitSettingsService.class),
                screenRepo,
                versionRepo,
                permService,
                ownershipService,
                objectMapper);

        // 1. Standalone cockpit (/summary and /drill/*) ignores screenId even when screen 21 has ALL grant
        MockHttpServletRequest standaloneSummaryReq = new MockHttpServletRequest("GET", "/api/project-cockpit/summary");
        standaloneSummaryReq.addHeader("X-DTS-User", "leader01");
        standaloneSummaryReq.addHeader("X-DTS-Dept-Code", "1202");
        standaloneSummaryReq.addHeader("X-DTS-Roles", "ROLE_DEPT_LEADER");
        standaloneSummaryReq.setParameter("screenId", "21");

        ResponseEntity<?> summaryResp = resource.summary(null, null, null, null, null, standaloneSummaryReq);
        assertThat(summaryResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(capturedFilters[0].viewerScopeMode()).isEqualTo("DEPTS");
        assertThat(capturedFilters[0].allowedDepts()).containsExactly("1202");

        MockHttpServletRequest standaloneDrillReq = new MockHttpServletRequest("GET", "/api/project-cockpit/drill/overdue");
        standaloneDrillReq.addHeader("X-DTS-User", "leader01");
        standaloneDrillReq.addHeader("X-DTS-Dept-Code", "1202");
        standaloneDrillReq.addHeader("X-DTS-Roles", "ROLE_DEPT_LEADER");
        standaloneDrillReq.setParameter("screenId", "10");

        ResponseEntity<?> drillResp = resource.drillDetail("overdue", null, null, null, null, null, null, null, standaloneDrillReq);
        assertThat(drillResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(capturedFilters[0].viewerScopeMode()).isEqualTo("DEPTS");
        assertThat(capturedFilters[0].allowedDepts()).containsExactly("1202");

        // 2. Finance screen (10) with ALL grant cannot be used on /screen/overview -> 403 Forbidden
        MockHttpServletRequest financeBypassReq = new MockHttpServletRequest("GET", "/api/project-cockpit/screen/overview");
        financeBypassReq.addHeader("X-DTS-User", "leader01");
        financeBypassReq.addHeader("X-DTS-Dept-Code", "1202");
        financeBypassReq.addHeader("X-DTS-Roles", "ROLE_DEPT_LEADER");
        financeBypassReq.setParameter("screenId", "10");

        ResponseEntity<?> bypassResp = resource.screenOverview(null, null, null, null, null, financeBypassReq);
        assertThat(bypassResp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // 3. Project screen (21) only binds overview, so /screen/execution?screenId=21 -> 403 Forbidden
        MockHttpServletRequest unboundSubpathReq = new MockHttpServletRequest("GET", "/api/project-cockpit/screen/execution");
        unboundSubpathReq.addHeader("X-DTS-User", "leader01");
        unboundSubpathReq.addHeader("X-DTS-Dept-Code", "1202");
        unboundSubpathReq.addHeader("X-DTS-Roles", "ROLE_DEPT_LEADER");
        unboundSubpathReq.setParameter("screenId", "21");

        ResponseEntity<?> unboundResp = resource.screenExecution(null, null, null, null, null, unboundSubpathReq);
        assertThat(unboundResp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // 4. Legitimate published Project Cockpit screen (21) + matching componentId -> 200 OK with screen ALL scope
        MockHttpServletRequest validProjectScreenReq = new MockHttpServletRequest("GET", "/api/project-cockpit/screen/overview");
        validProjectScreenReq.addHeader("X-DTS-User", "leader01");
        validProjectScreenReq.addHeader("X-DTS-Dept-Code", "1202");
        validProjectScreenReq.addHeader("X-DTS-Roles", "ROLE_DEPT_LEADER");
        validProjectScreenReq.setParameter("screenId", "21");
        validProjectScreenReq.setParameter("componentId", "proj-overview-card");

        ResponseEntity<?> validScreenResp = resource.screenOverview(null, null, null, null, null, validProjectScreenReq);
        assertThat(validScreenResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(capturedFilters[0].viewerScopeMode()).isEqualTo("ALL");
    }

    @Test
    void reselectingSelfDeptOrSpecificDeptsOverwritesPriorAllDeptsInSingleAndBatchGrants() throws Exception {
        AnalyticsUser instAdmin = new AnalyticsUser();
        instAdmin.setId(9L);
        instAdmin.setPlatformUsername("xiezm");
        instAdmin.setActive(true);
        instAdmin.setSuperuser(false);

        AnalyticsUser deptLeader = new AnalyticsUser();
        deptLeader.setId(15L);
        deptLeader.setPlatformUsername("dept_leader_1203");
        deptLeader.setActive(true);
        deptLeader.setSuperuser(false);

        AnalyticsUser targetViewer = new AnalyticsUser();
        targetViewer.setId(23L);
        targetViewer.setPlatformUsername("test1");
        targetViewer.setActive(true);
        targetViewer.setSuperuser(false);

        AnalyticsScreen screen10 = new AnalyticsScreen();
        screen10.setId(10L);
        screen10.setCreatorId(9L);
        screen10.setArchived(false);

        AnalyticsScreenVersion published10 = new AnalyticsScreenVersion();
        published10.setScreenId(10L);
        published10.setVersionNo(1);
        published10.setCurrentPublished(true);

        AnalyticsSessionService sessionService = mock(AnalyticsSessionService.class);
        AnalyticsScreenRepository screenRepo = mock(AnalyticsScreenRepository.class);
        AnalyticsScreenAccessRepository accessRepo = mock(AnalyticsScreenAccessRepository.class);
        AnalyticsScreenVersionRepository versionRepo = mock(AnalyticsScreenVersionRepository.class);
        ScreenPermissionService permService = mock(ScreenPermissionService.class);

        Map<String, AnalyticsScreenAccess> store = new LinkedHashMap<>();
        when(accessRepo.findByScreenIdAndGranteeTypeAndGranteeId(any(), any(), any())).thenAnswer(inv -> {
            String key = inv.getArgument(0) + ":" + inv.getArgument(1) + ":" + inv.getArgument(2);
            return Optional.ofNullable(store.get(key));
        });
        when(accessRepo.findByScreenId(any())).thenAnswer(inv -> {
            Long sid = inv.getArgument(0);
            return store.values().stream().filter(a -> sid.equals(a.getScreenId())).toList();
        });
        when(accessRepo.save(any())).thenAnswer(inv -> {
            AnalyticsScreenAccess row = inv.getArgument(0);
            if (row.getId() == null) {
                row.setId((long) (store.size() + 100));
            }
            store.put(row.getScreenId() + ":" + row.getGranteeType() + ":" + row.getGranteeId(), row);
            return row;
        });

        when(screenRepo.findById(10L)).thenReturn(Optional.of(screen10));
        when(screenRepo.findAllById(any())).thenReturn(List.of(screen10));
        when(versionRepo.findFirstByScreenIdAndCurrentPublishedTrue(10L)).thenReturn(Optional.of(published10));
        when(versionRepo.findAllByScreenIdInAndCurrentPublishedTrue(any())).thenReturn(List.of(published10));
        when(permService.snapshot(any(), any(), any(PlatformContext.class))).thenReturn(PermissionSnapshot.all());

        ScreenOwnershipService ownershipService = new ScreenOwnershipService(accessRepo);
        ScreenResource resource = new ScreenResource(
                sessionService,
                screenRepo,
                accessRepo,
                versionRepo,
                mock(AnalyticsUserRepository.class),
                permService,
                ownershipService,
                mock(ScreenAuditService.class),
                mock(ScreenEditLockService.class),
                mock(ScreenWarmupService.class),
                mock(ScreenAiGenerationService.class),
                mock(ScreenComplianceService.class),
                mock(ScreenServerRenderExportService.class),
                mock(ScreenSpecValidator.class),
                mock(PublicLinkService.class),
                mock(AnalyticsConsumerClassificationService.class),
                mock(ScreenImportService.class),
                objectMapper);

        when(sessionService.resolveUser(any())).thenReturn(Optional.of(instAdmin));
        MockHttpServletRequest adminReq = new MockHttpServletRequest("PUT", "/api/screens/10/grants");
        adminReq.addHeader("X-DTS-User", "xiezm");
        adminReq.addHeader("X-DTS-Dept-Code", "1204");
        adminReq.addHeader("X-DTS-Roles", "ROLE_OP_ADMIN");

        PlatformContext test1Ctx = new PlatformContext("2201", "SECRET", "ROLE_EMPLOYEE");

        // 1. Grant "全所部门" on Screen 10 -> test1 gets ALL
        ResponseEntity<?> grantAllResp = resource.addGrant(
                10L,
                objectMapper.readTree("""
                    {"granteeType":"USER","granteeId":"test1","permission":"VIEWER","extraDeptCodes":["__ALL_DEPTS__"],"mergeExtraDepts":false}
                    """),
                adminReq);
        assertThat(grantAllResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ownershipService.resolveScreenDataScope(screen10, targetViewer, test1Ctx, true).scope()).isEqualTo("ALL");

        // 2. Re-select "本部门 + 指定部门" (1202) in single-screen form -> overwrites __ALL_DEPTS__ to ["1202"]
        ResponseEntity<?> setSpecificResp = resource.addGrant(
                10L,
                objectMapper.readTree("""
                    {"granteeType":"USER","granteeId":"test1","permission":"VIEWER","extraDeptCodes":["1202"],"mergeExtraDepts":false}
                    """),
                adminReq);
        assertThat(setSpecificResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        ScreenDataScope afterSpecific = ownershipService.resolveScreenDataScope(screen10, targetViewer, test1Ctx, true);
        assertThat(afterSpecific.scope()).isEqualTo("DEPTS");
        assertThat(afterSpecific.deptCodes()).containsExactly("2201", "1202");

        // 3. Inline "+部门" on existing row (mergeExtraDepts=true) -> appends 1203 onto ["1202"]
        ResponseEntity<?> appendResp = resource.addGrant(
                10L,
                objectMapper.readTree("""
                    {"granteeType":"USER","granteeId":"test1","permission":"VIEWER","extraDeptCodes":["1203"],"mergeExtraDepts":true}
                    """),
                adminReq);
        assertThat(appendResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ownershipService.resolveScreenDataScope(screen10, targetViewer, test1Ctx, true).deptCodes())
                .containsExactly("2201", "1202", "1203");

        // 4. Grant "全所部门" again, then re-select "仅本部门" (extraDeptCodes=[], mergeExtraDepts=false) -> reverts to ["2201"]
        resource.addGrant(
                10L,
                objectMapper.readTree("""
                    {"granteeType":"USER","granteeId":"test1","permission":"VIEWER","extraDeptCodes":["__ALL_DEPTS__"],"mergeExtraDepts":false}
                    """),
                adminReq);
        assertThat(ownershipService.resolveScreenDataScope(screen10, targetViewer, test1Ctx, true).scope()).isEqualTo("ALL");

        ResponseEntity<?> resetToSelfResp = resource.addGrant(
                10L,
                objectMapper.readTree("""
                    {"granteeType":"USER","granteeId":"test1","permission":"VIEWER","extraDeptCodes":[],"mergeExtraDepts":false}
                    """),
                adminReq);
        assertThat(resetToSelfResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        ScreenDataScope afterResetSelf = ownershipService.resolveScreenDataScope(screen10, targetViewer, test1Ctx, true);
        assertThat(afterResetSelf.scope()).isEqualTo("DEPTS");
        assertThat(afterResetSelf.deptCodes()).containsExactly("2201");

        // 5. Batch grant: ALL -> CUSTOM (1202) -> SELF ([]) also overwrites prior __ALL_DEPTS__
        ResponseEntity<?> batchAllResp = resource.batchAddGrants(
                objectMapper.readTree("""
                    {"screenIds":[10],"targets":[{"granteeType":"USER","granteeId":"test1"}],"permission":"VIEWER","extraDeptCodes":["__ALL_DEPTS__"],"mergeExtraDepts":false}
                    """),
                adminReq);
        assertThat(batchAllResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ownershipService.resolveScreenDataScope(screen10, targetViewer, test1Ctx, true).scope()).isEqualTo("ALL");

        ResponseEntity<?> batchCustomResp = resource.batchAddGrants(
                objectMapper.readTree("""
                    {"screenIds":[10],"targets":[{"granteeType":"USER","granteeId":"test1"}],"permission":"VIEWER","extraDeptCodes":["1202"],"mergeExtraDepts":false}
                    """),
                adminReq);
        assertThat(batchCustomResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ownershipService.resolveScreenDataScope(screen10, targetViewer, test1Ctx, true).deptCodes())
                .containsExactly("2201", "1202");

        ResponseEntity<?> batchSelfResp = resource.batchAddGrants(
                objectMapper.readTree("""
                    {"screenIds":[10],"targets":[{"granteeType":"USER","granteeId":"test1"}],"permission":"VIEWER","extraDeptCodes":[],"mergeExtraDepts":false}
                    """),
                adminReq);
        assertThat(batchSelfResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ownershipService.resolveScreenDataScope(screen10, targetViewer, test1Ctx, true).deptCodes())
                .containsExactly("2201");

        // 6. Non-institute SELF_DEPT leader cannot pass mergeExtraDepts=false to wipe an institute ALL grant
        resource.addGrant(
                10L,
                objectMapper.readTree("""
                    {"granteeType":"USER","granteeId":"test1","permission":"VIEWER","extraDeptCodes":["__ALL_DEPTS__"],"mergeExtraDepts":false}
                    """),
                adminReq);
        when(sessionService.resolveUser(any())).thenReturn(Optional.of(deptLeader));
        when(permService.snapshot(any(), any(), any(PlatformContext.class))).thenReturn(PermissionSnapshot.readOnly());
        MockHttpServletRequest selfDeptReq = new MockHttpServletRequest("PUT", "/api/screens/10/grants");
        selfDeptReq.addHeader("X-DTS-User", "dept_leader_1203");
        selfDeptReq.addHeader("X-DTS-Dept-Code", "1203");
        selfDeptReq.addHeader("X-DTS-Roles", "ROLE_DEPT_LEADER");

        ResponseEntity<?> selfDeptShareResp = resource.addGrant(
                10L,
                objectMapper.readTree("""
                    {"granteeType":"USER","granteeId":"test1","permission":"VIEWER","extraDeptCodes":["1203"],"mergeExtraDepts":false}
                    """),
                selfDeptReq);
        assertThat(selfDeptShareResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ownershipService.resolveScreenDataScope(screen10, targetViewer, test1Ctx, true).scope()).isEqualTo("ALL");
    }

    @Test
    void managerGrantCarriesDataScopeAndKeepsDeptsWhenUpgradedFromViewer() throws Exception {
        AnalyticsUser instAdmin = new AnalyticsUser();
        instAdmin.setId(9L);
        instAdmin.setPlatformUsername("xiezm");
        instAdmin.setActive(true);
        instAdmin.setSuperuser(false);

        AnalyticsUser plainOwner = new AnalyticsUser();
        plainOwner.setId(31L);
        plainOwner.setPlatformUsername("owner_plain");
        plainOwner.setActive(true);
        plainOwner.setSuperuser(false);

        AnalyticsUser target = new AnalyticsUser();
        target.setId(23L);
        target.setPlatformUsername("test1");
        target.setActive(true);
        target.setSuperuser(false);

        AnalyticsScreen screen10 = new AnalyticsScreen();
        screen10.setId(10L);
        screen10.setCreatorId(9L);
        screen10.setArchived(false);

        AnalyticsScreenVersion published10 = new AnalyticsScreenVersion();
        published10.setScreenId(10L);
        published10.setVersionNo(1);
        published10.setCurrentPublished(true);

        AnalyticsSessionService sessionService = mock(AnalyticsSessionService.class);
        AnalyticsScreenRepository screenRepo = mock(AnalyticsScreenRepository.class);
        AnalyticsScreenAccessRepository accessRepo = mock(AnalyticsScreenAccessRepository.class);
        AnalyticsScreenVersionRepository versionRepo = mock(AnalyticsScreenVersionRepository.class);
        ScreenPermissionService permService = mock(ScreenPermissionService.class);

        Map<String, AnalyticsScreenAccess> store = new LinkedHashMap<>();
        when(accessRepo.findByScreenIdAndGranteeTypeAndGranteeId(any(), any(), any())).thenAnswer(inv ->
            Optional.ofNullable(store.get(inv.getArgument(0) + ":" + inv.getArgument(1) + ":" + inv.getArgument(2))));
        when(accessRepo.findByScreenId(any())).thenAnswer(inv -> {
            Long sid = inv.getArgument(0);
            return store.values().stream().filter(a -> sid.equals(a.getScreenId())).toList();
        });
        when(accessRepo.save(any())).thenAnswer(inv -> {
            AnalyticsScreenAccess row = inv.getArgument(0);
            if (row.getId() == null) {
                row.setId((long) (store.size() + 100));
            }
            store.put(row.getScreenId() + ":" + row.getGranteeType() + ":" + row.getGranteeId(), row);
            return row;
        });
        when(screenRepo.findById(10L)).thenReturn(Optional.of(screen10));
        when(versionRepo.findFirstByScreenIdAndCurrentPublishedTrue(10L)).thenReturn(Optional.of(published10));
        when(permService.snapshot(any(), any(), any(PlatformContext.class))).thenReturn(PermissionSnapshot.all());

        ScreenOwnershipService ownershipService = new ScreenOwnershipService(accessRepo);
        ScreenResource resource = new ScreenResource(
                sessionService,
                screenRepo,
                accessRepo,
                versionRepo,
                mock(AnalyticsUserRepository.class),
                permService,
                ownershipService,
                mock(ScreenAuditService.class),
                mock(ScreenEditLockService.class),
                mock(ScreenWarmupService.class),
                mock(ScreenAiGenerationService.class),
                mock(ScreenComplianceService.class),
                mock(ScreenServerRenderExportService.class),
                mock(ScreenSpecValidator.class),
                mock(PublicLinkService.class),
                mock(AnalyticsConsumerClassificationService.class),
                mock(ScreenImportService.class),
                objectMapper);

        when(sessionService.resolveUser(any())).thenReturn(Optional.of(instAdmin));
        MockHttpServletRequest adminReq = new MockHttpServletRequest("PUT", "/api/screens/10/grants");
        adminReq.addHeader("X-DTS-User", "xiezm");
        adminReq.addHeader("X-DTS-Dept-Code", "1204");
        adminReq.addHeader("X-DTS-Roles", "ROLE_OP_ADMIN");
        PlatformContext test1Ctx = new PlatformContext("2201", "SECRET", "ROLE_EMPLOYEE");

        // 1. 所级管理员授“管理者 + 指定部门”：管理者也带额外可看部门。
        ResponseEntity<?> managerCustom = resource.addGrant(
                10L,
                objectMapper.readTree("""
                    {"granteeType":"USER","granteeId":"test1","permission":"MANAGER","extraDeptCodes":["1202"],"mergeExtraDepts":false}
                    """),
                adminReq);
        assertThat(managerCustom.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.get("10:USER:test1").getPermission()).isEqualTo("MANAGER");
        assertThat(ownershipService.resolveScreenDataScope(screen10, target, test1Ctx, true).deptCodes())
                .containsExactly("2201", "1202");

        // 2. 管理者那一行点“全所部门”（查看者 + 合并）：仍是管理者，可看全所。
        ResponseEntity<?> appendAll = resource.addGrant(
                10L,
                objectMapper.readTree("""
                    {"granteeType":"USER","granteeId":"test1","permission":"VIEWER","extraDeptCodes":["__ALL_DEPTS__"],"mergeExtraDepts":true}
                    """),
                adminReq);
        assertThat(appendAll.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.get("10:USER:test1").getPermission()).isEqualTo("MANAGER");
        assertThat(ownershipService.resolveScreenDataScope(screen10, target, test1Ctx, true).scope()).isEqualTo("ALL");

        // 3. 先是“查看者 + 全所部门”，再由无所级角色的创建者升为管理者：原有全所部门保留。
        resource.addGrant(
                10L,
                objectMapper.readTree("""
                    {"granteeType":"USER","granteeId":"test1","permission":"VIEWER","extraDeptCodes":["__ALL_DEPTS__"],"mergeExtraDepts":false}
                    """),
                adminReq);
        assertThat(store.get("10:USER:test1").getPermission()).isEqualTo("VIEWER");
        screen10.setCreatorId(31L);
        when(sessionService.resolveUser(any())).thenReturn(Optional.of(plainOwner));
        MockHttpServletRequest ownerReq = new MockHttpServletRequest("PUT", "/api/screens/10/grants");
        ownerReq.addHeader("X-DTS-User", "owner_plain");
        ownerReq.addHeader("X-DTS-Dept-Code", "2201");
        ownerReq.addHeader("X-DTS-Roles", "ROLE_EMPLOYEE");

        ResponseEntity<?> upgrade = resource.addGrant(
                10L,
                objectMapper.readTree("""
                    {"granteeType":"USER","granteeId":"test1","permission":"MANAGER","mergeExtraDepts":true}
                    """),
                ownerReq);
        assertThat(upgrade.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(store.get("10:USER:test1").getPermission()).isEqualTo("MANAGER");
        assertThat(ownershipService.resolveScreenDataScope(screen10, target, test1Ctx, true).scope()).isEqualTo("ALL");

        // 4. 无所级角色的创建者仍不能给管理者授其他部门。
        ResponseEntity<?> crossDept = resource.addGrant(
                10L,
                objectMapper.readTree("""
                    {"granteeType":"USER","granteeId":"test1","permission":"MANAGER","extraDeptCodes":["1202"],"mergeExtraDepts":true}
                    """),
                ownerReq);
        assertThat(crossDept.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void publishedScreenQueryEnforcesComponentSkipCacheEvenWhenClientAllowsCache() throws Exception {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(88L);
        screen.setArchived(false);

        AnalyticsScreenVersion published = new AnalyticsScreenVersion();
        published.setScreenId(88L);
        published.setVersionNo(1);
        published.setCurrentPublished(true);
        published.setComponentsJson("""
            [
              {
                "id": "live-sql-card",
                "type": "number-card",
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT count(*) AS v FROM public.biz_ads_eqp_risk_board",
                    "skipCache": true
                  }
                }
              },
              {
                "id": "legacy-live-card",
                "type": "number-card",
                "dataSource": {
                  "type": "database",
                  "databaseConfig": {
                    "databaseId": 2,
                    "query": "SELECT count(*) AS v FROM public.biz_ads_eqp_tracking_board",
                    "skipCache": true
                  }
                }
              },
              {
                "id": "cached-sql-card",
                "type": "number-card",
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT count(*) AS v FROM public.biz_ads_eqp_risk_board"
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

        when(screenRepo.findById(88L)).thenReturn(Optional.of(screen));
        when(versionRepo.findFirstByScreenIdAndCurrentPublishedTrue(88L)).thenReturn(Optional.of(published));
        when(permService.snapshot(any(), any(), any(PlatformContext.class))).thenReturn(PermissionSnapshot.readOnly());
        when(ownershipService.resolveScreenDataScope(any(), any(), any(), any(Boolean.class))).thenReturn(
                new ScreenDataScope(true, false, "ALL", List.of(), Map.of(), "policy-all", "all"));

        Boolean[] capturedSkipCache = new Boolean[1];
        when(gateway.executePreparedWithPolicy(any(), any(), any(), any(), any(Integer.class), any(), any(Boolean.class)))
                .thenAnswer(inv -> {
                    capturedSkipCache[0] = inv.getArgument(6);
                    DatasetQueryService.DatasetResult ds = new DatasetQueryService.DatasetResult(
                            List.of(List.of(1)), List.of(Map.of("name", "v")), List.of(), "Asia/Shanghai");
                    AnalysisQueryGateway.AnalysisQueryResult qr = new AnalysisQueryGateway.AnalysisQueryResult(
                            "q-skip", List.of(Map.of("name", "v")), List.of(List.of(1)), 1, false, false, 1L, "chk");
                    return new AnalysisQueryGateway.GatewayExecution(qr, ds);
                });

        ScreenPublishedQueryService service = new ScreenPublishedQueryService(
                screenRepo, versionRepo, publicLinkService, permService, ownershipService, templateService, facade, gateway, objectMapper);

        AnalyticsUser viewer = new AnalyticsUser();
        viewer.setId(30L);
        viewer.setPlatformUsername("viewer");
        viewer.setActive(true);
        MockHttpServletRequest httpReq = new MockHttpServletRequest("POST", "/api/dataset");

        JsonNode liveReq = objectMapper.readTree("""
            {"type":"screen-component","queryContext":{"source":"screen-component","componentId":"live-sql-card","runtimeMeta":{"screenId":88,"screenMode":"published"}}}
            """);
        assertThat(service.execute(viewer, liveReq, httpReq, DatasetQueryService.DatasetConstraints.defaults(), false).succeeded()).isTrue();
        assertThat(capturedSkipCache[0]).isTrue();

        JsonNode legacyReq = objectMapper.readTree("""
            {"type":"screen-component","queryContext":{"source":"screen-component","componentId":"legacy-live-card","runtimeMeta":{"screenId":88,"screenMode":"published"}}}
            """);
        assertThat(service.execute(viewer, legacyReq, httpReq, DatasetQueryService.DatasetConstraints.defaults(), false).succeeded()).isTrue();
        assertThat(capturedSkipCache[0]).isTrue();

        JsonNode cachedReq = objectMapper.readTree("""
            {"type":"screen-component","queryContext":{"source":"screen-component","componentId":"cached-sql-card","runtimeMeta":{"screenId":88,"screenMode":"published"}}}
            """);
        assertThat(service.execute(viewer, cachedReq, httpReq, DatasetQueryService.DatasetConstraints.defaults(), false).succeeded()).isTrue();
        assertThat(capturedSkipCache[0]).isFalse();
    }

    @Test
    void publishedResearchFundQueryUsesBridgeScopeAndKeepsDeptFilterDropdownUnlocked() throws Exception {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(48L);
        screen.setArchived(false);

        AnalyticsScreenVersion published = new AnalyticsScreenVersion();
        published.setScreenId(48L);
        published.setVersionNo(2);
        published.setCurrentPublished(true);
        published.setComponentsJson("""
            [
              {
                "id": "fr-kpi-untagged",
                "type": "number-card",
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT ROUND(COALESCE(SUM(d.total_fund), 0), 2) AS value FROM public.biz_ads_research_fund_status d"
                  }
                }
              },
              {
                "id": "fr-filter-filterDept",
                "type": "filter-select",
                "config": {
                  "variableKey": "filterDept"
                },
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT DISTINCT dept.dept_name AS label, dept.dept_name AS value FROM public.biz_ads_research_fund_department dept ORDER BY 1"
                  }
                }
              },
              {
                "id": "fr-filter-filterYear",
                "type": "filter-select",
                "config": {
                  "variableKey": "filterYear"
                },
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT y::text AS label, y::text AS value FROM (SELECT DISTINCT GENERATE_SERIES(EXTRACT(YEAR FROM d.cycle_start_date)::int, EXTRACT(YEAR FROM d.cycle_end_date)::int) AS y FROM public.biz_ads_research_fund_status d WHERE d.cycle_start_date IS NOT NULL AND d.cycle_end_date IS NOT NULL [[ AND EXISTS (SELECT 1 FROM public.biz_ads_research_fund_department dept WHERE dept.research_fund_id = d.research_fund_id AND dept.dept_name = {{filterDept}}) ]]) years ORDER BY y DESC",
                    "parameterBindings": [{"name": "filterDept", "variableKey": "filterDept"}]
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

        when(screenRepo.findById(48L)).thenReturn(Optional.of(screen));
        when(versionRepo.findFirstByScreenIdAndCurrentPublishedTrue(48L)).thenReturn(Optional.of(published));
        when(permService.snapshot(any(), any(), any(PlatformContext.class))).thenReturn(PermissionSnapshot.readOnly());
        when(ownershipService.resolveScreenDataScope(any(), any(), any(), any(Boolean.class))).thenReturn(
                new ScreenDataScope(
                        true,
                        false,
                        "DEPTS",
                        List.of("1202", "2201"),
                        Map.of("1202", "总体室", "2201", "动力室"),
                        "policy-rf",
                        "department_scoped"));

        QueryExecutionFacade.PreparedQuery[] captured = new QueryExecutionFacade.PreparedQuery[1];
        when(gateway.executePreparedWithPolicy(any(), any(), any(), any(), any(Integer.class), any(), any(Boolean.class)))
                .thenAnswer(inv -> {
                    captured[0] = inv.getArgument(1);
                    DatasetQueryService.DatasetResult ds = new DatasetQueryService.DatasetResult(
                            List.of(List.of(100)), List.of(Map.of("name", "value")), List.of(), "Asia/Shanghai");
                    AnalysisQueryGateway.AnalysisQueryResult qr = new AnalysisQueryGateway.AnalysisQueryResult(
                            "q-rf", List.of(Map.of("name", "value")), List.of(List.of(100)), 1, false, false, 1L, "chk");
                    return new AnalysisQueryGateway.GatewayExecution(qr, ds);
                });

        ScreenPublishedQueryService service = new ScreenPublishedQueryService(
                screenRepo, versionRepo, publicLinkService, permService, ownershipService, templateService, facade, gateway, objectMapper);

        AnalyticsUser viewer = new AnalyticsUser();
        viewer.setId(44L);
        viewer.setPlatformUsername("rf_viewer");
        viewer.setActive(true);
        MockHttpServletRequest httpReq = new MockHttpServletRequest("POST", "/api/dataset");
        httpReq.addHeader("X-DTS-Dept-Code", "2201");
        httpReq.addHeader("X-DTS-Roles", "ROLE_EMPLOYEE");

        // 1. Untagged top-level query on biz_ads_research_fund_status enforces EXISTS against bridge table
        JsonNode untaggedReq = objectMapper.readTree("""
            {"type":"screen-component","queryContext":{"source":"screen-component","componentId":"fr-kpi-untagged","globalVariables":{"filterDept":""},"runtimeMeta":{"screenId":48,"screenMode":"published"}}}
            """);
        var untaggedOutcome = service.execute(viewer, untaggedReq, httpReq, DatasetQueryService.DatasetConstraints.defaults(), false);
        assertThat(untaggedOutcome.succeeded()).isTrue();
        assertThat(captured[0].sql())
                .contains(
                        "WHERE (EXISTS (SELECT 1 FROM public.biz_ads_research_fund_department _dts_dept "
                                + "WHERE _dts_dept.research_fund_id = d.research_fund_id "
                                + "AND _dts_dept.dept_name IN (?, ?, ?, ?)))");
        assertThat(captured[0].bindings()).containsExactly("1202", "2201", "总体室", "动力室");

        // 2. Department dropdown keeps all authorized departments selectable even after selecting 动力室
        JsonNode deptDropdownReq = objectMapper.readTree("""
            {"type":"screen-component","queryContext":{"source":"screen-component","componentId":"fr-filter-filterDept","globalVariables":{"filterDept":"动力室"},"runtimeMeta":{"screenId":48,"screenMode":"published"}}}
            """);
        var deptDropdownOutcome = service.execute(viewer, deptDropdownReq, httpReq, DatasetQueryService.DatasetConstraints.defaults(), false);
        assertThat(deptDropdownOutcome.succeeded()).isTrue();
        assertThat(captured[0].sql()).contains("WHERE (dept.dept_name IN (?, ?, ?, ?)) ORDER BY 1");
        assertThat(captured[0].bindings()).containsExactly("1202", "2201", "总体室", "动力室");

        // 3. Year dropdown with {{filterDept}} narrows to selected in-scope department via bridge EXISTS IN
        JsonNode yearReq = objectMapper.readTree("""
            {"type":"screen-component","parameters":[{"name":"filterDept","value":"动力室"}],"queryContext":{"source":"screen-component","componentId":"fr-filter-filterYear","globalVariables":{"filterDept":"动力室"},"runtimeMeta":{"screenId":48,"screenMode":"published"}}}
            """);
        var yearOutcome = service.execute(viewer, yearReq, httpReq, DatasetQueryService.DatasetConstraints.defaults(), false);
        assertThat(yearOutcome.succeeded()).isTrue();
        assertThat(captured[0].sql())
                .contains("dept.research_fund_id = d.research_fund_id AND dept.dept_name IN (?, ?)");
        assertThat(captured[0].bindings()).containsExactly("2201", "动力室");
    }
}
