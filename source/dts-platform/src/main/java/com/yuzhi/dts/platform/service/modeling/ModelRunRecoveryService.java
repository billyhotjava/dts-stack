package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository.StopRecovery;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import com.yuzhi.dts.platform.service.etl.DbtDagService;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Durable stop requests use the existing dispatch row and never create another business run. */
@Service
public class ModelRunRecoveryService {
    private static final Logger LOG=LoggerFactory.getLogger(ModelRunRecoveryService.class);
    private final PlanOperationalRunRepository runs;
    private final ModelRunPlanRepository plans;
    private final DbtDagService dags;
    private final AirflowClient airflow;

    public ModelRunRecoveryService(PlanOperationalRunRepository runs,ModelRunPlanRepository plans,DbtDagService dags,AirflowClient airflow) {
        this.runs=runs;
        this.plans=plans;
        this.dags=dags;
        this.airflow=airflow;
    }

    @Scheduled(fixedDelayString="${dts.modeling.stop-recovery-delay-ms:5000}")
    public void dispatchPending() {
        var request=runs.claimStopRecovery(Instant.now());
        if (request.isEmpty()) return;
        var work=request.orElseThrow();
        try {
            submit(work);
        } catch (RuntimeException failed) {
            // Task boundary: preserve an unconfirmed delivery; the same request has one deterministic DagRun id.
            LOG.warn("event=model_stop_recovery_submission_unknown run_group={} request={} error_type={}",
                work.groupId(),work.requestId(),failed.getClass().getSimpleName());
        }
    }

    private void submit(StopRecovery request) {
        if (runs.completion(request.groupId()).isPresent()) {
            runs.recoverySubmitted(request.groupId(),request.requestId());
            return;
        }
        String dag=dags.ensureOperationalRecoveryDag();
        if (airflow.getDag(dag).isEmpty()) return; // Waiting for DAG discovery is not a failed execution.
        String run="dts_recover_"+request.groupId().toString().replace("-", "")+"_"+request.requestId().toString().replace("-", "");
        if (airflow.getDagRun(dag,run).isPresent() || airflow.triggerDag(dag,Map.of("dag_run_id",run,
            "conf",Map.of("pipelineRunGroupId",request.groupId().toString(),"recoveryRequestId",request.requestId().toString()))).isPresent()) {
            runs.recoverySubmitted(request.groupId(),request.requestId());
        }
    }

    public RecoveryContext context(UUID group,UUID request) {
        if (!runs.isRecoveryRequest(group,request)) throw new PlanExecutionException(
            "MODEL_RUN_RECOVERY_REQUEST_CHANGED","停止恢复请求不存在或已被新请求替换",PlanExecutionException.Kind.CONFLICT);
        var completed=runs.completion(group);
        if (completed.isPresent()) return new RecoveryContext(group,completed.orElseThrow().status(),null,null,null,false);
        var scope=runs.loadEvidenceScope(group);
        var plan=plans.findByGroup(group).orElseThrow(() -> new PlanExecutionException(
            "MODEL_RUN_PLAN_REQUIRED","该运行没有固定的受控计划",PlanExecutionException.Kind.CONFLICT));
        return new RecoveryContext(group,"UNKNOWN",scope.profileLeaseId(),scope.projectBundleChecksum(),
            plan.request().mode().name(),runs.control(group).cancelRequested());
    }

    public record RecoveryContext(UUID pipelineRunGroupId,String status,UUID profileLeaseId,
        String projectBundleChecksum,String mode,boolean cancelRequested) {}
}
