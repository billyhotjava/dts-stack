package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.platform.security.modeling.ModelingIdentityException;
import com.yuzhi.dts.platform.service.etl.DbtRuntimeTargetException;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Request;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanService;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanService.CreationStage;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@ExtendWith({ MockitoExtension.class, OutputCaptureExtension.class })
class ModelRunPlanResourceTest {
    private static final UUID PLAN = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID BINDING = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Mock
    private ModelRunPlanService service;

    @Mock
    private WarehousePlanActorProvider actors;

    @Test
    void unexpectedPlanFailureExposesSafeStageAndCorrelatesWithOperatorLog(CapturedOutput output) throws Exception {
        failAt(CreationStage.SAVE_PLAN, new IllegalStateException("private SQL text", new SQLException("private row data", "42P01")));

        var response = createPlan()
            .andExpect(status().isInternalServerError())
            .andExpect(jsonPath("$.code").value("MODEL_RUN_PLAN_INTERNAL_ERROR"))
            .andExpect(jsonPath("$.message").value("保存运行计划时发生系统异常，请提供关联 ID 排查"))
            .andExpect(jsonPath("$.data.stage").value("SAVE_PLAN"))
            .andReturn().getResponse();

        String correlationId = response.getHeader("X-Correlation-Id");
        assertThat(correlationId).isNotBlank();
        assertThat(response.getContentAsString()).contains(correlationId).doesNotContain("private SQL text", "private row data");
        assertThat(output.getAll()).contains("event=model_run_plan_creation_failed", "correlationId=" + correlationId,
            "stage=SAVE_PLAN", "status=500", "causeType=java.sql.SQLException", "sqlState=42P01")
            .doesNotContain("private SQL text", "private row data");
    }

    @Test
    void preservesBusinessRejectionStatusAndDetails() throws Exception {
        failAt(CreationStage.FIX_INPUTS, new ModelSpecException("MODEL_RUN_PLAN_STALE", "所选批次已变化",
            ModelSpecException.Kind.CONFLICT, Map.of("input", "budget")));

        var response = createPlan()
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("MODEL_RUN_PLAN_STALE"))
            .andExpect(jsonPath("$.message").value("所选批次已变化"))
            .andExpect(jsonPath("$.data.input").value("budget"))
            .andReturn().getResponse();

        assertThat(response.getHeader("X-Correlation-Id")).isNotBlank();
    }

    @Test
    void unavailableUpstreamIsAConflictWithItsOwnMessage() throws Exception {
        failAt(CreationStage.FIX_INPUTS, new PlanExecutionException("MODEL_OPERATIONAL_UPSTREAM_UNAVAILABLE",
            "上游模型 biz_dwd_quality_goal_period 在当前环境还没有可用的数据结果", PlanExecutionException.Kind.CONFLICT));

        createPlan()
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("MODEL_OPERATIONAL_UPSTREAM_UNAVAILABLE"))
            .andExpect(jsonPath("$.message").value("上游模型 biz_dwd_quality_goal_period 在当前环境还没有可用的数据结果"))
            .andExpect(jsonPath("$.data.stage").value("FIX_INPUTS"))
            .andExpect(jsonPath("$.data.correlationId").isNotEmpty());
    }

    @Test
    void returnsTargetDiagnosticAsActionableBudgetRejection() throws Exception {
        failAt(CreationStage.CHECK_BUDGET, new DbtRuntimeTargetException("DBT_TARGET_SECRET_UNAVAILABLE", "目标数仓凭据缺失或无法解密"));

        createPlan()
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("MODEL_RUN_PLAN_TARGET_UNAVAILABLE"))
            .andExpect(jsonPath("$.data.stage").value("CHECK_BUDGET"))
            .andExpect(jsonPath("$.data.targetErrorCode").value("DBT_TARGET_SECRET_UNAVAILABLE"));
    }

    @Test
    void retainsAuthenticationStatusWhenActorIsMissing() throws Exception {
        when(actors.currentActor()).thenThrow(new ModelingIdentityException(401, "MODELING_REAUTHENTICATION_REQUIRED", "请重新登录"));

        createPlan()
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("MODELING_REAUTHENTICATION_REQUIRED"));
    }

    private void failAt(CreationStage stage, RuntimeException failure) {
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("operator", "finance"));
        when(service.create(eq("default"), eq("operator"), eq(PLAN), eq(BINDING), eq("test-key"), any(Request.class), any()))
            .thenAnswer(call -> {
                call.<Consumer<CreationStage>>getArgument(6).accept(stage);
                throw failure;
            });
    }

    private ResultActions createPlan() throws Exception {
        return MockMvcBuilders.standaloneSetup(new ModelRunPlanResource(service, actors, "default")).build()
            .perform(post("/api/modeling/plans/{planId}/execution-bindings/{bindingId}/run-plans", PLAN, BINDING)
                .header("Idempotency-Key", "test-key")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"bindingVersion":1,"mode":"INITIALIZE","sources":[],
                     "budget":{"maxInputRows":100,"maxOutputRowsPerModel":100,"maxEstimatedCost":100,"timeoutSeconds":30,"threads":1}}
                    """));
    }
}
