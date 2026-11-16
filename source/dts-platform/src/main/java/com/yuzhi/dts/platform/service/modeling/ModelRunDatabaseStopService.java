package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository.EvidenceScope;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Process-group stop and database stop are independent; an expired tmpfs profile cannot prove either. */
@Service
public class ModelRunDatabaseStopService {
    private final ModelRunPlanRepository plans;
    private final DbtTargetConnectionFactory targets;

    public ModelRunDatabaseStopService(ModelRunPlanRepository plans,DbtTargetConnectionFactory targets) {
        this.plans=plans;
        this.targets=targets;
    }

    public void confirm(EvidenceScope scope,UUID stoppedLeaseId) {
        var stored=plans.findByGroup(scope.pipelineRunGroupId());
        if (stored.isEmpty()) return;
        require(scope.profileLeaseId().equals(stoppedLeaseId));
        var plan=stored.orElseThrow();
        var target=targets.resolveRuntimeTarget();
        require(plan.target().dataSourceId().equals(target.dataSourceId())
            && plan.target().credentialVersionRef().equals(target.credentialVersionRef())
            && scope.credentialVersionRef().equals(target.credentialVersionRef()));
        String application="dts_model_"+scope.profileLeaseId().toString().replace("-", "");
        try (var connection=targets.open(target)) {
            connection.setAutoCommit(true);
            require(Objects.equals(connection.getCatalog(),plan.target().database()));
            try (var terminate=connection.prepareStatement("""
                select pg_terminate_backend(pid) from pg_stat_activity
                 where application_name=? and datname=current_database() and usename=current_user and pid<>pg_backend_pid()
                """)) {
                terminate.setQueryTimeout(5);
                terminate.setString(1,application);
                try (var rows=terminate.executeQuery()) {
                    // A backend can disappear between selection and termination; the subsequent poll is authoritative.
                    while (rows.next()) rows.getBoolean(1);
                }
            }
            long deadline=System.nanoTime()+5_000_000_000L;
            try (var active=connection.prepareStatement("""
                select exists(select 1 from pg_stat_activity where application_name=?
                 and datname=current_database() and usename=current_user and pid<>pg_backend_pid())
                """)) {
                active.setQueryTimeout(2);
                active.setString(1,application);
                while (true) {
                    try (var rows=active.executeQuery()) {
                        require(rows.next());
                        if (!rows.getBoolean(1)) break;
                    }
                    require(System.nanoTime()<deadline);
                    Thread.sleep(50);
                }
            }
            if (plan.request().mode()!=ModelRunPlanContract.Mode.TRIAL) {
                String schema="__dts_plan_"+plan.id().toString().replace("-", "");
                try (var owned=connection.prepareStatement("""
                    select nspowner=(select oid from pg_roles where rolname=current_user)
                      from pg_namespace where nspname=?
                    """)) {
                    owned.setQueryTimeout(5);
                    owned.setString(1,schema);
                    try (var rows=owned.executeQuery()) {
                        if (rows.next()) require(rows.getBoolean(1));
                    }
                }
                try (var drop=connection.createStatement()) {
                    drop.setQueryTimeout(5);
                    drop.execute("drop schema if exists "+ModelRunPlanSqlCompiler.quote(schema)+" cascade");
                }
            }
        } catch (SQLException failed) {
            throw unknown(failed);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unknown(interrupted);
        }
    }

    private static void require(boolean valid) {
        if (!valid) throw unknown(null);
    }

    private static PlanExecutionException unknown(Exception cause) {
        var result=new PlanExecutionException("DBT_MANAGED_STOP_UNCONFIRMED","尚未确认本次数据库执行停止，保留运行占用等待恢复",PlanExecutionException.Kind.CONFLICT);
        if (cause!=null) result.initCause(cause);
        return result;
    }
}
