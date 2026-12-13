package com.yuzhi.dts.platform.service.filling;

import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient;
import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient.Workflow;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.filling.FillSubmission;
import com.yuzhi.dts.platform.repository.filling.FillSubmissionRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DataJpaTest(properties = {
    "spring.liquibase.enabled=true",
    "spring.liquibase.change-log=classpath:config/liquibase/master.xml",
    "logging.file.name=/tmp/dts-platform-data-filling-it.log",
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({DataFillingService.class, DataFillingPostgresIT.JacksonConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
class DataFillingPostgresIT {

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private AdminWorkflowConfigClient workflows;

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @DynamicPropertySource
    static void dataSourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class JacksonConfig {

        @Bean
        ObjectMapper fillingObjectMapper() {
            return new ObjectMapper();
        }
    }

    @Autowired
    private DataFillingService service;

    @Autowired
    private FillSubmissionRepository submissionRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private AuditService auditService;

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void approvalWritesFrozenOdsTargetOnceAndRollsBackAFailedBatch() {
        authenticate("admin", "D00", AuthoritiesConstants.ADMIN);
        UUID formId = service.createForm(
            Map.of("code", "FILLING_IT", "name", "采购填报", "targetTable", "filling_it_v1", "fields", fields("amount")),
            "admin",
            "D00"
        ).getId();
        service.publishForm(formId, "admin");
        UUID taskId = service.createTask(
            Map.of("formId", formId.toString(), "title", "期次任务", "assigneeDept", "D01"),
            "admin"
        ).getId();
        service.updateForm(formId, Map.of("targetTable", "filling_it_v2", "fields", fields("new_amount")));
        service.publishForm(formId, "admin");

        authenticate("alice", "D01", AuthoritiesConstants.EMPLOYEE);
        UUID submissionId = submit(taskId, "alice", List.of(Map.of("amount", 4)));

        authenticate("dept-owner", "D01", AuthoritiesConstants.DEPT_DATA_OWNER);
        service.reviewSubmission(submissionId, true, "通过", "dept-owner");
        assertThat(submissionRepository.findById(submissionId).orElseThrow().getStatus()).isEqualTo("APPROVED");
        assertThat(jdbcTemplate.queryForObject("select amount from ods.filling_it_v1 where _submission_id = ?", Double.class, submissionId))
            .isEqualTo(4.0);
        assertThat(jdbcTemplate.queryForObject("select count(*) from ods.filling_it_v2", Long.class)).isZero();
        assertThatThrownBy(() -> service.reviewSubmission(submissionId, true, null, "dept-owner"))
            .isInstanceOf(ResponseStatusException.class);
        assertThat(jdbcTemplate.queryForObject("select count(*) from ods.filling_it_v1 where _submission_id = ?", Long.class, submissionId))
            .isEqualTo(1);

        jdbcTemplate.execute("alter table ods.filling_it_v1 add constraint positive_amount check (amount > 0)");
        authenticate("bob", "D01", AuthoritiesConstants.EMPLOYEE);
        UUID rejectedBatchId = submit(taskId, "bob", List.of(Map.of("amount", 8), Map.of("amount", -1)));

        authenticate("dept-owner", "D01", AuthoritiesConstants.DEPT_DATA_OWNER);
        assertThatThrownBy(() -> service.reviewSubmission(rejectedBatchId, true, null, "dept-owner"))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(submissionRepository.findById(rejectedBatchId).orElseThrow().getStatus()).isEqualTo("SUBMITTED");
        assertThat(jdbcTemplate.queryForObject("select count(*) from ods.filling_it_v1 where _submission_id = ?", Long.class, rejectedBatchId))
            .isZero();

        org.mockito.Mockito.when(workflows.automatic(Workflow.DATA_FILLING)).thenReturn(true);
        authenticate("carol", "D01", AuthoritiesConstants.EMPLOYEE);
        UUID automatic = submit(taskId, "carol", List.of(Map.of("amount", 6)));
        assertThat(submissionRepository.findById(automatic).orElseThrow().getStatus()).isEqualTo("APPROVED");
        assertThat(jdbcTemplate.queryForObject("select amount from ods.filling_it_v1 where _submission_id = ?", Double.class, automatic))
            .isEqualTo(6.0);
        long count = submissionRepository.count();
        authenticate("dave", "D01", AuthoritiesConstants.EMPLOYEE);
        assertThatThrownBy(() -> submit(taskId, "dave", List.of(Map.of("amount", 7), Map.of("amount", -1))))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(submissionRepository.count()).isEqualTo(count);
        assertThat(jdbcTemplate.queryForObject("select count(*) from ods.filling_it_v1", Long.class)).isEqualTo(2);
    }

    private UUID submit(UUID taskId, String login, List<Map<String, Object>> rows) {
        return ((FillSubmission) service.saveOrSubmitRows(taskId, rows, true, login, "D01").get("submission")).getId();
    }

    private static List<Map<String, Object>> fields(String key) {
        return List.of(Map.of("name", key, "label", key, "type", "NUMBER", "required", true));
    }

    private static void authenticate(String username, String deptCode, String role) {
        var authorities = List.of(new SimpleGrantedAuthority(role));
        Jwt jwt = new Jwt("test-token", Instant.now(), Instant.now().plusSeconds(60), Map.of("alg", "none"),
            Map.of("preferred_username", username, "dept_code", deptCode, "roles", List.of(role)));
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, authorities, username));
    }
}
