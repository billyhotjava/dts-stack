package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Only local metadata is locked here; source HTTP, SQL estimation, filesystem and Airflow stay outside. */
@Service
public class ModelRunPlanAdmission {
    private final ModelRunPlanRepository plans;
    private final PlanOperationalRunRepository runs;
    public ModelRunPlanAdmission(ModelRunPlanRepository plans,PlanOperationalRunRepository runs) { this.plans=plans;this.runs=runs; }

    @Transactional
    public PlanOperationalRunRepository.OpenedRun consume(String tenant,ModelRunPlanContract.View expected,
        String targetName,Instant now) {
        var locked=plans.lock(tenant,expected.planId(),expected.id());
        if(!locked.checksum().equals(expected.checksum()) || (locked.consumedRunGroupId()==null && !now.isBefore(locked.expiresAt()))) {
            throw stale();
        }
        String dagRun="dts_plan_"+expected.bindingId().toString().replace("-", "")+"_bounded_"+expected.id().toString().replace("-", "");
        var selection=locked.request().selectedModelSpecIds();
        var opened=selection.isEmpty()
            ? runs.open(tenant,expected.planId(),expected.bindingId(),dagRun,"MANUAL",null,targetName,null,now)
            : runs.open(tenant,expected.planId(),expected.bindingId(),dagRun,"MANUAL",null,targetName,null,now,selection);
        if(locked.consumedRunGroupId()==null) {
            ModelRunPlanService.requireScope(expected,plans.scope(tenant,expected.planId(),expected.bindingId()));
            if (expected.request().mode()!=ModelRunPlanContract.Mode.TRIAL) runs.claimOutputs(opened.pipelineRunGroupId(),expected.target());
            if(!plans.consume(tenant,expected.id(),expected.checksum(),opened.pipelineRunGroupId(),now)) throw stale();
        } else if(!locked.consumedRunGroupId().equals(opened.pipelineRunGroupId())) throw stale();
        return opened;
    }
    private static ModelSpecException stale() {
        return new ModelSpecException("MODEL_RUN_PLAN_STALE","运行计划已变化、过期或被其他运行消费",ModelSpecException.Kind.CONFLICT);
    }

    @Transactional
    public void consumeScheduled(String tenant,ModelRunPlanContract.View expected,java.util.UUID group,Instant now) {
        var locked=plans.lock(tenant,expected.planId(),expected.id());
        if(!locked.checksum().equals(expected.checksum()) || (locked.consumedRunGroupId()==null && !now.isBefore(locked.expiresAt()))) throw stale();
        if (locked.consumedRunGroupId() != null) {
            if (!locked.consumedRunGroupId().equals(group)) throw stale();
            return;
        }
        ModelRunPlanService.requireScope(expected,plans.scope(tenant,expected.planId(),expected.bindingId()));
        if (expected.request().mode()!=ModelRunPlanContract.Mode.TRIAL) runs.claimOutputs(group,expected.target());
        if(!plans.consume(tenant,expected.id(),expected.checksum(),group,now)) throw stale();
    }
}
