package com.yuzhi.dts.analytics.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenAccess;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenVersion;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenAccessRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenDeptMigrationRecordRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenVersionRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsUserRepository;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Real PostgreSQL integration test for V225-F3 (F5/S4/T03):
 * 1. Liquibase 0001..0058 schema creation (`analytics_screen_dept_migration_record`)
 * 2. Screen department-binding migration preview, stop-on-conflict, apply, idempotent re-run,
 *    layout/title/classification/grants preservation, version rollback (skipping post-migration edits), and auth
 * 3. PJM seed SQL multi-dept & institute-wide completion rate recomputation = 43.75% on real PostgreSQL 17.6
 */
@SpringBootTest(properties = "dts.analytics.screen-permission.platform-source-enabled=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@EnabledIfSystemProperty(named = "dts.it.postgres", matches = "true")
class ScreenDeptBindingMigrationPostgresIT {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AnalyticsUserRepository userRepository;

    @Autowired
    private AnalyticsSessionService sessionService;

    @Autowired
    private AnalyticsScreenRepository screenRepository;

    @Autowired
    private AnalyticsScreenVersionRepository versionRepository;

    @Autowired
    private AnalyticsScreenAccessRepository accessRepository;

    @Autowired
    private AnalyticsScreenDeptMigrationRecordRepository migrationRecordRepository;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TransactionTemplate transactions;

    @Test
    void liquibaseCreatesMigrationRecordTableAndIndexes() {
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM information_schema.columns WHERE table_name = 'analytics_screen_dept_migration_record'",
            Integer.class
        )).isEqualTo(13);

        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM pg_indexes WHERE tablename = 'analytics_screen_dept_migration_record' "
                + "AND indexname IN ('idx_screen_dept_mig_batch', 'idx_screen_dept_mig_screen')",
            Integer.class
        )).isEqualTo(2);
    }

    @Test
    void fullMigrationLifecyclePreviewConflictStopIdempotentApplyAndSafeRollback() throws Exception {
        Cookie adminCookie = authenticate("mig-admin@example.com", true);
        Cookie employeeCookie = authenticate("mig-employee@example.com", false);

        // Auth guard: unauthenticated -> 401, employee -> 403
        mockMvc.perform(post("/api/analytics/screens/dept-binding-migration/preview"))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/analytics/screens/dept-binding-migration/preview")
                .cookie(employeeCookie)
                .header("X-DTS-Roles", "ROLE_EMPLOYEE"))
            .andExpect(status().isForbidden());

        // Seed 3 published screens:
        //   S1: clean convertible (layout + classification + grant must stay untouched)
        //   S2: clean convertible (will be edited & republished after migration to verify rollback skips it)
        //   S3: conflicted (LIKE predicate -> triggers stop-on-conflict)
        AnalyticsScreen s1 = createPublishedScreen(
            "项目执行监控-S1",
            "INTERNAL",
            """
            [
              {
                "id": "kpi-rate",
                "name": "完成率",
                "type": "number-card",
                "x": 88,
                "y": 144,
                "width": 400,
                "height": 220,
                "config": {"title": "节点完成率"},
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT ROUND(SUM(completed_task_count)::numeric/NULLIF(SUM(total_task_count),0)*100,2) FROM biz_dws_progress_monthly_v2 d WHERE 1=1 [[AND d.resp_dept_code = {{deptId}}]] [[AND d.project_code = {{projectNo}}]]",
                    "parameterBindings": [{"name": "deptId", "variableKey": "deptId"}]
                  }
                }
              },
              {
                "id": "dict-status",
                "name": "字典下拉",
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
        AnalyticsScreenAccess s1Grant = new AnalyticsScreenAccess();
        s1Grant.setScreenId(s1.getId());
        s1Grant.setGranteeType("ROLE");
        s1Grant.setGranteeId("ROLE_CROSS_AB");
        s1Grant.setPermission("VIEWER");
        s1Grant.setExtraDeptCodesList(List.of("DEPT-ZTS", "DEPT-KZS"));
        accessRepository.save(s1Grant);

        AnalyticsScreen s2 = createPublishedScreen(
            "设备跟踪-S2",
            "SECRET",
            """
            [
              {
                "id": "eqp-list",
                "name": "设备台账",
                "type": "table",
                "x": 10,
                "y": 20,
                "width": 600,
                "height": 300,
                "dataSource": {
                  "sourceType": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT * FROM biz_ads_eqp_tracking_board t WHERE 1=1 [[ AND t.resp_unit = {{respUnit}} ]]"
                  }
                }
              }
            ]
            """
        );

        AnalyticsScreen s3Conflict = createPublishedScreen(
            "冲突屏-S3",
            "INTERNAL",
            """
            [
              {
                "id": "bad-pred",
                "name": "非法模糊匹配",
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

        AnalyticsScreenVersion s1V1 = versionRepository.findFirstByScreenIdAndCurrentPublishedTrue(s1.getId()).orElseThrow();
        AnalyticsScreenVersion s2V1 = versionRepository.findFirstByScreenIdAndCurrentPublishedTrue(s2.getId()).orElseThrow();

        // 1. Preview across all 3 screens -> 2 convertible, 1 conflict, 0 DB writes
        JsonNode preview = read(mockMvc.perform(post("/api/analytics/screens/dept-binding-migration/preview")
                .cookie(adminCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"screenIds\":[" + s1.getId() + "," + s2.getId() + "," + s3Conflict.getId() + "]}"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());

        assertThat(preview.path("totalScreensScanned").asInt()).isEqualTo(3);
        assertThat(preview.path("convertibleScreens").asInt()).isEqualTo(2);
        assertThat(preview.path("conflictScreens").asInt()).isEqualTo(1);
        assertThat(preview.path("hasConflicts").asBoolean()).isTrue();

        // 2. Apply with default abortOnConflict=true -> 409 Conflict, ZERO versions created
        JsonNode aborted = read(mockMvc.perform(post("/api/analytics/screens/dept-binding-migration/apply")
                .cookie(adminCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"screenIds\":[" + s1.getId() + "," + s2.getId() + "," + s3Conflict.getId() + "],\"batchId\":\"pg-abort-batch\"}"))
            .andExpect(status().isConflict())
            .andReturn().getResponse().getContentAsString());

        assertThat(aborted.path("abortedDueToConflict").asBoolean()).isTrue();
        assertThat(aborted.path("appliedScreens").asInt()).isZero();
        assertThat(versionRepository.findAllByScreenIdOrderByVersionNoDesc(s1.getId())).hasSize(1);
        assertThat(migrationRecordRepository.existsByBatchId("pg-abort-batch")).isFalse();

        // 3. Apply targeting clean screens S1 & S2 -> 200 OK, creates v2 with normalized IN ({{deptVar}})
        JsonNode applied = read(mockMvc.perform(post("/api/analytics/screens/dept-binding-migration/apply")
                .cookie(adminCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"screenIds\":[" + s1.getId() + "," + s2.getId() + "],\"batchId\":\"pg-clean-batch-1\"}"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());

        assertThat(applied.path("abortedDueToConflict").asBoolean()).isFalse();
        assertThat(applied.path("appliedScreens").asInt()).isEqualTo(2);
        assertThat(applied.path("convertedComponents").asInt()).isEqualTo(2);

        AnalyticsScreenVersion s1V2 = versionRepository.findFirstByScreenIdAndCurrentPublishedTrue(s1.getId()).orElseThrow();
        assertThat(s1V2.getVersionNo()).isEqualTo(2);
        JsonNode s1V2Comps = objectMapper.readTree(s1V2.getComponentsJson());
        assertThat(s1V2Comps.get(0).path("x").asInt()).isEqualTo(88);
        assertThat(s1V2Comps.get(0).path("y").asInt()).isEqualTo(144);
        assertThat(s1V2Comps.get(0).path("config").path("title").asText()).isEqualTo("节点完成率");
        assertThat(s1V2Comps.get(0).path("dataSource").path("sqlConfig").path("query").asText())
            .contains("AND d.resp_dept_code IN ({{deptId}})")
            .contains("[[AND d.project_code = {{projectNo}}]]")
            .doesNotContain("[[AND d.resp_dept_code");

        // Verify title, classification, and grants are 100% untouched!
        AnalyticsScreen s1After = screenRepository.findById(s1.getId()).orElseThrow();
        assertThat(s1After.getName()).isEqualTo("项目执行监控-S1");
        assertThat(s1After.getClassification()).isEqualTo("INTERNAL");
        List<AnalyticsScreenAccess> grantsAfter = accessRepository.findByScreenId(s1.getId());
        assertThat(grantsAfter).hasSize(1);
        assertThat(grantsAfter.getFirst().getExtraDeptCodesList()).containsExactly("DEPT-ZTS", "DEPT-KZS");

        // 4. Idempotent 2nd apply -> 0 applied, 2 unchanged, no v3 created!
        JsonNode secondApply = read(mockMvc.perform(post("/api/analytics/screens/dept-binding-migration/apply")
                .cookie(adminCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"screenIds\":[" + s1.getId() + "," + s2.getId() + "],\"batchId\":\"pg-clean-batch-2\"}"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());

        assertThat(secondApply.path("appliedScreens").asInt()).isZero();
        assertThat(secondApply.path("unchangedScreens").asInt()).isEqualTo(2);
        assertThat(versionRepository.findAllByScreenIdOrderByVersionNoDesc(s1.getId())).hasSize(2);

        // 5. Simulate user editing & republishing S2 to v3 AFTER migration
        AnalyticsScreenVersion s2UserV3 = transactions.execute(status -> {
            versionRepository.clearCurrentPublished(s2.getId());
            AnalyticsScreenVersion v3 = new AnalyticsScreenVersion();
            v3.setScreenId(s2.getId());
            v3.setVersionNo(3);
            v3.setStatus("PUBLISHED");
            v3.setName("设备跟踪-S2-用户新版");
            v3.setWidth(1920);
            v3.setHeight(1080);
            v3.setComponentsJson("[]");
            v3.setCurrentPublished(true);
            v3.setPublishedAt(Instant.now());
            return versionRepository.save(v3);
        });

        // 6. Rollback batch -> S1 restored to v1, S2 safely skipped preserving user's v3!
        JsonNode rollbackResp = read(mockMvc.perform(post("/api/analytics/screens/dept-binding-migration/rollback")
                .cookie(adminCookie)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"batchId\":\"pg-clean-batch-1\"}"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());

        assertThat(rollbackResp.path("rolledBackScreens").asInt()).isEqualTo(1);
        assertThat(rollbackResp.path("skippedScreens").asInt()).isEqualTo(1);
        assertThat(versionRepository.findFirstByScreenIdAndCurrentPublishedTrue(s1.getId()).orElseThrow().getId())
            .isEqualTo(s1V1.getId());
        assertThat(versionRepository.findFirstByScreenIdAndCurrentPublishedTrue(s2.getId()).orElseThrow().getId())
            .isEqualTo(s2UserV3.getId());
        assertThat(s2V1.getId()).isNotEqualTo(s2UserV3.getId());

        // Inspect batch status endpoint
        JsonNode batchView = read(mockMvc.perform(get("/api/analytics/screens/dept-binding-migration/batches/pg-clean-batch-1")
                .cookie(adminCookie))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());
        assertThat(batchView.path("totalRecords").asInt()).isEqualTo(2);
    }

    @Test
    void pjmSeedVerificationSqlRunsCleanlyOnRealPostgresAndConfirms4375Percent() throws Exception {
        Path fixturePath = Path.of("worklog/v2.2.4/s10/datagovernance/03-modeling/pjm/dbt/tests/fixtures/verify_pjm_dept_mapping_and_rate_4375.sql");
        if (!Files.exists(fixturePath)) {
            fixturePath = Path.of("../../worklog/v2.2.4/s10/datagovernance/03-modeling/pjm/dbt/tests/fixtures/verify_pjm_dept_mapping_and_rate_4375.sql").normalize();
        }
        assertThat(fixturePath).exists();
        String sql = Files.readString(fixturePath, StandardCharsets.UTF_8);
        // Executes full transaction with PL/pgSQL assertions (40.00%, 50.00%, 43.75%, distinct=3, TC22, TC11)
        jdbc.execute(sql);
    }

    private AnalyticsScreen createPublishedScreen(String name, String classification, String componentsJson) {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setName(name);
        screen.setClassification(classification);
        screen.setManualClassificationFloor(classification);
        screen.setWidth(1920);
        screen.setHeight(1080);
        screen.setArchived(false);
        screen = screenRepository.save(screen);

        AnalyticsScreenVersion v1 = new AnalyticsScreenVersion();
        v1.setScreenId(screen.getId());
        v1.setVersionNo(1);
        v1.setStatus("PUBLISHED");
        v1.setName(name);
        v1.setWidth(1920);
        v1.setHeight(1080);
        v1.setComponentsJson(componentsJson);
        v1.setCurrentPublished(true);
        v1.setPublishedAt(Instant.now());
        versionRepository.save(v1);
        return screen;
    }

    private Cookie authenticate(String email, boolean superuser) {
        AnalyticsUser user = userRepository.findByEmailIgnoreCase(email).orElseGet(() -> {
            AnalyticsUser row = new AnalyticsUser();
            row.setEmail(email);
            row.setFirstName("Mig");
            row.setLastName("User");
            row.setPasswordHash("test-hash");
            row.setSuperuser(superuser);
            row.setActive(true);
            return userRepository.save(row);
        });
        return new Cookie("metabase.SESSION", sessionService.createSession(user.getId()).toString());
    }

    private JsonNode read(String json) throws Exception {
        return objectMapper.readTree(json);
    }
}
