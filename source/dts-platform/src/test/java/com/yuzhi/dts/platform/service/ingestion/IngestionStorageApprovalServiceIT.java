package com.yuzhi.dts.platform.service.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class IngestionStorageApprovalServiceIT {

    private static final String CHANGELOG = "config/liquibase/changelog/20261205_01_ingestion_storage_approval.xml";

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17.6")
            .withDatabaseName("ingestion_storage_approval_it")
            .withUsername("approval_test")
            .withPassword("approval_test");

    private static JdbcTemplate jdbcTemplate;

    private IngestionStorageApprovalService service;

    @BeforeAll
    static void migrateSchema() throws Exception {
        DataSource dataSource = new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(),
            POSTGRES.getUsername(),
            POSTGRES.getPassword()
        );
        jdbcTemplate = new JdbcTemplate(dataSource);
        try (
            ClassLoaderResourceAccessor resources = new ClassLoaderResourceAccessor();
            Connection connection = dataSource.getConnection()
        ) {
            Database database = DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (Liquibase liquibase = new Liquibase(CHANGELOG, resources, database)) {
                liquibase.update(new Contexts(), new LabelExpression());
            }
        }
    }

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("delete from ingestion_storage_approval_request");
        GovernanceProperties properties = new GovernanceProperties();
        properties.setRelaxed(false);
        service = new IngestionStorageApprovalService(jdbcTemplate, properties, null);
        authenticate("alice", AuthoritiesConstants.DEPT_DATA_OWNER);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void enforcesPerTableSubmitApproveRejectMismatchAndExecutionLinkageInStrictMode() {
        Map<String, Object> twoTableTask = Map.of(
            "id",
            101L,
            "name",
            "核心业务库接入",
            "ownerDept",
            "D01",
            "syncMode",
            "incremental",
            "tableMapping",
            List.of(
                Map.of("source", "erp.orders", "target", "ods.ods_orders"),
                Map.of("source", "erp.customers", "target", "ods.ods_customers")
            )
        );

        // 1. Unsubmitted task is blocked in strict mode
        assertThatThrownBy(() -> service.requireApprovedForExecution(101L, twoTableTask, "alice"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> {
                ResponseStatusException rse = (ResponseStatusException) ex;
                assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
                assertThat(rse.getReason()).contains("INGESTION_STORAGE_APPROVAL_REQUIRED");
                assertThat(rse.getReason()).contains("ods.ods_orders").contains("ods.ods_customers");
            });

        // 2. Submitting an unknown target table not belonging to the task is rejected (422)
        assertThatThrownBy(() ->
            service.submitForTask(
                101L,
                twoTableTask,
                new IngestionStorageApprovalService.SubmitStorageApprovalCommand(List.of("ods.rogue_table"), "越权表"),
                "alice"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));

        // 3. Submit both tables
        var submitted = service.submitForTask(
            101L,
            twoTableTask,
            new IngestionStorageApprovalService.SubmitStorageApprovalCommand(null, "生产首期入湖"),
            "alice"
        );
        assertThat(submitted.strictMode()).isTrue();
        assertThat(submitted.allApproved()).isFalse();
        assertThat(submitted.pendingCount()).isEqualTo(2);
        assertThat(submitted.tables()).allSatisfy(item -> assertThat(item.canApprove()).isFalse());

        UUID ordersReqId = submitted.tables().get(0).requestId();
        UUID customersReqId = submitted.tables().get(1).requestId();

        // 4. Self-approval is forbidden in strict mode
        assertThatThrownBy(() -> service.decide(ordersReqId, true, "自批", "alice"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));

        // 5. Non-approver role (ROLE_EMPLOYEE) is forbidden
        authenticate("bob_emp", AuthoritiesConstants.EMPLOYEE);
        assertThatThrownBy(() -> service.decide(ordersReqId, true, "无权审批", "bob_emp"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));

        // 6. Authorized approver approves orders, rejects customers -> still blocked because customers rejected
        authenticate("steward_bob", AuthoritiesConstants.INST_DATA_OWNER);
        var pendingView = service.summaryForTask(101L, twoTableTask, "steward_bob");
        assertThat(pendingView.tables()).allSatisfy(item -> assertThat(item.canApprove()).isTrue());

        service.decide(ordersReqId, true, "订单表同意入湖", "steward_bob");
        service.decide(customersReqId, false, "客户表缺少脱敏规则", "steward_bob");

        assertThatThrownBy(() -> service.requireApprovedForExecution(101L, twoTableTask, "alice"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> {
                ResponseStatusException rse = (ResponseStatusException) ex;
                assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
                assertThat(rse.getReason()).contains("ods.ods_customers(已驳回)");
                assertThat(rse.getReason()).doesNotContain("ods.ods_orders");
            });

        // 7. Re-submit only the rejected customers table and approve it
        authenticate("alice", AuthoritiesConstants.DEPT_DATA_OWNER);
        var resubmitted = service.submitForTask(
            101L,
            twoTableTask,
            new IngestionStorageApprovalService.SubmitStorageApprovalCommand(List.of("ods.ods_customers"), "已补充脱敏"),
            "alice"
        );
        UUID secondCustomersReqId = resubmitted.tables().get(1).requestId();
        assertThat(secondCustomersReqId).isNotEqualTo(customersReqId);

        assertThat(service.listPending("D01", 20)).hasSize(1);
        assertThat(service.listPending("D99", 20)).isEmpty();

        authenticate("steward_bob", AuthoritiesConstants.INST_DATA_OWNER);
        service.decide(secondCustomersReqId, true, "复核通过", "steward_bob");

        // 8. Now all tables approved -> execution allowed & linked!
        List<IngestionStorageApprovalService.ApprovedTableRecord> approvedRecords = service.requireApprovedForExecution(
            101L,
            twoTableTask,
            "alice"
        );
        assertThat(approvedRecords).hasSize(2);

        service.recordExecution(101L, approvedRecords, Map.of("executionId", "run-20261205-001"), "alice");

        var afterExec = service.summaryForTask(101L, twoTableTask, "alice");
        assertThat(afterExec.allApproved()).isTrue();
        assertThat(afterExec.approvedCount()).isEqualTo(2);
        assertThat(afterExec.tables()).allSatisfy(item -> {
            assertThat(item.approved()).isTrue();
            assertThat(item.lastExecutionId()).isEqualTo("run-20261205-001");
            assertThat(item.lastExecutedBy()).isEqualTo("alice");
            assertThat(item.lastExecutedAt()).isNotNull();
        });

        // 9. Changing writeMode invalidates prior approval (STALE) and blocks execution again!
        Map<String, Object> mutatedTask = Map.of(
            "id",
            101L,
            "name",
            "核心业务库接入",
            "ownerDept",
            "D01",
            "syncMode",
            "overwrite",
            "tableMapping",
            List.of(
                Map.of("source", "erp.orders", "target", "ods.ods_orders"),
                Map.of("source", "erp.customers", "target", "ods.ods_customers")
            )
        );
        var staleSummary = service.summaryForTask(101L, mutatedTask, "alice");
        assertThat(staleSummary.allApproved()).isFalse();
        assertThat(staleSummary.staleCount()).isEqualTo(2);

        assertThatThrownBy(() -> service.requireApprovedForExecution(101L, mutatedTask, "alice"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getReason()).contains("审批对象不符"));

        // 10. Direct landing gate accepts approved target and blocks unapproved target
        assertThat(service.requireApprovedForDirectTarget(101L, "ods", "ods_orders", "alice")).hasSize(1);
        assertThatThrownBy(() -> service.requireApprovedForDirectTarget(101L, "ods", "ods_unapproved", "alice"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));

        // 11. Runtime targetTable override (realtime/MQ) must match an approved target table
        service.requireApprovedTargetMatchesOverride(
            101L,
            approvedRecords,
            Map.of("config", Map.of("targetTable", "ods.ods_orders")),
            "alice"
        );
        assertThatThrownBy(() ->
            service.requireApprovedTargetMatchesOverride(
                101L,
                approvedRecords,
                Map.of("config", Map.of("targetTable", "ods.rogue_table")),
                "alice"
            )
        )
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));

        // 12. Addax writer destinationConfig.connection[].table fallback + X-Active-Dept fallback
        Map<String, Object> addaxTask = Map.of(
            "id",
            202L,
            "name",
            "Addax直连任务",
            "destinationConfig",
            Map.of("schema", "ods", "connection", List.of(Map.of("table", List.of("ods_addax_fact"))))
        );
        var addaxSummary = service.submitForTask(202L, addaxTask, null, "alice", "D02");
        assertThat(addaxSummary.totalTables()).isEqualTo(1);
        assertThat(addaxSummary.tables().get(0).targetTableKey()).isEqualTo("ods.ods_addax_fact");
        assertThat(service.listPending("D02", 10)).hasSize(1);
    }

    private static void authenticate(String login, String role) {
        SecurityContextHolder.getContext()
            .setAuthentication(
                new UsernamePasswordAuthenticationToken(login, "N/A", List.of(new SimpleGrantedAuthority(role)))
            );
    }
}
