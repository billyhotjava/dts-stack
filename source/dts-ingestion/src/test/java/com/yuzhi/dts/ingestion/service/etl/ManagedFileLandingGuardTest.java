package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ManagedFileLandingGuardTest {

    private static final String LAKE = "a0000000-0000-0000-0000-000000000001";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final IngestionTaskRepository taskRepository = mock(IngestionTaskRepository.class);
    private final TargetTableProvisioner provisioner = mock(TargetTableProvisioner.class);
    private final ManagedFileLandingGuard guard = new ManagedFileLandingGuard(taskRepository, provisioner);

    @Test
    void shouldRejectTargetFieldNamesTheWizardWouldReject() {
        IngestionTask plan = filePlan("public.ods_finance_research_fund", "project_model", "dept_name\"", "9cycle");

        assertThatThrownBy(() -> guard.validate(plan, null))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("dept_name\"、9cycle");

        verifyNoInteractions(taskRepository, provisioner);
    }

    @Test
    void shouldRejectLandingTableAlreadyWrittenByAnotherTask() {
        IngestionTask legacy = new IngestionTask();
        legacy.setId(21L);
        legacy.setName("ods_finance_research_fund");
        legacy.setStatus("active");
        legacy.setTableMapping(objectMapper.valueToTree(List.of(
            Map.of("source", "ods_finance_research_fund", "target", "ods_finance_research_fund")
        )));
        legacy.setDestinationConfig(objectMapper.valueToTree(Map.of("targetDataSourceId", LAKE)));
        when(taskRepository.findAll()).thenReturn(List.of(legacy));

        assertThatThrownBy(() -> guard.validate(filePlan("public.ods_finance_research_fund", "project_model"), null))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("已被入湖任务“ods_finance_research_fund”（ID 21）使用");

        verifyNoInteractions(provisioner);
    }

    @Test
    void shouldIgnoreItselfDeletedTasksAndOtherTargetDataSources() {
        when(taskRepository.findAll()).thenReturn(List.of(
            writer(30L, "active", LAKE, "public.ods_orders"),
            writer(31L, "deleted", LAKE, "public.ods_orders"),
            writer(32L, "active", "b0000000-0000-0000-0000-000000000002", "ods_orders")
        ));

        guard.validate(filePlan("public.ods_orders", "order_no"), 30L);

        verify(provisioner).findForeignCreateNewTarget(any());
    }

    @Test
    void shouldRejectCreateNewOverAnExistingTable() {
        when(taskRepository.findAll()).thenReturn(List.of());
        when(provisioner.findForeignCreateNewTarget(any())).thenReturn("public.ods_orders");

        assertThatThrownBy(() -> guard.validate(filePlan("public.ods_orders", "order_no"), null))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("目标表 public.ods_orders 已存在，且不是本任务建的");
    }

    @Test
    void shouldLeaveLegacyAndModelBoundPlansToTheirOwnChecks() {
        IngestionTask legacy = filePlan("public.ods_orders", "dept_name\"");
        ((ObjectNode) legacy.getSourceConfig()).remove("_fileLanding");
        guard.validate(legacy, null);

        IngestionTask modelBound = filePlan("public.ods_orders", "order_no");
        ((ObjectNode) modelBound.getDestinationConfig()).putObject("modelTarget").put("tableName", "ods_orders");
        guard.validate(modelBound, null);

        verifyNoInteractions(taskRepository, provisioner);
    }

    private IngestionTask filePlan(String targetTable, String... columnNames) {
        IngestionTask task = new IngestionTask();
        task.setName("file-plan");
        task.setSourceType("txtfilereader");
        task.setSyncMode("full_refresh");
        List<Map<String, Object>> columns = new ArrayList<>();
        for (String name : columnNames) {
            columns.add(Map.of("name", name, "type", "string"));
        }
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("_fileColumns", columns);
        source.put("_fileLanding", Map.of("version", 1, "landingMode", "create_new", "targetTable", targetTable));
        task.setSourceConfig(objectMapper.valueToTree(source));
        task.setDestinationConfig(objectMapper.valueToTree(Map.of("targetDataSourceId", LAKE)));
        task.setTableMapping(objectMapper.valueToTree(List.of(Map.of("source", "upload.xlsx", "target", targetTable))));
        return task;
    }

    private IngestionTask writer(Long id, String status, String dataSourceId, String target) {
        IngestionTask task = new IngestionTask();
        task.setId(id);
        task.setName("task-" + id);
        task.setStatus(status);
        task.setDestinationConfig(objectMapper.valueToTree(Map.of(
            "targetDataSourceId", dataSourceId,
            "connection", List.of(Map.of("table", List.of(target)))
        )));
        return task;
    }
}
