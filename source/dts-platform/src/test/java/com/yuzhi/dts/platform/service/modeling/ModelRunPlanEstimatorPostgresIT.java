package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.*;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named="DTS_F3_PG_URL",matches=".+")
class ModelRunPlanEstimatorPostgresIT {
    private final String schema="f3_batch_columns_"+UUID.randomUUID().toString().replace("-","");
    private final UUID dataSource=UUID.randomUUID();
    private final DbtTargetConnectionFactory targets=mock(DbtTargetConnectionFactory.class);
    private final ModelRunPlanEstimator estimator=new ModelRunPlanEstimator(targets,new ObjectMapper());

    private Connection open() throws Exception {
        assertThat(System.getenv("DTS_F3_PG_URL")).contains("/f3_");
        return DriverManager.getConnection(System.getenv("DTS_F3_PG_URL"),System.getenv("DTS_F3_PG_USER"),System.getenv("DTS_F3_PG_PASSWORD"));
    }

    @BeforeEach void seed() throws Exception {
        try(var connection=open();var statement=connection.createStatement()) {
            statement.execute("create schema "+schema);
            statement.execute("create table "+schema+".legacy (_dts_batch_id text, amount numeric)");
            statement.execute("create table "+schema+".ready (_dts_task_id text, _dts_batch_id text, amount numeric)");
            var target=new DbtTargetConnectionFactory.RuntimeTarget(dataSource,connection.getCatalog(),schema,"postgres",
                System.getenv("DTS_F3_PG_URL"),System.getenv("DTS_F3_PG_USER"),System.getenv("DTS_F3_PG_PASSWORD"),"test-credential");
            when(targets.resolveRuntimeTarget()).thenReturn(target);
            when(targets.open(target)).thenAnswer(call -> open());
        }
    }

    @AfterEach void cleanup() throws Exception {
        try(var connection=open();var statement=connection.createStatement()) {statement.execute("drop schema "+schema+" cascade");}
    }

    @Test void rejectsLegacyApiTableWhenSelectingABatchWithAnActionableError() {
        assertThatThrownBy(() -> estimator.requireInputTarget(fact("legacy")))
            .isInstanceOf(ModelSpecException.class)
            .satisfies(failure -> assertThat(((ModelSpecException)failure).code()).isEqualTo("MODEL_RUN_INPUT_BATCH_COLUMNS_REQUIRED"));
    }

    @Test void estimateRejectsMissingBatchColumnsBeforeRunningExplain() {
        assertThatThrownBy(() -> estimator.estimate(List.of(),List.of(fact("legacy")),budget()))
            .isInstanceOf(ModelSpecException.class)
            .satisfies(failure -> assertThat(((ModelSpecException)failure).code()).isEqualTo("MODEL_RUN_INPUT_BATCH_COLUMNS_REQUIRED"));
    }

    @Test void acceptsReadyTableWithoutChangingItsStructureOrRows() throws Exception {
        estimator.requireInputTarget(fact("ready"));
        assertThat(estimator.estimate(List.of(),List.of(fact("ready")),budget()).estimates()).hasSize(1);
        try(var connection=open();var statement=connection.createStatement();
            var rows=statement.executeQuery("select count(*) from information_schema.columns where table_schema='"+schema+"' and table_name='ready'")) {
            assertThat(rows.next()).isTrue();assertThat(rows.getInt(1)).isEqualTo(3);
        }
    }

    private InputFact fact(String table) {
        return new InputFact(UUID.randomUUID(),"v1",11L,21L,"batch-11",0L,schema,table,dataSource.toString(),null,Instant.EPOCH);
    }
    private Budget budget() {return new Budget(100,100,BigDecimal.valueOf(1_000_000),10,1);}
}
