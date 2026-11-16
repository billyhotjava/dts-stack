package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository;
import com.yuzhi.dts.platform.service.etl.DbtRuntimeProfileLeaseService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationRunArtifactService.FinalizeCommand;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationRunArtifactService.RunArtifactView;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationRunArtifactService.SyncProbeCommand;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** Read-only execution evidence has no physical-observation or production-success side effect. */
@Service
public class ModelTrialRunService {
    @org.springframework.beans.factory.annotation.Autowired
    private ModelRunDatabaseStopService databaseStop;
    private final ModelRunPlanRepository plans;
    private final PlanOperationalRunRepository runs;
    private final DbtScopedProjectService projects;
    private final DbtRuntimeProfileLeaseService leases;
    private final ObjectMapper json;

    public ModelTrialRunService(ModelRunPlanRepository plans, PlanOperationalRunRepository runs,
        DbtScopedProjectService projects, DbtRuntimeProfileLeaseService leases, ObjectMapper json) {
        this.plans = plans;
        this.runs = runs;
        this.projects = projects;
        this.leases = leases;
        this.json = json;
    }

    public JsonNode verify(UUID group, SyncProbeCommand command) {
        var scope = runs.loadEvidenceScope(group);
        require(command != null && "OPERATIONAL_RUN".equals(command.runPurpose())
            && scope.projectBundleChecksum().equals(command.projectBundleChecksum()));
        var plan = requireTrial(group);
        var path = projects.resolveRunArtifactDirectory(group).resolve("trial_results.json");
        require(!Files.isSymbolicLink(path) && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS));
        JsonNode document;
        try {
            long size = Files.size(path);
            require(size > 0 && size <= 1024 * 1024);
            document = json.readTree(Files.readAllBytes(path));
        } catch (IOException failure) {
            throw new UncheckedIOException("无法读取本次试算结果", failure);
        }
        require(document != null && document.path("schemaVersion").asInt() == 1
            && group.toString().equals(document.path("pipelineRunGroupId").asText())
            && plan.id().toString().equals(document.path("planId").asText())
            && plan.checksum().equals(document.path("planChecksum").asText())
            && "SUCCEEDED".equals(document.path("status").asText()));
        Instant started = instant(document.path("startedAt"));
        Instant finished = instant(document.path("finishedAt"));
        require(!started.isBefore(plan.createdAt()) && started.isBefore(plan.expiresAt())
            && !finished.isBefore(started) && !finished.isAfter(Instant.now().plusSeconds(30))
            && java.time.Duration.between(started, finished).getSeconds() <= plan.request().budget().timeoutSeconds() + 30L);
        long expected = plan.inputs().stream().mapToLong(ModelRunPlanContract.InputFact::committedRows).reduce(0, Math::addExact);
        if(!plan.upstreams().isEmpty()) {
            var counts=document.path("upstreamRows");
            require(counts.isObject() && counts.size()==plan.upstreams().size());
            for(var input:plan.upstreams()) {
                var count=counts.path(input.pin().modelSpecId().toString());
                require(count.isIntegralNumber() && count.canConvertToLong() && count.longValue()>=0);
                expected=Math.addExact(expected,count.longValue());
            }
        }
        require(document.path("inputRows").isIntegralNumber() && document.path("inputRows").canConvertToLong()
            && document.path("inputRows").longValue() == expected && expected <= plan.request().budget().maxInputRows());
        var expectedModels = scope.entries().stream().map(e -> e.modelSpecId().toString()).collect(Collectors.toSet());
        var seen = new HashSet<String>();
        require(document.path("results").isArray());
        for (var result : document.path("results")) {
            require(seen.add(result.path("modelSpecId").asText()));
            var rows = result.path("actualRows");
            var elapsed = result.path("executionMillis");
            require(rows.isIntegralNumber() && rows.canConvertToLong() && rows.longValue() >= 0
                && rows.longValue() <= plan.request().budget().maxOutputRowsPerModel()
                && elapsed.isNumber() && Double.isFinite(elapsed.doubleValue()) && elapsed.doubleValue() >= 0);
        }
        require(expectedModels.equals(seen));
        return document;
    }

    public RunArtifactView finalizeRun(UUID group, FinalizeCommand command) {
        requireTrial(group);
        require(command != null && ("SUCCEEDED".equals(command.outcome()) || "FAILED".equals(command.outcome())));
        var scope = runs.loadEvidenceScope(group);
        var failure = command.dbtFailure();
        require(failure == null || failure.matches(group, scope.projectBundleChecksum()));
        if (failure != null && "DBT_MANAGED_STOP_UNCONFIRMED".equals(failure.errorCode())) {
            runs.markUnknown(group, failure.errorCode(), Instant.now());
            if (runs.completion(group).isEmpty()) return new RunArtifactView(group, "UNKNOWN", null, 0);
        }
        boolean succeeded = "SUCCEEDED".equals(command.outcome());
        if (runs.completion(group).isEmpty()) {
            try {
                databaseStop.confirm(scope,command.stoppedLeaseId());
            } catch (PlanExecutionException unconfirmed) {
                runs.markUnknown(group,unconfirmed.code(),Instant.now());
                if (runs.completion(group).isEmpty()) return new RunArtifactView(group,"UNKNOWN",null,0);
            }
            if (succeeded) verify(group, new SyncProbeCommand("OPERATIONAL_RUN", scope.projectBundleChecksum()));
            if (!succeeded && failure != null && "MODEL_RUN_CANCELLED".equals(failure.errorCode())
                && runs.control(group).cancelRequested()) runs.finalizeCancelled(group,Instant.now());
            else runs.finalizeTrial(group, succeeded,
                succeeded ? null : failure != null && failure.errorCode() != null ? failure.errorCode() : "MODEL_TRIAL_FAILED", Instant.now());
        }
        var completion=runs.completion(group).orElseThrow(ModelTrialRunService::invalid);
        projects.releaseCandidateProject(scope.projectBundleChecksum());
        leases.release(scope.profileLeaseId());
        return new RunArtifactView(group, completion.status(), null, completion.modelCount());
    }

    private ModelRunPlanContract.View requireTrial(UUID group) {
        var plan = plans.findByGroup(group).orElseThrow(() -> invalid());
        require(plan.request().mode() == ModelRunPlanContract.Mode.TRIAL);
        return plan;
    }

    private static Instant instant(JsonNode value) {
        try { return Instant.parse(value.asText()); }
        catch (DateTimeParseException failure) {
            throw new IllegalArgumentException("试算结果时间不合法", failure);
        }
    }

    private static void require(boolean valid) { if (!valid) throw invalid(); }
    private static PlanExecutionException invalid() {
        return new PlanExecutionException("MODEL_TRIAL_EVIDENCE_INVALID", "试算结果缺失或与本次运行不一致", PlanExecutionException.Kind.CONFLICT);
    }
}
