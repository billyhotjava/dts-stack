package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportRetentionPolicy;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelImportBackgroundTaskPort.*;
import com.yuzhi.dts.platform.service.modeling.imports.support.ImportDbFixture;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;

@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class ModelImportJobAccessRevocationDbTest {
    @Test void revokingPlanMaintenanceHidesJobsAndTheirCompletedInspectionPayloads() throws Exception {
        try (var database = new ImportDbFixture()) {
            database.jobs();
            UUID plan = UUID.randomUUID();
            var plans = mock(ModelSpecPlanWriteAccessPort.class);
            when(plans.canMaintain(eq("t"), eq(plan), eq("alice"))).thenReturn(true);
            var mapper = new ObjectMapper();
            var payloads = database.transactional(new ModelImportDurableJobPayloads(database.jdbc, mapper, new ModelImportRetentionPolicy(), plans));
            var actors = mock(WarehousePlanActorProvider.class); when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
            @SuppressWarnings("unchecked") ObjectProvider<AsyncTaskExecutor> provider = mock(ObjectProvider.class);
            var jobs = new ModelSpecImportPreviewJobService(database.jdbc, provider, mock(ModelingIdentityService.class), actors, Clock.systemUTC(), "t");
            ReflectionTestUtils.setField(jobs, "durableInputs", payloads);
            Instant now = Instant.now();
            UUID inspection = payloads.create("t", "alice", plan, TaskKind.INSPECT, mapper.createObjectNode(), null, now);
            UUID preview = payloads.create("t", "alice", plan, TaskKind.PREVIEW, mapper.createObjectNode(), null, now);
            UUID token = UUID.randomUUID(); assertThat(payloads.claim("t", inspection, token, now)).isTrue();
            payloads.finish("t", inspection, token, "SUCCEEDED", new Result(UUID.randomUUID(), mapper.createObjectNode().put("private", "metadata")), null, null, now);
            assertThat(jobs.inspectionResult(inspection).path("private").asText()).isEqualTo("metadata");
            assertThat(jobs.mine()).extracting(job -> job.jobId()).containsExactly(preview);
            assertThat(jobs.inspections()).hasSize(1);
            when(plans.canMaintain(eq("t"), eq(plan), eq("alice"))).thenReturn(false);
            assertThatThrownBy(() -> jobs.get(preview)).hasMessageContaining("不存在");
            assertThatThrownBy(() -> jobs.inspectionResult(inspection)).hasMessageContaining("不存在");
            assertThat(jobs.mine()).isEmpty(); assertThat(jobs.inspections()).isEmpty();
        }
    }
}
