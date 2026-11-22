package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.security.AuthoritiesConstants;
import com.yuzhi.dts.ingestion.security.SecurityUtils;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class IngestionTargetInspectServiceTest {

    private static final UUID LAKE_ID = UUID.fromString("a0000000-0000-0000-0000-000000000001");
    private final ObjectMapper mapper = new ObjectMapper();

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void enforcesMax1000TargetsLimit() {
        var service = new IngestionTargetInspectService(
            new IngestionTargetResolver(),
            mock(IngestionTaskRepository.class),
            mock(IngestionExecutionRepository.class),
            mock(IngestionSourceResolver.class),
            mock(JdbcMetadataService.class),
            mock(PlatformInfraClient.class)
        );
        List<com.fasterxml.jackson.databind.JsonNode> tooMany = Collections.nCopies(1001, mapper.getNodeFactory().textNode("ods_t"));
        var req = new IngestionTargetInspectService.InspectRequest(null, LAKE_ID.toString(), "DATABASE", "full_refresh", null, "public", tooMany);

        assertThatThrownBy(() -> service.inspect(req))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("INGESTION_TARGET_INSPECT_LIMIT_EXCEEDED");
    }

    @Test
    void returnsNonBlockingInspectionWithCrossDeptMaskingDerivedRejectionAndDownstreamModels() throws Exception {
        // Viewer belongs to dept-a with department-scoped role
        var auth = new UsernamePasswordAuthenticationToken(
            "dept-user", null, List.of(new SimpleGrantedAuthority(AuthoritiesConstants.DEPT_DATA_OWNER))
        );
        auth.setDetails(new SecurityUtils.ForwardedUserContextDetails(null, "dept-a"));
        SecurityContextHolder.getContext().setAuthentication(auth);

        var taskRepo = mock(IngestionTaskRepository.class);
        var execRepo = mock(IngestionExecutionRepository.class);
        var sourceResolver = mock(IngestionSourceResolver.class);
        var metadata = mock(JdbcMetadataService.class);
        var platform = mock(PlatformInfraClient.class);

        // Simulate unreachable target database -> inspectionSkipped=true, still does not throw
        when(sourceResolver.resolveJdbcInfo(LAKE_ID)).thenThrow(new IllegalStateException("db down"));

        // Same-department task + cross-department task both targeting public.ods_orders
        IngestionTask sameDeptTask = new IngestionTask();
        sameDeptTask.setId(10L);
        sameDeptTask.setName("财务订单同步");
        sameDeptTask.setOwnerDept("dept-a");
        sameDeptTask.setStatus("active");
        sameDeptTask.setSourceType("mysqlreader");
        sameDeptTask.setSyncMode("full_refresh");
        sameDeptTask.setDestinationConfig(mapper.readTree("{\"targetDataSourceId\":\"" + LAKE_ID + "\"}"));
        sameDeptTask.setTableMapping(mapper.readTree("[{\"source\":\"orders\",\"target\":\"ods_orders\"}]"));

        IngestionTask otherDeptTask = new IngestionTask();
        otherDeptTask.setId(20L);
        otherDeptTask.setName("绝密研发订单");
        otherDeptTask.setOwnerDept("dept-secret");
        otherDeptTask.setStatus("active");
        otherDeptTask.setSourceType("excelreader");
        otherDeptTask.setSyncMode("full_refresh");
        otherDeptTask.setDestinationConfig(mapper.readTree("{\"targetDataSourceId\":\"" + LAKE_ID + "\"}"));
        otherDeptTask.setSourceConfig(mapper.readTree("{\"_fileLanding\":{\"targetTable\":\"public.ods_orders\"}}"));

        when(taskRepo.findAll()).thenReturn(List.of(sameDeptTask, otherDeptTask));

        IngestionExecution activeExec = new IngestionExecution();
        activeExec.setId(501L);
        activeExec.setTask(otherDeptTask);
        activeExec.setStatus("running");
        activeExec.setStartTime(Instant.now());
        when(execRepo.findByStatusesIgnoreCase(any())).thenReturn(List.of(activeExec));

        when(platform.inspectTargetStructurePolicy(any(), anyList(), any())).thenReturn(
            new PlatformInfraClient.TargetStructurePolicyResult(
                true,
                Map.of(
                    "public.ods_orders", new PlatformInfraClient.TargetStructurePolicyItem(
                        "default", "public", "ods_orders", "INGESTION_ALLOWED", true, true,
                        List.of(
                            new PlatformInfraClient.DownstreamModelRef("dwd_orders", "DWD", "dept-a"),
                            new PlatformInfraClient.DownstreamModelRef("ads_secret_kpi", "ADS", "dept-secret")
                        )
                    ),
                    "dwd.dwd_orders", new PlatformInfraClient.TargetStructurePolicyItem(
                        "default", "dwd", "dwd_orders", "MODEL_DERIVED", false, false, List.of()
                    )
                )
            )
        );

        var service = new IngestionTargetInspectService(
            new IngestionTargetResolver(platform), taskRepo, execRepo, sourceResolver, metadata, platform
        );

        var req = new IngestionTargetInspectService.InspectRequest(
            null,
            LAKE_ID.toString(),
            "DATABASE",
            "full_refresh",
            null,
            "public",
            List.of(
                mapper.getNodeFactory().textNode("ods_orders"),
                mapper.getNodeFactory().textNode("dwd.dwd_orders"),
                mapper.getNodeFactory().textNode("pg_catalog.pg_class")
            )
        );

        var resp = service.inspect(req);
        assertThat(resp.inspectionSkipped()).isTrue();
        assertThat(resp.downstreamUnverified()).isFalse();
        assertThat(resp.items()).hasSize(3);

        var odsItem = resp.items().get(0);
        assertThat(odsItem.target()).isEqualTo("public.ods_orders");
        assertThat(odsItem.forbidden()).isFalse();
        assertThat(odsItem.downstreamModels()).extracting(IngestionTargetInspectService.DownstreamModelInfo::modelName)
            .containsExactly("dwd_orders", "其他部门模型");
        assertThat(odsItem.relatedTasks()).hasSize(2);
        var visibleRel = odsItem.relatedTasks().stream().filter(t -> t.taskId().equals(10L)).findFirst().orElseThrow();
        assertThat(visibleRel.crossDepartment()).isFalse();
        assertThat(visibleRel.taskName()).isEqualTo("财务订单同步");
        assertThat(visibleRel.displayLabel()).isEqualTo("财务订单同步");
        var maskedRel = odsItem.relatedTasks().stream().filter(t -> t.taskId().equals(20L)).findFirst().orElseThrow();
        assertThat(maskedRel.crossDepartment()).isTrue();
        assertThat(maskedRel.taskName()).isNull();
        assertThat(maskedRel.displayLabel()).isEqualTo("其他部门任务 #20");

        assertThat(odsItem.activeExecutions()).hasSize(1);
        assertThat(odsItem.activeExecutions().getFirst().taskName()).isNull();
        assertThat(odsItem.activeExecutions().getFirst().displayLabel()).isEqualTo("其他部门任务 #20");

        var derivedItem = resp.items().get(1);
        assertThat(derivedItem.category()).isEqualTo("MODEL_DERIVED");
        assertThat(derivedItem.forbidden()).isTrue();
        assertThat(derivedItem.forbiddenReason()).contains("INGESTION_TARGET_FORBIDDEN_DERIVED");

        var systemItem = resp.items().get(2);
        assertThat(systemItem.category()).isEqualTo("SYSTEM_INTERNAL");
        assertThat(systemItem.forbidden()).isTrue();
        assertThat(systemItem.forbiddenReason()).contains("INGESTION_TARGET_FORBIDDEN_SYSTEM");
    }
}
