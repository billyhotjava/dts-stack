package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository.EvidenceEntry;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository.EvidenceScope;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.modeling.PhysicalRelationInspector.ExpectedRelationType;
import com.yuzhi.dts.platform.service.modeling.PhysicalRelationInspector.RelationLocator;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** A missing run_results.json cannot erase a model's transactionally committed data marker. */
@Service
public class ModelCommittedOutputRecovery {
    private final ModelRunPlanRepository plans;
    private final DbtTargetConnectionFactory targets;

    public ModelCommittedOutputRecovery(ModelRunPlanRepository plans,DbtTargetConnectionFactory targets) {
        this.plans=plans;
        this.targets=targets;
    }

    public List<CommittedOutput> find(EvidenceScope scope) {
        var stored=plans.findByGroup(scope.pipelineRunGroupId());
        if (stored.isEmpty() || stored.orElseThrow().request().mode()==ModelRunPlanContract.Mode.TRIAL) return List.of();
        var plan=stored.orElseThrow();
        var target=targets.resolveRuntimeTarget();
        require(plan.target().dataSourceId().equals(target.dataSourceId())
            && plan.target().credentialVersionRef().equals(target.credentialVersionRef())
            && scope.credentialVersionRef().equals(target.credentialVersionRef()));
        Map<UUID,EvidenceEntry> expected=scope.entries().stream().collect(Collectors.toMap(EvidenceEntry::modelSpecId,value -> value));
        try (var connection=targets.open(target)) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            try {
                require(Objects.equals(connection.getCatalog(),plan.target().database()));
                try (var exists=connection.prepareStatement("select to_regclass('__dts_control.model_data_receipt') is not null")) {
                    exists.setQueryTimeout(5);
                    try (var rows=exists.executeQuery()) {
                        require(rows.next());
                        if (!rows.getBoolean(1)) return List.of();
                    }
                }
                try (var statement=connection.prepareStatement("""
                    select model_spec_id,model_revision,model_checksum,implementation_revision,implementation_checksum,
                           dbt_unique_id,invocation_id,database_name,schema_name,identifier,committed_at
                      from __dts_control.model_data_receipt
                     where tenant_id=? and environment=? and execution_target_key=? and run_group_id=? and plan_checksum=?
                     order by model_spec_id limit 101
                    """)) {
                    statement.setQueryTimeout(5);
                    statement.setString(1,scope.tenantId());
                    statement.setString(2,plan.environment());
                    statement.setString(3,scope.executionTargetKey());
                    statement.setObject(4,scope.pipelineRunGroupId());
                    statement.setString(5,plan.checksum());
                    var result=new ArrayList<CommittedOutput>();
                    var seen=new HashSet<UUID>();
                    try (var rows=statement.executeQuery()) {
                        while (rows.next()) {
                            UUID model=rows.getObject("model_spec_id",UUID.class);
                            var entry=expected.get(model);
                            require(entry!=null && seen.add(model) && result.size()<100);
                            UUID invocation=rows.getObject("invocation_id",UUID.class);
                            var committed=rows.getTimestamp("committed_at");
                            require(invocation!=null && committed!=null && !committed.toInstant().isAfter(Instant.now().plusSeconds(30))
                                && rows.getInt("model_revision")==entry.modelRevision()
                                && entry.modelChecksum().equals(rows.getString("model_checksum"))
                                && rows.getInt("implementation_revision")==entry.implementationRevision()
                                && entry.implementationChecksum().equals(rows.getString("implementation_checksum"))
                                && entry.dbtUniqueId().equals(rows.getString("dbt_unique_id"))
                                && entry.targetIdentifier().equals(rows.getString("identifier"))
                                && Objects.equals(connection.getCatalog(),rows.getString("database_name"))
                                && !entry.expectedColumns().isEmpty());
                            var locator=new RelationLocator(rows.getString("database_name"),rows.getString("schema_name"),
                                rows.getString("identifier"),ExpectedRelationType.TABLE,entry.expectedColumns(),Map.of());
                            result.add(new CommittedOutput(entry,invocation,locator));
                        }
                    }
                    return List.copyOf(result);
                }
            } finally {
                connection.rollback();
            }
        } catch (SQLException failed) {
            var translated=unknown();
            translated.initCause(failed);
            throw translated;
        }
    }

    public record CommittedOutput(EvidenceEntry entry,UUID invocationId,RelationLocator locator) {}

    private static void require(boolean valid) {
        if (!valid) throw unknown();
    }

    private static PlanExecutionException unknown() {
        return new PlanExecutionException("MODEL_RUN_COMMIT_STATE_UNKNOWN","无法确认本次运行已提交的数据结果，保留运行占用等待恢复",PlanExecutionException.Kind.CONFLICT);
    }
}
