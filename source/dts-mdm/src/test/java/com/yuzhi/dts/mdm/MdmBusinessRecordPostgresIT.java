package com.yuzhi.dts.mdm;

import static com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Operation.RESTORE;
import static com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Operation.RETIRE;
import static com.yuzhi.dts.mdm.domain.MdmBusinessRecord.RecordStatus.ACTIVE;
import static com.yuzhi.dts.mdm.domain.MdmBusinessRecord.RecordStatus.RETIRED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.DATE;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.DECIMAL;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.INTEGER;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.STRING;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Operator.GE;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Operator.IN;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Reference.ORGANIZATION;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.RuleType.COMPARE;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.RuleType.REQUIRED_WHEN;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.DRAFT;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.PUBLISHED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.REJECTED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.SUPERSEDED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Actor;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Version;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Field;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Condition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Rule;
import com.yuzhi.dts.mdm.service.MdmApiException;
import com.yuzhi.dts.mdm.service.MdmBusinessRecordService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService.Scope;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
@SpringBootTest(properties = "dts.mdm.approval.provider=BUILTIN")
class MdmBusinessRecordPostgresIT {

    private static final UUID PROJECT_DOMAIN = UUID.fromString("991d1c39-8356-4b31-bc06-9f368beab231");
    private static final String PROJECT = "PROGRAM_ITEM";
    private static final Scope PROGRAM_SCOPE = new Scope(PROJECT_DOMAIN, PROJECT);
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
        jdbc.execute("TRUNCATE mdm_approval_ticket, mdm_business_record_version, mdm_business_record");
        jdbc.update("DELETE FROM mdm_object_definition_version");
        jdbc.update("DELETE FROM mdm_object_definition");
        registerReleasedObject(PROGRAM_SCOPE, "PROGRAM", programDefinition());
    }

    @Test
    void onlyReleasedRecordsAreVisibleAndScopedByAuthorityDepartmentAndClassification() {
        ObjectNode input = project("p-001", "初版项目");
        UUID request = UUID.randomUUID();
        assertError(() -> service.create(PROJECT_DOMAIN, PROJECT, input, "INTERNAL", request, OWNER), "MDM_RECORD_INVALID_VALUES");

        Version draft = service.create(PROJECT_DOMAIN, PROJECT, input, "SECRET", request, OWNER);
        assertThat(draft.status()).isEqualTo(DRAFT);
        assertThat(draft.values().path("project_no").asText()).isEqualTo("P-001");
        assertThat(draft.values().path("release_level").asText()).isEqualTo("SECRET");
        assertThat(service.create(PROJECT_DOMAIN, PROJECT, input, "SECRET", request, OWNER)).isEqualTo(draft);
        assertError(() -> service.create(PROJECT_DOMAIN, PROJECT, project("P-001", "不同请求内容"), "SECRET", request, OWNER),
            "MDM_RECORD_REQUEST_CONFLICT");
        assertError(() -> service.create(PROJECT_DOMAIN, PROJECT, project("P-001", "重复"), "SECRET", UUID.randomUUID(), OWNER),
            "MDM_RECORD_DUPLICATE_KEY");
        assertThat(service.list(PROJECT_DOMAIN, PROJECT, READER, 0, 10, null).total()).isZero();
        assertThat(service.list(PROJECT_DOMAIN, PROJECT, OWNER, 0, 10, "p-001").items()).singleElement()
            .satisfies(summary -> assertThat(summary.workflowStatus()).isEqualTo(DRAFT));
        assertError(() -> service.detail(PROJECT_DOMAIN, PROJECT, draft.recordId(), READER), "MDM_RECORD_NOT_FOUND");
        Actor departmentMaintainer = new Actor("department-maintainer", true, false, false, "SECRET", DEPARTMENT, false);
        assertError(() -> service.create(PROJECT_DOMAIN, PROJECT, project("P-002", "跨部门登记").put("accountable_team", "DTS-S200"),
            "SECRET", UUID.randomUUID(), departmentMaintainer), "MDM_RECORD_PERMISSION_REQUIRED");
        assertError(() -> service.update(PROJECT_DOMAIN, PROJECT, draft.recordId(), 1, draft.revision(),
            project("P-001", "跨部门").put("accountable_team", "DTS-S200"), "SECRET", OWNER), "MDM_RECORD_INVALID_VALUES");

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
        jdbc.update("UPDATE mdm_object_definition SET domain_code = ? WHERE object_code = ?", "RENAMED_PROGRAM", PROJECT);
        var read = service.detail(PROJECT_DOMAIN, PROJECT, published.recordId(), READER);
        assertThat(read.currentVersion()).isEqualTo(1);
        assertThat(read.versions()).singleElement().satisfies(version -> {
            assertThat(version.values().path("project_model").asText()).isEqualTo("更新项目");
            assertThat(version.reviewerId()).isNull();
        });
        assertError(() -> service.detail(UUID.randomUUID(), PROJECT, published.recordId(), OWNER), "MDM_RECORD_NOT_FOUND");
        assertError(() -> service.revise(PROJECT_DOMAIN, PROJECT, draft.recordId(), 1,
            project("P-001", "转归部门").put("accountable_team", "DTS-S200"), "SECRET", UUID.randomUUID(), OWNER),
            "MDM_RECORD_INVALID_VALUES");

        Actor lowClearance = new Actor("low", false, false, false, "INTERNAL", DEPARTMENT, false);
        assertThat(service.list(PROJECT_DOMAIN, PROJECT, lowClearance, 0, 10, null).total()).isZero();
        assertError(() -> service.detail(PROJECT_DOMAIN, PROJECT, published.recordId(), lowClearance), "MDM_RECORD_NOT_FOUND");
    }

    @Test
    void concealsRestrictedVersionsAndRejectsWritingAboveClearance() {
        Version original = publish(approve(submit(create("P-CLEARANCE", "现行版本"))));
        Actor limitedOwner = new Actor(OWNER.id(), true, false, true, "SECRET", DEPARTMENT, true);
        ObjectNode changes = project("P-CLEARANCE", "限制查看的修订");
        UUID requestId = UUID.randomUUID();
        assertError(() -> service.revise(PROJECT_DOMAIN, PROJECT, original.recordId(), original.version(), changes, "CONFIDENTIAL", requestId,
            limitedOwner), "MDM_RECORD_CLASSIFICATION_DENIED");

        Version restricted = service.revise(PROJECT_DOMAIN, PROJECT, original.recordId(), original.version(), changes, "CONFIDENTIAL", requestId, OWNER);
        assertError(() -> service.revise(PROJECT_DOMAIN, PROJECT, original.recordId(), original.version(), changes, "CONFIDENTIAL", requestId,
            limitedOwner), "MDM_RECORD_NOT_FOUND");
        assertError(() -> service.update(PROJECT_DOMAIN, PROJECT, restricted.recordId(), restricted.version(), restricted.revision(), changes, "SECRET",
            limitedOwner), "MDM_RECORD_NOT_FOUND");
        assertThat(service.detail(PROJECT_DOMAIN, PROJECT, original.recordId(), limitedOwner).versions()).extracting(Version::version)
            .containsExactly(original.version());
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
        assertThat(restore.values().path("release_level").asText()).isEqualTo("CONFIDENTIAL");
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
        UUID financeDomain = UUID.randomUUID();
        String finance = "COST_CENTER";
        List<Field> fields = List.of(
            new Field("center_code", "中心编码", STRING, 32, true, null, List.of(), null),
            new Field("sequence", "顺序号", INTEGER, null, true, null, List.of(), null),
            new Field("allocation", "分摊系数", DECIMAL, null, true, null, List.of(), null),
            departmentField("accounting_department")
        );
        var definition = new Definition("成本中心", null, "center_code", "accounting_department", null, "SECRET", fields, List.of());
        registerReleasedObject(new Scope(financeDomain, finance), null, definition);

        var input = mapper.createObjectNode().put("center_code", "c-1").put("sequence", "123456789012345678")
            .put("allocation", "12345678901234567890.123456789012345678").put("accounting_department", DEPARTMENT);
        assertError(() -> service.create(financeDomain, finance, input, "INTERNAL", UUID.randomUUID(), OWNER),
            "MDM_RECORD_INVALID_VALUES");
        Version draft = service.create(financeDomain, finance, input, "SECRET", UUID.randomUUID(), OWNER);
        assertThat(draft.values().path("sequence").asText()).isEqualTo("123456789012345678");
        assertThat(draft.values().path("allocation").asText()).isEqualTo("12345678901234567890.123456789012345678");
        assertThat(service.list(financeDomain, finance, OWNER, 0, 10, "C-1").total()).isEqualTo(1);
        assertThat(service.list(financeDomain, finance, OWNER, 0, 10, "C-1").items()).singleElement()
            .satisfies(summary -> assertThat(summary.ownerDepartmentCode()).isEqualTo(DEPARTMENT));
        assertThat(service.list(PROJECT_DOMAIN, PROJECT, OWNER, 0, 10, null).total()).isZero();
        assertError(() -> service.list(PROJECT_DOMAIN, finance, OWNER, 0, 10, null), "MDM_RECORD_NOT_FOUND");
        insertReleasedObject(financeDomain, "DEPARTMENT", definition);
        insertReleasedObject(financeDomain, "MDM_PERSONNEL", definition);
        assertError(() -> service.create(financeDomain, "DEPARTMENT", input, "SECRET", UUID.randomUUID(), OWNER),
            "MDM_RECORD_NOT_FOUND");
        assertError(() -> service.create(financeDomain, "MDM_PERSONNEL", input, "SECRET", UUID.randomUUID(), OWNER),
            "MDM_RECORD_NOT_FOUND");
    }

    @Test
    void enforcesDeclaredConditionsAndBoundsForAnyObjectCode() {
        UUID domain = UUID.randomUUID();
        String object = "PURCHASE_ITEM";
        List<Field> fields = List.of(
            new Field("contract_track_no", "跟踪编号", STRING, 32, true, null, List.of(), null),
            new Field("contract_no", "编号", STRING, 64, false, null, List.of(), null),
            new Field("signing_stage_code", "签订阶段", STRING, 32, true, null, List.of("SS-INIT", "SS-SIGNED"), null),
            new Field("signed_amount_wan", "签订金额", DECIMAL, null, false, null, List.of(), null, 18, 4, "0", null, null),
            departmentField("purchasing_unit")
        );
        Condition signed = new Condition("signing_stage_code", IN, List.of(TextNode.valueOf("SS-SIGNED")));
        var definition = new Definition("采购登记", null, "contract_track_no", "purchasing_unit", null, "SECRET", fields, List.of(
            new Rule(REQUIRED_WHEN, "contract_no", signed, null, null, null, "请填写合同编号"),
            new Rule(REQUIRED_WHEN, "signed_amount_wan", signed, null, null, null, "请填写签订金额")
        ));
        registerReleasedObject(new Scope(domain, object), "PROCUREMENT", definition);
        var input = mapper.createObjectNode().put("contract_track_no", "C-2").put("signing_stage_code", "SS-SIGNED")
            .put("purchasing_unit", DEPARTMENT);
        assertThatThrownBy(() -> service.create(domain, object, input, "SECRET", UUID.randomUUID(), OWNER)).hasMessage("请填写合同编号");
        input.put("contract_no", "CNT-2").put("signed_amount_wan", "-1");
        assertError(() -> service.create(domain, object, input, "SECRET", UUID.randomUUID(), OWNER), "MDM_RECORD_INVALID_VALUES");
        input.put("signed_amount_wan", "10000000000000.0001");
        assertThat(service.create(domain, object, input, "SECRET", UUID.randomUUID(), OWNER).values().path("contract_no").asText())
            .isEqualTo("CNT-2");
    }

    @Test
    void validatesDeclaredDateComparisonAndRecordsLatestValidationDefinition() {
        ObjectNode invalid = project("P-DATE", "日期校验").put("open_date", "2026-12-07").put("close_date", "2026-12-06");
        assertThatThrownBy(() -> service.create(PROJECT_DOMAIN, PROJECT, invalid, "SECRET", UUID.randomUUID(), OWNER))
            .hasMessage("结束日期不得早于开始日期");

        Version draft = create("P-REVISION", "定义升级期间的记录");
        releaseProgramDefinition("extra_note");
        Version submitted = submit(draft);
        assertThat(submitted.definitionVersion()).isEqualTo(2);
        Version approved = approve(submitted);
        releaseProgramDefinition("another_note");
        assertThat(publish(approved).definitionVersion()).isEqualTo(3);
    }

    @Test
    void registersAndPublishesTheDeliveredDefinitionsInTwoDomains() throws IOException {
        UUID suppliers = UUID.randomUUID();
        String supplier = registerDeliveredDefinition(suppliers, null, "supplier");
        var supplierData = mapper.createObjectNode().put("supplier_code", "s-1").put("supplier_name", "测试供应商")
            .put("resp_dept_code", DEPARTMENT).put("supplier_grade_code", "SG-A").put("supplier_risk_code", "SR-NORMAL")
            .put("composite_score", "90.00").put("on_time_delivery_orders", "5").put("total_delivery_orders", "4")
            .put("quality_pass_batches", "1").put("total_inspected_batches", "1");
        assertThatThrownBy(() -> service.create(suppliers, supplier, supplierData, "INTERNAL", UUID.randomUUID(), OWNER))
            .isInstanceOfSatisfying(MdmApiException.class, failure -> assertThat(failure.field()).isEqualTo("on_time_delivery_orders"));
        supplierData.put("total_delivery_orders", "5");
        var savedSupplier = service.create(suppliers, supplier, supplierData, "INTERNAL", UUID.randomUUID(), OWNER);
        assertThat(savedSupplier.values().path("supplier_code").asText()).isEqualTo("S-1");
        assertThat(releaseRecord(suppliers, supplier, savedSupplier, OWNER).status()).isEqualTo(PUBLISHED);
        assertThat(service.detail(suppliers, supplier, savedSupplier.recordId(), READER).currentVersion()).isEqualTo(savedSupplier.version());

        UUID contracts = UUID.randomUUID();
        String contract = registerDeliveredDefinition(contracts, "CONTRACTING", "contract");
        var contractData = mapper.createObjectNode().put("contract_req_code", "c-1").put("contract_name", "测试合同")
            .put("resp_dept_code", DEPARTMENT).put("contract_type_code", "CT-PURCHASE").put("signing_stage_code", "SS-SIGNED")
            .put("signed_amount_wan", "12345678901234.0012").put("paid_amount_wan", "0");
        assertThatThrownBy(() -> service.create(contracts, contract, contractData, "SECRET", UUID.randomUUID(), OWNER))
            .isInstanceOfSatisfying(MdmApiException.class, failure -> assertThat(failure.field()).isEqualTo("contract_no"));
        contractData.put("contract_no", "CN-1").put("signed_amount_wan", "12345678901234.001200");
        var saved = service.create(contracts, contract, contractData, "SECRET", UUID.randomUUID(), OWNER);
        assertThat(saved.values().path("signed_amount_wan").asText()).isEqualTo("12345678901234.0012");
        Actor reviewerPublisher = new Actor(REVIEWER.id(), false, true, true, "CONFIDENTIAL", DEPARTMENT, true);
        assertThat(releaseRecord(contracts, contract, saved, reviewerPublisher).status()).isEqualTo(PUBLISHED);
        assertThat(service.detail(contracts, contract, saved.recordId(), READER).currentVersion()).isEqualTo(saved.version());
        assertError(() -> service.detail(suppliers, contract, saved.recordId(), OWNER), "MDM_RECORD_NOT_FOUND");
    }

    @Test
    void assignsTheFirstOwnerFieldWithoutChangingPublishedRecordHistory() throws JsonProcessingException {
        var scope = new Scope(UUID.randomUUID(), "LEGACY_ASSET");
        var key = new Field("asset_code", "资产编码", STRING, 64, true, null, List.of(), null);
        insertReleasedObject(scope.domainId(), scope.objectCode(), new Definition("资产", null, key.code(),
            null, null, null, List.of(key), List.of()));
        ObjectNode original = mapper.createObjectNode().put(key.code(), "ASSET-1");
        UUID activeId = insertLegacyRecord(scope, original, true);
        UUID approvedId = insertLegacyRecord(scope, original.deepCopy().put(key.code(), "ASSET-2"), false);

        Field owner = departmentField("asset_owner");
        var candidate = new Definition("资产", null, key.code(), owner.code(), null, null, List.of(key, owner), List.of());
        releaseDefinition(scope, definitions.create(scope, candidate, "model-owner"));

        Actor publisher = new Actor("publisher", true, false, true, "CONFIDENTIAL", "DTS-S200", true);
        var active = service.detail(scope.domainId(), scope.objectCode(), activeId, publisher);
        assertThat(active.ownerDepartmentCode()).isEqualTo(DEPARTMENT);
        assertThat(active.versions().getFirst().values()).isEqualTo(original);
        assertThat(active.versions().getFirst().definitionVersion()).isEqualTo(1);
        assertError(() -> service.revise(scope.domainId(), scope.objectCode(), activeId, 1,
            original.deepCopy().put(owner.code(), "DTS-S200"), "SECRET", UUID.randomUUID(), publisher), "MDM_RECORD_INVALID_VALUES");
        assertError(() -> service.create(scope.domainId(), scope.objectCode(), original, "SECRET", UUID.randomUUID(), publisher),
            "MDM_RECORD_INVALID_VALUES");

        var released = service.publish(scope.domainId(), scope.objectCode(), approvedId, 1, 1, null, publisher);
        assertThat(released.definitionVersion()).isEqualTo(2);
        assertThat(released.values().path(owner.code()).asText()).isEqualTo(DEPARTMENT);
        assertError(() -> service.revise(scope.domainId(), scope.objectCode(), approvedId, 1,
            original.deepCopy().put(key.code(), "ASSET-2"), "SECRET", UUID.randomUUID(), publisher), "MDM_RECORD_INVALID_VALUES");

        var revised = service.revise(scope.domainId(), scope.objectCode(), activeId, 1, original, "SECRET", UUID.randomUUID(), OWNER);
        assertThat(revised.values().path(owner.code()).asText()).isEqualTo(DEPARTMENT);
        var current = releaseRecord(scope.domainId(), scope.objectCode(), revised, publisher);
        var restored = service.restore(scope.domainId(), scope.objectCode(), activeId, current.version(), 1,
            "恢复历史版本", UUID.randomUUID(), publisher);
        assertThat(restored.values().path(owner.code()).asText()).isEqualTo(DEPARTMENT);
        var history = service.detail(scope.domainId(), scope.objectCode(), activeId, publisher).versions();
        assertThat(history.stream().filter(version -> version.version() == 1).findFirst().orElseThrow().values()).isEqualTo(original);
    }

    @Test
    void checksExistingOwnerFieldAgainstHistoricalRecordOwnershipAtPublication() throws JsonProcessingException {
        var scope = new Scope(UUID.randomUUID(), "LEGACY_WITH_DEPARTMENT");
        var key = new Field("asset_code", "资产编码", STRING, 64, true, null, List.of(), null);
        var optionalOwner = new Field("department_code", "部门", STRING, 64, false, ORGANIZATION, List.of(), null);
        insertReleasedObject(scope.domainId(), scope.objectCode(), new Definition("资产", null, key.code(),
            null, null, null, List.of(key, optionalOwner), List.of()));
        insertLegacyRecord(scope, mapper.createObjectNode().put(key.code(), "ASSET-1").put(optionalOwner.code(), "DTS-S200"), true);

        var candidate = new Definition("资产", null, key.code(), optionalOwner.code(), null, null,
            List.of(key, departmentField(optionalOwner.code())), List.of());
        var draft = definitions.create(scope, candidate, "model-owner");
        var submitted = definitions.submit(scope, draft.version(), draft.revision(), null, "model-owner");
        var approved = definitions.approve(scope, submitted.version(), submitted.revision(), null, "model-reviewer");
        assertThatThrownBy(() -> definitions.publish(scope, approved.version(), approved.revision(), null, "model-publisher"))
            .isInstanceOfSatisfying(MdmApiException.class, failure -> {
                assertThat(failure.code()).isEqualTo("MDM_OBJECT_INCOMPATIBLE_DEFINITION");
                assertThat(failure.field()).isEqualTo(optionalOwner.code());
            });
        assertThat(definitions.catalog(scope, false).currentVersion()).isEqualTo(1);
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

    @Test
    void formalNumberUniquenessSerializesConcurrentPublicationAndChecksRestoration() throws Exception {
        UUID domain = UUID.randomUUID();
        String object = registerDeliveredDefinition(domain, "CONTRACTING", "contract");
        var storedDefinition = mapper.readTree(jdbc.queryForObject(
            "SELECT definition::text FROM mdm_object_definition_version WHERE object_code = ?", String.class, object
        ));
        assertThat(storedDefinition.path("uniqueRules").get(0).path("type").asText()).isEqualTo("UNIQUE_WHEN");
        assertThat(mapper.treeToValue(storedDefinition, EarlierDefinition.class).rules())
            .containsExactly(new EarlierRule(EarlierRuleType.REQUIRED_WHEN));

        Version pending = contractDraft(domain, object, "TRACK-INIT", "SS-INIT");
        assertThat(releaseRecord(domain, object, pending, OWNER).status()).isEqualTo(PUBLISHED);
        Version signed = approveRecord(domain, object, contractDraft(domain, object, "TRACK-SIGNED", "SS-SIGNED"));
        Version archived = approveRecord(domain, object, contractDraft(domain, object, "TRACK-ARCHIVED", "SS-ARCHIVED"));

        List<ContractPublication> outcomes;
        var ready = new CountDownLatch(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> tryContractPublication(domain, object, signed, ready));
            var second = workers.submit(() -> tryContractPublication(domain, object, archived, ready));
            outcomes = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        }
        assertThat(outcomes).filteredOn(outcome -> outcome.problem() == null).hasSize(1);
        var winner = outcomes.stream().filter(outcome -> outcome.problem() == null).findFirst().orElseThrow().version();
        var failure = outcomes.stream().filter(outcome -> outcome.problem() != null).findFirst().orElseThrow();
        assertUniqueConflict(failure.problem());
        assertThat(service.detail(domain, object, failure.version().recordId(), OWNER).versions()).containsExactly(failure.version());
        assertThatThrownBy(() -> contractDraft(domain, object, "TRACK-DUPLICATE", "SS-SIGNED"))
            .isInstanceOfSatisfying(MdmApiException.class, MdmBusinessRecordPostgresIT::assertUniqueConflict);

        Version retire = service.retire(domain, object, winner.recordId(), winner.version(), "释放正式编号", UUID.randomUUID(), OWNER);
        Version retired = releaseRecord(domain, object, retire, OWNER);
        Version restore = service.restore(domain, object, winner.recordId(), retired.version(), winner.version(),
            "恢复已签版本", UUID.randomUUID(), OWNER);
        Version approvedRestore = approveRecord(domain, object, restore);
        Version replacement = service.publish(domain, object, failure.version().recordId(), failure.version().version(),
            failure.version().revision(), null, OWNER);
        assertThat(replacement.status()).isEqualTo(PUBLISHED);
        assertThatThrownBy(() -> service.publish(domain, object, winner.recordId(), approvedRestore.version(), approvedRestore.revision(), null, OWNER))
            .isInstanceOfSatisfying(MdmApiException.class, MdmBusinessRecordPostgresIT::assertUniqueConflict);
        assertThat(service.detail(domain, object, winner.recordId(), OWNER).recordStatus()).isEqualTo(RETIRED);
        assertThat(service.revise(domain, object, replacement.recordId(), replacement.version(), replacement.values(), "SECRET",
            UUID.randomUUID(), OWNER).status()).isEqualTo(DRAFT);
    }

    private Version contractDraft(UUID domain, String object, String key, String stage) {
        var values = mapper.createObjectNode().put("contract_req_code", key).put("contract_no", "CN-UNIQUE")
            .put("contract_name", "测试合同").put("resp_dept_code", DEPARTMENT).put("contract_type_code", "CT-PURCHASE")
            .put("signing_stage_code", stage).put("signed_amount_wan", "1").put("paid_amount_wan", "0");
        return service.create(domain, object, values, "SECRET", UUID.randomUUID(), OWNER);
    }

    private Version approveRecord(UUID domain, String object, Version draft) {
        Version submitted = service.submit(domain, object, draft.recordId(), draft.version(), draft.revision(), null, OWNER);
        return service.approve(domain, object, draft.recordId(), draft.version(), submitted.revision(), null, REVIEWER);
    }

    private ContractPublication tryContractPublication(UUID domain, String object, Version approved, CountDownLatch ready)
        throws InterruptedException {
        ready.countDown();
        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        try {
            return new ContractPublication(service.publish(domain, object, approved.recordId(), approved.version(), approved.revision(), null, OWNER), null);
        } catch (MdmApiException failure) {
            return new ContractPublication(approved, failure);
        }
    }

    private static void assertUniqueConflict(MdmApiException failure) {
        assertThat(failure.httpStatus()).isEqualTo(409);
        assertThat(failure.code()).isEqualTo("MDM_RECORD_UNIQUE_CONFLICT");
        assertThat(failure.field()).isEqualTo("contract_no");
        assertThat(failure.getMessage()).isEqualTo("已签订或归档的正式合同编号不可重复");
    }

    private record ContractPublication(Version version, MdmApiException problem) {}

    private record EarlierDefinition(List<EarlierRule> rules) {}

    private record EarlierRule(EarlierRuleType type) {}

    private enum EarlierRuleType { REQUIRED_WHEN, COMPARE }

    private Version publishAfter(Version approved, CountDownLatch ready) throws InterruptedException {
        ready.countDown();
        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        return publish(approved);
    }

    private Definition programDefinition() {
        return new Definition("计划登记", null, "project_no", "accountable_team", "release_level", "SECRET", List.of(
            new Field("project_no", "编号", STRING, 64, true, null, List.of(), null),
            new Field("project_model", "名称", STRING, 120, true, null, List.of(), null),
            departmentField("accountable_team"),
            new Field("release_level", "发布密级", STRING, 32, false, null, List.of("SECRET", "CONFIDENTIAL"), null),
            new Field("open_date", "开始日期", DATE, null, false, null, List.of(), null),
            new Field("close_date", "结束日期", DATE, null, false, null, List.of(), null)
        ), List.of(new Rule(COMPARE, null, null, "close_date", GE, "open_date", "结束日期不得早于开始日期")));
    }

    private static Field departmentField(String code) {
        return new Field(code, "归口部门", STRING, 64, true, ORGANIZATION, List.of(), null);
    }

    private void registerReleasedObject(Scope scope, String domainCode, Definition definition) {
        releaseDefinition(scope, definitions.register(scope, domainCode, definition, "model-owner"));
    }

    private String registerDeliveredDefinition(UUID domainId, String domainCode, String file) throws IOException {
        Path relative = Path.of("docs", "delivery-v2.2.5", "mdm-object-definitions", file + ".json");
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.isRegularFile(root.resolve(relative))) root = root.getParent();
        assertThat(root).as("repository root for delivered definition %s", file).isNotNull();
        var registration = mapper.readTree(root.resolve(relative).toFile());
        String code = registration.path("objectCode").asText();
        registerReleasedObject(new Scope(domainId, code), domainCode, mapper.treeToValue(registration.get("definition"), Definition.class));
        return code;
    }

    private void releaseProgramDefinition(String fieldCode) {
        var published = definitions.catalog(PROGRAM_SCOPE, false).versions().getFirst().definition();
        var fields = new ArrayList<>(published.fields());
        fields.add(new Field(fieldCode, "备注", STRING, 64, false, null, List.of(), null));
        var candidate = new Definition(published.name(), null, published.businessKey(), published.ownerDepartmentField(),
            published.classificationField(), published.minimumClassification(), List.copyOf(fields), published.rules());
        releaseDefinition(PROGRAM_SCOPE, definitions.create(PROGRAM_SCOPE, candidate, "model-owner"));
    }

    private void releaseDefinition(Scope scope, com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Version draft) {
        var submitted = definitions.submit(scope, draft.version(), draft.revision(), null, "model-owner");
        var approved = definitions.approve(scope, submitted.version(), submitted.revision(), null, "model-reviewer");
        definitions.publish(scope, approved.version(), approved.revision(), null, "model-publisher");
    }

    private void insertReleasedObject(UUID domain, String object, Definition definition) throws JsonProcessingException {
        jdbc.update("INSERT INTO mdm_object_definition (object_code, domain_id) VALUES (?, ?)", object, domain);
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

    private UUID insertLegacyRecord(Scope scope, ObjectNode values, boolean published) {
        UUID recordId = UUID.randomUUID();
        jdbc.update("INSERT INTO mdm_business_record (id, object_code, business_key, owner_department_code) VALUES (?, ?, ?, ?)",
            recordId, scope.objectCode(), values.path("asset_code").asText(), DEPARTMENT);
        jdbc.update(
            """
            INSERT INTO mdm_business_record_version (
                record_id, object_code, version, definition_version, request_id, request_fingerprint, status,
                change_kind, record_data, classification, author_id, reviewer_id, publisher_id, submitted_at, reviewed_at, published_at
            ) VALUES (?, ?, 1, 1, ?, repeat('f', 64), ?, 'UPSERT', CAST(? AS jsonb), 2, 'owner', 'reviewer',
                CASE WHEN ? THEN 'owner' END, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CASE WHEN ? THEN CURRENT_TIMESTAMP END)
            """,
            recordId, scope.objectCode(), UUID.randomUUID(), published ? "PUBLISHED" : "APPROVED", values.toString(), published, published
        );
        if (published) jdbc.update("UPDATE mdm_business_record SET current_version = 1 WHERE id = ?", recordId);
        return recordId;
    }

    private Version create(String code, String title) {
        return service.create(PROJECT_DOMAIN, PROJECT, project(code, title), "SECRET", UUID.randomUUID(), OWNER);
    }

    private ObjectNode project(String code, String title) {
        return mapper.createObjectNode()
            .put("project_no", code)
            .put("project_model", title)
            .put("accountable_team", DEPARTMENT);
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

    private Version releaseRecord(UUID domainId, String objectCode, Version draft, Actor publisher) {
        var submitted = service.submit(domainId, objectCode, draft.recordId(), draft.version(), draft.revision(), null, OWNER);
        var approved = service.approve(domainId, objectCode, draft.recordId(), draft.version(), submitted.revision(), null, REVIEWER);
        return service.publish(domainId, objectCode, draft.recordId(), draft.version(), approved.revision(), null, publisher);
    }

    private static void assertError(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(MdmApiException.class, error -> assertThat(error.code()).isEqualTo(code));
    }
}
