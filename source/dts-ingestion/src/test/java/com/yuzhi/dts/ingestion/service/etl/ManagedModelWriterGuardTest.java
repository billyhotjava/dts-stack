package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import java.sql.Connection;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ManagedModelWriterGuardTest {
    private final JdbcMetadataService metadata=mock(JdbcMetadataService.class);
    private final ModelTargetGuard targets=mock(ModelTargetGuard.class);
    private final Connection connection=mock(Connection.class);
    private final ManagedModelWriterGuard guard=new ManagedModelWriterGuard(metadata,targets);
    private final IngestionTask task=new IngestionTask();
    private final ObjectMapper json=new ObjectMapper();
    @BeforeEach void setup() throws Exception {
        task.setDestinationConfig(json.createObjectNode().put("table","public.frontend_hint"));
        when(metadata.openConnection(any())).thenReturn(connection);
        when(connection.getCatalog()).thenReturn("warehouse");when(connection.getSchema()).thenReturn("public");
        when(metadata.getTableColumns(any(),anyString())).thenReturn(List.of());
    }
    private Map<String,Object> job(String table,boolean sql) throws Exception {
        var p=new LinkedHashMap<String,Object>();
        p.put("connection",List.of(Map.of("jdbcUrl",List.of("jdbc:postgresql://database:5432/warehouse"),"table",List.of(table))));
        p.put("username","test");p.put("password","synthetic");
        if(sql)p.put("preSql",List.of("truncate table public.ods_actual"));
        var writer=new LinkedHashMap<String,Object>();writer.put("name","postgresqlwriter");writer.put("parameter",p);
        return new LinkedHashMap<>(Map.of("job",Map.of("content",List.of(Map.of("writer",writer)))));
    }
    @Test void usesFinalWriterTargetEvenIfFrontendDoesNotBindAModel() throws Exception {
        guard.requireAllowed(task,job("public.ods_actual",false));
        verify(targets).requireUnboundAllowed(task,connection,"public","ods_actual");
        verify(targets,never()).validate(any(),any(),anyString(),anyString(),anyList());
        verify(metadata,never()).getTableColumns(any(),anyString());
    }
    @Test void managedTargetDenialStopsExecutionRatherThanFallingBackToUnmanaged() throws Exception {
        doThrow(new IllegalStateException("MODEL_INGESTION_MANAGED_TARGET_REQUIRES_BINDING")).when(targets).requireUnboundAllowed(task,connection,"public","ods_actual");
        assertThatThrownBy(()->guard.requireAllowed(task,job("public.ods_actual",false)))
            .hasMessageContaining("MODEL_INGESTION_MANAGED_TARGET_REQUIRES_BINDING");
        verify(metadata,never()).getTableColumns(any(),anyString());
    }
    @Test void boundJobRevalidatesActualIdentityAndRejectsCustomSql() throws Exception {
        task.setDestinationConfig(json.createObjectNode().set("modelTarget",json.createObjectNode()));
        guard.requireAllowed(task,job("public.ods_actual",false));
        verify(targets).validate(task,connection,"public","ods_actual",List.of());
        verify(targets,never()).requireUnboundAllowed(any(),any(),anyString(),anyString());
        assertThatThrownBy(()->guard.requireAllowed(task,job("public.ods_actual",true)))
            .hasMessageContaining("MODEL_INGESTION_CUSTOM_SQL_FORBIDDEN");
    }
    @Test void verifiesGeneratedStageAndSqlAgainstTheExecutionAndValidatesTheFinalTable() throws Exception {
        var binding = Map.<String,Object>of("schemaName","public","tableName","ods_actual","databaseName","warehouse",
            "modelSpecId",UUID.randomUUID().toString(),"physicalVersion",UUID.randomUUID().toString());
        task.setDestinationConfig(json.createObjectNode().set("modelTarget",json.valueToTree(binding)));
        task.setSyncMode("full_refresh");
        var execution = new com.yuzhi.dts.ingestion.domain.IngestionExecution();
        execution.setId(242L);
        var generated = job("public.ods_actual",false);
        var body = json.convertValue(generated,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
        AtomicModelRefreshPlan.configure(body,binding,Map.of("executionId",242));
        guard.requireAllowed(task,body,execution);
        verify(targets).validate(task,connection,"public","ods_actual",List.of());
        verify(metadata).getTableColumns(any(),eq("public.ods_actual"));
        execution.setId(243L);
        assertThatThrownBy(()->guard.requireAllowed(task,body,execution)).hasMessageContaining("IDENTITY_MISMATCH");
        execution.setId(242L);
        var modified = json.valueToTree(body);
        ((com.fasterxml.jackson.databind.node.ObjectNode) modified.at("/job/content/0/writer/parameter"))
            .putArray("preSql").add("select 1");
        assertThatThrownBy(()->guard.requireAllowed(task,json.convertValue(modified,
            new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}),execution)).hasMessageContaining("CUSTOM_SQL_FORBIDDEN");
    }
    @Test void rejectsAnAmbiguousOrUnsafeWriterBeforePolicyOrTargetSql() throws Exception {
        assertThatThrownBy(()->guard.requireAllowed(task,job("public.ods_actual;drop",false)))
            .hasMessageContaining("MODEL_INGESTION_TARGET_IDENTITY_REQUIRED");
        verifyNoInteractions(targets);
        assertThatThrownBy(()->guard.requireAllowed(task,Map.of("job",Map.of("content","not-a-list"))))
            .hasMessageContaining("MODEL_INGESTION_JOB_INVALID");
        assertThatThrownBy(()->guard.requireAllowed(task,Map.of("job",Map.of("content",Collections.nCopies(ManagedModelWriterGuard.MAX_TARGETS_PER_JOB + 1,Map.of())))))
            .hasMessageContaining("INGESTION_JOB_TARGET_LIMIT_EXCEEDED")
            .hasMessageContaining(String.valueOf(ManagedModelWriterGuard.MAX_TARGETS_PER_JOB));
    }

    @Test void allowsMoreThan100UnboundTablesReusingOneConnectionAndBatchedPolicyCheck() throws Exception {
        List<Map<String, Object>> contents = new ArrayList<>();
        for (int i = 1; i <= 162; i++) {
            var p = new LinkedHashMap<String, Object>();
            p.put("connection", List.of(Map.of("jdbcUrl", List.of("jdbc:postgresql://database:5432/warehouse"), "table", List.of("public.ods_prs_t_" + i))));
            p.put("username", "test");
            p.put("password", "synthetic");
            var writer = new LinkedHashMap<String, Object>();
            writer.put("name", "postgresqlwriter");
            writer.put("parameter", p);
            contents.add(Map.of("writer", writer));
        }
        guard.requireAllowed(task, new LinkedHashMap<>(Map.of("job", Map.of("content", contents))));
        verify(metadata, times(1)).openConnection(any());
        verify(connection, times(1)).close();
        verify(targets, times(1)).requireUnboundAllowedBatch(eq(task), eq(connection), argThat(list -> list.size() == 162));
        verify(targets, never()).requireUnboundAllowed(any(), any(), anyString(), anyString());
    }
    @Test void platformFailureIsNotTreatedAsAnUnmanagedTarget() throws Exception {
        doThrow(new IllegalStateException("PLATFORM_TIMEOUT")).when(targets).requireUnboundAllowed(any(),any(),anyString(),anyString());
        assertThatThrownBy(()->guard.requireAllowed(task,job("public.ods_actual",false))).hasRootCauseMessage("PLATFORM_TIMEOUT");
    }
    @Test void uppercaseAndQuotedTargetsUsePostgresFoldingBeforePolicy()throws Exception {
        guard.requireAllowed(task,job("PUBLIC.ODS_ACTUAL",false));
        verify(targets).requireUnboundAllowed(task,connection,"public","ods_actual");
        guard.requireAllowed(task,job("\"Mixed\".\"ODS_Actual\"",false));
        verify(targets).requireUnboundAllowed(task,connection,"Mixed","ODS_Actual");
    }
    @Test void missingJdbcUrlCannotSkipManagedTargetProtection() {
        Map<String,Object> writer=Map.of("name","postgresqlwriter","parameter",Map.of("table",List.of("ods_actual")));
        var job=Map.<String,Object>of("job",Map.of("content",List.of(Map.of("writer",writer))));
        assertThatThrownBy(()->guard.requireAllowed(task,job)).hasMessageContaining("MODEL_INGESTION_TARGET_IDENTITY_REQUIRED");
        verifyNoInteractions(targets);
    }

}
