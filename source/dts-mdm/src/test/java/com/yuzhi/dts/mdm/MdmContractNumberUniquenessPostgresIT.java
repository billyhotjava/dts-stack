package com.yuzhi.dts.mdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Connection;
import java.util.List;
import java.util.UUID;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class MdmContractNumberUniquenessPostgresIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    private static final String CONTRACT = "MDM_CONTRACT";
    private static final String STANDARD = """
        {
          "name":"合同档案", "businessKey":"contract_req_code", "ownerDepartmentField":"resp_dept_code",
          "minimumClassification":"SECRET",
          "fields":[
            {"code":"contract_req_code","dataType":"STRING","required":true,"maxLength":64},
            {"code":"contract_no","dataType":"STRING","required":false,"maxLength":64},
            {"code":"contract_name","dataType":"STRING","required":true},
            {"code":"contract_type_code","dataType":"STRING","required":true},
            {"code":"signing_stage_code","dataType":"STRING","required":true,
             "allowedValues":["SS-INIT","SS-REVIEW","SS-APPROVING","SS-SIGNED","SS-ARCHIVED","SS-TERMINATED"]},
            {"code":"resp_dept_code","dataType":"STRING","required":true,"reference":"ORGANIZATION"},
            {"code":"actual_sign_date","dataType":"DATE","required":false},
            {"code":"signed_amount_wan","dataType":"DECIMAL","required":true}
          ],
          "rules":[{"type":"REQUIRED_WHEN","field":"contract_no","message":"已签合同须填写正式编号",
                    "when":{"field":"signing_stage_code","op":"IN","values":["SS-SIGNED","SS-ARCHIVED"]}}]
        }
        """;

    private final ObjectMapper mapper = new ObjectMapper();
    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void beforeRoleAndRuleMigrations() throws Exception {
        String schema = "mdm_" + UUID.randomUUID().toString().replace("-", "");
        String url = POSTGRES.getJdbcUrl();
        var base = new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
        new JdbcTemplate(base).execute("CREATE SCHEMA " + schema);
        dataSource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
            POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        update(6);
        insertObject(CONTRACT);
    }

    @Test
    void migratesOldTemplateAndCurrentDraftWithoutChangingHistoryOrRetiredOccupancy() throws Exception {
        var modern = mapper.readValue(STANDARD, ObjectNode.class);
        var legacy = modern.deepCopy();
        legacy.remove(List.of("rules", "ownerDepartmentField"));
        ((ObjectNode) legacy.at("/fields/7")).put("required", false);
        insertDefinition(CONTRACT, 1, null, "SUPERSEDED", legacy);
        insertDefinition(CONTRACT, 2, 1, "PUBLISHED", legacy);
        insertDefinition(CONTRACT, 3, 2, "DRAFT", modern);
        insertObject("CUSTOM_CONTRACT");
        insertDefinition("CUSTOM_CONTRACT", 1, null, "PUBLISHED", modern);

        insertCurrent(2, "TRACK-001", "CN-SAME", "SS-SIGNED", "UPSERT");
        insertCurrent(2, "TRACK-002", "CN-SAME", "SS-ARCHIVED", "RETIRE");
        insertCurrent(2, "TRACK-003", "CN-SAME", "SS-INIT", "UPSERT");
        update(8);
        update(8);

        JsonNode published = load(CONTRACT, 2);
        assertThat(published.path("rules").size()).isEqualTo(2);
        assertThat(published.path("uniqueRules").size()).isEqualTo(1);
        assertThat(published.at("/uniqueRules/0/type").asText()).isEqualTo("UNIQUE_WHEN");
        assertThat(load(CONTRACT, 3).path("uniqueRules")).isEqualTo(published.path("uniqueRules"));
        assertThat(load(CONTRACT, 3).path("rules")).isEqualTo(modern.path("rules"));
        assertThat(load(CONTRACT, 1).has("uniqueRules")).isFalse();
        assertThat(load("CUSTOM_CONTRACT", 1)).isEqualTo(modern);
    }

    @Test
    void rejectsDuplicateCurrentNumbersWithoutExposingTheirValues() throws Exception {
        var standard = mapper.readValue(STANDARD, ObjectNode.class);
        insertDefinition(CONTRACT, 1, null, "PUBLISHED", standard);
        insertCurrent(1, "TRACK-001", "CN-PRIVATE-FIXTURE", "SS-SIGNED", "UPSERT");
        insertCurrent(1, "TRACK-002", "CN-PRIVATE-FIXTURE", "SS-ARCHIVED", "UPSERT");

        assertThatThrownBy(() -> update(8)).hasRootCauseInstanceOf(PSQLException.class)
            .hasStackTraceContaining("MDM_CONTRACT UNIQUE_WHEN contract_no: duplicate numbers in current active signed or archived records")
            .hasMessageNotContaining("CN-PRIVATE-FIXTURE");
        assertThat(load(CONTRACT, 1).has("uniqueRules")).isFalse();
    }

    @Test
    void rejectsPendingDefinitionThatCouldRemoveTheRuleAfterUpgrade() throws Exception {
        var standard = mapper.readValue(STANDARD, ObjectNode.class);
        insertDefinition(CONTRACT, 1, null, "PUBLISHED", standard);
        var pending = standard.deepCopy();
        pending.putArray("rules");
        insertDefinition(CONTRACT, 2, 1, "DRAFT", pending);

        assertThatThrownBy(() -> update(8)).hasRootCauseInstanceOf(PSQLException.class)
            .hasStackTraceContaining("MDM_CONTRACT UNIQUE_WHEN contract_no: pending definition version 2 needs reconciliation");
        assertThat(load(CONTRACT, 1).has("uniqueRules")).isFalse();
    }

    private void insertObject(String object) {
        jdbc.update("INSERT INTO mdm_object_definition (object_code, domain_code, domain_id) VALUES (?, 'CONTRACTING', ?)",
            object, UUID.randomUUID());
    }

    private void insertDefinition(String object, int version, Integer basedOn, String status, ObjectNode definition) {
        boolean released = !"DRAFT".equals(status);
        jdbc.update(
            """
            INSERT INTO mdm_object_definition_version (
                object_code, version, based_on_version, status, definition, author_id, reviewer_id, publisher_id,
                submitted_at, reviewed_at, published_at
            ) VALUES (?, ?, ?, ?, CAST(? AS jsonb), 'author', CASE WHEN ? THEN 'reviewer' END,
                CASE WHEN ? THEN 'publisher' END, CASE WHEN ? THEN now() END, CASE WHEN ? THEN now() END, CASE WHEN ? THEN now() END)
            """,
            object, version, basedOn, status, definition.toString(), released, released, released, released, released
        );
    }

    private void insertCurrent(int definitionVersion, String key, String contractNo, String stage, String kind) {
        UUID recordId = UUID.randomUUID();
        jdbc.update("INSERT INTO mdm_business_record (id, object_code, business_key, owner_department_code) VALUES (?, ?, ?, 'DTS-S100')",
            recordId, CONTRACT, key);
        var values = mapper.createObjectNode().put("contract_req_code", key).put("contract_no", contractNo).put("signing_stage_code", stage);
        jdbc.update(
            """
            INSERT INTO mdm_business_record_version (
                record_id, object_code, version, definition_version, request_id, request_fingerprint, status,
                change_kind, record_data, classification, author_id, reviewer_id, publisher_id, submitted_at, reviewed_at, published_at
            ) VALUES (?, ?, 1, ?, ?, repeat('f', 64), 'PUBLISHED', ?, CAST(? AS jsonb), 2,
                'author', 'reviewer', 'publisher', now(), now(), now())
            """,
            recordId, CONTRACT, definitionVersion, UUID.randomUUID(), kind, values.toString()
        );
        jdbc.update("UPDATE mdm_business_record SET current_version = 1 WHERE id = ?", recordId);
    }

    private JsonNode load(String object, int version) throws Exception {
        return mapper.readTree(jdbc.queryForObject(
            "SELECT definition::text FROM mdm_object_definition_version WHERE object_code = ? AND version = ?", String.class, object, version
        ));
    }

    private void update(int count) throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var liquibase = new Liquibase("config/liquibase/master.xml", new ClassLoaderResourceAccessor(), database)) {
                liquibase.update(count, new Contexts(), new LabelExpression());
            }
        }
    }
}
