package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenDeptMigrationRecord;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenVersion;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenDeptMigrationRecordRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenVersionRepository;
import com.yuzhi.dts.analytics.service.ScreenDeptBindingMigrationService.ApplyRequest;
import com.yuzhi.dts.analytics.service.ScreenDeptBindingMigrationService.ApplyResponse;
import com.yuzhi.dts.analytics.service.ScreenDeptBindingMigrationService.BindingStatus;
import com.yuzhi.dts.analytics.service.ScreenDeptBindingMigrationService.PreviewRequest;
import com.yuzhi.dts.analytics.service.ScreenDeptBindingMigrationService.PreviewResponse;
import com.yuzhi.dts.analytics.service.ScreenDeptBindingMigrationService.RollbackRequest;
import com.yuzhi.dts.analytics.service.ScreenDeptBindingMigrationService.RollbackResponse;
import com.yuzhi.dts.analytics.service.ScreenDeptBindingMigrationService.SqlAnalysisResult;
import com.yuzhi.dts.analytics.service.ScreenOwnershipService.ScreenDataScope;
import com.yuzhi.dts.analytics.service.ScreenPermissionService.PermissionSnapshot;
import com.yuzhi.dts.analytics.service.analysis.AnalysisQueryGateway;
import com.yuzhi.dts.analytics.web.rest.ScreenDeptBindingMigrationResource;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

class ScreenDeptBindingMigrationServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private AnalyticsScreenRepository screenRepository;
    private AnalyticsScreenVersionRepository versionRepository;
    private AnalyticsScreenDeptMigrationRecordRepository recordRepository;
    private ScreenEditLockService editLockService;
    private ScreenAuditService auditService;
    private ScreenDeptBindingMigrationService service;

    @BeforeEach
    void setUp() {
        screenRepository = mock(AnalyticsScreenRepository.class);
        versionRepository = mock(AnalyticsScreenVersionRepository.class);
        recordRepository = mock(AnalyticsScreenDeptMigrationRecordRepository.class);
        editLockService = mock(ScreenEditLockService.class);
        auditService = mock(ScreenAuditService.class);
        service = new ScreenDeptBindingMigrationService(
            screenRepository,
            versionRepository,
            recordRepository,
            editLockService,
            auditService,
            objectMapper
        );
    }

    @Test
    void sqlAnalyzerClassifiesAndNormalizesLegacyBindingsIdempotently() {
        // 1. Optional [[AND col = {{deptId}}]] + preserved non-dept optional block
        String pjmSql = "SELECT COUNT(*) FROM biz_dwd_project_node_v2 d "
            + "WHERE d.plan_date BETWEEN {{dateFrom}}::date AND {{dateTo}}::date "
            + "[[AND d.dept = {{deptId}}]] [[AND d.project_no = {{projectNo}}]]";
        SqlAnalysisResult r1 = ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(pjmSql, null, null, Set.of());
        assertThat(r1.status()).isEqualTo(BindingStatus.CONVERTIBLE);
        assertThat(r1.deptTags()).containsExactly("deptId");
        assertThat(r1.convertedSql()).isEqualTo(
            "SELECT COUNT(*) FROM biz_dwd_project_node_v2 d "
                + "WHERE d.plan_date BETWEEN {{dateFrom}}::date AND {{dateTo}}::date "
                + "AND d.dept IN ({{deptId}}) [[AND d.project_no = {{projectNo}}]]"
        );

        // Re-running analyzer on converted SQL is 100% idempotent -> ALREADY_NORMALIZED
        SqlAnalysisResult r1Second = ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(r1.convertedSql(), null, null, Set.of());
        assertThat(r1Second.status()).isEqualTo(BindingStatus.ALREADY_NORMALIZED);
        assertThat(r1Second.convertedSql()).isEqualTo(r1.convertedSql());

        // 2. Supports respUnit, filterDept, department, dept_code, resp_dept_code, ${...}
        String respUnitSql = "SELECT * FROM biz_ads_eqp_tracking_board t WHERE 1=1 [[ AND t.resp_unit = {{respUnit}} ]]";
        SqlAnalysisResult r2 = ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(respUnitSql, null, null, Set.of());
        assertThat(r2.status()).isEqualTo(BindingStatus.CONVERTIBLE);
        assertThat(r2.convertedSql()).isEqualTo("SELECT * FROM biz_ads_eqp_tracking_board t WHERE 1=1 AND t.resp_unit IN ({{respUnit}})");

        String filterDeptSql = "SELECT * FROM biz_dwd_aux_balance_personal d WHERE d.employee_dept = {{filterDept}}";
        SqlAnalysisResult r3 = ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(filterDeptSql, null, null, Set.of());
        assertThat(r3.status()).isEqualTo(BindingStatus.CONVERTIBLE);
        assertThat(r3.convertedSql()).isEqualTo("SELECT * FROM biz_dwd_aux_balance_personal d WHERE d.employee_dept IN ({{filterDept}})");

        String dollarSql = "SELECT * FROM biz_dwd_project_node_v2 d WHERE d.resp_dept_code = ${dept_code}";
        SqlAnalysisResult r4 = ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(dollarSql, null, null, Set.of());
        assertThat(r4.status()).isEqualTo(BindingStatus.CONVERTIBLE);
        assertThat(r4.convertedSql()).isEqualTo("SELECT * FROM biz_dwd_project_node_v2 d WHERE d.resp_dept_code IN (${dept_code})");

        // 3. Optional [[AND col IN ({{department}})]] still needs [[...]] stripped
        String optInSql = "SELECT * FROM biz_dwd_project_node_v2 d WHERE 1=1 [[AND d.dept IN ({{department}})]]";
        SqlAnalysisResult r5 = ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(optInSql, null, null, Set.of());
        assertThat(r5.status()).isEqualTo(BindingStatus.CONVERTIBLE);
        assertThat(r5.convertedSql()).isEqualTo("SELECT * FROM biz_dwd_project_node_v2 d WHERE 1=1 AND d.dept IN ({{department}})");

        // 4. Parenthesized OR earlier in WHERE does NOT false-positive
        String orInDateSql = "SELECT COUNT(*) FROM biz_dwd_project_node_v2 d "
            + "WHERE (d.plan_date >= {{dateFrom}}::date OR d.actual_date >= {{dateFrom}}::date) [[AND d.dept = {{deptId}}]]";
        SqlAnalysisResult r6 = ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(orInDateSql, null, null, Set.of());
        assertThat(r6.status()).isEqualTo(BindingStatus.CONVERTIBLE);
        assertThat(r6.convertedSql()).contains("AND d.dept IN ({{deptId}})");

        // 5. Whitelisted public dictionary & constant queries
        SqlAnalysisResult dictRes = ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(
            "SELECT code, label FROM dim_completion_status_v2 ORDER BY sort_order", null, "DictionaryOnly", Set.of());
        assertThat(dictRes.status()).isEqualTo(BindingStatus.WHITELISTED_PUBLIC);

        SqlAnalysisResult clockRes = ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(
            "SELECT CURRENT_DATE AS today", null, null, Set.of());
        assertThat(clockRes.status()).isEqualTo(BindingStatus.WHITELISTED_PUBLIC);
    }

    @Test
    void sqlAnalyzerDetectsConflictsAccurately() {
        // 1. Mixed dept + non-dept inside single optional block
        SqlAnalysisResult mixed = ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(
            "SELECT * FROM biz_dwd_project_node_v2 d WHERE 1=1 [[AND d.dept = {{deptId}} AND d.status = {{status}}]]",
            null, null, Set.of()
        );
        assertThat(mixed.status()).isEqualTo(BindingStatus.CONFLICT);
        assertThat(mixed.reason()).contains("MIXED_OPTIONAL_BLOCK");

        // 2. Unsupported operator (LIKE / != / NOT IN / function-wrapped)
        assertThat(ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(
            "SELECT * FROM biz_dwd_project_node_v2 d WHERE d.dept LIKE {{deptId}}", null, null, Set.of()
        ).status()).isEqualTo(BindingStatus.CONFLICT);

        assertThat(ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(
            "SELECT * FROM biz_dwd_project_node_v2 d WHERE d.dept != {{deptId}}", null, null, Set.of()
        ).status()).isEqualTo(BindingStatus.CONFLICT);

        assertThat(ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(
            "SELECT * FROM biz_dwd_project_node_v2 d WHERE d.dept NOT IN ({{deptId}})", null, null, Set.of()
        ).status()).isEqualTo(BindingStatus.CONFLICT);

        assertThat(ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(
            "SELECT * FROM biz_dwd_project_node_v2 d WHERE COALESCE(d.dept, '') = {{deptId}}", null, null, Set.of()
        ).status()).isEqualTo(BindingStatus.CONFLICT);

        // 3. Ambiguous OR directly combined with dept predicate
        SqlAnalysisResult orConflict = ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(
            "SELECT * FROM biz_dwd_project_node_v2 d WHERE d.is_public = true OR d.dept = {{deptId}}",
            null, null, Set.of()
        );
        assertThat(orConflict.status()).isEqualTo(BindingStatus.CONFLICT);
        assertThat(orConflict.reason()).contains("AMBIGUOUS_OR_PREDICATE");

        // 4. Business table without any dept parameter
        SqlAnalysisResult missingDept = ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(
            "SELECT COUNT(*) FROM biz_dwd_project_node_v2 d WHERE d.is_incomplete = true",
            null, null, Set.of()
        );
        assertThat(missingDept.status()).isEqualTo(BindingStatus.CONFLICT);
        assertThat(missingDept.reason()).contains("UNBOUND_DEPT_REFERENCE");

        // 5. Invalid scopeExempt on business fact table
        SqlAnalysisResult fakeExempt = ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(
            "SELECT * FROM biz_dwd_project_node_v2 d",
            null, "DictionaryOnly", Set.of()
        );
        assertThat(fakeExempt.status()).isEqualTo(BindingStatus.CONFLICT);
        assertThat(fakeExempt.reason()).contains("INVALID_SCOPE_EXEMPT");

        // 6. Unmapped dept code literal against validDeptCodes catalog
        SqlAnalysisResult unmappedLiteral = ScreenDeptBindingMigrationService.analyzeAndNormalizeSql(
            "SELECT * FROM biz_dwd_project_node_v2 d WHERE d.resp_dept_code = 'ILLEGAL-999' AND d.dept = {{deptId}}",
            null, null, Set.of("DEPT-ZTS", "DEPT-KZS", "DTS-LOCAL-SPECIAL")
        );
        assertThat(unmappedLiteral.status()).isEqualTo(BindingStatus.CONFLICT);
        assertThat(unmappedLiteral.reason()).contains("UNMAPPED_DEPT_REFERENCE");
    }

    @Test
    void previewStopOnConflictApplyIdempotencyAndSafeRollbackWorkEndToEnd() throws Exception {
        Instant baseUpdatedAt = Instant.parse("2026-12-01T10:00:00Z");
        AnalyticsScreen cleanScreen = makeScreen(40L, "项目执行监控", "INTERNAL", baseUpdatedAt);
        AnalyticsScreen conflictScreen = makeScreen(48L, "冲突风险屏", "SECRET", baseUpdatedAt);

        AnalyticsScreenVersion cleanV1 = makeVersion(
            101L,
            40L,
            1,
            true,
            """
            [
              {
                "id": "kpi-1",
                "name": "完成率",
                "type": "number-card",
                "x": 120,
                "y": 240,
                "width": 320,
                "height": 180,
                "config": {"title": "节点完成率"},
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT COUNT(*) FROM biz_dwd_project_node_v2 d WHERE 1=1 [[AND d.resp_dept_code = {{deptId}}]]",
                    "parameterBindings": [{"name": "deptId", "variableKey": "deptId"}]
                  }
                }
              },
              {
                "id": "dict-1",
                "name": "状态字典",
                "type": "filter-select",
                "dataSource": {
                  "sourceType": "sql",
                  "scopeExempt": "DictionaryOnly",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT code, label FROM dim_completion_status_v2 ORDER BY sort_order"
                  }
                }
              }
            ]
            """
        );

        AnalyticsScreenVersion conflictV1 = makeVersion(
            201L,
            48L,
            1,
            true,
            """
            [
              {
                "id": "bad-like",
                "name": "模糊匹配组件",
                "type": "table",
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT * FROM biz_dwd_risk_info_v2 d WHERE d.dept LIKE {{filterDept}}"
                  }
                }
              }
            ]
            """
        );

        when(screenRepository.findAllByArchivedFalseOrderByIdDesc()).thenReturn(List.of(cleanScreen, conflictScreen));
        when(screenRepository.findAllByIdInAndArchivedFalse(List.of(40L))).thenReturn(List.of(cleanScreen));
        when(screenRepository.findByIdForUpdate(40L)).thenReturn(Optional.of(cleanScreen));
        when(versionRepository.findAllByScreenIdInAndCurrentPublishedTrue(any()))
            .thenAnswer(inv -> {
                List<Long> ids = inv.getArgument(0);
                List<AnalyticsScreenVersion> res = new ArrayList<>();
                if (ids.contains(40L)) {
                    res.add(cleanV1.isCurrentPublished() ? cleanV1 : null);
                }
                if (ids.contains(48L)) {
                    res.add(conflictV1);
                }
                return res.stream().filter(v -> v != null).toList();
            });

        // 1. Preview returns full diff without writing anything
        PreviewResponse preview = service.preview(new PreviewRequest(null, null));
        assertThat(preview.totalScreensScanned()).isEqualTo(2);
        assertThat(preview.convertibleScreens()).isEqualTo(1);
        assertThat(preview.conflictScreens()).isEqualTo(1);
        assertThat(preview.hasConflicts()).isTrue();
        verify(versionRepository, never()).save(any());
        verify(recordRepository, never()).save(any());

        // 2. Apply with default abortOnConflict=true stops and mutates nothing
        ApplyResponse aborted = service.apply(new ApplyRequest(null, true, null, null, "batch-abort"), 99L, "req-1");
        assertThat(aborted.abortedDueToConflict()).isTrue();
        assertThat(aborted.appliedScreens()).isZero();
        assertThat(aborted.conflictScreens()).isEqualTo(1);
        verify(versionRepository, never()).save(any());
        verify(recordRepository, never()).save(any());

        // 3. Apply targeting clean screen 40L creates v2 and preserves layout/title/classification
        AtomicLong versionSeq = new AtomicLong(102L);
        List<AnalyticsScreenVersion> savedVersions = new ArrayList<>();
        List<AnalyticsScreenDeptMigrationRecord> savedRecords = new ArrayList<>();
        when(versionRepository.findFirstByScreenIdAndCurrentPublishedTrue(40L))
            .thenAnswer(inv -> savedVersions.stream().filter(AnalyticsScreenVersion::isCurrentPublished).findFirst().or(() -> Optional.of(cleanV1)));
        when(versionRepository.findFirstByScreenIdOrderByVersionNoDesc(40L))
            .thenAnswer(inv -> savedVersions.isEmpty() ? Optional.of(cleanV1) : Optional.of(savedVersions.getLast()));
        when(versionRepository.clearCurrentPublished(40L)).thenAnswer(inv -> {
            cleanV1.setCurrentPublished(false);
            savedVersions.forEach(v -> v.setCurrentPublished(false));
            return 1;
        });
        when(versionRepository.save(any(AnalyticsScreenVersion.class))).thenAnswer(inv -> {
            AnalyticsScreenVersion v = inv.getArgument(0);
            if (v.getId() == null) {
                v.setId(versionSeq.getAndIncrement());
                savedVersions.add(v);
            }
            return v;
        });
        when(recordRepository.save(any(AnalyticsScreenDeptMigrationRecord.class))).thenAnswer(inv -> {
            AnalyticsScreenDeptMigrationRecord rec = inv.getArgument(0);
            if (!savedRecords.contains(rec)) {
                savedRecords.add(rec);
            }
            return rec;
        });

        ApplyResponse applied = service.apply(new ApplyRequest(List.of(40L), true, null, null, "batch-clean-1"), 99L, "req-2");
        assertThat(applied.abortedDueToConflict()).isFalse();
        assertThat(applied.appliedScreens()).isEqualTo(1);
        assertThat(applied.convertedComponents()).isEqualTo(1);
        assertThat(savedVersions).hasSize(1);

        AnalyticsScreenVersion migratedV2 = savedVersions.getFirst();
        assertThat(migratedV2.getVersionNo()).isEqualTo(2);
        assertThat(migratedV2.isCurrentPublished()).isTrue();
        assertThat(migratedV2.getName()).isEqualTo("项目执行监控");
        assertThat(migratedV2.getWidth()).isEqualTo(1920);
        assertThat(migratedV2.getHeight()).isEqualTo(1080);
        assertThat(cleanScreen.getClassification()).isEqualTo("INTERNAL");
        JsonNode migratedComps = objectMapper.readTree(migratedV2.getComponentsJson());
        assertThat(migratedComps.get(0).path("x").asInt()).isEqualTo(120);
        assertThat(migratedComps.get(0).path("y").asInt()).isEqualTo(240);
        assertThat(migratedComps.get(0).path("config").path("title").asText()).isEqualTo("节点完成率");
        assertThat(migratedComps.get(0).path("dataSource").path("sqlConfig").path("query").asText())
            .isEqualTo("SELECT COUNT(*) FROM biz_dwd_project_node_v2 d WHERE 1=1 AND d.resp_dept_code IN ({{deptId}})");

        // 4. Idempotent 2nd apply -> 0 changes, no v3 created!
        when(versionRepository.findAllByScreenIdInAndCurrentPublishedTrue(List.of(40L))).thenReturn(List.of(migratedV2));
        ApplyResponse secondApply = service.apply(new ApplyRequest(List.of(40L), true, null, null, "batch-clean-2"), 99L, "req-3");
        assertThat(secondApply.appliedScreens()).isZero();
        assertThat(secondApply.unchangedScreens()).isEqualTo(1);
        assertThat(savedVersions).hasSize(1);

        // 5. Rollback when unmodified restores v1
        when(recordRepository.findAllByBatchIdOrderByScreenIdAsc("batch-clean-1")).thenReturn(savedRecords);
        when(versionRepository.findByIdAndScreenId(101L, 40L)).thenReturn(Optional.of(cleanV1));
        RollbackResponse rolledBack = service.rollback(new RollbackRequest("batch-clean-1", null), 99L, "req-4").orElseThrow();
        assertThat(rolledBack.rolledBackScreens()).isEqualTo(1);
        assertThat(rolledBack.skippedScreens()).isZero();
        assertThat(cleanV1.isCurrentPublished()).isTrue();
        assertThat(migratedV2.isCurrentPublished()).isFalse();

        // 6. Rollback skips screen edited after migration (republished to v3)
        AnalyticsScreenDeptMigrationRecord editedRec = new AnalyticsScreenDeptMigrationRecord();
        editedRec.setBatchId("batch-edited");
        editedRec.setScreenId(40L);
        editedRec.setPreviousVersionId(101L);
        editedRec.setMigratedVersionId(102L);
        editedRec.setPreviousScreenUpdatedAt(baseUpdatedAt);
        editedRec.setStatus(AnalyticsScreenDeptMigrationRecord.STATUS_APPLIED);

        AnalyticsScreenVersion userEditedV3 = makeVersion(103L, 40L, 3, true, "[]");
        when(recordRepository.findAllByBatchIdOrderByScreenIdAsc("batch-edited")).thenReturn(List.of(editedRec));
        when(versionRepository.findFirstByScreenIdAndCurrentPublishedTrue(40L)).thenReturn(Optional.of(userEditedV3));

        RollbackResponse skipped = service.rollback(new RollbackRequest("batch-edited", null), 99L, "req-5").orElseThrow();
        assertThat(skipped.rolledBackScreens()).isZero();
        assertThat(skipped.skippedScreens()).isEqualTo(1);
        assertThat(skipped.results().getFirst().status()).isEqualTo("SKIPPED_EDITED_AFTER_MIGRATION");
        assertThat(userEditedV3.isCurrentPublished()).isTrue();
    }

    @Test
    void migratedSqlWorksForBothAllScopeAndStrictDeptsScopeInPublishedQueryService() throws Exception {
        AnalyticsScreen screen = makeScreen(71L, "项目执行监控", "INTERNAL", Instant.now());
        AnalyticsScreenVersion migrated = makeVersion(
            301L,
            71L,
            2,
            true,
            """
            [
              {
                "id": "kpi-completion",
                "type": "number-card",
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT ROUND(SUM(completed_task_count)::numeric / NULLIF(SUM(total_task_count), 0) * 100, 2) AS rate FROM biz_dws_progress_monthly_v2 d WHERE d.plan_month = '2026-11' AND d.resp_dept_code IN ({{deptId}})",
                    "parameterBindings": [{"name": "deptId", "variableKey": "deptId"}]
                  }
                }
              }
            ]
            """
        );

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
            mock(ScreenComplianceService.class)
        );
        AnalysisQueryGateway gateway = mock(AnalysisQueryGateway.class);

        when(screenRepo.findById(71L)).thenReturn(Optional.of(screen));
        when(versionRepo.findFirstByScreenIdAndCurrentPublishedTrue(71L)).thenReturn(Optional.of(migrated));
        when(permService.snapshot(any(), any(), any(PlatformContext.class))).thenReturn(PermissionSnapshot.readOnly());

        QueryExecutionFacade.PreparedQuery[] captured = new QueryExecutionFacade.PreparedQuery[1];
        when(gateway.executePreparedWithPolicy(any(), any(), any(), any(), any(Integer.class), any(), any(Boolean.class)))
            .thenAnswer(inv -> {
                captured[0] = inv.getArgument(1);
                DatasetQueryService.DatasetResult ds = new DatasetQueryService.DatasetResult(
                    List.of(List.of(43.75)), List.of(Map.of("name", "rate")), List.of(), "Asia/Shanghai"
                );
                AnalysisQueryGateway.AnalysisQueryResult qr = new AnalysisQueryGateway.AnalysisQueryResult(
                    "q1", List.of(Map.of("name", "rate")), List.of(List.of(43.75)), 1, false, false, 2L, "chk"
                );
                return new AnalysisQueryGateway.GatewayExecution(qr, ds);
            });

        ScreenPublishedQueryService queryService = new ScreenPublishedQueryService(
            screenRepo, versionRepo, publicLinkService, permService, ownershipService, templateService, facade, gateway, objectMapper
        );

        AnalyticsUser actor = new AnalyticsUser();
        actor.setId(10L);
        actor.setPlatformUsername("inst_leader");
        actor.setActive(true);

        JsonNode emptyDeptReq = objectMapper.readTree("""
            {
              "type": "screen-component",
              "parameters": [{"name": "deptId", "value": ""}],
              "queryContext": {
                "source": "screen-component",
                "componentId": "kpi-completion",
                "runtimeMeta": {"screenId": 71, "screenMode": "published"}
              }
            }
            """);

        // Case A: Institute leader (scope=ALL) with empty deptId neutralizes dept IN predicate cleanly to 1 = 1
        when(ownershipService.resolveScreenDataScope(any(), any(), any(), eq(true)))
            .thenReturn(new ScreenDataScope(true, false, "ALL", List.of(), Map.of(), "v1", "institute_all"));
        MockHttpServletRequest leaderReq = new MockHttpServletRequest("POST", "/api/dataset");
        leaderReq.addHeader("X-DTS-Roles", "ROLE_INST_LEADER");
        var allOutcome = queryService.execute(actor, emptyDeptReq, leaderReq, DatasetQueryService.DatasetConstraints.defaults(), false);
        assertThat(allOutcome.succeeded()).isTrue();
        assertThat(captured[0].sql()).contains("AND 1 = 1");
        assertThat(captured[0].bindings()).isEmpty();

        // Case B: Cross-dept viewer (scope=DEPTS [DEPT-ZTS, DEPT-KZS]) binds ONLY strict codes (no Chinese labels mixed in!)
        when(ownershipService.resolveScreenDataScope(any(), any(), any(), eq(true)))
            .thenReturn(new ScreenDataScope(
                true, false, "DEPTS",
                List.of("DEPT-ZTS", "DEPT-KZS"),
                Map.of("DEPT-ZTS", "总体室", "DEPT-KZS", "控制室"),
                "v2", "department_scoped"
            ));
        MockHttpServletRequest crossDeptReq = new MockHttpServletRequest("POST", "/api/dataset");
        crossDeptReq.addHeader("X-DTS-Dept-Code", "DEPT-KZS");
        crossDeptReq.addHeader("X-DTS-Roles", "ROLE_EMPLOYEE");
        var deptOutcome = queryService.execute(actor, emptyDeptReq, crossDeptReq, DatasetQueryService.DatasetConstraints.defaults(), false);
        assertThat(deptOutcome.succeeded()).isTrue();
        assertThat(captured[0].sql()).contains("AND d.resp_dept_code IN (?, ?)");
        assertThat(captured[0].bindings()).containsExactly("DEPT-ZTS", "DEPT-KZS");
    }

    @Test
    void migrationResourceEnforcesAdminGovernanceAuthAndConflictStatus() {
        AnalyticsSessionService sessionService = mock(AnalyticsSessionService.class);
        ScreenDeptBindingMigrationService mockService = mock(ScreenDeptBindingMigrationService.class);
        ScreenDeptBindingMigrationResource resource = new ScreenDeptBindingMigrationResource(sessionService, mockService);

        // 1. Unauthenticated -> 401
        MockHttpServletRequest anonReq = new MockHttpServletRequest("POST", "/api/analytics/screens/dept-binding-migration/preview");
        when(sessionService.resolveUser(anonReq)).thenReturn(Optional.empty());
        assertThat(resource.preview(null, anonReq).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // 2. Ordinary employee -> 403
        AnalyticsUser employee = new AnalyticsUser();
        employee.setId(5L);
        employee.setSuperuser(false);
        MockHttpServletRequest empReq = new MockHttpServletRequest("POST", "/api/analytics/screens/dept-binding-migration/preview");
        empReq.addHeader("X-DTS-Roles", "ROLE_EMPLOYEE");
        when(sessionService.resolveUser(empReq)).thenReturn(Optional.of(employee));
        assertThat(resource.preview(null, empReq).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // 3. Governance admin (ROLE_INST_DATA_OWNER) -> 409 on conflict abort
        MockHttpServletRequest adminReq = new MockHttpServletRequest("POST", "/api/analytics/screens/dept-binding-migration/apply");
        adminReq.addHeader("X-DTS-Roles", "ROLE_INST_DATA_OWNER");
        when(sessionService.resolveUser(adminReq)).thenReturn(Optional.of(employee));
        when(mockService.apply(any(), eq(5L), any())).thenReturn(
            new ApplyResponse("batch-1", true, 0, 0, 1, 0, List.of())
        );
        ResponseEntity<?> conflictResp = resource.apply(new ApplyRequest(null, true, null, null, "batch-1"), adminReq);
        assertThat(conflictResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // 4. Unknown batch rollback -> 404
        when(mockService.rollback(any(), eq(5L), any())).thenReturn(Optional.empty());
        ResponseEntity<?> notFoundResp = resource.rollback(new RollbackRequest("missing-batch", null), adminReq);
        assertThat(notFoundResp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    private AnalyticsScreen makeScreen(Long id, String name, String classification, Instant updatedAt) throws Exception {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(id);
        screen.setName(name);
        screen.setClassification(classification);
        screen.setManualClassificationFloor(classification);
        screen.setWidth(1920);
        screen.setHeight(1080);
        screen.setArchived(false);
        Field updatedField = AnalyticsScreen.class.getDeclaredField("updatedAt");
        updatedField.setAccessible(true);
        updatedField.set(screen, updatedAt);
        return screen;
    }

    private AnalyticsScreenVersion makeVersion(Long id, Long screenId, int versionNo, boolean published, String componentsJson) {
        AnalyticsScreenVersion v = new AnalyticsScreenVersion();
        v.setId(id);
        v.setScreenId(screenId);
        v.setVersionNo(versionNo);
        v.setStatus("PUBLISHED");
        v.setName("项目执行监控");
        v.setWidth(1920);
        v.setHeight(1080);
        v.setComponentsJson(componentsJson);
        v.setCurrentPublished(published);
        v.setPublishedAt(Instant.parse("2026-12-01T10:00:00Z"));
        return v;
    }
}
