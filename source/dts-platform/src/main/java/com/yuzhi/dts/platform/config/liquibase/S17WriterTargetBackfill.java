package com.yuzhi.dts.platform.config.liquibase;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.DbtProperties;
import java.io.IOException;
import java.net.URI;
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

/** Supplies the legacy draft target only for the transaction that freezes S17 writer coordinates. */
public final class S17WriterTargetBackfill implements CustomTaskChange {
    @Override
    public void execute(Database database) throws CustomChangeException {
        Connection connection = ((JdbcConnection) database.getConnection()).getUnderlyingConnection();
        try (var statement = connection.createStatement();
             var missing = statement.executeQuery("""
                 select exists(select 1 from modeling_model_implementation where status='ACTIVE'
                     and import_reset_id is null and lower(materialization)<>'ephemeral'),
                     num_nonnulls(nullif(current_setting('dts.writer_source',true),''),
                                  nullif(current_setting('dts.writer_database',true),''),
                                  nullif(current_setting('dts.writer_schema',true),''))
                 """)) {
            missing.next();
            if (!missing.getBoolean(1) || missing.getInt(2) == 3) return;
            if (missing.getInt(2) != 0) throw unresolved("Incomplete writer coordinates in migration session");
            var change = Scope.getCurrentScope().get(Scope.Attr.changeSet, ChangeSet.class);
            Object configuredPath = change.getChangeLogParameters().getValue("s17-dbt-config-path", change.getChangeLog());
            Path path = Path.of(configuredPath == null ? new DbtProperties().getConfigPath() : configuredPath.toString());
            if (!Files.isRegularFile(path)) throw unresolved("Active drafts require the configured dbt workspace file: " + path);
            JsonNode config = new ObjectMapper().readTree(path.toFile());
            if (config == null || !config.path("enabled").asBoolean(true) || !config.path("targetDataSourceId").isTextual())
                throw unresolved("The dbt workspace has no enabled target data source");
            UUID source = UUID.fromString(config.get("targetDataSourceId").asText());
            String jdbcUrl = defaultLakeUrl(connection, source);
            String db = config.path("database").asText("").trim();
            if (db.isEmpty()) {
                if (jdbcUrl == null || !jdbcUrl.startsWith("jdbc:postgresql://")) throw unresolved("Missing warehouse database");
                String dbPath = URI.create(jdbcUrl.substring(5)).getPath();
                if (dbPath == null || dbPath.length() < 2) throw unresolved("Missing warehouse database in JDBC URL");
                db = dbPath.substring(1);
            }
            String schema = config.path("schema").asText("").trim();
            try (var apply = connection.prepareStatement("""
                    select set_config('dts.writer_source',?,true),set_config('dts.writer_database',?,true),
                           set_config('dts.writer_schema',?,true)
                    """)) {
                apply.setString(1, source.toString());
                apply.setString(2, db);
                apply.setString(3, schema.isEmpty() ? "public" : schema);
                apply.execute();
            }
        } catch (SQLException | IOException | IllegalArgumentException ex) {
            throw new CustomChangeException("MODEL_PHYSICAL_TARGET_UNRESOLVED: unable to read the configured warehouse target", ex);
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
