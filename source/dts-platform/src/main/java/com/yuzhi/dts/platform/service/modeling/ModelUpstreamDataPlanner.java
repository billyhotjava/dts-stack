package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Budget;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.UpstreamInput;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Pin;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Relation;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Checks a dbt transaction's data marker against the platform's own per-model success evidence. */
@Service
public class ModelUpstreamDataPlanner {
    private final OperationalModelDependencies dependencies;
    private final DbtTargetConnectionFactory targets;
    private final ModelRunPlanEstimator estimates;
    public ModelUpstreamDataPlanner(OperationalModelDependencies dependencies,DbtTargetConnectionFactory targets,ModelRunPlanEstimator estimates) {
        this.dependencies=dependencies;this.targets=targets;this.estimates=estimates;
    }

    public List<UpstreamInput> plan(String tenant,UUID plan,UUID binding,String environment,List<Pin> requested,Budget budget) {
        if(requested.isEmpty()) return List.of();
        var relations=dependencies.forBinding(tenant,plan,binding,requested);
        return estimate(tenant,environment,relations,budget);
    }

    public List<UpstreamInput> preview(String tenant,UUID plan,String environment,List<Pin> requested,Budget budget) {
        if(requested.isEmpty()) return List.of();
        return estimate(tenant,environment,dependencies.forPreview(tenant,plan,environment,requested),budget);
    }

    private List<UpstreamInput> estimate(String tenant,String environment,List<Relation> relations,Budget budget) {
        var target=targets.resolveRuntimeTarget();
        long deadline=System.nanoTime()+Math.min(15,budget.timeoutSeconds())*1000000000L;
        try(var connection=targets.open(target)) {
            connection.setReadOnly(true);connection.setAutoCommit(false);connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            try {
                requireControlTable(connection,deadline);
                var result=new ArrayList<UpstreamInput>();long total=0;
                for(var relation:relations) {
                    var receipt=read(connection,tenant,environment,relation,deadline);
                    long estimated;
                    try(var statement=connection.prepareStatement("explain (format json,analyze false,costs true) select * from "
                        +ModelRunPlanSqlCompiler.quote(relation.schemaName())+"."+ModelRunPlanSqlCompiler.quote(relation.identifier()))) {
                        statement.setQueryTimeout(remaining(deadline));
                        try(var rows=statement.executeQuery()) {
                            if(!rows.next()) throw unavailable("外部上游缺少可用的输入规模估算");
                            var estimate=estimates.decode("UPSTREAM",relation.pin().modelSpecId(),rows.getString(1));
                            if(estimate.totalCost().compareTo(budget.maxEstimatedCost())>0) throw unavailable("外部上游查询成本超过预算");
                            estimated=estimate.outputRows();
                        }
                    }
                    if(estimated>budget.maxInputRows()-total) throw unavailable("外部上游估算行数超过输入预算");
                    total+=estimated;
                    result.add(new UpstreamInput(receipt.pin(),receipt.dataRunGroupId(),receipt.receiptChecksum(),receipt.databaseName(),
                        receipt.schemaName(),receipt.identifier(),estimated,receipt.committedAt()));
                }
                return List.copyOf(result);
            } finally { connection.rollback(); }
        } catch(SQLException failure) { throw translated(failure); }
    }

    public void requireCurrent(String tenant,UUID plan,UUID binding,String environment,String targetKey,List<UpstreamInput> expected) {
        if(expected.isEmpty()) return;
        var pins=expected.stream().map(UpstreamInput::pin).toList();
        var relations=binding==null ? dependencies.forPreview(tenant,plan,environment,pins) : dependencies.forBinding(tenant,plan,binding,pins);
        long deadline=System.nanoTime()+15000000000L;
        try(var connection=targets.open(targets.resolveRuntimeTarget())) {
            connection.setReadOnly(true);connection.setAutoCommit(false);connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            try {
                requireControlTable(connection,deadline);
                for(var relation:relations) {
                    if(!targetKey.equals(relation.executionTargetKey())) throw unavailable("外部上游运行目标已变化");
                    var receipt=read(connection,tenant,environment,relation,deadline);
                    var pin=expected.stream().filter(value -> value.pin().modelSpecId().equals(relation.pin().modelSpecId())).findFirst().orElseThrow();
                    if(!receipt.dataRunGroupId().equals(pin.dataRunGroupId()) || !receipt.receiptChecksum().equals(pin.receiptChecksum())
                        || !receipt.committedAt().equals(pin.committedAt()) || !receipt.databaseName().equals(pin.databaseName())
                        || !receipt.schemaName().equals(pin.schemaName()) || !receipt.identifier().equals(pin.identifier())) {
                        throw unavailable("外部上游已产生另一轮数据结果，请重新计划");
                    }
                }
            } finally { connection.rollback(); }
        } catch(SQLException failure) { throw translated(failure); }
    }

    private static void requireControlTable(Connection connection,long deadline) throws SQLException {
        try(var statement=connection.prepareStatement("select to_regclass('__dts_control.model_data_receipt') is not null")) {
            statement.setQueryTimeout(Math.min(5,remaining(deadline)));
            try(var rows=statement.executeQuery()) {
                if(!rows.next() || !rows.getBoolean(1)) throw unavailable("该上游尚无事务内的数据版本记录，请先通过受控运行生成数据");
            }
        }
    }

    /** Acquire relation locks before the first snapshot query, then compare markers inside that same snapshot. */
    public void verifyPreviewSnapshot(Connection connection,String tenant,String environment,String targetKey,List<UpstreamInput> inputs,long deadline,
        java.util.function.BooleanSupplier cancelled)
        throws SQLException {
        if(inputs.isEmpty()) return;
        String relations=inputs.stream().map(input -> ModelRunPlanSqlCompiler.quote(input.schemaName())+"."
            +ModelRunPlanSqlCompiler.quote(input.identifier())).distinct().sorted().collect(java.util.stream.Collectors.joining(","));
        try(var lock=connection.createStatement()) {
            lock.setQueryTimeout(Math.min(5,remaining(deadline)));
            lock.execute("lock table "+relations+" in access share mode");
        }
        requireControlTable(connection,deadline);
        for(var input:inputs) {
            if(cancelled.getAsBoolean()) return;
            var expected=new Relation(input.pin(),targetKey,"postgres",input.databaseName(),input.schemaName(),input.identifier(),true,
                input.dataRunGroupId(),input.committedAt());
            var current=read(connection,tenant,environment,expected,deadline);
            if(!input.receiptChecksum().equals(current.receiptChecksum()) || !input.committedAt().equals(current.committedAt())) {
                throw unavailable("上游数据版本在取样前已变化，请重新发起预览");
            }
        }
    }

    private static UpstreamInput read(Connection connection,String tenant,String environment,Relation expected,long deadline) throws SQLException {
        if(!Objects.equals(connection.getCatalog(),expected.databaseName())) throw unavailable("外部上游不属于当前运行数据库");
        try(var statement=connection.prepareStatement("""
            select model_revision,model_checksum,implementation_revision,implementation_checksum,dbt_unique_id,
                   run_group_id,plan_checksum,database_name,schema_name,identifier,committed_at
            from __dts_control.model_data_receipt where tenant_id=? and environment=? and execution_target_key=? and model_spec_id=?
            """)) {
            statement.setQueryTimeout(Math.min(5,remaining(deadline)));
            statement.setString(1,tenant);statement.setString(2,environment);statement.setString(3,expected.executionTargetKey());
            statement.setObject(4,expected.pin().modelSpecId());
            try(var row=statement.executeQuery()) {
                if(!row.next()) throw unavailable("外部上游没有可固定的数据版本；旧物理表不会被自动当作已验证数据");
                var pin=new Pin(expected.pin().modelSpecId(),row.getInt(1),row.getString(2),row.getInt(3),row.getString(4),row.getString(5));
                UUID group=row.getObject(6,UUID.class);String checksum=row.getString(7),database=row.getString(8),schema=row.getString(9),table=row.getString(10);
                Timestamp committed=row.getTimestamp(11);
                if(!expected.pin().equals(pin) || !Objects.equals(expected.dataRunGroupId(),group) || checksum==null || !checksum.matches("[0-9a-f]{64}")
                    || !Objects.equals(expected.databaseName(),database) || !Objects.equals(expected.schemaName(),schema)
                    || !Objects.equals(expected.identifier(),table) || committed==null || row.next()) throw unavailable("外部上游的数据版本与当前已验证结果不一致");
                return new UpstreamInput(pin,group,checksum,database,schema,table,0,committed.toInstant());
            }
        }
    }
    private static int remaining(long deadline) {
        long nanos=deadline-System.nanoTime();
        if(nanos<=0) throw unavailable("核对外部上游数据版本超时");
        return (int)Math.max(1,(nanos+999999999L)/1000000000L);
    }
    private static ModelSpecException unavailable(String message) {
        return new ModelSpecException("MODEL_RUN_UPSTREAM_DATA_VERSION_REQUIRED",message,ModelSpecException.Kind.CONFLICT);
    }
    private static ModelSpecException translated(SQLException failure) {
        var translated=unavailable("无法读取外部上游的数据版本，请检查目标权限和运行状态");translated.initCause(failure);return translated;
    }
}
