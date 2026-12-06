package com.yuzhi.dts.platform.config.liquibase;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.DbtProperties;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import liquibase.Scope;
import liquibase.change.custom.CustomTaskChange;
import liquibase.changelog.ChangeSet;
import liquibase.database.Database;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.CustomChangeException;
import liquibase.exception.ValidationErrors;
import liquibase.resource.ResourceAccessor;

/** Resolves legacy writer targets in the transaction that freezes S17 writer coordinates. */
public final class LegacyModelWriterTargetBackfill implements CustomTaskChange {
    private static final String LEGACY_DEPLOYMENT_TARGETS = "/config/liquibase/sql/20261206_s17_legacy_deployment_writer_targets.sql";

    @Override
    public void execute(Database database) throws CustomChangeException {
        Connection connection = ((JdbcConnection) database.getConnection()).getUnderlyingConnection();
        try (var statement = connection.createStatement();
             var missing = statement.executeQuery("""
                 select exists(select 1 from modeling_model_implementation where status='ACTIVE'
                     and import_reset_id is null and lower(materialization)<>'ephemeral'),
                     nullif(current_setting('dts.writer_source',true),''),
                     num_nonnulls(nullif(current_setting('dts.writer_source',true),''),
                                  nullif(current_setting('dts.writer_database',true),''),
                                  nullif(current_setting('dts.writer_schema',true),''))
                 """)) {
            missing.next();
            boolean activeDrafts = missing.getBoolean(1);
            boolean legacyDeployments = hasUnpinnedLegacyDeployments(connection);
            if (legacyDeployments) {
                backfillLegacyDeployments(connection, "");
                legacyDeployments = hasUnpinnedLegacyDeployments(connection);
            }
            if (!activeDrafts && !legacyDeployments) return;
            int sessionCoordinates = missing.getInt(3);
            if (sessionCoordinates != 0 && sessionCoordinates != 3) throw unresolved("Incomplete writer coordinates in migration session");
            var change = Scope.getCurrentScope().get(Scope.Attr.changeSet, ChangeSet.class);
            String configuredUrl = sessionCoordinates == 0 ? setConfiguredTarget(connection, change) : null;
            if (legacyDeployments) {
                var defaults = new ModelMaterializationProperties();
                String adapter = parameter(change, "s17-execution-adapter", defaults.getAdapter());
                if ("postgres".equalsIgnoreCase(adapter)) {
                    String jdbcUrl = sessionCoordinates == 0 ? configuredUrl
                        : defaultLakeUrl(connection, UUID.fromString(missing.getString(2)));
                    if (jdbcUrl != null && jdbcUrl.startsWith("jdbc:postgresql://")) {
                        backfillLegacyDeployments(connection, parameter(change, "s17-execution-target-key", defaults.getExecutionTargetKey()));
                    }
                }
            }
        } catch (SQLException | IOException | IllegalArgumentException ex) {
            throw new CustomChangeException("MODEL_PHYSICAL_TARGET_UNRESOLVED: unable to read the configured warehouse target", ex);
        }
    }

    private static String setConfiguredTarget(Connection connection, ChangeSet change) throws SQLException, IOException, CustomChangeException {
        Path path = Path.of(parameter(change, "s17-dbt-config-path", new DbtProperties().getConfigPath()));
        if (!Files.isRegularFile(path)) throw unresolved("Legacy writers require the configured dbt workspace file: " + path);
        JsonNode config = new ObjectMapper().readTree(path.toFile());
        if (config == null || !config.path("enabled").asBoolean(true) || !config.path("targetDataSourceId").isTextual())
            throw unresolved("The dbt workspace has no enabled target data source");
        UUID source = UUID.fromString(config.get("targetDataSourceId").asText());
        String jdbcUrl = defaultLakeUrl(connection, source);
        String database = config.path("database").asText("").trim();
        if (database.isEmpty()) {
            if (jdbcUrl == null || !jdbcUrl.startsWith("jdbc:postgresql://")) throw unresolved("Missing warehouse database");
            String dbPath = URI.create(jdbcUrl.substring(5)).getPath();
            if (dbPath == null || dbPath.length() < 2) throw unresolved("Missing warehouse database in JDBC URL");
            database = dbPath.substring(1);
        }
        String schema = config.path("schema").asText("").trim();
        try (var apply = connection.prepareStatement("""
                select set_config('dts.writer_source',?,true),set_config('dts.writer_database',?,true),
                       set_config('dts.writer_schema',?,true)
                """)) {
            apply.setString(1, source.toString());
            apply.setString(2, database);
            apply.setString(3, schema.isEmpty() ? "public" : schema);
            apply.execute();
        }
        return jdbcUrl;
    }

    private static String parameter(ChangeSet change, String name, String defaultValue) {
        Object value = change.getChangeLogParameters().getValue(name, change.getChangeLog());
        return value == null ? defaultValue : value.toString();
    }

    private static boolean hasUnpinnedLegacyDeployments(Connection connection) throws SQLException {
        try (var query = connection.createStatement();
             var result = query.executeQuery("""
                 select exists(select 1 from modeling_plan_execution_binding_entry
                   where published_release_id is not null and writer_source is null)
                 """)) {
            result.next();
            return result.getBoolean(1);
        }
    }

    private static void backfillLegacyDeployments(Connection connection, String fallbackTargetKey) throws IOException, SQLException {
        try (var apply = connection.prepareStatement("select set_config('dts.s17_legacy_target_key',?,true)")) {
            apply.setString(1, fallbackTargetKey);
            apply.execute();
        }
        try (var targets = LegacyModelWriterTargetBackfill.class.getResourceAsStream(LEGACY_DEPLOYMENT_TARGETS);
             var update = connection.createStatement()) {
            if (targets == null) throw new IOException("Missing migration resource " + LEGACY_DEPLOYMENT_TARGETS);
            String query = new String(targets.readAllBytes(), StandardCharsets.UTF_8);
            update.executeUpdate("""
                update modeling_plan_execution_binding_entry e
                   set writer_source=t.data_source_id,writer_database=t.database_name,writer_schema=t.schema_name
                  from (
                """ + query + """
                  ) t where e.id=t.entry_id
                """);
        }
    }

    private static String defaultLakeUrl(Connection connection, UUID configured) throws SQLException, CustomChangeException {
        try (var query = connection.createStatement();
             var mirrors = query.executeQuery("""
                 select id,jdbc_url from infra_data_source
                  where upper(status)='ACTIVE' and case when props is json object then
                        props::jsonb @> '{"source":"admin-default-data-lake","defaultLake":true}'::jsonb
                        and jsonb_typeof(props::jsonb->'adminDataLakeId')='string'
                        and trim(props::jsonb->>'adminDataLakeId')<>'' else false end
                 """)) {
            if (!mirrors.next() || !configured.equals(mirrors.getObject(1, UUID.class)))
                throw unresolved("Configured dbt target does not match the active default lake");
            String url = mirrors.getString(2);
            if (mirrors.next()) throw unresolved("Multiple active default lakes");
            return url;
        }
    }

    private static CustomChangeException unresolved(String detail) {
        return new CustomChangeException("MODEL_PHYSICAL_TARGET_UNRESOLVED: " + detail);
    }

    @Override public String getConfirmationMessage() { return "S17 legacy draft target checked"; }
    @Override public void setUp() {}
    @Override public void setFileOpener(ResourceAccessor accessor) {}
    @Override public ValidationErrors validate(Database database) { return new ValidationErrors(); }
}
