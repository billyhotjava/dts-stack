package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository;
import com.yuzhi.dts.platform.service.etl.DbtRuntimeTargetException;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory.RuntimeTarget;
import com.yuzhi.dts.platform.service.modeling.ModelRecomputeInputEvidence.Comparison;
import com.yuzhi.dts.platform.service.modeling.ModelRecomputeInputEvidence.Status;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.UpstreamInput;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.View;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Pin;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Relation;
import java.sql.SQLException;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/** Read-only comparison of previously consumed external upstream receipts. */
@Service
public class ModelRecomputeUpstreamEvidence {

    private static final int MAX_MODELS = 100;
    private static final String RECEIPT_UNAVAILABLE = "当前无法核对外部上游的数据回执";

    private final ModelingSourceScopeGuard access;
    private final ModelMaterializationSourceSnapshotRepository snapshots;
    private final DbtTargetConnectionFactory targets;
    private final ModelMaterializationProperties properties;

    public ModelRecomputeUpstreamEvidence(ModelingSourceScopeGuard access, ModelMaterializationSourceSnapshotRepository snapshots,
        DbtTargetConnectionFactory targets, ModelMaterializationProperties properties) {
        this.access = access;
        this.snapshots = snapshots;
        this.targets = targets;
        this.properties = properties;
    }

    public Map<UpstreamInput, Comparison> compareByUpstream(String tenant, UUID planId, UUID bindingId, String environment,
        String targetKey, Collection<View> previousPlans) {
        Map<UpstreamInput, Comparison> result = new LinkedHashMap<>();
        for (var plan : previousPlans) {
            if (plan.upstreams() == null) continue;
            for (var upstream : plan.upstreams()) {
                if (upstream != null) result.put(upstream, unknown(RECEIPT_UNAVAILABLE));
            }
        }
        if (result.isEmpty() || !Objects.equals(properties.getExecutionTargetKey(), targetKey)
            || !"postgres".equalsIgnoreCase(properties.getAdapter())) return Map.copyOf(result);

        Set<UpstreamInput> eligible = new HashSet<>();
        Set<UpstreamInput> mismatched = new HashSet<>();
        RuntimeTarget target;
        try {
            target = targets.resolveRuntimeTarget();
        } catch (DbtRuntimeTargetException unavailable) {
            result.replaceAll((upstream, evidence) -> unknown("当前任务的运行数仓配置无法核对"));
            return Map.copyOf(result);
        }
        for (var plan : previousPlans) {
            if (plan.upstreams() == null) continue;
            boolean matching = sameScope(plan, planId, bindingId, environment, targetKey) && sameTarget(plan, target);
            for (var upstream : plan.upstreams()) {
                if (upstream == null) continue;
                if (matching && completeReceipt(upstream) && target.database().equals(upstream.databaseName())) eligible.add(upstream);
                else mismatched.add(upstream);
            }
        }
        for (var upstream : mismatched) {
            result.put(upstream, unknown(upstream.confirmedTable() == null ? "历史上游的数据回执或运行目标无法核对"
                : "上游只有已确认的表结构，缺少可核对的数据回执"));
        }
        eligible.removeAll(mismatched);
        var ids = eligible.stream().map(upstream -> upstream.pin().modelSpecId()).distinct().sorted().limit(MAX_MODELS + 1L).toList();
        if (ids.isEmpty()) return Map.copyOf(result);
        if (ids.size() > MAX_MODELS) {
            eligible.forEach(upstream -> result.put(upstream, unknown("预览读取达到上限，外部上游的数据回执尚未核对")));
            return Map.copyOf(result);
        }

        List<Relation> relations;
        try {
            access.requireModels(tenant, planId, ids);
            relations = snapshots.findBindingDependencyRelations(tenant, bindingId, ids);
        } catch (ModelSpecException denied) {
            eligible.forEach(upstream -> result.put(upstream, unknown("当前无法核对外部上游的数据访问权限")));
            return Map.copyOf(result);
        } catch (DataAccessException unavailable) {
            return Map.copyOf(result);
        }
        Map<UUID, Relation> verified = new HashMap<>();
        for (var relation : relations) {
            if (relation.available() && relation.confirmedTable() == null && relation.dataRunGroupId() != null && relation.observedAt() != null
                && targetKey.equals(relation.executionTargetKey()) && "postgres".equalsIgnoreCase(relation.adapter())) {
                verified.put(relation.pin().modelSpecId(), relation);
            }
        }
        var comparable = eligible.stream().filter(upstream -> matchesRelation(upstream, verified.get(upstream.pin().modelSpecId()))).toList();
        if (comparable.isEmpty()) return Map.copyOf(result);

        Map<UUID, UpstreamInput> current;
        try {
            current = readCommitted(target, tenant, environment, targetKey,
                comparable.stream().map(upstream -> upstream.pin().modelSpecId()).distinct().sorted().toList());
        } catch (SQLException unavailable) {
            return Map.copyOf(result);
        }
        for (var upstream : comparable) {
            UUID model = upstream.pin().modelSpecId();
            var receipt = current.get(model);
            if (receipt == null || !matchesRelation(receipt, verified.get(model))
                || !verified.get(model).dataRunGroupId().equals(receipt.dataRunGroupId())) continue;
            if (upstream.dataRunGroupId().equals(receipt.dataRunGroupId()) && upstream.receiptChecksum().equals(receipt.receiptChecksum())
                && upstream.committedAt().equals(receipt.committedAt())) {
                result.put(upstream, new Comparison(Status.MATCH, "外部上游的数据回执与上次成功运行一致"));
            } else if (!upstream.dataRunGroupId().equals(receipt.dataRunGroupId()) && !upstream.receiptChecksum().equals(receipt.receiptChecksum())
                && receipt.committedAt().isAfter(upstream.committedAt())) {
                result.put(upstream, new Comparison(Status.CHANGED, "外部上游已有较新的已提交结果"));
            }
        }
        return Map.copyOf(result);
    }

    private Map<UUID, UpstreamInput> readCommitted(RuntimeTarget target, String tenant, String environment, String targetKey, List<UUID> ids)
        throws SQLException {
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        Map<UUID, UpstreamInput> result = new HashMap<>();
        try (var connection = targets.open(target)) {
            connection.setReadOnly(true);
            connection.setNetworkTimeout(Runnable::run, 5000);
            if (!target.database().equals(connection.getCatalog())) return Map.of();
            try (var statement = connection.prepareStatement("""
                select model_spec_id,model_revision,model_checksum,implementation_revision,implementation_checksum,dbt_unique_id,
                       run_group_id,plan_checksum,database_name,schema_name,identifier,committed_at
                  from __dts_control.model_data_receipt
                 where tenant_id=? and environment=? and execution_target_key=? and model_spec_id in (%s)
                 limit 101
                """.formatted(placeholders))) {
                statement.setQueryTimeout(3);
                statement.setString(1, tenant);
                statement.setString(2, environment);
                statement.setString(3, targetKey);
                for (int index = 0; index < ids.size(); index++) statement.setObject(4 + index, ids.get(index));
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        UUID id = rows.getObject("model_spec_id", UUID.class);
                        var pin = new Pin(id, rows.getInt("model_revision"), rows.getString("model_checksum"),
                            rows.getInt("implementation_revision"), rows.getString("implementation_checksum"), rows.getString("dbt_unique_id"));
                        var committed = rows.getTimestamp("committed_at");
                        var receipt = new UpstreamInput(pin, rows.getObject("run_group_id", UUID.class), rows.getString("plan_checksum"),
                            rows.getString("database_name"), rows.getString("schema_name"), rows.getString("identifier"), 0,
                            committed == null ? null : committed.toInstant());
                        if (!completeReceipt(receipt) || !ids.contains(id) || result.putIfAbsent(id, receipt) != null) return Map.of();
                    }
                }
            }
        }
        return Map.copyOf(result);
    }

    private static boolean sameScope(View plan, UUID planId, UUID bindingId, String environment, String targetKey) {
        return planId.equals(plan.planId()) && bindingId.equals(plan.bindingId()) && environment.equals(plan.environment())
            && targetKey.equals(plan.targetKey());
    }

    private static boolean sameTarget(View previous, RuntimeTarget target) {
        var recorded = previous.target();
        String schema = target.schema() == null || target.schema().isBlank() ? "public" : target.schema();
        return recorded != null && target.database() != null && target.database().equals(recorded.database())
            && Objects.equals(target.dataSourceId(), recorded.dataSourceId()) && schema.equals(recorded.schema())
            && Objects.equals(target.credentialVersionRef(), recorded.credentialVersionRef());
    }

    private static boolean matchesRelation(UpstreamInput receipt, Relation relation) {
        return relation != null && receipt.pin().equals(relation.pin()) && receipt.databaseName().equals(relation.databaseName())
            && receipt.schemaName().equals(relation.schemaName()) && receipt.identifier().equals(relation.identifier());
    }

    private static boolean completeReceipt(UpstreamInput upstream) {
        return upstream.confirmedTable() == null && upstream.pin() != null && upstream.pin().modelSpecId() != null
            && upstream.dataRunGroupId() != null && upstream.receiptChecksum() != null && upstream.receiptChecksum().matches("[0-9a-f]{64}")
            && upstream.committedAt() != null && upstream.databaseName() != null && upstream.schemaName() != null && upstream.identifier() != null;
    }

    private static Comparison unknown(String reason) {
        return new Comparison(Status.UNKNOWN, reason);
    }
}
