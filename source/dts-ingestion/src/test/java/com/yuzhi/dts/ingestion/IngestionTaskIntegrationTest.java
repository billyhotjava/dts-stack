package com.yuzhi.dts.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.service.dto.IngestionTaskDTO;
import com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver;
import com.yuzhi.dts.ingestion.service.etl.JdbcMetadataService;
import com.yuzhi.dts.ingestion.service.infra.InfraServiceSettingsRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 集成测试：完整的任务创建流程
 * 测试从创建任务到执行的完整流程
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@org.springframework.test.annotation.DirtiesContext
@Testcontainers
class IngestionTaskIntegrationTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withDatabaseName("f2_task_http_test").withUsername("f2_test").withPassword("f2_test");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        properties.add("spring.liquibase.enabled", () -> "true");
        properties.add("dts.platform.infra.encryption-key", () -> java.util.Base64.getEncoder().encodeToString(new byte[32]));
    }


    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private IngestionSourceResolver sourceResolver;

    @MockBean
    private JdbcMetadataService externalMetadata;

    @MockBean
    private InfraServiceSettingsRepository infraServiceSettingsRepository;

    @Test
    @WithMockUser(authorities = "ROLE_ADMIN")
    void shouldCreateAndManageTaskCompleteFlow() throws Exception {
        mockSourceResolver();
        // Step 1: Create task
        IngestionTaskDTO createdTask = createTask("integration-test-task");
        Long taskId = createdTask.getId();

        // Step 2: Get task list
        mockMvc.perform(get("/api/ingestion/tasks/list")
                .param("page", "0")
                .param("size", "20"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content").isArray())
            .andExpect(jsonPath("$.content[*].id", hasItem(taskId.intValue())));

        // Step 3: Get task details
        mockMvc.perform(get("/api/ingestion/tasks/{id}", taskId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(taskId))
            .andExpect(jsonPath("$.name").value("integration-test-task"))
            .andExpect(jsonPath("$.sourceType").value("postgresqlreader"));

        // Step 4: Update task
        createdTask.setDescription("Updated description");
        String updateJson = objectMapper.writeValueAsString(createdTask);

        mockMvc.perform(put("/api/ingestion/tasks/{id}", taskId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(updateJson))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.description").value("Updated description"));

        // A saved draft is not an admitted executable access contract.
        // Execution and publication are tested separately against sealed revisions.
        // Step 5: Reject execution without creating a fake running attempt.
        mockMvc.perform(post("/api/ingestion/tasks/{id}/execute", taskId))
            .andExpect(status().isConflict());

        // Step 7: Get execution history
        mockMvc.perform(get("/api/ingestion/tasks/{id}/executions", taskId)
                .param("page", "0")
                .param("size", "20"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content").isArray());

        // Step 8: Get latest execution
        mockMvc.perform(get("/api/ingestion/tasks/{id}/executions/latest", taskId))
            .andExpect(status().isNotFound());

        // Step 9: Delete task (soft delete)
        mockMvc.perform(delete("/api/ingestion/tasks/{id}", taskId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("deleted"));

        // Step 10: Verify task is soft-deleted
        mockMvc.perform(get("/api/ingestion/tasks/{id}", taskId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("deleted"));
    }

    @Test
    @WithMockUser(authorities = "ROLE_ADMIN")
    void shouldFilterTasksByStatus() throws Exception {
        mockSourceResolver();
        // Create tasks with different statuses
        createTask("task-draft");
        var retired = createTask("task-retired");
        mockMvc.perform(delete("/api/ingestion/tasks/{id}", retired.getId()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("deleted"));

        // Filter by status
        mockMvc.perform(get("/api/ingestion/tasks/list")
                .param("status", "draft")
                .param("page", "0")
                .param("size", "20"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content[*].status", everyItem(is("draft"))));

        mockMvc.perform(get("/api/ingestion/tasks/list")
                .param("status", "active")
                .param("page", "0")
                .param("size", "20"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content[*].status", everyItem(is("active"))));
    }

    @Test
    @WithMockUser(authorities = "ROLE_ADMIN")
    void shouldHandleInvalidTaskId() throws Exception {
        mockSourceResolver();
        Long invalidId = 999999L;

        // Get non-existent task
        mockMvc.perform(get("/api/ingestion/tasks/{id}", invalidId))
            .andExpect(status().isNotFound());

        // Update non-existent task
        IngestionTaskDTO taskDTO = createTask("task-invalid");
        taskDTO.setId(invalidId);
        String taskJson = objectMapper.writeValueAsString(taskDTO);

        mockMvc.perform(put("/api/ingestion/tasks/{id}", invalidId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(taskJson))
            .andExpect(status().isNotFound());

        // Execute non-existent task
        mockMvc.perform(post("/api/ingestion/tasks/{id}/execute", invalidId))
            .andExpect(status().isNotFound());
    }

    @Test
    void shouldDenyAccessWithoutAuthentication() throws Exception {
        // Attempt to access without authentication
        mockMvc.perform(get("/api/ingestion/tasks/list"))
            .andExpect(status().isForbidden());
    }

    // Helper methods
    private IngestionTaskDTO createTask(String name) throws Exception {
        mockSourceResolver();
        String taskJson = objectMapper.writeValueAsString(buildTaskRequest(name));
        String response = mockMvc.perform(post("/api/ingestion/tasks")
                .contentType(MediaType.APPLICATION_JSON)
                .content(taskJson))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.task.id").exists())
            .andReturn()
            .getResponse()
            .getContentAsString();

        JsonNode root = objectMapper.readTree(response);
        JsonNode taskNode = root.path("data").path("task");
        return objectMapper.treeToValue(taskNode, IngestionTaskDTO.class);
    }

    private ObjectNode buildTaskRequest(String name) {
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("name", name);
        payload.put("description", "Integration test task");
        payload.put("draft", true);
        payload.set("classificationSeal", buildClassificationSeal());
        payload.set("fieldClassifications", objectMapper.createObjectNode());

        ObjectNode source = payload.putObject("source");
        source.put("dataSourceId", UUID.randomUUID().toString());
        source.putObject("config").putArray("table").add("source_table");

        ObjectNode destination = payload.putObject("destination");
        destination.put("usePlatformDefault", false);
        destination.put("type", "postgresqlwriter");
        destination.set("config", buildJdbcConfig("jdbc:postgresql://localhost:5432/targetdb", "target_table"));

        ObjectNode sync = payload.putObject("sync");
        sync.put("mode", "full_refresh");

        ObjectNode airflow = payload.putObject("airflow");
        airflow.put("enabled", false);

        var streams = payload.putObject("streams");
        streams.put("selection", "selected");
        streams.putArray("include").add("source_table");
        payload.put("runNow", false);
        return payload;
    }

    private ObjectNode buildClassificationSeal() {
        ObjectNode seal = objectMapper.createObjectNode();
        seal.put("sealId", "integration-seal");
        seal.put("subjectType", "ASSET");
        seal.put("subjectKey", "ingestion-task:integration");
        seal.put("effectiveLevel", "INTERNAL");
        seal.put("snapshotVersion", 1L);
        seal.put("checksum", "0123456789abcdef0123456789abcdef");
        seal.put("sealedAt", "2026-07-28T00:00:00Z");
        return seal;
    }

    private ObjectNode buildJdbcConfig(String jdbcUrl, String table) {
        ObjectNode config = objectMapper.createObjectNode();
        config.put("targetDataSourceId", "00000000-0000-0000-0000-000000000123");
        ArrayNode columns = objectMapper.createArrayNode();
        columns.add("*");
        config.set("column", columns);
        ArrayNode connections = objectMapper.createArrayNode();
        ObjectNode connection = objectMapper.createObjectNode();
        ArrayNode jdbcUrls = objectMapper.createArrayNode();
        jdbcUrls.add(jdbcUrl);
        connection.set("jdbcUrl", jdbcUrls);
        ArrayNode tables = objectMapper.createArrayNode();
        tables.add(table);
        connection.set("table", tables);
        connections.add(connection);
        config.set("connection", connections);
        return config;
    }

    private void mockSourceResolver() {
        when(externalMetadata.getTableColumns(any(), org.mockito.ArgumentMatchers.anyString())).thenReturn(new java.util.ArrayList<>(List.of(
            new JdbcMetadataService.ColumnMeta("id", java.sql.Types.INTEGER, "int4", 10, 0),
            new JdbcMetadataService.ColumnMeta("name", java.sql.Types.VARCHAR, "varchar", 100, 0))));
        Map<String, Object> readerConfig = Map.of(
            "username", "test",
            "password", "test",
            "column", List.of("*"),
            "connection", List.of(Map.of("jdbcUrl", List.of("jdbc:postgresql://localhost:5432/testdb"), "table", List.of("source_table")))
        );
        when(sourceResolver.resolve(any(UUID.class), anyList()))
            .thenAnswer(call -> new IngestionSourceResolver.ResolvedSource("postgresqlreader",
                objectMapper.convertValue(readerConfig, new com.fasterxml.jackson.core.type.TypeReference<java.util.LinkedHashMap<String, Object>>() {}), null));
        when(sourceResolver.resolveJdbcInfo(any(UUID.class)))
            .thenReturn(new JdbcMetadataService.JdbcConnectionInfo(
                "jdbc:postgresql://localhost:5432/testdb", "test", "test", "org.postgresql.Driver", null, Map.of()
            ));
    }
}
