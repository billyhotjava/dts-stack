package com.yuzhi.dts.mdm;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Connection;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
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
