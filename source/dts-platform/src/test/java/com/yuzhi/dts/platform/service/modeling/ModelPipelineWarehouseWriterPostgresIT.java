package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory.RuntimeTarget;
import com.yuzhi.dts.platform.service.modeling.ModelPipelineDataStageExecutor.BatchInput;
import com.yuzhi.dts.platform.service.modeling.ModelPipelineDataStageExecutor.TargetIdentity;
import com.yuzhi.dts.platform.service.modeling.ModelPipelineDataStageExecutor.WriteResult;
import com.yuzhi.dts.platform.service.modeling.ModelPipelineWarehouseWriter.Output;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ModelPipelineWarehouseWriterPostgresIT {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17.6");

    private ModelPipelineWarehouseWriter writer;
    private RuntimeTarget runtime;
    private TargetIdentity pin;
    private CatalogDataset input;
    private CatalogDataset first;
    private CatalogDataset second;

    @BeforeEach
    void setup() throws SQLException {
        var factory = mock(DbtTargetConnectionFactory.class);
        UUID source = UUID.randomUUID();
        runtime = new RuntimeTarget(source, postgres.getDatabaseName(), "dwd", "postgres",
            postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword(), "credential-1");
        when(factory.open(runtime)).thenAnswer(unused -> connect());
        writer = new ModelPipelineWarehouseWriter(factory, new ObjectMapper());
        pin = new TargetIdentity(source, postgres.getDatabaseName(), "credential-1", "local-test");
        input = asset("ods", "orders");
        first = asset("dwd", "all_orders");
        second = asset("dwd", "positive_orders");

        try (var connection = connect(); var sql = connection.createStatement()) {
            sql.execute("drop schema if exists __dts_control cascade");
            sql.execute("drop schema if exists ods cascade");
            sql.execute("drop schema if exists dwd cascade");
            sql.execute("create schema ods");
            sql.execute("create schema dwd");
            sql.execute("create table ods.orders(id int primary key)");
            sql.execute("insert into ods.orders select generate_series(1, 315)");
            sql.execute("create table dwd.all_orders(id int primary key)");
            sql.execute("create table dwd.positive_orders(id int primary key check(id > 0))");
        }
    }

    @Test
    void commitsCompleteResultsForTwoTargetsAndReplaysReceiptWithoutExtraRows() throws SQLException {
        UUID runId = UUID.randomUUID();
        List<Output> outputs = List.of(
            output("all", first, "select id from ods.orders"),
            output("some", second, "select id from ods.orders where id <= 150"));
        var expected = List.of(new WriteResult("all", first.getId(), 315), new WriteResult("some", second.getId(), 150));

        assertThat(writer.write(runtime, pin, "tenant", runId, "outputs", outputs)).isEqualTo(expected);
        assertThat(writer.write(runtime, pin, "tenant", runId, "outputs", outputs)).isEqualTo(expected);
        assertThat(count("dwd.all_orders")).isEqualTo(315);
        assertThat(count("dwd.positive_orders")).isEqualTo(150);
        assertThat(count("__dts_control.pipeline_stage_group_receipt")).isEqualTo(1);

        assertThatThrownBy(() -> writer.write(runtime, pin, "tenant", runId, "outputs",
            List.of(output("all", first, "select id from ods.orders where id < 150"))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不同的输入版本");
        assertThat(count("dwd.all_orders")).isEqualTo(315);
    }

    @Test
    void failedSecondTargetRollsBackBothTargetsAndAllowsTheSameRunToProceed() throws SQLException {
        UUID runId = UUID.randomUUID();
        List<Output> outputs = List.of(
            output("all", first, "select id from ods.orders"),
            output("some", second, "select -id as id from ods.orders")
        );

        assertThatThrownBy(() -> writer.write(runtime, pin, "tenant", runId, "outputs", outputs))
            .isInstanceOf(IllegalStateException.class)
            .hasCauseInstanceOf(SQLException.class);
        assertThat(count("dwd.all_orders")).isZero();
        assertThat(count("dwd.positive_orders")).isZero();

        List<Output> corrected = List.of(outputs.getFirst(), output("some", second, "select id from ods.orders"));
        assertThat(writer.write(runtime, pin, "tenant", runId, "outputs", corrected)).hasSize(2);
        assertThat(count("dwd.all_orders")).isEqualTo(315);
        assertThat(count("dwd.positive_orders")).isEqualTo(315);
        assertThat(count("__dts_control.pipeline_stage_group_receipt")).isEqualTo(1);
    }

    @Test
    void onlyWritesThePinnedIngestionBatchAndRequiresItsCommittedRowCount() throws SQLException {
        try (var connection = connect(); var sql = connection.createStatement()) {
            sql.execute("alter table ods.orders add column _dts_task_id text, add column _dts_batch_id text");
            sql.execute("update ods.orders set _dts_task_id='17', _dts_batch_id='new' where id <= 150");
            sql.execute("update ods.orders set _dts_task_id='18', _dts_batch_id='new' where id > 150 and id <= 250");
            sql.execute("update ods.orders set _dts_task_id='17', _dts_batch_id='old' where id > 250");
        }
        String selected = "select id from ods.orders where _dts_task_id='17' and _dts_batch_id='new'";
        Output outdated = new Output("all", first, List.of("id"), selected, List.of(input), List.of(new BatchInput(input, 17L, "new", 151L)));
        UUID runId = UUID.randomUUID();
        assertThatThrownBy(() -> writer.write(runtime, pin, "tenant", runId, "outputs", List.of(outdated)))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("批次已变化");
        assertThat(count("dwd.all_orders")).isZero();

        Output matching = new Output("all", first, List.of("id"), selected, List.of(input), List.of(new BatchInput(input, 17L, "new", 150L)));
        assertThat(writer.write(runtime, pin, "tenant", runId, "outputs", List.of(matching)))
            .containsExactly(new WriteResult("all", first.getId(), 150));
        assertThat(count("dwd.all_orders")).isEqualTo(150);
    }

    private CatalogDataset asset(String schema, String table) {
        var result = new CatalogDataset();
        result.setId(UUID.randomUUID());
        result.setSourceId(pin.sourceId());
        result.setHiveDatabase(schema);
        result.setHiveTable(table);
        return result;
    }

    private Output output(String stage, CatalogDataset dataset, String select) {
        return new Output(stage, dataset, List.of("id"), select, List.of(input), List.of());
    }

    private int count(String table) throws SQLException {
        try (var connection = connect(); var statement = connection.createStatement();
             var rows = statement.executeQuery("select count(*) from " + table)) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }
}
