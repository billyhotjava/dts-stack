package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelField;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Synchronizes changed column descriptions ({@code COMMENT ON COLUMN}) onto already-built warehouse relations when a
 * model save updates only descriptive metadata. Never alters {@code COMMENT ON TABLE}, preserving {@code dts:ods:...}
 * provenance markers on ODS tables.
 */
@Component
public class ModelColumnCommentSynchronizer {
    private static final Logger LOG = LoggerFactory.getLogger(ModelColumnCommentSynchronizer.class);

    private final JdbcTemplate jdbc;
    private final DbtTargetConnectionFactory targets;

    public ModelColumnCommentSynchronizer(JdbcTemplate jdbc, DbtTargetConnectionFactory targets) {
        this.jdbc = jdbc;
        this.targets = targets;
    }

    public void syncIfDescriptionsChanged(String tenantId, ModelSpecView previous, ModelSpecView updated) {
        if (previous == null || updated == null) return;
        if (!ModelBuildFingerprint.fromView(previous).equals(ModelBuildFingerprint.fromView(updated))) return;
        Map<String, String> before = commentsByColumn(previous.fields());
        Map<String, String> after = commentsByColumn(updated.fields());
        Map<String, String> changed = new LinkedHashMap<>();
        for (var entry : after.entrySet()) {
            if (!Objects.equals(before.get(entry.getKey()), entry.getValue())) {
                changed.put(entry.getKey(), entry.getValue());
            }
        }
        if (changed.isEmpty()) return;
        List<DeployedRelation> relations = loadVerifiedRelations(tenantId, updated.id());
        if (relations.isEmpty()) return;
        Runnable task = () -> applyComments(updated.id(), relations, changed);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    private List<DeployedRelation> loadVerifiedRelations(String tenantId, UUID modelSpecId) {
        return jdbc.query("""
            select distinct on (c.environment, c.execution_target_key)
                   o.data_source_id, o.database_name, o.schema_name, o.identifier, o.actual_type
              from modeling_physical_relation_observation o
              join modeling_pipeline_run p on p.tenant_id = o.tenant_id and p.id = o.pipeline_run_id
              join modeling_model_release_candidate c on c.tenant_id = o.tenant_id and c.id = o.release_candidate_id
             where o.tenant_id = ? and o.model_spec_id = ? and o.run_purpose = 'RELEASE_BUILD'
               and o.verified = true and o.relation_exists = true
               and p.status in ('DBT_SUCCEEDED', 'BUILT', 'PUBLISHED')
               and not exists (
                   select 1 from modeling_ods_generation_fence f
                    where f.tenant_id = o.tenant_id and f.model_spec_id = o.model_spec_id
                      and f.execution_target_key = c.execution_target_key
                      and (f.suspended or o.created_date <= f.invalidated_before)
               )
             order by c.environment, c.execution_target_key, o.observed_at desc, o.created_date desc, o.id desc
            """, (rs, rowNum) -> new DeployedRelation(
                rs.getObject("data_source_id", UUID.class),
                rs.getString("database_name"),
                rs.getString("schema_name"),
                rs.getString("identifier"),
                rs.getString("actual_type")
            ), tenantId, modelSpecId);
    }

    private void applyComments(UUID modelSpecId, List<DeployedRelation> relations, Map<String, String> changed) {
        final DbtTargetConnectionFactory.RuntimeTarget runtime;
        try {
            runtime = targets.resolveRuntimeTarget();
        } catch (RuntimeException unavailable) {
            LOG.warn("event=model_column_comment_sync_skipped model={} reason={}",
                modelSpecId, unavailable.getClass().getSimpleName());
            return;
        }
        for (DeployedRelation relation : relations) {
            if (relation.dataSourceId() != null && !relation.dataSourceId().equals(runtime.dataSourceId())) continue;
            if (relation.databaseName() != null && !relation.databaseName().equals(runtime.database())) continue;
            if (!isSafeIdentifier(relation.schemaName()) || !isSafeIdentifier(relation.identifier())) continue;
            try (var conn = targets.open(runtime)) {
                conn.setAutoCommit(false);
                try (var stmt = conn.createStatement()) {
                    stmt.execute("SET LOCAL lock_timeout='2s'");
                    stmt.execute("SET LOCAL statement_timeout='10s'");
                    String qualifiedTable = quote(relation.schemaName()) + "." + quote(relation.identifier());
                    for (var entry : changed.entrySet()) {
                        if (!isSafeIdentifier(entry.getKey())) continue;
                        String commentLiteral = entry.getValue() == null || entry.getValue().isBlank()
                            ? "NULL"
                            : "'" + entry.getValue().replace("'", "''") + "'";
                        stmt.execute("COMMENT ON COLUMN " + qualifiedTable + "." + quote(entry.getKey()) + " IS " + commentLiteral);
                    }
                    conn.commit();
                } catch (SQLException | RuntimeException failure) {
                    conn.rollback();
                    LOG.warn("event=model_column_comment_sync_failed model={} relation={}.{} reason={}",
                        modelSpecId, relation.schemaName(), relation.identifier(), failure.getMessage());
                }
            } catch (SQLException | RuntimeException failure) {
                LOG.warn("event=model_column_comment_connection_failed model={} reason={}",
                    modelSpecId, failure.getMessage());
            }
        }
    }

    private static Map<String, String> commentsByColumn(List<ModelField> fields) {
        Map<String, String> map = new LinkedHashMap<>();
        if (fields == null) return map;
        for (ModelField field : fields) {
            if (field.name() == null) continue;
            String display = field.displayName() == null ? "" : field.displayName().trim();
            map.put(field.name(), display.isEmpty() ? null : display);
        }
        return map;
    }

    private static boolean isSafeIdentifier(String value) {
        return value != null && !value.isBlank() && !value.contains("\0");
    }

    private static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    private record DeployedRelation(UUID dataSourceId, String databaseName, String schemaName, String identifier, String actualType) {}
}
