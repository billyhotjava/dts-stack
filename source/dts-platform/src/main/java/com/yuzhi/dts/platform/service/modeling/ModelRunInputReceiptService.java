package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Actual copied input counts are separate from planning estimates and production model outcomes. */
@Service
public class ModelRunInputReceiptService {
    private final ModelRunPlanRepository plans;
    private final DbtScopedProjectService projects;
    private final ObjectMapper json;

    public ModelRunInputReceiptService(ModelRunPlanRepository plans,DbtScopedProjectService projects,ObjectMapper json) {
        this.plans=plans;
        this.projects=projects;
        this.json=json;
    }

    public void verify(UUID group) {
        var plan=plans.findByGroup(group).orElseThrow(() -> new PlanExecutionException(
            "MODEL_RUN_PLAN_REQUIRED", "运行必须绑定已确认的运行计划", PlanExecutionException.Kind.CONFLICT));
        if (plan.request().mode()==ModelRunPlanContract.Mode.TRIAL) return;
        var path=projects.resolveRunArtifactDirectory(group).resolve("input_receipt.json");
        require(!Files.isSymbolicLink(path) && Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS));
        JsonNode receipt;
        try {
            require(Files.size(path)>0 && Files.size(path)<=1048576);
            receipt=json.readTree(Files.readAllBytes(path));
        } catch (IOException failed) {
            throw new UncheckedIOException("无法读取本次实际输入行数记录",failed);
        }
        require(receipt!=null && receipt.path("schemaVersion").asInt()==1
            && group.toString().equals(receipt.path("pipelineRunGroupId").asText())
            && plan.id().toString().equals(receipt.path("planId").asText())
            && plan.checksum().equals(receipt.path("planChecksum").asText()));
        Instant started=Instant.parse(receipt.path("startedAt").asText());
        Instant finished=Instant.parse(receipt.path("finishedAt").asText());
        require(!started.isBefore(plan.createdAt()) && started.isBefore(plan.expiresAt()) && !finished.isBefore(started)
            && !finished.isAfter(Instant.now().plusSeconds(30))
            && Duration.between(started,finished).getSeconds()<=plan.request().budget().timeoutSeconds()+30L);
        var sources=receipt.path("sourceRows");
        var upstreams=receipt.path("upstreamRows");
        require(sources.isObject() && sources.size()==plan.inputs().size()
            && upstreams.isObject() && upstreams.size()==plan.upstreams().size());
        long count=0;
        for (var input:plan.inputs()) {
            long actual=rows(sources.path(input.sourceBindingId().toString()));
            require(actual==input.committedRows() && actual<=plan.request().budget().maxInputRows()-count);
            count+=actual;
        }
        for (var input:plan.upstreams()) {
            long actual=rows(upstreams.path(input.pin().modelSpecId().toString()));
            require(actual<=plan.request().budget().maxInputRows()-count);
            count+=actual;
        }
        require(rows(receipt.path("inputRows"))==count);
    }

    private static long rows(JsonNode value) {
        require(value.isIntegralNumber() && value.canConvertToLong() && value.longValue()>=0);
        return value.longValue();
    }

    private static void require(boolean valid) {
        if (!valid) throw new PlanExecutionException("MODEL_RUN_INPUT_RECEIPT_INVALID","实际输入行数记录缺失或与固定批次不一致",PlanExecutionException.Kind.CONFLICT);
    }
}
