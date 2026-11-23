package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.infra.InfraSecretService;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.*;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named="DTS_F3_PG_URL",matches=".+")
class ModelRunPlanEstimatorPostgresIT {
    private final String schema="f3_batch_columns_"+UUID.randomUUID().toString().replace("-","");
    private final UUID dataSource=UUID.randomUUID();
    private ModelRunPlanEstimator estimator;

    private Connection open() throws Exception {
        assertThat(System.getenv("DTS_F3_PG_URL")).contains("/f3_");
        return DriverManager.getConnection(System.getenv("DTS_F3_PG_URL"),System.getenv("DTS_F3_PG_USER"),System.getenv("DTS_F3_PG_PASSWORD"));
    }

    @BeforeEach void seed() throws Exception {
        try(var connection=open();var statement=connection.createStatement()) {
            statement.execute("create schema "+schema);
            statement.execute("create table "+schema+".legacy (_dts_batch_id text, amount numeric)");
            statement.execute("create table "+schema+".ready (_dts_task_id text, _dts_batch_id text, amount numeric)");
            statement.execute("insert into " + schema + ".ready values ('11', 'batch-11', 42.50)");

            var catalogSource = new InfraDataSource();
            catalogSource.setId(dataSource);
            catalogSource.setType("POSTGRESQL");
            catalogSource.setJdbcUrl(System.getenv("DTS_F3_PG_URL"));
            catalogSource.setUsername(System.getenv("DTS_F3_PG_USER"));
            catalogSource.setSecureKeyVersion("test-key-version");

            var config = mock(DbtConfigService.class);
            var catalog = mock(InfraDataSourceRepository.class);
            var secrets = mock(InfraSecretService.class);
            when(config.loadRuntimeConfig()).thenReturn(new DbtConfigService.DbtWorkspaceConfig(
                true, "/project", "/profiles", "dts", "dev", dataSource, connection.getCatalog(), schema, Map.of()
            ));
            when(catalog.findById(dataSource)).thenReturn(Optional.of(catalogSource));
            when(secrets.readSecrets(catalogSource)).thenReturn(Map.of("password", System.getenv("DTS_F3_PG_PASSWORD")));

            estimator = new ModelRunPlanEstimator(new DbtTargetConnectionFactory(config, catalog, secrets), new ObjectMapper());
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
        var aggregate = new ModelRunPlanSqlCompiler.Query(
            UUID.randomUUID(), "select sum(amount) from " + schema + ".ready", true, false
        );
        assertThat(estimator.estimate(List.of(aggregate), List.of(fact("ready")), budget()).estimates())
            .extracting(Estimate::kind).containsExactly("INPUT", "MODEL");
        try (var connection = open(); var statement = connection.createStatement();
             var rows = statement.executeQuery("select _dts_task_id, _dts_batch_id, amount from " + schema + ".ready")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getString(1)).isEqualTo("11");
            assertThat(rows.getString(2)).isEqualTo("batch-11");
            assertThat(rows.getBigDecimal(3)).isEqualByComparingTo("42.50");
            assertThat(rows.next()).isFalse();
        }
    }

    private InputFact fact(String table) {
        return new InputFact(UUID.randomUUID(),"v1",11L,21L,"batch-11","ready".equals(table) ? 1L : 0L,schema,table,dataSource.toString(),null,Instant.EPOCH);
    }
    private Budget budget() {return new Budget(100,100,BigDecimal.valueOf(1_000_000),10,1);}
}
