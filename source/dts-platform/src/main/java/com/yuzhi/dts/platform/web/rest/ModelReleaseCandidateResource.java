package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateApplicationService;
import com.yuzhi.dts.platform.service.modeling.CandidateQualityRuleContextService;
import com.yuzhi.dts.platform.service.modeling.CandidateQualityRuleContextService.CandidateQualityContextView;
import com.yuzhi.dts.platform.service.modeling.CandidateGovernanceQualityRerunService;
import com.yuzhi.dts.platform.service.modeling.CandidateGovernanceQualityRerunService.RerunResult;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CommandResult;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CreateCandidateCommand;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.ModelMaterializationStatusView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.MaterializationAttemptView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.ReplaceScopeCommand;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.ScopeEntryCommand;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.WorkbenchView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException.Kind;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidatePreflightService.BatchPreflightView;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Strategy;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Strict plan-scoped REST boundary for release-candidate workbench reads and commands. */
@RestController
@RequestMapping("/api/modeling/plans/{planId}/release-candidates")
public class ModelReleaseCandidateResource {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(ModelReleaseCandidateResource.class);

    private static final String RELEASE_DUTY_EXPRESSION =
        "hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_RELEASE_DUTIES)";
    private static final Pattern STRONG_ETAG = Pattern.compile(
        "^\\\"release-candidate:([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}):([1-9][0-9]*)\\\"$"
    );

    private final ModelReleaseCandidateApplicationService service;
    /** Optional so narrow web-slice fixtures of this resource need not provide it; production always has it. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateBuildService builds;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService structureBuilds;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.yuzhi.dts.platform.service.modeling.ModelBuildWaitService buildWaits;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.yuzhi.dts.platform.service.modeling.ModelCheckService checks;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService progress;
    private final CandidateQualityRuleContextService qualityContext;
    private final CandidateGovernanceQualityRerunService governanceQualityReruns;
    private final WarehousePlanActorProvider actorProvider;
    private final String serverTenantId;

    public ModelReleaseCandidateResource(
        ModelReleaseCandidateApplicationService service,
        CandidateQualityRuleContextService qualityContext,
        CandidateGovernanceQualityRerunService governanceQualityReruns,
        WarehousePlanActorProvider actorProvider,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String serverTenantId
    ) {
        this.service = service;
        this.qualityContext = qualityContext;
        this.governanceQualityReruns = governanceQualityReruns;
        this.actorProvider = actorProvider;
        this.serverTenantId = serverTenantId;
    }

    @GetMapping("/workspace")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<WorkbenchView>> workspace(@PathVariable UUID planId) {
        WorkbenchView view = service.workspace(serverTenantId, actorId(), planId);
        ResponseEntity.BodyBuilder response = ResponseEntity.ok();
        if (view.etag() != null) response.eTag(view.etag());
        return response.body(ApiResponses.ok(view));
    }

    @GetMapping("/workspace/scope")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<WorkbenchView>> workspaceForScope(
        @PathVariable UUID planId, @RequestParam String environment, @RequestParam List<UUID> modelSpecIds
    ) {
        WorkbenchView view = service.workspaceForScope(serverTenantId, actorId(), planId, environment, modelSpecIds);
        ResponseEntity.BodyBuilder response = ResponseEntity.ok();
        if (view.etag() != null) response.eTag(view.etag());
        return response.body(ApiResponses.ok(view));
    }

    @GetMapping("/build-workspace")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<WorkbenchView>> buildWorkspace(
        @PathVariable UUID planId, @RequestParam String environment, @RequestParam List<UUID> modelSpecIds
    ) {
        return ResponseEntity.ok(ApiResponses.ok(service.buildWorkspaceForScope(serverTenantId, actorId(), planId, environment, modelSpecIds)));
    }

    @GetMapping("/{candidateId}")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CandidateView>> get(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId
    ) {
        CandidateView candidate = service.get(serverTenantId, actorId(), planId, candidateId);
        return ResponseEntity
            .ok()
            .eTag(ModelReleaseCandidateApplicationService.etag(candidate))
            .body(ApiResponses.ok(candidate));
    }

    /** Exact verified physical outputs and their quality-rule bindings. This read never registers assets. */
    @GetMapping("/{candidateId}/quality-context")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CandidateQualityContextView>> qualityContext(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        CandidateView candidate = service.get(serverTenantId, actorId(), planId, candidateId);
        return ResponseEntity.ok(ApiResponses.ok(qualityContext.context(candidate, activeDept)));
    }

    @GetMapping("/materializations")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<List<ModelMaterializationStatusView>>> materializationStatuses(
        @PathVariable UUID planId,
        @RequestParam List<UUID> modelSpecIds
    ) {
        return ResponseEntity.ok(
            ApiResponses.ok(service.materializationStatuses(serverTenantId, actorId(), planId, modelSpecIds))
        );
    }

    @GetMapping("/{candidateId}/materialization-attempts")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<List<MaterializationAttemptView>>> materializationHistory(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId
    ) {
        return ResponseEntity.ok(
            ApiResponses.ok(service.materializationHistory(serverTenantId, actorId(), planId, candidateId))
        );
    }

    @PostMapping("/preflight")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<BatchPreflightView>> preflight(
        @PathVariable UUID planId,
        @RequestBody(required = false) CreateRequest request
    ) {
        CreateRequest body = requiredRequest(request, "preflight request");
        return ResponseEntity.ok(
            ApiResponses.ok(
                service.preflight(
                    serverTenantId,
                    actorId(),
                    planId,
                    new CreateCandidateCommand(
                        planId,
                        body.environment(),
                        body.entries(),
                        "preflight",
                        body.reason()
                    )
                )
            )
        );
    }

    @PostMapping
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> create(
        @PathVariable UUID planId,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) CreateRequest request
    ) {
        String key = requiredIdempotencyKey(idempotencyKey);
        CreateRequest body = requiredRequest(request, "create request");
        CreateCandidateCommand command = new CreateCandidateCommand(
            planId,
            body.environment(),
            body.entries(),
            key,
            body.reason()
        );
        CommandResult result = body.materializationPlanChecksum() == null
            ? service.create(serverTenantId, actorId(), planId, command)
            : service.create(
                serverTenantId,
                actorId(),
                planId,
                command,
                body.materializationPlanChecksum(),
                body.strategy()
            );
        HttpStatus status = result.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity
            .status(status)
            .location(candidateLocation(planId, result.candidate().id()))
            .eTag(ModelReleaseCandidateApplicationService.etag(result.candidate()))
            .body(ApiResponses.ok(result));
    }

    /** One request per build intent; the Idempotency-Key is kept by the client until the build has started. */
    /** Creates the selected tables without upstream data; it never occupies the plan and is not a release. */
    @PostMapping("/structure-builds")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.StructureBuildResult>> structureBuild(
        @PathVariable UUID planId,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) StructureBuildRequest request
    ) {
        String key = requiredIdempotencyKey(idempotencyKey);
        StructureBuildRequest body = requiredRequest(request, "structure build request");
        if (structureBuilds == null) throw new IllegalStateException("Structure build service is not available");
        return ResponseEntity.ok(ApiResponses.ok(structureBuilds.start(
            serverTenantId,
            actorId(),
            planId,
            key,
            new com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.StructureBuildCommand(
                body.environment(), body.modelSpecIds(), body.reason(), body.strategy()
            )
        )));
    }

    public record StructureBuildRequest(
        String environment,
        List<UUID> modelSpecIds,
        String reason,
        com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Strategy strategy
    ) {}

    @GetMapping("/build-waits")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<List<com.yuzhi.dts.platform.service.modeling.ModelBuildWaitService.WaitView>>> buildWaits(
        @PathVariable UUID planId,
        @RequestParam("environment") String environment
    ) {
        if (buildWaits == null) throw new IllegalStateException("Build wait service is not available");
        return ResponseEntity.ok(ApiResponses.ok(buildWaits.list(serverTenantId, actorId(), planId, environment)));
    }

    @PostMapping("/build-waits/cancel")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<Map<String, Integer>>> cancelBuildWaits(
        @PathVariable UUID planId,
        @RequestBody(required = false) CancelBuildWaitRequest request
    ) {
        CancelBuildWaitRequest body = requiredRequest(request, "cancel request");
        if (buildWaits == null) throw new IllegalStateException("Build wait service is not available");
        int cancelled = buildWaits.cancel(serverTenantId, actorId(), planId, body.environment(), body.modelSpecIds());
        return ResponseEntity.ok(ApiResponses.ok(Map.of("cancelled", cancelled)));
    }

    public record CancelBuildWaitRequest(String environment, List<UUID> modelSpecIds) {}

    /** Stage 3: compile, plan, SQL, target tables and publishing requirements in one request, listed per model. */
    @PostMapping("/checks")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<com.yuzhi.dts.platform.service.modeling.ModelCheckService.CheckResult>> check(
        @PathVariable UUID planId,
        @RequestBody(required = false) CheckRequest request
    ) {
        CheckRequest body = requiredRequest(request, "check request");
        if (checks == null) throw new IllegalStateException("Model check service is not available");
        return ResponseEntity.ok(ApiResponses.ok(checks.check(
            serverTenantId,
            actorId(),
            planId,
            new com.yuzhi.dts.platform.service.modeling.ModelCheckService.CheckCommand(
                body.environment(), body.modelSpecIds(), body.strategy()
            )
        )));
    }

    public record CheckRequest(
        String environment,
        List<UUID> modelSpecIds,
        com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Strategy strategy
    ) {}

    /** Stages 4 to 6 per model, with the one action the page offers next. */
    @PostMapping("/progress")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.ProgressView>> progress(
        @PathVariable UUID planId,
        @RequestBody(required = false) ProgressRequest request
    ) {
        ProgressRequest body = requiredRequest(request, "progress request");
        if (progress == null) throw new IllegalStateException("Release progress service is not available");
        return ResponseEntity.ok(ApiResponses.ok(progress.progress(serverTenantId, actorId(), planId, body.environment(), body.modelSpecIds())));
    }

    public record ProgressRequest(String environment, List<UUID> modelSpecIds) {}

    /** The build button: closes releases that cannot go on, builds the missing tables and queues the trial builds. */
    @PostMapping("/progress/build")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.BuildResult>> buildFromProgress(
        @PathVariable UUID planId,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) ProgressBuildRequest request
    ) {
        String key = requiredIdempotencyKey(idempotencyKey);
        ProgressBuildRequest body = requiredRequest(request, "build request");
        if (progress == null) throw new IllegalStateException("Release progress service is not available");
        String tenant = serverTenantId;
        String actor = actorId();
        var result = progress.build(tenant, actor, planId, key,
            new com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.BuildCommand(
                body.environment(), body.modelSpecIds(), body.strategy()));
        if (result.started() && buildWaits != null) buildWaits.prioritize(tenant, planId, body.environment().trim());
        // Read after the build committed, so the page shows the new state right away.
        var view = progress.progress(tenant, actor, planId, body.environment(), body.modelSpecIds());
        return ResponseEntity.ok(ApiResponses.ok(new com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.BuildResult(
            result.started(), result.structureBuild(), view)));
    }

    public record ProgressBuildRequest(
        String environment,
        List<UUID> modelSpecIds,
        com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Strategy strategy
    ) {}

    /** The publish button: publishes the ready releases of the selection one after another, upstream first. */
    @PostMapping("/progress/publish")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.PublishResult>> publishFromProgress(
        @PathVariable UUID planId,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) ProgressPublishRequest request
    ) {
        String key = requiredIdempotencyKey(idempotencyKey);
        ProgressPublishRequest body = requiredRequest(request, "publish request");
        if (progress == null) throw new IllegalStateException("Release progress service is not available");
        return ResponseEntity.ok(ApiResponses.ok(progress.publish(serverTenantId, actorId(), planId, key,
            new com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.PublishCommand(
                body.environment(), body.modelSpecIds(), body.reason()))));
    }

    public record ProgressPublishRequest(String environment, List<UUID> modelSpecIds, String reason) {}

    @PostMapping("/builds")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> build(
        @PathVariable UUID planId,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) BuildRequest request
    ) {
        String key = requiredIdempotencyKey(idempotencyKey);
        BuildRequest body = requiredRequest(request, "build request");
        if (builds == null) throw new IllegalStateException("Release-candidate build service is not available");
        return write(
            builds.build(
                serverTenantId,
                actorId(),
                planId,
                key,
                new com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateBuildService.BuildCommand(
                    body.action(),
                    body.candidateId(),
                    body.candidateVersion(),
                    body.environment(),
                    body.entries(),
                    body.strategy(),
                    body.reason()
                )
            )
        );
    }

    @PutMapping("/{candidateId}/scope")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> replaceScope(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) ScopeRequest request
    ) {
        int expectedVersion = expectedVersion(candidateId, ifMatch);
        String key = requiredIdempotencyKey(idempotencyKey);
        ScopeRequest body = requiredRequest(request, "scope request");
        return write(
            service.replaceScope(
                serverTenantId,
                actorId(),
                planId,
                candidateId,
                new ReplaceScopeCommand(expectedVersion, body.entries(), key, body.reason())
            )
        );
    }

    @PostMapping("/{candidateId}/lock")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> lock(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) ReasonRequest request
    ) {
        int expectedVersion = expectedVersion(candidateId, ifMatch);
        String key = requiredIdempotencyKey(idempotencyKey);
        ReasonRequest body = requiredRequest(request, "lock request");
        return write(
            service.lock(
                serverTenantId,
                actorId(),
                planId,
                candidateId,
                expectedVersion,
                key,
                body.reason()
            )
        );
    }

    @PostMapping("/{candidateId}/retry")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> retry(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) ReasonRequest request
    ) {
        int expectedVersion = expectedVersion(candidateId, ifMatch);
        String key = requiredIdempotencyKey(idempotencyKey);
        ReasonRequest body = requiredRequest(request, "retry request");
        return write(
            service.retry(
                serverTenantId,
                actorId(),
                planId,
                candidateId,
                expectedVersion,
                key,
                body.reason()
            )
        );
    }

    @PostMapping("/{candidateId}/refresh")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> refreshDrift(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) ReasonRequest request
    ) {
        int expectedVersion = expectedVersion(candidateId, ifMatch);
        String key = requiredIdempotencyKey(idempotencyKey);
        ReasonRequest body = requiredRequest(request, "refresh request");
        return write(
            service.refreshDrift(
                serverTenantId,
                actorId(),
                planId,
                candidateId,
                expectedVersion,
                key,
                body.reason()
            )
        );
    }

    @PostMapping("/{candidateId}/abandon-build")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> abandonBuild(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) ReasonRequest request
    ) {
        int expectedVersion = expectedVersion(candidateId, ifMatch);
        String key = requiredIdempotencyKey(idempotencyKey);
        ReasonRequest body = requiredRequest(request, "abandon build request");
        return write(
            service.abandonBuild(
                serverTenantId,
                actorId(),
                planId,
                candidateId,
                expectedVersion,
                key,
                body.reason()
            )
        );
    }

    @PostMapping("/{candidateId}/cancel")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> cancel(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) ReasonRequest request
    ) {
        int expectedVersion = expectedVersion(candidateId, ifMatch);
        String key = requiredIdempotencyKey(idempotencyKey);
        ReasonRequest body = requiredRequest(request, "cancel request");
        return write(
            service.cancel(
                serverTenantId,
                actorId(),
                planId,
                candidateId,
                expectedVersion,
                key,
                body.reason()
            )
        );
    }

    @PostMapping("/{candidateId}/replacement")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> createReplacement(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) CreateRequest request
    ) {
        int expectedVersion = expectedVersion(candidateId, ifMatch);
        String key = requiredIdempotencyKey(idempotencyKey);
        CreateRequest body = requiredRequest(request, "replacement request");
        CreateCandidateCommand command = new CreateCandidateCommand(
            planId,
            body.environment(),
            body.entries(),
            key,
            body.reason()
        );
        CommandResult result = body.materializationPlanChecksum() == null
            ? service.createReplacement(
                serverTenantId,
                actorId(),
                planId,
                candidateId,
                expectedVersion,
                command
            )
            : service.createReplacement(
                serverTenantId,
                actorId(),
                planId,
                candidateId,
                expectedVersion,
                command,
                body.materializationPlanChecksum(),
                body.strategy()
            );
        return ResponseEntity
            .status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
            .location(candidateLocation(planId, result.candidate().id()))
            .eTag(ModelReleaseCandidateApplicationService.etag(result.candidate()))
            .body(ApiResponses.ok(result));
    }

    @PostMapping("/{candidateId}/rematerialize")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> rematerialize(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) CreateRequest request
    ) {
        int expectedVersion = expectedVersion(candidateId, ifMatch);
        String key = requiredIdempotencyKey(idempotencyKey);
        CreateRequest body = requiredRequest(request, "rematerialization request");
        CreateCandidateCommand command = new CreateCandidateCommand(
            planId,
            body.environment(),
            body.entries(),
            key,
            body.reason()
        );
        CommandResult result = body.materializationPlanChecksum() == null
            ? service.rematerialize(
                serverTenantId,
                actorId(),
                planId,
                candidateId,
                expectedVersion,
                command
            )
            : service.rematerialize(
                serverTenantId,
                actorId(),
                planId,
                candidateId,
                expectedVersion,
                command,
                body.materializationPlanChecksum(),
                body.strategy()
            );
        return ResponseEntity
            .status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
            .location(candidateLocation(planId, result.candidate().id()))
            .eTag(ModelReleaseCandidateApplicationService.etag(result.candidate()))
            .body(ApiResponses.ok(result));
    }

    @PostMapping("/{candidateId}/quality")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> runQuality(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept,
        @RequestBody(required = false) ReasonRequest request
    ) {
        String actor = actorId();
        String key = requiredIdempotencyKey(idempotencyKey);
        CommandResult command = service.runQuality(
            serverTenantId,
            actor,
            planId,
            candidateId,
            expectedVersion(candidateId, ifMatch),
            key,
            requiredRequest(request, "quality request").reason()
        );
        try {
            governanceQualityReruns.rerun(
                serverTenantId,
                actor,
                planId,
                candidateId,
                command.candidate().version(),
                key + ":governance",
                activeDept
            );
        } catch (RuntimeException ex) {
            // The rerun ran in its own transaction, which has already rolled back here.
            if (!governanceQualityReruns.governanceQualityRequired()) {
                LOG.warn(
                    "event=model_governance_quality_start_skipped candidateId={} reason={}",
                    candidateId,
                    ex instanceof ModelReleaseCandidateException failure ? failure.code() : ex.getClass().getSimpleName(),
                    ex
                );
                return write(command);
            }
            if (ex instanceof ModelReleaseCandidateException failure) throw failure;
            LOG.error("event=model_governance_quality_start_failed candidateId={}", candidateId, ex);
            throw new ModelReleaseCandidateException(
                "MODEL_SPEC_GOVERNANCE_QUALITY_START_FAILED",
                "质量验证工作流启动失败，请修复规则绑定或执行服务后重试",
                Kind.CONFLICT,
                Map.of(
                    "candidateId",
                    candidateId.toString(),
                    "errorType",
                    ex.getClass().getSimpleName(),
                    "retriable",
                    true
                )
            );
        }
        return write(command);
    }

    @PostMapping("/{candidateId}/governance-quality/runs")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<RerunResult>> rerunGovernanceQuality(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        RerunResult result = governanceQualityReruns.rerun(
            serverTenantId,
            actorId(),
            planId,
            candidateId,
            expectedVersion(candidateId, ifMatch),
            requiredIdempotencyKey(idempotencyKey),
            activeDept
        );
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(ApiResponses.ok(result));
    }

    @PostMapping("/{candidateId}/reviews")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> submitReview(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) ReasonRequest request
    ) {
        return write(
            service.submitReview(
                serverTenantId,
                actorId(),
                planId,
                candidateId,
                expectedVersion(candidateId, ifMatch),
                requiredIdempotencyKey(idempotencyKey),
                requiredRequest(request, "review request").reason()
            )
        );
    }

    @PostMapping("/{candidateId}/reviews/approve")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> approve(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) ApproveRequest request
    ) {
        ApproveRequest body = requiredRequest(request, "approval request");
        return write(
            service.approve(
                serverTenantId,
                actorId(),
                planId,
                candidateId,
                expectedVersion(candidateId, ifMatch),
                requiredIdempotencyKey(idempotencyKey),
                body.reason(),
                body.excludedModelIds()
            )
        );
    }

    @PostMapping("/{candidateId}/reviews/reject")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> reject(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) ReasonRequest request
    ) {
        return write(
            service.reject(
                serverTenantId,
                actorId(),
                planId,
                candidateId,
                expectedVersion(candidateId, ifMatch),
                requiredIdempotencyKey(idempotencyKey),
                requiredRequest(request, "rejection request").reason()
            )
        );
    }

    @PostMapping("/{candidateId}/publish")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> publish(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) ReasonRequest request
    ) {
        return write(
            service.publish(
                serverTenantId,
                actorId(),
                planId,
                candidateId,
                expectedVersion(candidateId, ifMatch),
                requiredIdempotencyKey(idempotencyKey),
                requiredRequest(request, "publish request").reason()
            )
        );
    }

    @PostMapping("/{candidateId}/publication/retry")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> retryPublication(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) ReasonRequest request
    ) {
        return write(
            service.retryPublication(
                serverTenantId,
                actorId(),
                planId,
                candidateId,
                expectedVersion(candidateId, ifMatch),
                requiredIdempotencyKey(idempotencyKey),
                requiredRequest(request, "publication retry request").reason()
            )
        );
    }

    @PostMapping("/{candidateId}/rollback")
    @PreAuthorize(RELEASE_DUTY_EXPRESSION)
    public ResponseEntity<ApiResponse<CommandResult>> rollback(
        @PathVariable UUID planId,
        @PathVariable UUID candidateId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
        @RequestBody(required = false) ReasonRequest request
    ) {
        return write(
            service.rollback(
                serverTenantId,
                actorId(),
                planId,
                candidateId,
                expectedVersion(candidateId, ifMatch),
                requiredIdempotencyKey(idempotencyKey),
                requiredRequest(request, "rollback request").reason()
            )
        );
    }

    @ExceptionHandler(ModelReleaseCandidateException.class)
    public ResponseEntity<ApiResponse<Object>> handleCandidateError(ModelReleaseCandidateException exception) {
        HttpStatus status = switch (exception.kind()) {
            case BAD_REQUEST -> HttpStatus.BAD_REQUEST;
            case UNPROCESSABLE -> HttpStatus.UNPROCESSABLE_ENTITY;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case PRECONDITION_REQUIRED -> HttpStatus.PRECONDITION_REQUIRED;
        };
        return ResponseEntity
            .status(status)
            .body(
                new ApiResponse<>(
                    ResultStatus.ERROR.getCode(),
                    exception.getMessage(),
                    exception.code(),
                    exception.details()
                )
            );
    }

    @ExceptionHandler({ IllegalArgumentException.class, HttpMessageNotReadableException.class })
    public ResponseEntity<ApiResponse<Object>> handleInvalidRequest(Exception exception) {
        return ResponseEntity
            .badRequest()
            .body(
                new ApiResponse<>(
                    ResultStatus.ERROR.getCode(),
                    "Release candidate request is invalid",
                    "MODEL_RELEASE_CANDIDATE_REQUEST_INVALID",
                    null
                )
            );
    }

    private ResponseEntity<ApiResponse<CommandResult>> write(CommandResult result) {
        return ResponseEntity
            .ok()
            .eTag(ModelReleaseCandidateApplicationService.etag(result.candidate()))
            .body(ApiResponses.ok(result));
    }

    private int expectedVersion(UUID candidateId, String value) {
        if (value == null || value.isBlank()) {
            throw new ModelReleaseCandidateException(
                "MODEL_RELEASE_CANDIDATE_IF_MATCH_REQUIRED",
                "A strong If-Match precondition is required",
                Kind.PRECONDITION_REQUIRED
            );
        }
        Matcher matcher = STRONG_ETAG.matcher(value.trim());
        if (!matcher.matches()) throw invalidEtag();
        try {
            UUID etagCandidateId = UUID.fromString(matcher.group(1));
            int version = Integer.parseInt(matcher.group(2));
            if (!candidateId.equals(etagCandidateId)) throw invalidEtag();
            return version;
        } catch (IllegalArgumentException exception) {
            throw invalidEtag();
        }
    }

    private String requiredIdempotencyKey(String value) {
        if (value == null || value.isBlank()) {
            throw new ModelReleaseCandidateException(
                "MODEL_RELEASE_CANDIDATE_IDEMPOTENCY_KEY_REQUIRED",
                "Idempotency-Key is required",
                Kind.BAD_REQUEST
            );
        }
        String key = value.trim();
        if (key.length() > 128) {
            throw new ModelReleaseCandidateException(
                "MODEL_RELEASE_CANDIDATE_IDEMPOTENCY_KEY_INVALID",
                "Idempotency-Key exceeds 128 characters",
                Kind.BAD_REQUEST
            );
        }
        return key;
    }

    private ModelReleaseCandidateException invalidEtag() {
        return new ModelReleaseCandidateException(
            "MODEL_RELEASE_CANDIDATE_IF_MATCH_INVALID",
            "If-Match must identify the request candidate and a positive version",
            Kind.BAD_REQUEST
        );
    }

    private String actorId() {
        WarehousePlanActorProvider.WarehousePlanActor actor = actorProvider.currentActor();
        return actor == null ? null : actor.ownerId();
    }

    private static URI candidateLocation(UUID planId, UUID candidateId) {
        return URI.create(
            "/api/modeling/plans/" +
            planId +
            "/release-candidates/" +
            candidateId
        );
    }

    private static <T> T requiredRequest(T request, String name) {
        if (request == null) {
            throw new ModelReleaseCandidateException(
                "MODEL_RELEASE_CANDIDATE_REQUEST_REQUIRED",
                name + " is required",
                Kind.BAD_REQUEST
            );
        }
        return request;
    }

    public record CreateRequest(
        String environment,
        List<ScopeEntryCommand> entries,
        String reason,
        String materializationPlanChecksum,
        Strategy strategy
    ) {}

    public record BuildRequest(
        com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateBuildService.BuildAction action,
        UUID candidateId,
        Integer candidateVersion,
        String environment,
        List<ScopeEntryCommand> entries,
        Strategy strategy,
        String reason
    ) {}

    public record ScopeRequest(List<ScopeEntryCommand> entries, String reason) {}

    public record ApproveRequest(String reason, Set<UUID> excludedModelIds) {
        public ApproveRequest {
            excludedModelIds = excludedModelIds == null ? Set.of() : excludedModelIds;
        }
    }

    public record ReasonRequest(String reason) {}
}
