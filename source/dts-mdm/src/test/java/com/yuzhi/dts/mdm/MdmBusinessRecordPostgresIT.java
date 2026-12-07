package com.yuzhi.dts.mdm;

import static com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Operation.RESTORE;
import static com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Operation.RETIRE;
import static com.yuzhi.dts.mdm.domain.MdmBusinessRecord.RecordStatus.ACTIVE;
import static com.yuzhi.dts.mdm.domain.MdmBusinessRecord.RecordStatus.RETIRED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.DECIMAL;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.INTEGER;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.STRING;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.DRAFT;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.PUBLISHED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.REJECTED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.SUPERSEDED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Actor;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Version;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Field;
import com.yuzhi.dts.mdm.service.MdmApiException;
import com.yuzhi.dts.mdm.service.MdmBusinessRecordService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest
class MdmBusinessRecordPostgresIT {

    private static final String PROJECT_DOMAIN = "Domain_Prj";
    private static final String PROJECT = "PROJECT_ARCHIVE";
    private static final String DEPARTMENT = "DTS-S100";
    private static final Actor OWNER = new Actor("owner", true, false, true, "CONFIDENTIAL", DEPARTMENT, true);
    private static final Actor REVIEWER = new Actor("reviewer", false, true, false, "CONFIDENTIAL", "DTS-REVIEW", true);
    private static final Actor READER = new Actor("reader", false, false, false, "SECRET", "dts-s100", false);
    private static final Actor OUTSIDE = new Actor("outsider", false, false, false, "CONFIDENTIAL", "DTS-S200", false);

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    MdmBusinessRecordService service;

    @Autowired
    MdmObjectDefinitionService definitions;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void prepare() {
        jdbc.execute("TRUNCATE mdm_business_record_version, mdm_business_record");
        jdbc.update("DELETE FROM mdm_object_definition_version");
        jdbc.update("DELETE FROM mdm_object_definition WHERE object_code <> ?", PROJECT);
        var draft = definitions.create(definitions.template(), "model-owner");
        var submitted = definitions.submit(draft.version(), draft.revision(), null, "model-owner");
        var approved = definitions.approve(submitted.version(), submitted.revision(), null, "model-reviewer");
        definitions.publish(approved.version(), approved.revision(), null, "model-publisher");
    }

    @Test
    void onlyReleasedRecordsAreVisibleAndScopedByAuthorityDepartmentAndClassification() {
        ObjectNode input = project("p-001", "初版项目");
        UUID request = UUID.randomUUID();
        assertError(() -> service.create(PROJECT_DOMAIN, PROJECT, input, "INTERNAL", request, OWNER), "MDM_RECORD_INVALID_VALUES");

        Version draft = service.create(PROJECT_DOMAIN, PROJECT, input, "SECRET", request, OWNER);
        assertThat(draft.status()).isEqualTo(DRAFT);
        assertThat(draft.values().path("project_no").asText()).isEqualTo("P-001");
        assertThat(draft.values().path("classification").asText()).isEqualTo("SECRET");
        assertThat(service.create(PROJECT_DOMAIN, PROJECT, input, "SECRET", request, OWNER)).isEqualTo(draft);
        assertError(() -> service.create(PROJECT_DOMAIN, PROJECT, project("P-001", "重复"), "SECRET", UUID.randomUUID(), OWNER),
            "MDM_RECORD_DUPLICATE_KEY");
        assertThat(service.list(PROJECT_DOMAIN, PROJECT, READER, 0, 10, null).total()).isZero();
        assertThat(service.list(PROJECT_DOMAIN, PROJECT, OWNER, 0, 10, "p-001").items()).singleElement()
            .satisfies(summary -> assertThat(summary.workflowStatus()).isEqualTo(DRAFT));
        assertError(() -> service.detail(PROJECT_DOMAIN, PROJECT, draft.recordId(), READER), "MDM_RECORD_NOT_FOUND");
        assertError(() -> service.update(PROJECT_DOMAIN, PROJECT, draft.recordId(), 1, draft.revision(),
            project("P-001", "跨部门").put("resp_dept_code", "DTS-S200"), "SECRET", OWNER), "MDM_RECORD_INVALID_VALUES");

        Version updated = service.update(PROJECT_DOMAIN, PROJECT, draft.recordId(), 1, draft.revision(),
            project("P-001", "更新项目"), "SECRET", OWNER);
        assertError(() -> service.update(PROJECT_DOMAIN, PROJECT, draft.recordId(), 1, draft.revision(),
            project("P-001", "旧草稿"), "SECRET", OWNER), "MDM_RECORD_VERSION_CONFLICT");
        Version submitted = submit(updated);
        Actor dualRole = new Actor(OWNER.id(), true, true, true, "CONFIDENTIAL", DEPARTMENT, true);
        assertError(() -> service.approve(PROJECT_DOMAIN, PROJECT, draft.recordId(), 1, submitted.revision(), null, dualRole),
            "MDM_RECORD_SELF_REVIEW");

        Version published = publish(approve(submitted));
        assertThat(published.status()).isEqualTo(PUBLISHED);
        assertThat(service.list(PROJECT_DOMAIN, PROJECT, OUTSIDE, 0, 10, null).total()).isZero();
        assertThat(service.list(PROJECT_DOMAIN, PROJECT, READER, 0, 10, "P-001").items()).singleElement()
            .satisfies(summary -> assertThat(summary.recordStatus()).isEqualTo(ACTIVE));
        var read = service.detail("domain_prj", PROJECT, published.recordId(), READER);
        assertThat(read.currentVersion()).isEqualTo(1);
        assertThat(read.versions()).singleElement().satisfies(version -> {
            assertThat(version.values().path("project_model").asText()).isEqualTo("更新项目");
            assertThat(version.reviewerId()).isNull();
        });
        assertError(() -> service.detail("Domain_Finance", PROJECT, published.recordId(), OWNER), "MDM_RECORD_NOT_FOUND");
        assertError(() -> service.revise(PROJECT_DOMAIN, PROJECT, draft.recordId(), 1,
            project("P-001", "转归部门").put("resp_dept_code", "DTS-S200"), "SECRET", UUID.randomUUID(), OWNER),
            "MDM_RECORD_INVALID_VALUES");

        Actor lowClearance = new Actor("low", false, false, false, "INTERNAL", DEPARTMENT, false);
        assertThat(service.list(PROJECT_DOMAIN, PROJECT, lowClearance, 0, 10, null).total()).isZero();
        assertError(() -> service.detail(PROJECT_DOMAIN, PROJECT, published.recordId(), lowClearance), "MDM_RECORD_NOT_FOUND");
    }

    @Test
    void recordsRejectionAndAtomicallyPublishesRevisionRetirementAndRestoration() {
        Version draft = create("P-003", "最初草稿");
        Version submitted = submit(draft);
        Version rejected = service.reject(PROJECT_DOMAIN, PROJECT, draft.recordId(), 1, submitted.revision(), "补充项目材料", REVIEWER);
        assertThat(rejected.status()).isEqualTo(REJECTED);
        assertThat(rejected.reviewComment()).isEqualTo("补充项目材料");
        UUID request = UUID.randomUUID();
        Version corrected = service.revise(PROJECT_DOMAIN, PROJECT, draft.recordId(), null, project("P-003", "原始档案"), "SECRET", request, OWNER);
        assertThat(service.revise(PROJECT_DOMAIN, PROJECT, draft.recordId(), null, project("P-003", "原始档案"), "SECRET", request, OWNER))
            .isEqualTo(corrected);
        Version first = publish(approve(submit(corrected)));
        Version revision = service.revise(PROJECT_DOMAIN, PROJECT, draft.recordId(), first.version(),
            project("P-003", "修订档案"), "CONFIDENTIAL", UUID.randomUUID(), OWNER);
        assertError(() -> service.update(PROJECT_DOMAIN, PROJECT, draft.recordId(), revision.version(), revision.revision(),
            project("P-003", "不得降低密级"), "SECRET", OWNER), "MDM_RECORD_INVALID_VALUES");
        Version approved = approve(submit(revision));
        assertThat(service.detail(PROJECT_DOMAIN, PROJECT, draft.recordId(), READER).currentVersion()).isEqualTo(first.version());

        Version second = publish(approved);
        assertError(() -> service.detail(PROJECT_DOMAIN, PROJECT, draft.recordId(), READER), "MDM_RECORD_NOT_FOUND");
        assertError(() -> service.revise(PROJECT_DOMAIN, PROJECT, draft.recordId(), first.version(), project("P-003", "旧基线"),
            "CONFIDENTIAL", UUID.randomUUID(), OWNER), "MDM_RECORD_VERSION_CONFLICT");

        Version retire = service.retire(PROJECT_DOMAIN, PROJECT, draft.recordId(), second.version(), "项目关闭", UUID.randomUUID(), OWNER);
        assertThat(retire.operation()).isEqualTo(RETIRE);
        Version retired = publish(approve(submit(retire)));
        assertThat(service.detail(PROJECT_DOMAIN, PROJECT, draft.recordId(), OWNER).recordStatus()).isEqualTo(RETIRED);

        Version restore = service.restore(PROJECT_DOMAIN, PROJECT, draft.recordId(), retired.version(), first.version(),
            "授权恢复原始档案", UUID.randomUUID(), OWNER);
        assertThat(restore.operation()).isEqualTo(RESTORE);
        assertThat(restore.classification()).isEqualTo("CONFIDENTIAL");
        assertThat(restore.targetVersion()).isEqualTo(first.version());
        assertThat(restore.values().path("project_model").asText()).isEqualTo("原始档案");
        Version restored = publish(approve(submit(restore)));
        var detail = service.detail(PROJECT_DOMAIN, PROJECT, draft.recordId(), OWNER);
        assertThat(detail.recordStatus()).isEqualTo(ACTIVE);
        assertThat(detail.currentVersion()).isEqualTo(restored.version());
        assertThat(detail.versions()).extracting(Version::status).containsExactly(PUBLISHED, SUPERSEDED, SUPERSEDED, SUPERSEDED, REJECTED);
    }

    @Test
    void usesGenericNonDirectoryObjectDefinitionAndPreservesExactNumericValues() throws JsonProcessingException {
        String financeDomain = "Domain_Finance";
        String finance = "COST_CENTER";
        List<Field> fields = List.of(
            new Field("center_code", "中心编码", STRING, 32, true, null, List.of(), null),
            new Field("sequence", "顺序号", INTEGER, null, true, null, List.of(), null),
            new Field("allocation", "分摊系数", DECIMAL, null, true, null, List.of(), null)
        );
        insertReleasedObject(financeDomain, finance, new Definition("成本中心", null, "center_code", fields, "SECRET"));

        var input = mapper.createObjectNode().put("center_code", "c-1").put("sequence", "123456789012345678")
            .put("allocation", "12345678901234567890.123456789012345678");
        assertError(() -> service.create(financeDomain, finance, input, "INTERNAL", UUID.randomUUID(), OWNER),
            "MDM_RECORD_INVALID_VALUES");
        Version draft = service.create(financeDomain, finance, input, "SECRET", UUID.randomUUID(), OWNER);
        assertThat(draft.values().path("sequence").asText()).isEqualTo("123456789012345678");
        assertThat(draft.values().path("allocation").asText()).isEqualTo("12345678901234567890.123456789012345678");
        assertThat(service.list(financeDomain, finance, OWNER, 0, 10, "C-1").total()).isEqualTo(1);
        assertThat(service.list(PROJECT_DOMAIN, PROJECT, OWNER, 0, 10, null).total()).isZero();
        assertError(() -> service.list(PROJECT_DOMAIN, finance, OWNER, 0, 10, null), "MDM_RECORD_NOT_FOUND");
        insertReleasedObject(financeDomain, "DEPARTMENT", new Definition("部门", null, "center_code", fields, "INTERNAL"));
        insertReleasedObject(financeDomain, "MDM_PERSONNEL", new Definition("人员", null, "center_code", fields, "INTERNAL"));
        assertError(() -> service.create(financeDomain, "DEPARTMENT", input, "SECRET", UUID.randomUUID(), OWNER),
            "MDM_RECORD_NOT_FOUND");
        assertError(() -> service.create(financeDomain, "MDM_PERSONNEL", input, "SECRET", UUID.randomUUID(), OWNER),
            "MDM_RECORD_NOT_FOUND");
    }

    @Test
    void enforcesContractNumberAndAmountWhenSigningIsComplete() throws JsonProcessingException {
        String domain = "Domain_Procurement";
        String object = "MDM_CONTRACT";
        List<Field> fields = List.of(
            new Field("contract_track_no", "跟踪编号", STRING, 32, true, null, List.of(), null),
            new Field("contract_no", "编号", STRING, 64, false, null, List.of(), null),
            new Field("signing_stage_code", "签订阶段", STRING, 32, true, null, List.of("SS-INIT", "SS-SIGNED"), null),
            new Field("signed_amount_wan", "签订金额", DECIMAL, null, false, null, List.of(), null)
        );
        insertReleasedObject(domain, object, new Definition("合同档案", null, "contract_track_no", fields, "SECRET"));
        var input = mapper.createObjectNode().put("contract_track_no", "C-2").put("signing_stage_code", "SS-SIGNED");
        assertError(() -> service.create(domain, object, input, "SECRET", UUID.randomUUID(), OWNER), "MDM_RECORD_INVALID_VALUES");
        input.put("contract_no", "CNT-2").put("signed_amount_wan", "-1");
        assertError(() -> service.create(domain, object, input, "SECRET", UUID.randomUUID(), OWNER), "MDM_RECORD_INVALID_VALUES");
        input.put("signed_amount_wan", "10000000000000.0001");
        assertThat(service.create(domain, object, input, "SECRET", UUID.randomUUID(), OWNER).values().path("contract_no").asText())
            .isEqualTo("CNT-2");
    }

    @Test
    void concurrentRetriesOfPublicationConvergeOnTheSameVersion() throws Exception {
        Version draft = create("P-004", "并发发布");
        Version request = approve(submit(draft));
        var ready = new CountDownLatch(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> publishAfter(request, ready));
            var second = workers.submit(() -> publishAfter(request, ready));
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(second.get(10, TimeUnit.SECONDS));
        }
        assertThat(service.detail(PROJECT_DOMAIN, PROJECT, draft.recordId(), OWNER).versions())
            .filteredOn(row -> row.status() == PUBLISHED).hasSize(1);
    }

    private Version publishAfter(Version approved, CountDownLatch ready) throws InterruptedException {
        ready.countDown();
        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        return publish(approved);
    }

    private void insertReleasedObject(String domain, String object, Definition definition) throws JsonProcessingException {
        jdbc.update("INSERT INTO mdm_object_definition (object_code, domain_code) VALUES (?, ?)", object, domain);
        jdbc.update(
            """
            INSERT INTO mdm_object_definition_version (
                object_code, version, status, definition, author_id, reviewer_id, publisher_id, submitted_at, reviewed_at, published_at
            )
            VALUES (?, 1, 'PUBLISHED', CAST(? AS jsonb), 'model-author', 'model-reviewer', 'model-publisher',
                CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
            """,
            object, mapper.writeValueAsString(definition)
        );
    }

    private Version create(String code, String title) {
        return service.create(PROJECT_DOMAIN, PROJECT, project(code, title), "SECRET", UUID.randomUUID(), OWNER);
    }

    private ObjectNode project(String code, String title) {
        return mapper.createObjectNode()
            .put("project_no", code)
            .put("project_model", title)
            .put("is_major_project", false)
            .put("resp_dept_code", DEPARTMENT)
            .put("project_phase_code", "ACTIVE");
    }

    private Version submit(Version draft) {
        return service.submit(PROJECT_DOMAIN, PROJECT, draft.recordId(), draft.version(), draft.revision(), null, OWNER);
    }

    private Version approve(Version submitted) {
        return service.approve(PROJECT_DOMAIN, PROJECT, submitted.recordId(), submitted.version(), submitted.revision(), "已核实", REVIEWER);
    }

    private Version publish(Version approved) {
        return service.publish(PROJECT_DOMAIN, PROJECT, approved.recordId(), approved.version(), approved.revision(), null, OWNER);
    }

    private static void assertError(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(MdmApiException.class, error -> assertThat(error.code()).isEqualTo(code));
    }
}
