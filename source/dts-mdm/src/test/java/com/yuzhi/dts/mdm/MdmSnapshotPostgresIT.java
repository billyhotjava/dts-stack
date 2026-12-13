package com.yuzhi.dts.mdm;

import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.BOOLEAN;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.DECIMAL;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.DataType.STRING;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Reference.ORGANIZATION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Actor;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Version;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Field;
import com.yuzhi.dts.mdm.service.MdmBusinessRecordService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService.Scope;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(properties = {"dts.mdm.service-tokens.dts-platform=fixture-platform-service-token", "dts.mdm.approval.provider=BUILTIN"})
@AutoConfigureMockMvc
class MdmSnapshotPostgresIT {

    private static final String SNAPSHOT = "/api/internal/mdm/v2/objects/{objectCode}/snapshot";
    private static final String LEGACY_DIRECTORY = "/api/internal/open-mdm/v1/depts";
    private static final String SERVICE_HEADER = "X-DTS-Service";
    private static final String TOKEN_HEADER = "X-DTS-Service-Token";
    private static final String SUPPLIER_READER = "supplier-fixture";
    private static final String CONTRACT_READER = "contract-fixture";
    private static final String PURCHASE = "DTS-PURCHASE";
    private static final String LEGAL = "DTS-LEGAL";
    private static final String JOINT = "DTS-JOINT";
    private static final Scope SUPPLIERS = new Scope(UUID.fromString("cabc5e23-5e22-4eec-93cb-3c43d74d9b7a"), "S12_SUPPLIER");
    private static final Scope CONTRACTS = new Scope(UUID.fromString("4b6e6048-c71f-4dde-9988-3c1269f51509"), "S12_CONTRACT");
    private static final Scope DRAFT_OBJECT = new Scope(SUPPLIERS.domainId(), "S12_UNPUBLISHED");
    private static final Actor OWNER = new Actor("fixture-author", true, false, true, "CONFIDENTIAL", PURCHASE, true);
    private static final Actor REVIEWER = new Actor("fixture-reviewer", false, true, false, "CONFIDENTIAL", PURCHASE, true);

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) throws NoSuchAlgorithmException {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        subscription(registry, SUPPLIER_READER, true, SUPPLIERS, "INTERNAL", List.of(PURCHASE, JOINT),
            List.of("supplier_name", "active", "memo", "details"));
        subscription(registry, CONTRACT_READER, true, CONTRACTS, "SECRET", List.of(LEGAL),
            List.of("contract_name", "contract_value"));
        subscription(registry, "disabled-fixture", false, SUPPLIERS, "INTERNAL", List.of(PURCHASE), List.of("supplier_name"));
        subscription(registry, "other-domain", true, new Scope(CONTRACTS.domainId(), SUPPLIERS.objectCode()), "INTERNAL",
            List.of(PURCHASE), List.of("supplier_name"));
        subscription(registry, "unpublished-fixture", true, DRAFT_OBJECT, "INTERNAL", List.of(PURCHASE), List.of("supplier_name"));
        subscription(registry, "bad-field-fixture", true, SUPPLIERS, "INTERNAL", List.of(PURCHASE), List.of("unknown_field"));
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MdmObjectDefinitionService definitions;

    @Autowired
    MdmBusinessRecordService records;

    @BeforeEach
    void createTwoReleasedDefinitions() {
        jdbc.execute("TRUNCATE mdm_object_definition CASCADE");
        releaseDefinition(SUPPLIERS, definitions.register(SUPPLIERS, "PURCHASE", supplierDefinition(), OWNER.id()));
        releaseDefinition(CONTRACTS, definitions.register(CONTRACTS, "LEGAL", contractDefinition(), OWNER.id()));
    }

    @Test
    void returnsOnlyCurrentPublishedRecordsAndApprovedFieldsForTwoDomains() throws Exception {
        assertThat(snapshot(SUPPLIERS, SUPPLIER_READER).path("records")).isEmpty();
        Version first = publish(SUPPLIERS, create(SUPPLIERS, supplier("SUP-1", PURCHASE, "Original"), "INTERNAL"));
        Version second = publish(SUPPLIERS, create(SUPPLIERS, supplier("SUP-2", JOINT, "Joint supplier"), "INTERNAL"));
        publish(SUPPLIERS, create(SUPPLIERS, supplier("SUP-3", LEGAL, "Other department"), "INTERNAL"));
        publish(SUPPLIERS, create(SUPPLIERS, supplier("SUP-4", PURCHASE, "Above subscription level"), "SECRET"));
        create(SUPPLIERS, supplier("SUP-5", PURCHASE, "Unpublished supplier"), "INTERNAL");
        Version contract = publish(CONTRACTS, create(CONTRACTS, mapper.createObjectNode().put("contract_no", "CTR-1")
            .put("legal_unit", LEGAL).put("contract_name", "Approved contract").put("contract_value", "12345678901234.012"),
            "SECRET"));

        var publishedDefinition = definitions.catalog(SUPPLIERS, false).versions().getFirst().definition();
        var extendedFields = new ArrayList<>(publishedDefinition.fields());
        extendedFields.add(new Field("new_public_label", "新别名", STRING, 100, false, null, List.of(), null));
        var extendedDefinition = new Definition(publishedDefinition.name(), publishedDefinition.description(), publishedDefinition.businessKey(),
            publishedDefinition.ownerDepartmentField(), publishedDefinition.classificationField(), publishedDefinition.minimumClassification(),
            extendedFields, publishedDefinition.rules());
        releaseDefinition(SUPPLIERS, definitions.create(SUPPLIERS, extendedDefinition, OWNER.id()));
        Version revised = records.revise(SUPPLIERS.domainId(), SUPPLIERS.objectCode(), first.recordId(), first.version(),
            supplier("SUP-1", PURCHASE, "Revised").put("new_public_label", "Not automatically distributed"), "INTERNAL", UUID.randomUUID(), OWNER);

        JsonNode supplierSnapshot = snapshot(SUPPLIERS, SUPPLIER_READER);
        assertThat(supplierSnapshot).isEqualTo(mapper.valueToTree(Map.of(
            "domainId", SUPPLIERS.domainId(),
            "objectCode", SUPPLIERS.objectCode(),
            "records", List.of(
                snapshotRecord(first, Map.of("supplier_name", "Original", "active", true)),
                snapshotRecord(second, Map.of("supplier_name", "Joint supplier", "active", true))
            ).stream().sorted(java.util.Comparator.comparing(row -> row.path("recordId").asText())).toList()
        )));
        assertThat(snapshot(CONTRACTS, CONTRACT_READER)).isEqualTo(mapper.valueToTree(Map.of(
            "domainId", CONTRACTS.domainId(),
            "objectCode", CONTRACTS.objectCode(),
            "records", List.of(snapshotRecord(contract, Map.of("contract_name", "Approved contract", "contract_value", "12345678901234.012")))
        )));

        Version updated = publish(SUPPLIERS, revised);
        Version retirement = records.retire(SUPPLIERS.domainId(), SUPPLIERS.objectCode(), second.recordId(), second.version(),
            "采购结束", UUID.randomUUID(), OWNER);
        assertThat(snapshot(SUPPLIERS, SUPPLIER_READER).path("records")).hasSize(2);
        publish(SUPPLIERS, retirement);
        assertThat(snapshot(SUPPLIERS, SUPPLIER_READER).path("records")).containsExactly(
            snapshotRecord(updated, Map.of("supplier_name", "Revised", "active", true)));
    }

    @Test
    void checksSubscriptionAtTheBoundaryAndPreservesTheLegacyCredential() throws Exception {
        mvc.perform(get(SNAPSHOT, SUPPLIERS.objectCode()))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
            .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get(SNAPSHOT, SUPPLIERS.objectCode()).header(SERVICE_HEADER, SUPPLIER_READER)
                .header(TOKEN_HEADER, token(CONTRACT_READER)))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
            .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get(SNAPSHOT, SUPPLIERS.objectCode()).header(SERVICE_HEADER, "dts-platform")
                .header(TOKEN_HEADER, "fixture-platform-service-token"))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        forbidden(snapshotRequest(CONTRACTS.objectCode(), SUPPLIER_READER));
        forbidden(snapshotRequest(SUPPLIERS.objectCode(), "disabled-fixture"));
        forbidden(snapshotRequest(SUPPLIERS.objectCode(), "other-domain"));
        forbidden(snapshotRequest(SUPPLIERS.objectCode(), "bad-field-fixture"));
        definitions.register(DRAFT_OBJECT, "PURCHASE", supplierDefinition(), OWNER.id());
        forbidden(snapshotRequest(DRAFT_OBJECT.objectCode(), "unpublished-fixture"));
        mvc.perform(snapshotRequest(SUPPLIERS.objectCode(), SUPPLIER_READER).queryParam("domainId", CONTRACTS.domainId().toString()))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MDM_SNAPSHOT_INVALID_REQUEST"))
            .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(post(SNAPSHOT, SUPPLIERS.objectCode()).header(SERVICE_HEADER, SUPPLIER_READER)
                .header(TOKEN_HEADER, token(SUPPLIER_READER)))
            .andExpect(status().isForbidden()).andExpect(header().string("Cache-Control", "no-store"));

        mvc.perform(get(LEGACY_DIRECTORY).header(SERVICE_HEADER, SUPPLIER_READER).header(TOKEN_HEADER, token(SUPPLIER_READER)))
            .andExpect(status().isUnauthorized());
        mvc.perform(get(LEGACY_DIRECTORY).header(SERVICE_HEADER, "dts-platform").header(TOKEN_HEADER, "fixture-platform-service-token"))
            .andExpect(status().isOk());
    }

    @Test
    void returnsExactRowLimitAndRefusesAnOversizedSnapshot() throws Exception {
        seedSuppliers(1, 500, 1);
        assertThat(snapshot(SUPPLIERS, SUPPLIER_READER).path("records")).hasSize(500);
        seedSuppliers(501, 501, 1);
        assertOverLimit();
    }

    @Test
    void refusesAnOversizedProjectionBelowTheRowLimit() throws Exception {
        seedSuppliers(1, 350, 4096);
        assertOverLimit();
    }

    private static Definition supplierDefinition() {
        return new Definition("供应商", null, "supplier_code", "purchase_team", null, "INTERNAL", List.of(
            text("supplier_code", 64, true),
            department("purchase_team"),
            text("supplier_name", 4096, true),
            new Field("active", "是否在用", BOOLEAN, null, false, null, List.of(), null),
            text("memo", 4096, false),
            text("details", 4096, false)
        ), List.of());
    }

    private static Definition contractDefinition() {
        return new Definition("合同", null, "contract_no", "legal_unit", null, "SECRET", List.of(
            text("contract_no", 64, true),
            department("legal_unit"),
            text("contract_name", 120, true),
            new Field("contract_value", "金额", DECIMAL, null, false, null, List.of(), null)
        ), List.of());
    }

    private static Field text(String code, int length, boolean required) {
        return new Field(code, code, STRING, length, required, null, List.of(), null);
    }

    private static Field department(String code) {
        return new Field(code, "归口部门", STRING, 64, true, ORGANIZATION, List.of(), null);
    }

    private void releaseDefinition(Scope scope, com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Version draft) {
        var submitted = definitions.submit(scope, draft.version(), draft.revision(), null, OWNER.id());
        var approved = definitions.approve(scope, draft.version(), submitted.revision(), null, REVIEWER.id());
        definitions.publish(scope, draft.version(), approved.revision(), null, OWNER.id());
    }

    private Version create(Scope scope, ObjectNode values, String level) {
        return records.create(scope.domainId(), scope.objectCode(), values, level, UUID.randomUUID(), OWNER);
    }

    private Version publish(Scope scope, Version draft) {
        var submitted = records.submit(scope.domainId(), scope.objectCode(), draft.recordId(), draft.version(), draft.revision(), null, OWNER);
        var approved = records.approve(scope.domainId(), scope.objectCode(), draft.recordId(), draft.version(), submitted.revision(), null, REVIEWER);
        return records.publish(scope.domainId(), scope.objectCode(), draft.recordId(), draft.version(), approved.revision(), null, OWNER);
    }

    private ObjectNode supplier(String code, String department, String name) {
        return mapper.createObjectNode().put("supplier_code", code).put("purchase_team", department).put("supplier_name", name).put("active", true);
    }

    private JsonNode snapshot(Scope scope, String subscriptionId) throws Exception {
        var response = mvc.perform(snapshotRequest(scope.objectCode(), subscriptionId))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray()).path("data");
    }

    private JsonNode snapshotRecord(Version version, Map<String, ?> values) {
        return mapper.valueToTree(Map.of("recordId", version.recordId(), "version", version.version(), "values", values));
    }

    private void forbidden(MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MDM_SNAPSHOT_FORBIDDEN"))
            .andExpect(header().string("Cache-Control", "no-store"));
    }

    private void assertOverLimit() throws Exception {
        mvc.perform(snapshotRequest(SUPPLIERS.objectCode(), SUPPLIER_READER))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MDM_SNAPSHOT_LIMIT_EXCEEDED"))
            .andExpect(jsonPath("$.data").doesNotExist()).andExpect(header().string("Cache-Control", "no-store"));
    }

    private void seedSuppliers(int start, int end, int fieldLength) {
        // Exercise the HTTP size boundary without holding hundreds of workflow transactions in the test.
        jdbc.update("""
            INSERT INTO mdm_business_record (id, object_code, business_key, owner_department_code)
            SELECT gen_random_uuid(), ?, 'BULK-' || n, ? FROM generate_series(?, ?) AS n
            """, SUPPLIERS.objectCode(), PURCHASE, start, end);
        jdbc.update("""
            INSERT INTO mdm_business_record_version (
                record_id, object_code, version, definition_version, request_id, request_fingerprint, status,
                change_kind, record_data, classification, author_id, reviewer_id, publisher_id, submitted_at, reviewed_at, published_at
            )
            SELECT r.id, r.object_code, 1, 1, gen_random_uuid(), 'fixture', 'PUBLISHED', 'UPSERT',
                jsonb_build_object('supplier_code', r.business_key, 'purchase_team', r.owner_department_code,
                    'supplier_name', repeat('x', ?), 'memo', repeat('x', ?), 'details', repeat('x', ?)),
                1, 'fixture-author', 'fixture-reviewer', 'fixture-publisher', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
                FROM mdm_business_record r WHERE r.object_code = ? AND r.current_version IS NULL
            """, fieldLength, fieldLength, fieldLength, SUPPLIERS.objectCode());
        jdbc.update("UPDATE mdm_business_record SET current_version = 1 WHERE object_code = ? AND current_version IS NULL", SUPPLIERS.objectCode());
    }

    private static MockHttpServletRequestBuilder snapshotRequest(String objectCode, String subscriptionId) {
        return get(SNAPSHOT, objectCode).header(SERVICE_HEADER, subscriptionId).header(TOKEN_HEADER, token(subscriptionId));
    }

    private static String token(String id) {
        return "s12-testcontainers-fixture-credential-for-" + id;
    }

    private static void subscription(
        DynamicPropertyRegistry registry, String id, boolean enabled, Scope scope, String level, List<String> departments, List<String> fields
    ) throws NoSuchAlgorithmException {
        String prefix = "dts.mdm.distribution.subscriptions." + id + ".";
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token(id).getBytes(StandardCharsets.UTF_8)));
        registry.add(prefix + "enabled", () -> enabled);
        registry.add(prefix + "token-sha256", () -> digest);
        registry.add(prefix + "domain-id", () -> scope.domainId().toString());
        registry.add(prefix + "object-code", scope::objectCode);
        registry.add(prefix + "max-data-level", () -> level);
        for (int index = 0; index < departments.size(); index++) {
            String department = departments.get(index);
            registry.add(prefix + "department-codes[" + index + "]", () -> department);
        }
        for (int index = 0; index < fields.size(); index++) {
            String field = fields.get(index);
            registry.add(prefix + "fields[" + index + "]", () -> field);
        }
    }
}
