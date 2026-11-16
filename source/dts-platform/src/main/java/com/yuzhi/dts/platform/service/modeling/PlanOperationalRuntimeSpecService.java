package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository.RuntimeRecord;
import com.yuzhi.dts.platform.service.etl.DbtRuntimeProfileException;
import com.yuzhi.dts.platform.service.etl.DbtRuntimeProfileLeaseService;
import com.yuzhi.dts.platform.service.etl.DbtRuntimeProfileLeaseService.LeaseRequest;
import com.yuzhi.dts.platform.service.etl.DbtRuntimeProfileLeaseService.LeaseView;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationRuntimeSpecService.RuntimeSpecView;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException.Kind;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Consumes a binding-owned runtime token without exposing paths or credentials. */
@Service
public class PlanOperationalRuntimeSpecService {

    @Autowired
    private com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository planDocuments;

    private final PlanOperationalRunRepository runs;
    private final ModelRuntimeSpecTokenCodec tokens;
    private final DbtRuntimeProfileLeaseService leases;
    private final Clock clock;
    private final ModelMaterializationProperties properties;

    @Autowired
    public PlanOperationalRuntimeSpecService(
        PlanOperationalRunRepository runs,
        ModelRuntimeSpecTokenCodec tokens,
        DbtRuntimeProfileLeaseService leases,
        ModelMaterializationProperties properties
    ) {
        this(runs, tokens, leases, properties, Clock.systemUTC());
    }

    PlanOperationalRuntimeSpecService(
        PlanOperationalRunRepository runs,
        ModelRuntimeSpecTokenCodec tokens,
        DbtRuntimeProfileLeaseService leases,
        ModelMaterializationProperties properties,
        Clock clock
    ) {
        this.runs = Objects.requireNonNull(runs, "runs is required");
        this.tokens = Objects.requireNonNull(tokens, "tokens is required");
        this.leases = Objects.requireNonNull(leases, "leases is required");
        this.clock = Objects.requireNonNull(clock, "clock is required");
        this.properties = Objects.requireNonNull(properties, "properties is required");
    }

    @Transactional
    public RuntimeSpecView consume(String suppliedToken) {
        String digest;
        try {
            digest = tokens.tokenDigest(suppliedToken);
        } catch (RuntimeException invalid) {
            throw failure(
                "MODEL_RUNTIME_SPEC_TOKEN_INVALID",
                "Runtime spec token is invalid",
                Kind.FORBIDDEN
            );
        }
        RuntimeRecord runtime = runs
            .lockRuntimeSpec(digest)
            .orElseThrow(() ->
                failure(
                    "MODEL_RUNTIME_SPEC_TOKEN_INVALID",
                    "Runtime spec token is invalid",
                    Kind.FORBIDDEN
                )
            );
        if (
            !tokens.matches(
                runtime.groupId(),
                suppliedToken,
                runtime.runtimeTokenDigest()
            )
        ) {
            throw failure(
                "MODEL_RUNTIME_SPEC_TOKEN_INVALID",
                "Runtime spec token is invalid",
                Kind.FORBIDDEN
            );
        }
        Instant now = clock.instant();
        if (
            runtime.runtimeTokenExpiresAt() == null ||
            !now.isBefore(runtime.runtimeTokenExpiresAt())
        ) {
            throw failure(
                "MODEL_RUNTIME_SPEC_TOKEN_EXPIRED",
                "Runtime spec token has expired",
                Kind.CONFLICT
            );
        }
        requireRuntime(runtime);
        ModelExecutionBudget budget = properties.executionBudget();
        var plan=planDocuments.findByGroup(runtime.groupId()).orElse(null);
        if(plan!=null) {
            if(!now.isBefore(plan.expiresAt())) throw failure("MODEL_RUN_PLAN_EXPIRED","运行计划已过期，请重新计划",Kind.CONFLICT);
            var requested=plan.request().budget();
            if(requested.timeoutSeconds()>budget.timeoutSeconds() || requested.threads()>budget.threads()) {
                throw failure("MODEL_RUN_PLAN_BUDGET_CHANGED","执行器资源上限已变化，请重新计划",Kind.CONFLICT);
            }
            budget=new ModelExecutionBudget(requested.timeoutSeconds(),requested.threads());
        }
        LeaseView lease;
        boolean issuedNow = runtime.profileLeaseId() == null;
        try {
            lease = issuedNow
                ? leases.issue(
                    new LeaseRequest(
                        runtime.tenantId(),
                        runtime.pipelineRunId(),
                        runtime.airflowRunId(),
                        runtime.environment(),
                        runtime.executionTargetKey()
                    )
                )
                : leases.viewActive(runtime.profileLeaseId());
        } catch (DbtRuntimeProfileException unavailable) {
            throw failure(
                unavailable.code() == null || unavailable.code().isBlank()
                    ? "DBT_EXECUTION_TARGET_SECRET_UNAVAILABLE"
                    : unavailable.code(),
                unavailable.getMessage(),
                Kind.UNAVAILABLE
            );
        }
        if(plan!=null && !plan.target().credentialVersionRef().equals(lease.credentialVersionRef())) {
            var changed=failure("MODEL_RUN_PLAN_TARGET_CHANGED","执行目标或凭据版本已变化，请重新计划",Kind.CONFLICT);
            if(issuedNow) {
                try { leases.release(lease.profileLeaseId()); }
                catch(RuntimeException cleanup) { changed.addSuppressed(cleanup); }
            }
            throw changed;
        }
        if (issuedNow) {
            if (
                !runs.attachRuntimeLease(
                    runtime.groupId(),
                    lease.profileLeaseId(),
                    now
                )
            ) {
                leases.release(lease.profileLeaseId());
                throw failure(
                    "MODEL_RUNTIME_SPEC_CONCURRENT_CONSUME",
                    "Runtime spec could not be consumed",
                    Kind.CONFLICT
                );
            }
        }
        RuntimeSpecView view=new RuntimeSpecView(
            runtime.groupId(),
            "OPERATIONAL_RUN",
            runtime.projectBundleChecksum(),
            runtime.selector(),
            lease.targetName(),
            lease.profileLeaseId(),
            lease.expiresAt(),
            lease.credentialVersionRef()
        ).withDbtCommand("run").withExecutionBudget(budget);
        if(plan!=null) view=view.withExecutionPlan(ModelRunPlanArtifacts.reference(plan))
            .withDbtCommand("run");
        return view;
    }

    private static void requireRuntime(RuntimeRecord runtime) {
        if (
            runtime.pipelineRunId() == null ||
            runtime.projectBundleChecksum() == null ||
            !runtime
                .projectBundleChecksum()
                .matches("^[0-9a-f]{64}$") ||
            runtime.selector() == null ||
            runtime.selector().isBlank()
        ) {
            throw failure(
                "MODEL_RUNTIME_SPEC_INCOMPLETE",
                "Runtime spec is incomplete",
                Kind.CONFLICT
            );
        }
    }

    private static PlanExecutionException failure(
        String code,
        String message,
        Kind kind
    ) {
        return new PlanExecutionException(code, message, kind);
    }
}
