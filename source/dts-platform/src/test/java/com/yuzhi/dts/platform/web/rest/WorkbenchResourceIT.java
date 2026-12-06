package com.yuzhi.dts.platform.web.rest;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.platform.IntegrationTest;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SessionDepartmentValidator;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.OrgNode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@AutoConfigureMockMvc
@IntegrationTest
@TestPropertySource(properties = "spring.datasource.hikari.maximum-pool-size=4")
class WorkbenchResourceIT {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CatalogDatasetRepository datasetRepository;

    @Autowired
    private SessionDepartmentValidator sessionDepartmentValidator;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockBean
    private AdminDirectoryGateway adminDirectoryGateway;

    @MockBean(name = "modelGovernanceJwtDecoder")
    private JwtDecoder modelGovernanceJwtDecoder;

    @BeforeEach
    void resetPreferences() throws Exception {
        mockMvc.perform(post("/api/workbench/preferences/reset")).andReturn();
        sessionDepartmentValidator.evictCache();
        when(adminDirectoryGateway.fetchOrgTreeReadOnly()).thenReturn(
            List.of(orgNode(101L, "研发一部", "D01"), orgNode(102L, "研发二部", "D02"), orgNode(100L, "全院", "D00"))
        );
        cleanupFixtures();
    }

    private void cleanupFixtures() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbcTemplate.update("delete from gov_quality_run where created_by = 't045-it'");
            jdbcTemplate.update("delete from gov_rule where created_by = 't045-it'");
            jdbcTemplate.update("delete from gov_issue_ticket where created_by = 't045-it'");
            jdbcTemplate.update("delete from catalog_lifecycle_request where created_by = 't037-it'");
            jdbcTemplate.update("delete from catalog_lifecycle_control_action where created_by = 't037-it'");
            jdbcTemplate.update("delete from ingestion_storage_approval_request where created_by = 't037-it'");
            jdbcTemplate.update("delete from catalog_classification_snapshot where created_by = 't037-it'");
            jdbcTemplate.update("delete from catalog_dataset where created_by = 't037-it'");
        });
    }

    @Test
    @WithMockUser(authorities = {"ROLE_INST_DATA_OWNER"})
    void overviewShouldReturnOk() throws Exception {
        mockMvc.perform(get("/api/workbench/overview")).andExpect(status().isOk());
    }

    @Test
    @WithMockUser(authorities = {"ROLE_INST_DATA_OWNER"})
    void favoritesEndpointIsRemoved() throws Exception {
        // Sprint-15 F2 removed the workbench favorites feature; the endpoint must be gone.
        mockMvc.perform(get("/api/workbench/favorites")).andExpect(status().isNotFound());
    }

    // P1-4 — security configuration regression: leader-overview must require auth.
    // If the endpoint pattern is ever moved to permitAll() this test fails.
    @Test
    void leaderOverviewWithoutAuthIsUnauthorized() throws Exception {
        mockMvc.perform(get("/api/workbench/leader-overview"))
            .andExpect(status().isUnauthorized());
    }

    // P1-4 — server-side scope downgrade: a plain employee may request scope=ALL
    // but the response must come back as scope=MINE rather than 403.
    @Test
    @WithMockUser(authorities = {"ROLE_EMPLOYEE"})
    void leaderOverviewEmployeeRequestingAllDowngradesToMine() throws Exception {
        mockMvc.perform(get("/api/workbench/leader-overview").param("scope", "ALL"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.scope", is("MINE")));
    }

    @Test
    @WithMockUser(username = "alice", authorities = {"ROLE_EMPLOYEE"})
    void preferencesReturnsRoleDefaultForCurrentUser() throws Exception {
        mockMvc.perform(get("/api/workbench/preferences"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.version").value(1))
            .andExpect(jsonPath("$.data.availableComponents[0].key").value("leader-kpi"))
            .andExpect(jsonPath("$.data.items[0].key").value("leader-kpi"))
            .andExpect(jsonPath("$.data.items[0].order").value(10));
    }

    @Test
    @WithMockUser(username = "alice", authorities = {"ROLE_INST_DATA_OWNER"})
    void preferencesSaveAndResetAreBoundToCurrentUser() throws Exception {
        mockMvc.perform(put("/api/workbench/preferences")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"items":[
                      {"key":"golden-chain","visible":true,"order":30},
                      {"key":"todo","visible":false,"order":10}
                    ]}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].key").value("todo"))
            .andExpect(jsonPath("$.data.items[0].visible").value(false))
            .andExpect(jsonPath("$.data.items[1].key").value("golden-chain"));

        mockMvc.perform(get("/api/workbench/preferences"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].key").value("todo"))
            .andExpect(jsonPath("$.data.items[1].key").value("golden-chain"));

        mockMvc.perform(post("/api/workbench/preferences/reset"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].key").value("leader-kpi"));
    }

    @Test
    @WithMockUser(username = "alice", authorities = {"ROLE_EMPLOYEE"})
    void preferencesRejectUnknownComponentKey() throws Exception {
        mockMvc.perform(put("/api/workbench/preferences")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"items":[{"key":"customer-demo","visible":true,"order":10}]}
                    """))
            .andExpect(status().isBadRequest());
    }

    @Test
    void aggregatesAllThreeLifecycleTablesInPostgresAndEnforcesDeptIsolationAgainstSpoofing() throws Exception {
        UUID legacyD01Id = UUID.randomUUID();
        UUID legacyD02Id = UUID.randomUUID();
        UUID controlD01Id = UUID.randomUUID();
        UUID controlD02Id = UUID.randomUUID();
        UUID expiredControlId = UUID.randomUUID();
        UUID storageD01Id = UUID.randomUUID();
        UUID storageD02Id = UUID.randomUUID();

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            CatalogDataset dsD01 = new CatalogDataset();
            dsD01.setName("t037_d01_orders");
            dsD01.setOwnerDept("D01");
            dsD01.setClassification("INTERNAL");
            dsD01.setEnabled(true);
            dsD01.setLifecycleStatus("IN_USE");
            dsD01.setCreatedBy("t037-it");
            dsD01 = datasetRepository.saveAndFlush(dsD01);

            CatalogDataset dsD02 = new CatalogDataset();
            dsD02.setName("t037_d02_finance");
            dsD02.setOwnerDept("D02");
            dsD02.setClassification("SECRET");
            dsD02.setEnabled(true);
            dsD02.setLifecycleStatus("TRASHED");
            dsD02.setCreatedBy("t037-it");
            dsD02 = datasetRepository.saveAndFlush(dsD02);

            Instant now = Instant.now();
            UUID sealId = UUID.randomUUID();
            jdbcTemplate.update(
                """
                insert into catalog_classification_snapshot (
                    id, subject_type, subject_key, asset_type, declared_level,
                    effective_level, origin_type, sealed_at, evidence_checksum,
                    propagation_status, record_version, created_by, created_date,
                    last_modified_by, last_modified_date
                ) values (?, 'ASSET', ?, 'DATASET', 'SECRET', 'SECRET',
                          'TEST_FIXTURE', ?, ?, 'PROPAGATED', 1, 't037-it', ?, 't037-it', ?)
                """,
                sealId,
                "t037:seal:" + sealId,
                Timestamp.from(now),
                "e".repeat(64),
                Timestamp.from(now),
                Timestamp.from(now)
            );

            jdbcTemplate.update(
                """
                insert into catalog_lifecycle_request (
                    id, dataset_id, owner_dept, request_type, status, notes,
                    previous_lifecycle_status, requested_lifecycle_status,
                    created_by, created_date
                ) values (?, ?, 'D01', 'ARCHIVE', 'PENDING', 'D01归档', 'IN_USE', 'ARCHIVED', 't037-it', ?)
                """,
                legacyD01Id,
                dsD01.getId(),
                Timestamp.from(now.minus(10, ChronoUnit.MINUTES))
            );
            jdbcTemplate.update(
                """
                insert into catalog_lifecycle_request (
                    id, dataset_id, owner_dept, request_type, status, notes,
                    previous_lifecycle_status, requested_lifecycle_status,
                    created_by, created_date
                ) values (?, ?, 'D02', 'ARCHIVE', 'PENDING', 'D02归档', 'IN_USE', 'ARCHIVED', 't037-it', ?)
                """,
                legacyD02Id,
                dsD02.getId(),
                Timestamp.from(now.minus(9, ChronoUnit.MINUTES))
            );

            jdbcTemplate.update(
                """
                insert into catalog_lifecycle_control_action (
                    id, dataset_id, action_type, stage, status, payload_checksum,
                    seal_id, seal_version, effective_level, requester, requester_dept,
                    reason, expires_at, created_by, created_date
                ) values (?, ?, 'ARCHIVE', 'ARCHIVE', 'PENDING', ?, ?, 1, 'INTERNAL',
                          'alice', 'D01', 'D01控制单', ?, 't037-it', ?)
                """,
                controlD01Id,
                dsD01.getId(),
                "a".repeat(64),
                sealId,
                Timestamp.from(now.plus(2, ChronoUnit.HOURS)),
                Timestamp.from(now.minus(8, ChronoUnit.MINUTES))
            );
            jdbcTemplate.update(
                """
                insert into catalog_lifecycle_control_action (
                    id, dataset_id, action_type, stage, status, payload_checksum,
                    seal_id, seal_version, effective_level, requester, requester_dept,
                    reason, expires_at, created_by, created_date
                ) values (?, ?, 'PERMANENT_DESTROY', 'DESTROY', 'SECOND_APPROVAL_PENDING', ?, ?, 1, 'SECRET',
                          'bob', 'D02', 'D02二次销毁', ?, 't037-it', ?)
                """,
                controlD02Id,
                dsD02.getId(),
                "b".repeat(64),
                sealId,
                Timestamp.from(now.plus(2, ChronoUnit.HOURS)),
                Timestamp.from(now.minus(7, ChronoUnit.MINUTES))
            );
            jdbcTemplate.update(
                """
                insert into catalog_lifecycle_control_action (
                    id, dataset_id, action_type, stage, status, payload_checksum,
                    seal_id, seal_version, effective_level, requester, requester_dept,
                    reason, expires_at, created_by, created_date
                ) values (?, ?, 'TRASH', 'DESTROY', 'PENDING', ?, ?, 1, 'INTERNAL',
                          'alice', 'D01', '已过期动作', ?, 't037-it', ?)
                """,
                expiredControlId,
                dsD01.getId(),
                "c".repeat(64),
                sealId,
                Timestamp.from(now.minus(1, ChronoUnit.HOURS)),
                Timestamp.from(now.minus(6, ChronoUnit.MINUTES))
            );

            jdbcTemplate.update(
                """
                insert into ingestion_storage_approval_request (
                    id, task_id, task_name, owner_dept, source_table, target_schema,
                    target_table, target_table_key, write_mode, task_config_checksum,
                    status, requester, reason, created_by, created_date
                ) values (?, 701, 'D01入湖', 'D01', 'src.t1', 'ods', 'ods_t1', 'ods.ods_t1',
                          'INCREMENTAL', ?, 'PENDING', 'alice', 'D01首期入湖', 't037-it', ?)
                """,
                storageD01Id,
                "d".repeat(64),
                Timestamp.from(now.minus(5, ChronoUnit.MINUTES))
            );
            jdbcTemplate.update(
                """
                insert into ingestion_storage_approval_request (
                    id, task_id, task_name, owner_dept, source_table, target_schema,
                    target_table, target_table_key, write_mode, task_config_checksum,
                    status, requester, reason, created_by, created_date
                ) values (?, 702, 'D02入湖', 'D02', 'src.t2', 'ods', 'ods_t2', 'ods.ods_t2',
                          'INCREMENTAL', ?, 'PENDING', 'bob', 'D02首期入湖', 't037-it', ?)
                """,
                storageD02Id,
                "e".repeat(64),
                Timestamp.from(now.minus(4, ChronoUnit.MINUTES))
            );
        });

        // 1. Institute role on /api/workbench/todos sees all 6 active items across D01 + D02 (and NOT the expired item)
        Authentication instAuth = auth("inst_owner", AuthoritiesConstants.INST_DATA_OWNER, "D00");
        mockMvc
            .perform(get("/api/workbench/todos").with(authentication(instAuth)).header("X-Active-Dept", "D00"))
            .andExpect(status().isOk())
            .andExpect(
                jsonPath(
                    "$.data[?(@.type=='LIFECYCLE_APPROVAL')].id",
                    containsInAnyOrder(
                        legacyD01Id.toString(),
                        legacyD02Id.toString(),
                        controlD01Id.toString(),
                        controlD02Id.toString(),
                        storageD01Id.toString(),
                        storageD02Id.toString()
                    )
                )
            )
            .andExpect(jsonPath("$.data[?(@.type=='LIFECYCLE_APPROVAL')].id", not(hasItem(expiredControlId.toString()))));

        // 2. Dept-scoped role (D01) spoofing X-Active-Dept: D02 on /api/workbench/todos only sees D01 items across all 3 tables
        Authentication deptD01Auth = auth("d01_owner", AuthoritiesConstants.DEPT_DATA_OWNER, "D01");
        mockMvc
            .perform(get("/api/workbench/todos").with(authentication(deptD01Auth)).header("X-Active-Dept", "D02"))
            .andExpect(status().isOk())
            .andExpect(
                jsonPath(
                    "$.data[?(@.type=='LIFECYCLE_APPROVAL')].id",
                    containsInAnyOrder(legacyD01Id.toString(), controlD01Id.toString(), storageD01Id.toString())
                )
            )
            .andExpect(jsonPath("$.data[?(@.type=='LIFECYCLE_APPROVAL')].ownerDept", everyItem(is("D01"))));

        // 3. Dept-scoped role (D01) spoofing ?ownerDept=D02 on /api/catalog/governance-workbench/lifecycle-requests/pending
        mockMvc
            .perform(
                get("/api/catalog/governance-workbench/lifecycle-requests/pending")
                    .param("ownerDept", "D02")
                    .with(authentication(deptD01Auth))
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data", hasSize(3)))
            .andExpect(
                jsonPath(
                    "$.data[*].id",
                    containsInAnyOrder(legacyD01Id.toString(), controlD01Id.toString(), storageD01Id.toString())
                )
            )
            .andExpect(jsonPath("$.data[*].ownerDept", everyItem(is("D01"))));

        // 4. Dept-scoped role (D01) spoofing ?ownerDept=D02 on /api/catalog/governance-workbench/lifecycle-metrics binds to D01
        mockMvc
            .perform(
                get("/api/catalog/governance-workbench/lifecycle-metrics")
                    .param("ownerDept", "D02")
                    .with(authentication(deptD01Auth))
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.ownerDept").value("D01"));

        // 5. Institute role on /lifecycle-requests/pending without ownerDept gets institute-wide results (PG ?::varchar is null)
        mockMvc
            .perform(
                get("/api/catalog/governance-workbench/lifecycle-requests/pending")
                    .with(authentication(instAuth))
                    .header("X-Active-Dept", "D00")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data", hasSize(6)));
    }

    @Test
    void workbenchTodosPullOpenAssignedQualityIssuesInPostgresPerUser() throws Exception {
        UUID aliceRunId = UUID.randomUUID();
        UUID aliceClosedRunId = UUID.randomUUID();
        UUID aliceIssueId = UUID.randomUUID();
        UUID bobIssueId = UUID.randomUUID();
        UUID aliceClosedId = UUID.randomUUID();
        Instant now = Instant.now();

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbcTemplate.update(
                """
                insert into gov_issue_ticket (
                    id, source_type, source_ref_id, title, summary, status, severity, priority,
                    data_level, owner_dept, assigned_to, owner, created_by, created_date, last_modified_date
                ) values (?, 'QUALITY_RUN', ?, 'Alice 空值检查异常', '摘要', 'OPEN', 'HIGH', 'HIGH',
                          'INTERNAL', 'D01', 'alice', 'alice', 't045-it', ?, ?)
                """,
                aliceIssueId,
                aliceRunId,
                Timestamp.from(now),
                Timestamp.from(now)
            );
            jdbcTemplate.update(
                """
                insert into gov_issue_ticket (
                    id, source_type, source_ref_id, title, summary, status, severity, priority,
                    data_level, owner_dept, assigned_to, owner, created_by, created_date, last_modified_date
                ) values (?, 'QUALITY_RUN', ?, 'Alice 已关闭问题', '摘要', 'CLOSED', 'LOW', 'LOW',
                          'INTERNAL', 'D01', 'alice', 'alice', 't045-it', ?, ?)
                """,
                aliceClosedId,
                aliceClosedRunId,
                Timestamp.from(now),
                Timestamp.from(now)
            );
            jdbcTemplate.update(
                """
                insert into gov_issue_ticket (
                    id, source_type, source_ref_id, title, summary, status, severity, priority,
                    data_level, owner_dept, assigned_to, owner, created_by, created_date, last_modified_date
                ) values (?, 'MANUAL', null, 'Bob 专属质量工单', '摘要', 'IN_PROGRESS', 'MEDIUM', 'MEDIUM',
                          'INTERNAL', 'D02', 'bob', 'bob', 't045-it', ?, ?)
                """,
                bobIssueId,
                Timestamp.from(now),
                Timestamp.from(now)
            );
        });

        Authentication aliceAuth = auth("ALICE", AuthoritiesConstants.EMPLOYEE, "D01");
        mockMvc
            .perform(get("/api/workbench/todos").with(authentication(aliceAuth)).header("X-Active-Dept", "D01"))
            .andExpect(status().isOk())
            .andExpect(
                jsonPath(
                    "$.data[?(@.type=='QUALITY_ISSUE')].id",
                    containsInAnyOrder(aliceIssueId.toString())
                )
            )
            .andExpect(
                jsonPath(
                    "$.data[?(@.type=='QUALITY_ISSUE')].route",
                    containsInAnyOrder("/governance/rules/runs/" + aliceRunId + "?issueId=" + aliceIssueId)
                )
            )
            .andExpect(jsonPath("$.data[?(@.type=='QUALITY_ISSUE')].id", not(hasItem(bobIssueId.toString()))))
            .andExpect(jsonPath("$.data[?(@.type=='QUALITY_ISSUE')].id", not(hasItem(aliceClosedId.toString()))));

        Authentication bobAuth = auth("bob", AuthoritiesConstants.EMPLOYEE, "D02");
        mockMvc
            .perform(get("/api/workbench/todos").with(authentication(bobAuth)).header("X-Active-Dept", "D02"))
            .andExpect(status().isOk())
            .andExpect(
                jsonPath(
                    "$.data[?(@.type=='QUALITY_ISSUE')].id",
                    containsInAnyOrder(bobIssueId.toString())
                )
            )
            .andExpect(
                jsonPath(
                    "$.data[?(@.type=='QUALITY_ISSUE')].route",
                    containsInAnyOrder("/governance/rules/runs?tab=issues&issueId=" + bobIssueId)
                )
            );
    }

    @Test
    void notificationsQualityAlertUsesCatalogDatasetOwnerFallbackAndRunDetailRouteInPostgres() throws Exception {
        UUID ruleId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        Instant now = Instant.now();

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            CatalogDataset dataset = new CatalogDataset();
            dataset.setName("t045_pg_alert_dataset");
            dataset.setOwner("ds_alert_owner");
            dataset.setOwnerDept("D01");
            dataset.setClassification("INTERNAL");
            dataset.setEnabled(true);
            dataset.setLifecycleStatus("IN_USE");
            dataset.setCreatedBy("t037-it");
            dataset = datasetRepository.saveAndFlush(dataset);

            jdbcTemplate.update(
                """
                insert into gov_rule (
                    id, code, name, type, dataset_id, enabled, alert_enabled,
                    owner, alert_owner_login, created_by, created_date, last_modified_date
                ) values (?, ?, '数据集负责人回退告警规则', 'COMPLETENESS', ?, true, true,
                          null, null, 't045-it', ?, ?)
                """,
                ruleId,
                "t045-it-" + ruleId,
                dataset.getId(),
                Timestamp.from(now),
                Timestamp.from(now)
            );
            jdbcTemplate.update(
                """
                insert into gov_quality_run (
                    id, rule_id, dataset_id, trigger_type, status, alert_status,
                    alert_owner_login, message, created_by, created_date, last_modified_date
                ) values (?, ?, ?, 'MANUAL', 'FAILED', 'ALERTED',
                          null, '触发数据集负责人回退告警', 't045-it', ?, ?)
                """,
                runId,
                ruleId,
                dataset.getId(),
                Timestamp.from(now),
                Timestamp.from(now)
            );
        });

        Authentication dsOwnerAuth = auth("ds_alert_owner", AuthoritiesConstants.EMPLOYEE, "D01");
        mockMvc
            .perform(
                get("/api/notifications")
                    .param("sourceType", "QUALITY_ALERT")
                    .with(authentication(dsOwnerAuth))
                    .header("X-Active-Dept", "D01")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[?(@.sourceId=='" + runId + "')].sourceType", containsInAnyOrder("QUALITY_ALERT")))
            .andExpect(
                jsonPath(
                    "$.data[?(@.sourceId=='" + runId + "')].route",
                    containsInAnyOrder("/governance/rules/runs/" + runId)
                )
            );

        Authentication unrelatedAuth = auth("unrelated_emp", AuthoritiesConstants.EMPLOYEE, "D01");
        mockMvc
            .perform(
                get("/api/notifications")
                    .param("sourceType", "QUALITY_ALERT")
                    .with(authentication(unrelatedAuth))
                    .header("X-Active-Dept", "D01")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[*].sourceId", not(hasItem(runId.toString()))));
    }

    private static Authentication auth(String login, String role, String deptCode) {
        List<GrantedAuthority> authorities = List.of(new SimpleGrantedAuthority(role));
        var principal = new DefaultOAuth2AuthenticatedPrincipal(
            login,
            Map.of("preferred_username", login, "dept_code", deptCode),
            authorities
        );
        return UsernamePasswordAuthenticationToken.authenticated(principal, "n/a", authorities);
    }

    private static OrgNode orgNode(Long id, String name, String deptCode) {
        OrgNode node = new OrgNode();
        node.setId(id);
        node.setName(name);
        node.setDeptCode(deptCode);
        node.setIsRoot(false);
        node.setDisabled(false);
        node.setStatus("ACTIVE");
        return node;
    }
}
