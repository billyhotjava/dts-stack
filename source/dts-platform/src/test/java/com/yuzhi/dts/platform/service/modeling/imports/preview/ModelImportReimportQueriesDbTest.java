package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ImplementationMode;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.w3c.dom.Element;

/** Executes the real repository SQL on PostgreSQL; projection column types come from shipped changesets.
 * This is query integration coverage, not a full migration or application deployment test. */
@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class ModelImportReimportQueriesDbTest {
    private static final String TENANT = "s106-query-tenant";
    private final ObjectMapper mapper = new ObjectMapper();
    private final UUID plan = UUID.randomUUID();
    private String schema;
    private JdbcTemplate jdbc;
    private ModelSpecImportPreviewRepository repository;

    @BeforeEach void setUp() throws Exception {
        schema = "s106_reimport_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(url(), user(), password()); var statement = connection.createStatement()) {
            statement.execute("create schema " + schema);
        }
        String scoped = url() + (url().contains("?") ? "&" : "?") + "currentSchema=" + schema;
        jdbc = new JdbcTemplate(new DriverManagerDataSource(scoped, user(), password()));
        repository = new ModelSpecImportPreviewRepository(jdbc, mapper);
        Map<String, Map<String, String>> columns = columnDefinitions();
        createProjection(columns, "modeling_model_spec",
            "id", "tenant_id", "plan_id", "name", "status", "contract_version", "depends_on", "revision", "current_checksum");
        createProjection(columns, "modeling_model_implementation",
            "tenant_id", "model_spec_id", "ownership", "project_key", "dbt_unique_id", "implementation_revision");
        String reset = Files.readString(Path.of("src/main/resources/config/liquibase/changelog/20261014_01_model_import_reset.xml"));
        assertThat(reset).contains("ALTER TABLE modeling_model_implementation ADD COLUMN IF NOT EXISTS import_reset_id uuid;");
        jdbc.execute("alter table modeling_model_implementation add column import_reset_id uuid");
        createProjection(columns, "modeling_dbt_artifact",
            "id", "model_spec_id", "project_key", "dbt_unique_id", "artifact_type", "content", "status", "revision",
            "model_checksum", "ownership", "implementation_revision", "node_kind", "last_modified_date");
    }

    @AfterEach void tearDown() throws Exception {
        if (schema == null) return;
        if (!schema.matches("s106_reimport_[0-9a-f]{32}")) throw new IllegalStateException("Not an owned test schema");
        try (var connection = DriverManager.getConnection(url(), user(), password()); var statement = connection.createStatement()) {
            statement.execute("drop schema " + schema + " cascade");
        }
    }

    @Test void readsOnlyTheCurrentRevisionImplementationAndIdentityDespiteNewerUnrelatedArtifacts() {
        UUID model = model(TENANT, plan, "current", ModelStatus.DRAFT, 2, "[]");
        implementation(model);
        UUID current = artifact(model, "select current_value", 2026);
        artifact(model, "select stale_model_revision", 2027);
        jdbc.update("update modeling_dbt_artifact set revision = 6 where content = 'select stale_model_revision'");
        artifact(model, "select wrong_model_checksum", 2027);
        jdbc.update("update modeling_dbt_artifact set model_checksum = 'other' where content = 'select wrong_model_checksum'");
        artifact(model, "select stale_implementation", 2027);
        jdbc.update("update modeling_dbt_artifact set implementation_revision = 2 where content = 'select stale_implementation'");
        artifact(model, "select another_project", 2027);
        jdbc.update("update modeling_dbt_artifact set project_key = 'other' where content = 'select another_project'");
        artifact(model, "select another_identity", 2027);
        jdbc.update("update modeling_dbt_artifact set dbt_unique_id = 'model.demo.other' where content = 'select another_identity'");
        artifact(model, "select another_owner", 2027);
        jdbc.update("update modeling_dbt_artifact set ownership = ? where content = 'select another_owner'",
            ImplementationMode.DESIGNER_GENERATED.name());
        artifact(model, "select macro_sql", 2027);
        jdbc.update("update modeling_dbt_artifact set node_kind = 'MACRO' where content = 'select macro_sql'");
        artifact(model, "select yaml_body", 2027);
        jdbc.update("update modeling_dbt_artifact set artifact_type = 'YAML' where content = 'select yaml_body'");
        artifact(model, "select failed_sql", 2027);
        jdbc.update("update modeling_dbt_artifact set status = 'FAILED' where content = 'select failed_sql'");

        assertThat(repository.findCurrentModelSql(TENANT, model)).contains("select current_value");
        jdbc.update("update modeling_dbt_artifact set status = 'COMPILED' where id = ?", current);
        assertThat(repository.findCurrentModelSql(TENANT, model)).contains("select current_value");
        jdbc.update("update modeling_model_spec set current_checksum = 'changed' where id = ?", model);
        assertThat(repository.findCurrentModelSql(TENANT, model)).isEmpty();
    }

    @Test void cannotReadAnotherTenantsSqlOrAnImportThatHasBeenReset() {
        UUID model = model(TENANT, plan, "current", ModelStatus.DRAFT, 2, "[]");
        implementation(model);
        artifact(model, "select protected_value", 2026);
        assertThat(repository.findCurrentModelSql("another-tenant", model)).isEmpty();
        assertThat(repository.findCurrentModelSql(TENANT, UUID.randomUUID())).isEmpty();
        jdbc.update("update modeling_model_implementation set import_reset_id = ? where model_spec_id = ?", UUID.randomUUID(), model);
        assertThat(repository.findCurrentModelSql(TENANT, model)).isEmpty();
        jdbc.update("update modeling_model_implementation set import_reset_id = null");
        jdbc.update("update modeling_model_spec set tenant_id = 'another-tenant' where id = ?", model);
        assertThat(repository.findCurrentModelSql(TENANT, model)).isEmpty();
    }

    @Test void findsCurrentDownstreamModelsAcrossPlansWithinTheSameTenant() throws Exception {
        UUID upstream = UUID.randomUUID();
        String dependency = mapper.writeValueAsString(List.of(Map.of("modelSpecId", upstream)));
        UUID local = model(TENANT, plan, "local", ModelStatus.PUBLISHED, 2, dependency);
        UUID externalPlan = UUID.randomUUID();
        UUID otherPlan = model(TENANT, externalPlan, "other-plan", ModelStatus.DRAFT, 2, dependency);
        model("another-tenant", plan, "foreign", ModelStatus.PUBLISHED, 2, dependency);
        model(TENANT, plan, "archived", ModelStatus.ARCHIVED, 2, dependency);
        model(TENANT, plan, "legacy", ModelStatus.DRAFT, 1, dependency);
        model(TENANT, plan, "unrelated", ModelStatus.DRAFT, 2, "[]");
        model(TENANT, plan, "empty", ModelStatus.DRAFT, 2, null);
        jdbc.update("insert into modeling_model_spec(id, tenant_id, plan_id, name, status, contract_version, depends_on, revision, current_checksum) "
            + "values (?, ?, ?, 'self-reference', 'DRAFT', 2, ?::jsonb, 7, 'current')", upstream, TENANT, plan, dependency);

        var found = repository.findDownstreamModels(TENANT, upstream);
        assertThat(found).extracting(row -> row.modelSpecId()).containsExactly(local, otherPlan);
        assertThat(found).extracting(row -> row.planId()).containsExactly(plan, externalPlan);
        assertThat(found).extracting(row -> row.status()).containsExactly(ModelStatus.PUBLISHED.name(), ModelStatus.DRAFT.name());
        assertThat(repository.findDownstreamModels("nobody", upstream)).isEmpty();
    }

    @Test void boundsDownstreamReadsAndKeepsStableOrdering() throws Exception {
        UUID upstream = UUID.randomUUID();
        String dependency = mapper.writeValueAsString(List.of(Map.of("modelSpecId", upstream)));
        for (int i = 204; i >= 0; i--) model(TENANT, plan, String.format("model-%03d", i), ModelStatus.DRAFT, 2, dependency);
        var found = repository.findDownstreamModels(TENANT, upstream);
        assertThat(found).hasSize(201);
        assertThat(found.getFirst().name()).isEqualTo("model-000");
        assertThat(found.getLast().name()).isEqualTo("model-200");
    }

    private UUID model(String tenant, UUID modelPlan, String name, ModelStatus status, int contractVersion, String dependencies) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into modeling_model_spec(id, tenant_id, plan_id, name, status, contract_version, depends_on, revision, current_checksum) "
            + "values (?, ?, ?, ?, ?, ?, ?::jsonb, 7, 'current')", id, tenant, modelPlan, name, status.name(), contractVersion, dependencies);
        return id;
    }

    private void implementation(UUID model) {
        jdbc.update("insert into modeling_model_implementation(tenant_id,model_spec_id,ownership,project_key,dbt_unique_id,implementation_revision) "
            + "values (?, ?, ?, 'demo', 'model.demo.current', 3)", TENANT, model, ImplementationMode.DBT_MANAGED.name());
    }

    private UUID artifact(UUID model, String content, int year) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into modeling_dbt_artifact(id,model_spec_id,project_key,dbt_unique_id,artifact_type,content,status,revision,"
            + "model_checksum,ownership,implementation_revision,node_kind,last_modified_date) "
            + "values (?, ?, 'demo', 'model.demo.current', 'SQL', ?, 'IMPORTED', 7, 'current', ?, 3, 'MODEL', ?)",
            id, model, content, ImplementationMode.DBT_MANAGED.name(), Timestamp.from(Instant.parse(year + "-01-01T00:00:00Z")));
        return id;
    }

    private Map<String, Map<String, String>> columnDefinitions() throws Exception {
        var result = new HashMap<String, Map<String, String>>();
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        for (String name : List.of("20260714-01_modeling_vnext.xml", "20260719_03_model_spec_v2_expand.xml",
            "20260720_02_model_spec_lifecycle.xml", "20260724_02_model_implementation_inputs.xml")) {
            var document = factory.newDocumentBuilder().parse(Path.of("src/main/resources/config/liquibase/changelog", name).toFile());
            for (String tag : List.of("createTable", "addColumn")) {
                var tables = document.getElementsByTagNameNS("*", tag);
                for (int i = 0; i < tables.getLength(); i++) {
                    var table = (Element) tables.item(i);
                    var definitions = result.computeIfAbsent(table.getAttribute("tableName"), ignored -> new HashMap<>());
                    var children = table.getChildNodes();
                    for (int c = 0; c < children.getLength(); c++) {
                        if (children.item(c) instanceof Element column && "column".equals(column.getLocalName())) {
                            definitions.put(column.getAttribute("name"), column.getAttribute("type").replace("$" + "{uuidType}", "uuid"));
                        }
                    }
                }
            }
        }
        return result;
    }

    private void createProjection(Map<String, Map<String, String>> definitions, String table, String... names) {
        List<String> columns = new ArrayList<>();
        for (String name : names) {
            String type = definitions.get(table).get(name);
            assertThat(type).as(table + "." + name + " must come from a shipped changeset").isNotBlank();
            columns.add(name + " " + type);
        }
        jdbc.execute("create table " + table + " (" + String.join(", ", columns) + ")");
    }

    private static String url() { return System.getProperty("jobs.db.url"); }
    private static String user() { return System.getProperty("jobs.db.user", "postgres"); }
    private static String password() { return System.getProperty("jobs.db.password", ""); }
}
