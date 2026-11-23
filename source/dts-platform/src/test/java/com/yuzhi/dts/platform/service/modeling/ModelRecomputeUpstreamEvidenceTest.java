package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory.RuntimeTarget;
import com.yuzhi.dts.platform.service.modeling.ModelRecomputeInputEvidence.Status;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.ConfirmedTable;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Target;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.UpstreamInput;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.View;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Pin;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Relation;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ModelRecomputeUpstreamEvidenceTest {

    private static final String TENANT = "tenant-a";
    private static final String ENVIRONMENT = "dev";
    private static final String TARGET_KEY = "postgres-primary";
    private static final String DATABASE = "warehouse";
    private static final String SCHEMA = "dwd";
    private static final UUID PLAN = UUID.randomUUID();
    private static final UUID BINDING = UUID.randomUUID();
    private static final UUID DATA_SOURCE = UUID.randomUUID();
    private static final Instant COMMITTED = Instant.parse("2026-11-23T00:00:00Z");
    private final ModelingSourceScopeGuard access = mock(ModelingSourceScopeGuard.class);
    private final ModelMaterializationSourceSnapshotRepository snapshots = mock(ModelMaterializationSourceSnapshotRepository.class);
    private final DbtTargetConnectionFactory targets = mock(DbtTargetConnectionFactory.class);
    private final ModelMaterializationProperties properties = new ModelMaterializationProperties();
    private final RuntimeTarget runtime = new RuntimeTarget(DATA_SOURCE, DATABASE, SCHEMA, "POSTGRESQL", "unused", "unused", "unused", "credential-1");
    private final ModelRecomputeUpstreamEvidence evidence = new ModelRecomputeUpstreamEvidence(access, snapshots, targets, properties);

    @BeforeEach
    void target() {
        properties.setExecutionTargetKey(TARGET_KEY);
        properties.setAdapter("postgres");
        when(targets.resolveRuntimeTarget()).thenReturn(runtime);
    }

    @Test
    void distinguishesNewerAndUnchangedExactReceiptsWithOneWarehouseRead() throws Exception {
        var budget = historical("budget");
        var unchanged = historical("funds");
        var newer = newer(budget);
        var comparisonPlan = plan(List.of(budget, unchanged));
        var ids = List.of(budget.pin().modelSpecId(), unchanged.pin().modelSpecId()).stream().sorted().toList();
        when(snapshots.findBindingDependencyRelations(TENANT, BINDING, ids)).thenReturn(List.of(relation(newer), relation(unchanged)));
        var connection = connectAndReturn(List.of(newer, unchanged));

        var comparisons = evidence.compareByUpstream(TENANT, PLAN, BINDING, ENVIRONMENT, TARGET_KEY, List.of(comparisonPlan));

        assertThat(comparisons.get(budget).status()).isEqualTo(Status.CHANGED);
        assertThat(comparisons.get(unchanged).status()).isEqualTo(Status.MATCH);
        verify(access).requireModels(TENANT, PLAN, ids);
        verify(snapshots).findBindingDependencyRelations(TENANT, BINDING, ids);
        verify(targets).open(runtime);
        verify(connection).setReadOnly(true);
        var sql = ArgumentCaptor.forClass(String.class);
        verify(connection, times(1)).prepareStatement(sql.capture());
        assertThat(sql.getValue()).contains("__dts_control.model_data_receipt", "tenant_id=?", "environment=?",
            "execution_target_key=?", "model_spec_id in (?,?)", "limit 101");
    }

    @Test
    void committedWarehouseMarkerRequiresMatchingVerifiedPlatformRunGroup() throws Exception {
        var previous = historical("budget");
        when(snapshots.findBindingDependencyRelations(TENANT, BINDING, List.of(previous.pin().modelSpecId())))
            .thenReturn(List.of(relation(previous)));
        connectAndReturn(List.of(newer(previous)));
        var plan = plan(List.of(previous));

        assertThat(evidence.compareByUpstream(TENANT, PLAN, BINDING, ENVIRONMENT, TARGET_KEY, List.of(plan)).get(previous).status())
            .isEqualTo(Status.UNKNOWN);
    }

    @Test
    void checksExactPinsAndPhysicalOnlyEvidenceBeforeOpeningTheWarehouse() throws SQLException {
        var previous = historical("budget");
        var physical = new UpstreamInput(previous.pin(), null, null, DATABASE, SCHEMA, "budget", 0, COMMITTED,
            new ConfirmedTable(UUID.randomUUID(), 99L, "schema-fingerprint", "digest"));
        var wrongVersion = new Pin(previous.pin().modelSpecId(), 2, "e".repeat(64), 2, "f".repeat(64), previous.pin().dbtUniqueId());
        var wrongVersionReceipt = new UpstreamInput(wrongVersion, UUID.randomUUID(), "1".repeat(64), DATABASE, SCHEMA, "budget", 10, COMMITTED);
        when(snapshots.findBindingDependencyRelations(TENANT, BINDING, List.of(previous.pin().modelSpecId())))
            .thenReturn(List.of(relation(wrongVersionReceipt)));

        assertThat(evidence.compareByUpstream(TENANT, PLAN, BINDING, ENVIRONMENT, TARGET_KEY, List.of(plan(List.of(previous, physical)))))
            .hasSize(2).allSatisfy((input, comparison) -> assertThat(comparison.status()).isEqualTo(Status.UNKNOWN));
        verify(targets, times(0)).open(runtime);
    }

    @Test
    void unauthorizedDependencyDoesNotReadTheWarehouseOrItsRelationMetadata() throws SQLException {
        var previous = historical("budget");
        org.mockito.Mockito.doThrow(new ModelSpecException("MODEL_SPEC_NOT_FOUND", "不可见", ModelSpecException.Kind.NOT_FOUND))
            .when(access).requireModels(TENANT, PLAN, List.of(previous.pin().modelSpecId()));

        assertThat(evidence.compareByUpstream(TENANT, PLAN, BINDING, ENVIRONMENT, TARGET_KEY, List.of(plan(List.of(previous))))
            .get(previous).status()).isEqualTo(Status.UNKNOWN);
        verifyNoInteractions(snapshots);
        verify(targets, times(0)).open(runtime);
    }

    private static UpstreamInput historical(String table) {
        var pin = new Pin(UUID.randomUUID(), 1, "a".repeat(64), 2, "b".repeat(64), "model.dts." + table);
        return new UpstreamInput(pin, UUID.randomUUID(), "c".repeat(64), DATABASE, SCHEMA, table, 10, COMMITTED);
    }

    private static UpstreamInput newer(UpstreamInput previous) {
        return new UpstreamInput(previous.pin(), UUID.randomUUID(), "d".repeat(64), previous.databaseName(), previous.schemaName(),
            previous.identifier(), 12, COMMITTED.plusSeconds(60));
    }

    private static Relation relation(UpstreamInput receipt) {
        return new Relation(receipt.pin(), TARGET_KEY, "postgres", receipt.databaseName(), receipt.schemaName(), receipt.identifier(), true,
            receipt.dataRunGroupId(), receipt.committedAt().plusSeconds(1));
    }

    private static View plan(List<UpstreamInput> upstreams) {
        return new View(UUID.randomUUID(), PLAN, BINDING, 1, ENVIRONMENT, TARGET_KEY, new Target(DATA_SOURCE, DATABASE, SCHEMA, "credential-1"),
            "scope", "deployment", "bundle", "checksum", null, List.of(), upstreams, List.of(), COMMITTED, COMMITTED.plusSeconds(60), UUID.randomUUID());
    }

    private Connection connectAndReturn(List<UpstreamInput> receipts) throws SQLException {
        var connection = mock(Connection.class);
        var statement = mock(PreparedStatement.class);
        var rows = mock(ResultSet.class);
        when(targets.open(runtime)).thenReturn(connection);
        when(connection.getCatalog()).thenReturn(DATABASE);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(rows);
        var index = new AtomicInteger(-1);
        when(rows.next()).thenAnswer(call -> index.incrementAndGet() < receipts.size());
        when(rows.getObject("model_spec_id", UUID.class)).thenAnswer(call -> receipts.get(index.get()).pin().modelSpecId());
        when(rows.getInt("model_revision")).thenAnswer(call -> receipts.get(index.get()).pin().modelRevision());
        when(rows.getInt("implementation_revision")).thenAnswer(call -> receipts.get(index.get()).pin().implementationRevision());
        when(rows.getString("model_checksum")).thenAnswer(call -> receipts.get(index.get()).pin().modelChecksum());
        when(rows.getString("implementation_checksum")).thenAnswer(call -> receipts.get(index.get()).pin().implementationChecksum());
        when(rows.getString("dbt_unique_id")).thenAnswer(call -> receipts.get(index.get()).pin().dbtUniqueId());
        when(rows.getObject("run_group_id", UUID.class)).thenAnswer(call -> receipts.get(index.get()).dataRunGroupId());
        when(rows.getString("plan_checksum")).thenAnswer(call -> receipts.get(index.get()).receiptChecksum());
        when(rows.getString("database_name")).thenAnswer(call -> receipts.get(index.get()).databaseName());
        when(rows.getString("schema_name")).thenAnswer(call -> receipts.get(index.get()).schemaName());
        when(rows.getString("identifier")).thenAnswer(call -> receipts.get(index.get()).identifier());
        when(rows.getTimestamp("committed_at")).thenAnswer(call -> Timestamp.from(receipts.get(index.get()).committedAt()));
        return connection;
    }
}
