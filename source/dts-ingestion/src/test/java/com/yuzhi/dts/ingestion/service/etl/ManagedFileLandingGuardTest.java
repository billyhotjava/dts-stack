package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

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
    void shouldAllowSharedLandingTableWithoutCrossTaskScanningOrForeignTableBlock() {
        IngestionTask plan = filePlan("public.ods_finance_research_fund", "project_model");

        assertThatCode(() -> guard.validate(plan, null)).doesNotThrowAnyException();

        verifyNoInteractions(taskRepository, provisioner);
    }

    @Test
    void shouldRejectAppendWithRecreateExisting() {
        IngestionTask plan = filePlan("public.ods_orders", "order_no");
        ObjectNode landing = (ObjectNode) plan.getSourceConfig().path("_fileLanding");
        landing.put("loadMode", "append");
        landing.put("landingMode", "recreate_existing");

        assertThatThrownBy(() -> guard.validate(plan, null))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("不能与“全量重建原表”同时使用");
    }

    @Test
    void shouldRejectSystemSchemaAndInternalStagingTables() {
        assertThatThrownBy(() -> guard.validate(filePlan("pg_catalog.pg_class", "order_no"), null))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("INGESTION_TARGET_FORBIDDEN_SYSTEM");

        assertThatThrownBy(() -> guard.validate(filePlan("public._dts_model_refresh_99", "order_no"), null))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("INGESTION_TARGET_FORBIDDEN_SYSTEM");

        assertThatThrownBy(() -> guard.validate(filePlan("public.dbt_tmp_orders", "order_no"), null))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("INGESTION_TARGET_FORBIDDEN_SYSTEM");
    }

    @Test
    void shouldSkipPlansWithoutFileLandingMetadata() {
        IngestionTask legacy = filePlan("public.ods_orders", "dept_name\"");
        ((ObjectNode) legacy.getSourceConfig()).remove("_fileLanding");
        assertThatCode(() -> guard.validate(legacy, null)).doesNotThrowAnyException();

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
}
