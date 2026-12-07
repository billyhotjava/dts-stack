package com.yuzhi.dts.mdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Actor;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Version;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.config.MdmApprovalProperties;
import com.yuzhi.dts.mdm.config.MdmProperties;
import com.yuzhi.dts.mdm.repository.MdmApprovalTicketRepository;
import com.yuzhi.dts.mdm.repository.MdmBusinessRecordRepository;
import com.yuzhi.dts.mdm.repository.MdmObjectDefinitionRepository;
import com.yuzhi.dts.mdm.service.MdmApiException;
import com.yuzhi.dts.mdm.service.MdmApprovalTickets;
import com.yuzhi.dts.mdm.service.MdmBusinessRecordService;
import java.sql.Connection;
import java.util.UUID;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.CommandExecutionException;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class MdmDefinitionRoleFieldsPostgresIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    private static final String CHANGELOG = "config/liquibase/master.xml";
    private static final String OWNER_DEPARTMENT = "ownerDepartmentField";
    private static final String CLASSIFICATION = "classificationField";
    private static final String MINIMUM = "minimumClassification";
    private static final String CONTRACT = "MDM_CONTRACT";
    private static final UUID CONTRACT_DOMAIN = UUID.fromString("2d3f99fc-b17f-4857-b597-ab0216725018");
    private static final Actor CONTRACT_OWNER = new Actor("owner", true, false, false, "SECRET", "DTS-S100", false);

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void backfillsOnlyEligibleDefinitionVersionsAndPreservesExistingConstraints() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        update(dataSource, 6);

        ObjectNode project = legacyDefinition();
        project.withArray("fields").addObject().put("code", "classification").put("dataType", "STRING").putArray("allowedValues");
        project.withArray("fields").addObject().put("code", "cycle_start_date").put("dataType", "DATE");
        project.withArray("fields").addObject().put("code", "cycle_end_date").put("dataType", "DATE");
        project.putNull(MINIMUM);
        insert(jdbc, "PROJECT_ARCHIVE", 1, project);
        ObjectNode explicitProject = project.deepCopy().put(MINIMUM, "CONFIDENTIAL");
        ((ObjectNode) explicitProject.withArray("fields").get(2)).putArray("allowedValues").add("CONFIDENTIAL");
        explicitProject.putArray("rules");
        insert(jdbc, "PROJECT_ARCHIVE", 2, explicitProject);
        ObjectNode withoutClassification = legacyDefinition();
        insert(jdbc, "SUPPLIER", 1, withoutClassification);
        ObjectNode missingDepartment = project.deepCopy();
        missingDepartment.withArray("fields").remove(0);
        insert(jdbc, "MISSING_DEPARTMENT", 1, missingDepartment);
        ObjectNode optionalDepartment = project.deepCopy();
        ((ObjectNode) optionalDepartment.path("fields").get(0)).put("required", false);
        insert(jdbc, "OPTIONAL_DEPARTMENT", 1, optionalDepartment);
        ObjectNode configured = project.deepCopy().put(OWNER_DEPARTMENT, "another_department");
        configured.putNull(CLASSIFICATION);
        insert(jdbc, "CONFIGURED", 1, configured);
        ObjectNode contract = legacyDefinition();
        contract.withArray("fields").addObject().put("code", "signing_stage_code").put("dataType", "STRING")
            .putArray("allowedValues").add("SS-INIT").add("SS-SIGNED").add("SS-ARCHIVED");
        contract.withArray("fields").addObject().put("code", "contract_no").put("dataType", "STRING");
        contract.withArray("fields").addObject().put("code", "signed_amount_wan").put("dataType", "DECIMAL")
            .putNull("precision").putNull("scale").putNull("minValue");
        insert(jdbc, "MDM_CONTRACT", 1, contract);
        ObjectNode configuredContract = contract.deepCopy();
        ((ObjectNode) configuredContract.withArray("fields").get(4))
            .put("precision", 12).put("scale", 2).put("minValue", "3").put("maxValue", "100");
        insert(jdbc, "MDM_CONTRACT", 2, configuredContract);
        ObjectNode wrongStage = contract.deepCopy();
        ((ObjectNode) wrongStage.withArray("fields").get(2)).putArray("allowedValues").add("SS-INIT");
        insert(jdbc, "MDM_CONTRACT", 3, wrongStage);

        update(dataSource, 2);

        final JsonNode migratedProject = load(jdbc, "PROJECT_ARCHIVE", 1);
        assertThat(migratedProject.path(OWNER_DEPARTMENT).asText()).isEqualTo("resp_dept_code");
        assertThat(migratedProject.path(CLASSIFICATION).asText()).isEqualTo("classification");
        assertThat(migratedProject.path(MINIMUM).asText()).isEqualTo("SECRET");
        assertThat(migratedProject.path("fields").get(2).path("allowedValues"))
            .isEqualTo(mapper.readTree("""
                ["PUBLIC", "INTERNAL", "SECRET", "CONFIDENTIAL"]
                """));
        assertThat(migratedProject.path("rules")).isEqualTo(mapper.readTree("""
            [{"type":"COMPARE","left":"cycle_end_date","op":"GE","right":"cycle_start_date","message":"研制结束日期须等于或晚于开始日期"}]
            """));
        assertThat(load(jdbc, "PROJECT_ARCHIVE", 2))
            .isEqualTo(explicitProject.deepCopy().put(OWNER_DEPARTMENT, "resp_dept_code").put(CLASSIFICATION, "classification"));
        assertThat(load(jdbc, "SUPPLIER", 1)).isEqualTo(withoutClassification.deepCopy().put(OWNER_DEPARTMENT, "resp_dept_code"));
        assertThat(load(jdbc, "MISSING_DEPARTMENT", 1)).isEqualTo(missingDepartment);
        assertThat(load(jdbc, "OPTIONAL_DEPARTMENT", 1)).isEqualTo(optionalDepartment);
        assertThat(load(jdbc, "CONFIGURED", 1)).isEqualTo(configured);
        JsonNode migratedContract = load(jdbc, "MDM_CONTRACT", 1);
        assertThat(migratedContract.path("fields").get(4)).isEqualTo(mapper.readTree("""
            {"code":"signed_amount_wan","dataType":"DECIMAL","precision":18,"scale":4,"minValue":"0"}
            """));
        assertThat(migratedContract.path("rules")).isEqualTo(mapper.readTree("""
            [
                {"type":"REQUIRED_WHEN","field":"contract_no",
                 "when":{"field":"signing_stage_code","op":"IN","values":["SS-SIGNED","SS-ARCHIVED"]},
                 "message":"已签订或归档的合同须填写正式合同编号"},
                {"type":"REQUIRED_WHEN","field":"signed_amount_wan",
                 "when":{"field":"signing_stage_code","op":"IN","values":["SS-SIGNED","SS-ARCHIVED"]},
                 "message":"已签订或归档的合同须填写签订金额"}
            ]
            """));
        assertThat(load(jdbc, "MDM_CONTRACT", 2).path("fields").get(4)).isEqualTo(configuredContract.path("fields").get(4));
        assertThat(load(jdbc, "MDM_CONTRACT", 3)).isEqualTo(wrongStage.deepCopy().put(OWNER_DEPARTMENT, "resp_dept_code"));
    }

    @Test
    void restoresContractValidationThroughRecordWritesAndPreservesModernDefinitions() throws Exception {
        var dataSource = isolatedDataSource("legacy_contracts");
        var jdbc = new JdbcTemplate(dataSource);
        update(dataSource, 6);
        insert(jdbc, CONTRACT, 1, legacyContract("SS-INIT", "SS-SIGNED"));
        ObjectNode archived = legacyContract("SS-ARCHIVED");
        ((ObjectNode) archived.path("fields").get(4)).put("precision", 12).put("scale", 2).put("minValue", "3");
        insert(jdbc, CONTRACT, 2, archived);
        ObjectNode unrestricted = legacyContract();
        ((ObjectNode) unrestricted.path("fields").get(2)).remove("allowedValues");
        insert(jdbc, CONTRACT, 3, unrestricted);
        insert(jdbc, CONTRACT, 4, legacyContract("SS-INIT"));
        ObjectNode withoutAmount = legacyContract("SS-INIT");
        withoutAmount.withArray("fields").remove(4);
        insert(jdbc, CONTRACT, 5, withoutAmount);
        insert(jdbc, CONTRACT, 6, legacyContract("SS-SIGNED", "SS-ARCHIVED"));
        jdbc.update("UPDATE mdm_object_definition SET domain_id = ? WHERE object_code = ?", CONTRACT_DOMAIN, CONTRACT);
        update(dataSource, 5);

        var definitions = new MdmObjectDefinitionRepository(jdbc, mapper);
        ObjectNode modern = legacyContract().put(OWNER_DEPARTMENT, "resp_dept_code");
        var modernVersion = definitions.insert(CONTRACT, null, mapper.treeToValue(modern, Definition.class), "author");
        JsonNode modernDefinition = load(jdbc, CONTRACT, modernVersion.version());
        assertThat(modernDefinition.path("rules")).isEqualTo(mapper.createArrayNode());
        JsonNode previouslyMigrated = load(jdbc, CONTRACT, 6);
        update(dataSource, 1);
        assertThat(load(jdbc, CONTRACT, 6)).isEqualTo(previouslyMigrated);
        assertThat(load(jdbc, CONTRACT, modernVersion.version())).isEqualTo(modernDefinition);

        var records = new MdmBusinessRecordRepository(new NamedParameterJdbcTemplate(dataSource), mapper);
        var service = new MdmBusinessRecordService(records, definitions, new MdmApprovalTickets(
            new MdmApprovalTicketRepository(new NamedParameterJdbcTemplate(dataSource)), new MdmApprovalProperties(), new MdmProperties()));
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        publishFixture(jdbc, 1);
        assertRejectedField(transaction, service, contractInput("SS-SIGNED"), "contract_no");
        assertRejectedField(transaction, service, contractInput("SS-SIGNED").put("contract_no", "C-1"), "signed_amount_wan");
        assertRejectedField(transaction, service, contractInput("SS-INIT").put("signed_amount_wan", "-1"), "signed_amount_wan");
        ObjectNode signed = contractInput("SS-SIGNED").put("contract_no", "C-1");
        assertRejectedField(transaction, service, signed.deepCopy().put("signed_amount_wan", "100000000000000"), "signed_amount_wan");
        assertRejectedField(transaction, service, signed.deepCopy().put("signed_amount_wan", "1.00001"), "signed_amount_wan");
        assertThat(createRecord(transaction, service, signed.put("signed_amount_wan", "99999999999999.9999"))
            .values().path("signed_amount_wan").asText()).isEqualTo("99999999999999.9999");

        publishFixture(jdbc, 2);
        assertRejectedField(transaction, service, contractInput("SS-ARCHIVED"), "contract_no");
        assertRejectedField(transaction, service, contractInput("SS-ARCHIVED").put("contract_no", "C-2"), "signed_amount_wan");
        assertRejectedField(transaction, service, contractInput("SS-ARCHIVED").put("contract_no", "C-2")
            .put("signed_amount_wan", "2.99"), "signed_amount_wan");
        assertThat(load(jdbc, CONTRACT, 2).path("fields").get(4)).isEqualTo(archived.path("fields").get(4));

        publishFixture(jdbc, 3);
        assertRejectedField(transaction, service, contractInput("SS-SIGNED"), "contract_no");
        assertRejectedField(transaction, service, contractInput("SS-ARCHIVED").put("contract_no", "C-3"), "signed_amount_wan");
        assertThat(createRecord(transaction, service, contractInput("SS-REVIEW")).definitionVersion()).isEqualTo(3);

        publishFixture(jdbc, 4);
        assertRejectedField(transaction, service, contractInput("SS-INIT").put("signed_amount_wan", "-1"), "signed_amount_wan");
        publishFixture(jdbc, 5);
        assertThat(createRecord(transaction, service, contractInput("SS-INIT")).definitionVersion()).isEqualTo(5);
        publishFixture(jdbc, modernVersion.version());
        assertThat(createRecord(transaction, service, contractInput("SS-SIGNED")).definitionVersion()).isEqualTo(modernVersion.version());
    }

    @Test
    void blocksUpgradeWhenSignedContractHasNoAmountField() throws Exception {
        var dataSource = isolatedDataSource("unconvertible_contracts");
        var jdbc = new JdbcTemplate(dataSource);
        update(dataSource, 6);
        insert(jdbc, CONTRACT, 1, legacyContract("SS-SIGNED"));
        ObjectNode unsupported = legacyContract("SS-SIGNED");
        unsupported.withArray("fields").remove(4);
        insert(jdbc, CONTRACT, 2, unsupported);
        update(dataSource, 5);

        assertThatThrownBy(() -> update(dataSource, 1))
            .isInstanceOf(CommandExecutionException.class)
            .hasStackTraceContaining("MDM_CONTRACT version 2: legacy signing stages require both contract_no and signed_amount_wan fields");
        assertThat(load(jdbc, CONTRACT, 1).has("rules")).isFalse();
    }

    private static void publishFixture(JdbcTemplate jdbc, int version) {
        jdbc.update("UPDATE mdm_object_definition_version SET status = 'SUPERSEDED' WHERE object_code = ? AND status = 'PUBLISHED'", CONTRACT);
        jdbc.update("""
            UPDATE mdm_object_definition_version
               SET status = 'PUBLISHED', reviewer_id = 'reviewer', publisher_id = 'publisher',
                   submitted_at = CURRENT_TIMESTAMP, reviewed_at = CURRENT_TIMESTAMP, published_at = CURRENT_TIMESTAMP
             WHERE object_code = ? AND version = ?
            """, CONTRACT, version);
    }

    private ObjectNode legacyContract(String... stages) {
        var definition = legacyDefinition();
        var fields = definition.withArray("fields");
        var options = fields.addObject().put("code", "signing_stage_code").put("dataType", "STRING").put("label", "签订阶段")
            .putArray("allowedValues");
        for (String stage : stages) options.add(stage);
        fields.addObject().put("code", "contract_no").put("dataType", "STRING").put("label", "正式合同编号");
        fields.addObject().put("code", "signed_amount_wan").put("dataType", "DECIMAL").put("label", "签订金额");
        return definition;
    }

    private ObjectNode contractInput(String stage) {
        return mapper.createObjectNode().put("record_code", UUID.randomUUID().toString()).put("resp_dept_code", "DTS-S100")
            .put("signing_stage_code", stage);
    }

    private static Version createRecord(TransactionTemplate transaction, MdmBusinessRecordService service, ObjectNode values) {
        return transaction.execute(status -> service.create(CONTRACT_DOMAIN, CONTRACT, values, "SECRET", UUID.randomUUID(), CONTRACT_OWNER));
    }

    private static void assertRejectedField(TransactionTemplate transaction, MdmBusinessRecordService service, ObjectNode values, String field) {
        assertThatThrownBy(() -> createRecord(transaction, service, values)).isInstanceOfSatisfying(MdmApiException.class, error -> {
            assertThat(error.code()).isEqualTo("MDM_RECORD_INVALID_VALUES");
            assertThat(error.field()).isEqualTo(field);
        });
    }

    private static DriverManagerDataSource isolatedDataSource(String schema) {
        String url = POSTGRES.getJdbcUrl();
        var defaultDataSource = new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
        new JdbcTemplate(defaultDataSource).execute("CREATE SCHEMA " + schema);
        return new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
            POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private ObjectNode legacyDefinition() {
        var definition = mapper.createObjectNode().put("name", "档案").put("businessKey", "record_code");
        var fields = definition.putArray("fields");
        fields.addObject().put("code", "resp_dept_code").put("dataType", "STRING").put("required", true).put("reference", "ORGANIZATION");
        fields.addObject().put("code", "record_code").put("dataType", "STRING").put("required", true).put("maxLength", 64);
        return definition;
    }

    private void insert(JdbcTemplate jdbc, String objectCode, int version, ObjectNode definition) {
        jdbc.update("INSERT INTO mdm_object_definition (object_code, domain_code) VALUES (?, 'TEST') ON CONFLICT (object_code) DO NOTHING", objectCode);
        jdbc.update("""
            INSERT INTO mdm_object_definition_version (object_code, version, status, definition, author_id)
            VALUES (?, ?, 'DRAFT', CAST(? AS jsonb), 'author')
            """, objectCode, version, definition.toString());
    }

    private JsonNode load(JdbcTemplate jdbc, String objectCode, int version) throws Exception {
        return mapper.readTree(jdbc.queryForObject(
            "SELECT definition FROM mdm_object_definition_version WHERE object_code = ? AND version = ?",
            String.class, objectCode, version
        ));
    }

    private static void update(DriverManagerDataSource dataSource, int changeSets) throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var liquibase = new Liquibase(CHANGELOG, new ClassLoaderResourceAccessor(), database)) {
                liquibase.update(changeSets, new Contexts(), new LabelExpression());
            }
        }
    }
}
