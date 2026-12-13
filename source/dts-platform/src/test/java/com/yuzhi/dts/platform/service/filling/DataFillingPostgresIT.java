package com.yuzhi.dts.platform.service.filling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import com.yuzhi.dts.platform.service.infra.InfraSecretService;
import com.yuzhi.dts.platform.service.modeling.OdsManagedTargetPolicy;
import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient;
import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient.Workflow;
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
@Import({DataFillingService.class, FillingOdsTargets.class, DbtTargetConnectionFactory.class, DataFillingPostgresIT.JacksonConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
class DataFillingPostgresIT {

    @MockitoBean private AdminWorkflowConfigClient workflows;
    @MockitoBean private InfraSecretService secrets;
    @MockitoBean private InfraDataSourceRepository sources;
    @MockitoBean private DbtConfigService config;
    @MockitoBean private OdsManagedTargetPolicy policy;
    @Autowired private FillingOdsTargets targets;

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

    @Test
    void appendingToAFillingTablePopulatesSystemColumnsWithoutExposingThemToUsers() {
        authenticate("admin", "D00", AuthoritiesConstants.ADMIN);
        var original = service.createForm(Map.of("code", "ORIGINAL_FILL", "name", "原填报",
            "targetTable", "shared_fill", "fields", fields("amount")), "admin", "D00");
        service.publishForm(original.getId(), "admin");
        assertThat(targets.columns(null, "ods", "shared_fill")).extracting(FillingOdsTable.Column::name)
            .containsExactly("amount");
        var form = service.createForm(Map.of("code", "APPEND_FILL", "name", "追加填报",
            "targetTable", "shared_fill", "targetMode", "EXISTING", "fields", fields("amount")), "admin", "D00");
        service.publishForm(form.getId(), "admin");
        UUID task = service.createTask(Map.of("formId", form.getId(), "title", "追加", "assigneeDept", "D01"), "admin").getId();
        org.mockito.Mockito.when(workflows.automatic(Workflow.DATA_FILLING)).thenReturn(true);
        authenticate("alice", "D01", AuthoritiesConstants.EMPLOYEE);
        UUID submission = submit(task, "alice", List.of(Map.of("amount", "12"), Map.of("amount", "34")));
        assertThat(jdbcTemplate.queryForObject("""
            select count(distinct _fill_id) from ods.shared_fill
             where _task_id = ? and _submission_id = ? and _submitter = 'alice'
               and _submitted_at is not null and amount in (12,34)
            """, Long.class, task, submission)).isEqualTo(2);
    }

    @Test
    void existingOdsAppendsMappedRowsWithoutChangingStructureAndRejectsSchemaDrift() {
        authenticate("admin", "D00", AuthoritiesConstants.ADMIN);
        jdbcTemplate.execute("create schema if not exists ods");
        jdbcTemplate.execute("""
            create table ods.project_target (
                id bigint generated always as identity primary key,
                project_name text not null, budget numeric(20,2) check (budget > 0),
                enabled boolean default true, start_date date, total numeric generated always as (budget * 2) stored)
            """);
        jdbcTemplate.update("insert into ods.project_target(project_name) values ('原记录')");
        var columns = targets.columns(null, "ods", "project_target");
        assertThat(targets.schemas(null)).contains("ods");
        assertThat(targets.tables(null, "ods")).contains("project_target");
        assertThat(columns.stream().filter(FillingOdsTable.Column::writable).map(FillingOdsTable.Column::name))
            .containsExactly("project_name", "budget", "enabled", "start_date");
        var form = service.createForm(Map.of("code", "ODS_PROJECT", "name", "项目", "targetTable", "project_target",
            "targetMode", "EXISTING", "fields", List.of(
                Map.of("name", "title", "targetColumn", "project_name", "required", true),
                Map.of("name", "amount", "targetColumn", "budget", "type", "NUMBER"),
                Map.of("name", "enabled", "type", "BOOLEAN"), Map.of("name", "start_date", "type", "DATE")
            )), "admin", "D00");
        service.publishForm(form.getId(), "admin");
        UUID task = service.createTask(Map.of("formId", form.getId(), "title", "填报", "assigneeDept", "D01"), "admin").getId();
        service.updateForm(form.getId(), Map.of("targetMode", "CREATE"));
        assertThatThrownBy(() -> service.publishForm(form.getId(), "admin")).hasMessageContaining("同名表");
        org.mockito.Mockito.when(workflows.automatic(Workflow.DATA_FILLING)).thenReturn(true);
        authenticate("alice", "D01", AuthoritiesConstants.EMPLOYEE);
        UUID id = submit(task, "alice", List.of(Map.of("title", "新项目", "amount", "1234567890123456.78", "start_date", "2026/12/13")));
        assertThat(submissionRepository.findById(id).orElseThrow().getStatus()).isEqualTo("APPROVED");
        assertThat(jdbcTemplate.queryForObject("select budget::text from ods.project_target where enabled and start_date=date '2026-12-13'", String.class))
            .isEqualTo("1234567890123456.78");
        assertThatThrownBy(() -> submit(task, "alice", List.of(Map.of("title", "回滚"), Map.of("title", "非法", "amount", -1))))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbcTemplate.queryForList("select project_name from ods.project_target order by id", String.class))
            .containsExactly("原记录", "新项目");
        assertThat(targets.columns(null, "ods", "project_target")).isEqualTo(columns);
        jdbcTemplate.execute("alter table ods.project_target rename column budget to changed");
        assertThatThrownBy(() -> submit(task, "alice", List.of(Map.of("title", "过期映射")))).hasMessageContaining("budget");
    }

    @Test
    void existingTableRejectsMissingRequiredColumnsAndNeverCreatesAbsentTargets() {
        authenticate("admin", "D00", AuthoritiesConstants.ADMIN);
        var form = service.createForm(Map.of("code", "ODS_MISSING", "name", "校验", "targetTable", "fill_missing",
            "targetMode", "EXISTING", "fields", fields("amount")), "admin", "D00");
        assertThatThrownBy(() -> service.publishForm(form.getId(), "admin")).hasMessageContaining("不存在");
        jdbcTemplate.execute("create schema if not exists ods");
        jdbcTemplate.execute("create table ods.fill_missing(amount numeric, dept text not null)");
        assertThatThrownBy(() -> service.publishForm(form.getId(), "admin")).hasMessageContaining("dept");
        jdbcTemplate.execute("alter table ods.fill_missing alter column amount type text");
        assertThatThrownBy(() -> service.publishForm(form.getId(), "admin")).hasMessageContaining("类型不匹配");
        assertThatThrownBy(() -> targets.tables(null, "public")).hasMessageContaining("Schema");
    }

    @Test
    void externalTargetUsesTheFrozenSourceAndRollsBackFailedInserts() {
        try (var remote = new PostgreSQLContainer<>("postgres:17.6")) {
            remote.start();
            var jdbc = new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                remote.getJdbcUrl(), remote.getUsername(), remote.getPassword()));
            InfraDataSource source = new InfraDataSource();
            UUID sourceId = UUID.randomUUID();
            source.setId(sourceId);
            source.setName("填报数仓");
            source.setStatus("ACTIVE");
            source.setType("postgresql");
            source.setOwnerDept("D01");
            source.setJdbcUrl(remote.getJdbcUrl());
            source.setUsername(remote.getUsername());
            source.setSecureKeyVersion("v1");
            when(sources.findById(sourceId)).thenReturn(java.util.Optional.of(source));
            when(sources.findByStatusIgnoreCase("ACTIVE")).thenReturn(List.of(source));
            when(secrets.readSecrets(source)).thenReturn(Map.of("password", remote.getPassword()));
            when(policy.inspect(any())).thenReturn(new OdsManagedTargetPolicy.Decision("INGESTION_ALLOWED", true, true, null, List.of(), List.of()));
            authenticate("other", "D02", AuthoritiesConstants.DEPT_DATA_OWNER);
            assertThat(targets.sources()).isEmpty();
            assertThatThrownBy(() -> targets.schemas(sourceId)).hasMessageContaining("无权");
            authenticate("admin", "D00", AuthoritiesConstants.ADMIN);
            assertThat(targets.sources()).containsExactly(new FillingOdsTargets.Source(sourceId, "填报数仓"));
            var form = service.createForm(Map.of("code", "REMOTE", "name", "外部表", "targetSourceId", sourceId.toString(),
                "targetMode", "CREATE", "targetTable", "remote_new", "fields", fields("amount")), "admin", "D00");
            service.publishForm(form.getId(), "admin");
            assertThat(targets.tables(sourceId, "ods")).contains("remote_new");
            UUID first = service.createTask(Map.of("formId", form.getId(), "title", "新建", "assigneeDept", "D01"), "admin").getId();
            jdbc.execute("create table ods.remote_existing (amount int not null check (amount>0))");
            service.updateForm(form.getId(), Map.of("targetMode","EXISTING","targetTable","remote_existing"));
            service.publishForm(form.getId(), "admin");
            UUID second = service.createTask(Map.of("formId", form.getId(), "title", "已有", "assigneeDept", "D01"), "admin").getId();
            service.updateForm(form.getId(), java.util.Collections.singletonMap("targetSourceId", null));
            when(workflows.automatic(Workflow.DATA_FILLING)).thenReturn(true);
            authenticate("alice", "D01", AuthoritiesConstants.EMPLOYEE);
            submit(first, "alice", List.of(Map.of("amount", 12)));
            submit(second, "alice", List.of(Map.of("amount", 18)));
            assertThatThrownBy(() -> submit(second, "alice", List.of(Map.of("amount", 1), Map.of("amount", -1))))
                .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(jdbc.queryForList("select amount from ods.remote_existing", Integer.class)).containsExactly(18);
            assertThat(jdbc.queryForList("select amount from ods.remote_new", Integer.class)).containsExactly(12);
            assertThat(jdbcTemplate.queryForObject("select to_regclass('ods.remote_new') is null", Boolean.class)).isTrue();
        }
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
