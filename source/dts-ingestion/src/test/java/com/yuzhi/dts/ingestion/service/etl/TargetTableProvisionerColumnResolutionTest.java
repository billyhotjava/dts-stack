package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionSchemaSnapshot;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class TargetTableProvisionerColumnResolutionTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldPreserveJdbcTypesWhenExplicitColumnsAreSelected() {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        IngestionSchemaSnapshotService snapshotService = mock(IngestionSchemaSnapshotService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            new ObjectMapper(),
            snapshotService,
            mock(IngestionSourceResolver.class)
        );
        JdbcMetadataService.JdbcConnectionInfo sourceInfo = new JdbcMetadataService.JdbcConnectionInfo(
            "jdbc:postgresql://127.0.0.1:5432/source",
            "user",
            "pwd",
            "org.postgresql.Driver",
            null,
            Map.of()
        );
        when(metadataService.getTableColumns(sourceInfo, "public.orders")).thenReturn(List.of(
            new JdbcMetadataService.ColumnMeta("id", Types.BIGINT, "BIGINT", null, null),
            new JdbcMetadataService.ColumnMeta("amount", Types.NUMERIC, "NUMERIC", 18, 2),
            new JdbcMetadataService.ColumnMeta("created_at", Types.TIMESTAMP, "TIMESTAMP", null, null)
        ));

        List<JdbcMetadataService.ColumnMeta> columns = provisioner.resolveColumns(
            sourceInfo,
            "public.orders",
            Map.of("column", List.of("amount", "created_at"))
        );

        assertThat(columns).extracting(JdbcMetadataService.ColumnMeta::name)
            .containsExactly("amount", "created_at");
        assertThat(columns.get(0).jdbcType()).isEqualTo(Types.NUMERIC);
        assertThat(columns.get(0).columnSize()).isEqualTo(18);
        assertThat(columns.get(0).decimalDigits()).isEqualTo(2);
        assertThat(columns.get(1).jdbcType()).isEqualTo(Types.TIMESTAMP);
    }

    @Test
    void shouldFallbackToTextWhenExplicitColumnMetadataIsUnavailable() {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            new ObjectMapper(),
            mock(IngestionSchemaSnapshotService.class),
            mock(IngestionSourceResolver.class)
        );
        JdbcMetadataService.JdbcConnectionInfo sourceInfo = new JdbcMetadataService.JdbcConnectionInfo(
            null,
            null,
            null,
            null,
            null,
            Map.of()
        );

        List<JdbcMetadataService.ColumnMeta> columns = provisioner.resolveColumns(
            sourceInfo,
            "orders",
            Map.of("column", List.of("amount"))
        );

        assertThat(columns).hasSize(1);
        assertThat(columns.get(0).name()).isEqualTo("amount");
        assertThat(columns.get(0).jdbcType()).isEqualTo(Types.VARCHAR);
        assertThat(columns.get(0).typeName()).isEqualTo("TEXT");
    }

    @Test
    void shouldResolveManagedDestinationCredentialsForProvisioning() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        IngestionSchemaSnapshotService snapshotService = mock(IngestionSchemaSnapshotService.class);
        IngestionSourceResolver sourceResolver = mock(IngestionSourceResolver.class);
        UUID targetDataSourceId = UUID.fromString("a0000000-0000-0000-0000-000000000001");
        JdbcMetadataService.JdbcConnectionInfo managedTarget = new JdbcMetadataService.JdbcConnectionInfo(
            "jdbc:postgresql://dts-pg:5432/biadmin",
            "biadmin",
            "managed-password",
            "org.postgresql.Driver",
            null,
            Map.of()
        );
        when(sourceResolver.resolveJdbcInfo(targetDataSourceId)).thenReturn(managedTarget);
        targetConnection(metadataService, false);
        when(metadataService.getTableColumns(any(), eq("orders"))).thenReturn(List.of(column("id")));
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            snapshotService,
            sourceResolver
        );
        IngestionTask task = task(List.of("orders"), List.of("ods_orders"));
        task.setDestinationConfig(objectMapper.valueToTree(Map.of(
            "targetDataSourceId",
            targetDataSourceId.toString(),
            "table",
            List.of("ods_orders"),
            "column",
            List.of("*")
        )));

        provisioner.ensureTargetTables(task);

        verify(sourceResolver).resolveJdbcInfo(targetDataSourceId);
        ArgumentCaptor<JdbcMetadataService.JdbcConnectionInfo> targetInfo = ArgumentCaptor.forClass(
            JdbcMetadataService.JdbcConnectionInfo.class
        );
        verify(metadataService).openConnection(targetInfo.capture());
        assertThat(targetInfo.getValue().jdbcUrl()).isEqualTo("jdbc:postgresql://dts-pg:5432/biadmin?sslmode=disable");
        assertThat(targetInfo.getValue().username()).isEqualTo("biadmin");
        assertThat(targetInfo.getValue().password()).isEqualTo("managed-password");
        assertThat(task.getDestinationConfig().has("password")).isFalse();
    }

    @Test
    void shouldPreserveCompleteDtsNamedSourceFieldsByRenamingThem() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        IngestionSchemaSnapshotService snapshotService = mock(IngestionSchemaSnapshotService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            snapshotService,
            mock(IngestionSourceResolver.class)
        );
        Connection targetConnection = targetConnection(metadataService, false);

        when(metadataService.getTableColumns(any(), eq("ods_orders"))).thenReturn(managedOdsColumns("id", "amount"));

        provisioner.ensureTargetTables(task(
            List.of("ods_orders"),
            List.of("ods_copy_orders")
        ));

        Statement statement = targetConnection.createStatement();
        org.mockito.ArgumentCaptor<String> sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(statement).execute(sql.capture());
        assertThat(sql.getValue())
            .contains("\"id\"")
            .contains("\"amount\"")
            .contains("\"_dts_source_system_2\"")
            .contains("\"_dts_task_id_2\"");
        assertThat(occurrences(sql.getValue(), "\"_dts_source_system\"")).isEqualTo(1);
    }

    @Test
    void shouldPreservePartialDtsNameCollisionWithoutDroppingExistingTarget() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        IngestionSchemaSnapshotService snapshotService = mock(IngestionSchemaSnapshotService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            snapshotService,
            mock(IngestionSourceResolver.class)
        );
        Connection targetConnection = targetConnection(metadataService, true);

        when(metadataService.getTableColumns(any(), eq("orders"))).thenReturn(List.of(column("id")));
        when(metadataService.getTableColumns(any(), eq("broken_orders"))).thenReturn(List.of(column("id"), column("_dts_source_system")));

        provisioner.ensureTargetTables(task(
            List.of("orders", "broken_orders"),
            List.of("ods_orders", "ods_broken_orders")
        ));

        verify(targetConnection.createStatement(), never()).execute(org.mockito.ArgumentMatchers.startsWith("DROP TABLE"));
        verify(targetConnection.createStatement(), atLeastOnce()).execute(
            org.mockito.ArgumentMatchers.contains("\"_dts_source_system_2\"")
        );
    }

    @Test
    void shouldPreserveSourceWithOnlyDtsNamedFields() {
        assertThat(DtsOdsTechnicalColumns.businessColumns(managedOdsColumns()))
            .extracting(JdbcMetadataService.ColumnMeta::name)
            .containsExactly(
                "_dts_source_system_2",
                "_dts_source_table_2",
                "_dts_import_time_2",
                "_dts_batch_id_2",
                "_dts_execution_id_2",
                "_dts_task_id_2"
            );
    }

    @Test
    void shouldRejectPartialTableMappingBeforeOpeningTargetConnection() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            mock(IngestionSchemaSnapshotService.class),
            mock(IngestionSourceResolver.class)
        );
        IngestionTask task = task(List.of("orders", "customers"), List.of("ods_orders", "ods_customers"));
        task.setTableMapping(objectMapper.valueToTree(List.of(
            Map.of("source", "orders", "target", "ods_orders"),
            Map.of("source", "customers", "target", "")
        )));

        assertThatThrownBy(() -> provisioner.ensureTargetTables(task))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("create table mapping validation failed");

        verify(metadataService, never()).openConnection(any());
    }

    @Test
    void shouldRollbackPostgresFullRefreshWhenCreateFails() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        IngestionSchemaSnapshotService snapshotService = mock(IngestionSchemaSnapshotService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            snapshotService,
            mock(IngestionSourceResolver.class)
        );
        Connection targetConnection = targetConnection(metadataService, false);
        Statement statement = targetConnection.createStatement();
        when(targetConnection.getAutoCommit()).thenReturn(true);
        when(metadataService.getTableColumns(any(), eq("orders"))).thenReturn(List.of(column("id")));
        doThrow(new java.sql.SQLException("create failed"))
            .when(statement)
            .execute(org.mockito.ArgumentMatchers.argThat(sql -> sql != null && sql.startsWith("create table")));

        assertThatThrownBy(() -> provisioner.ensureTargetTables(task(
            List.of("orders"),
            List.of("ods_orders")
        )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("create failed");

        verify(targetConnection).setAutoCommit(false);
        verify(targetConnection).rollback();
        verify(targetConnection, never()).commit();
        verify(snapshotService, never()).saveSnapshot(
            any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()
        );
    }

    @Test
    void shouldDropExistingCreateNewTargetBeforeRecreatingWithoutCascade() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            snapshotsOwning(7L, "public", "ods_orders"),
            mock(IngestionSourceResolver.class)
        );
        Connection targetConnection = targetConnection(metadataService, true);
        Statement statement = targetConnection.createStatement();
        IngestionTask task = managedFileTask("create_new", true);
        task.setId(7L);
        mockPhysicalColumnNames(targetConnection, "order_no", "amount");

        provisioner.ensureTargetTables(task);

        // Task replacement preserves the physical table; publication replaces only this task's batch.
        verify(statement, never()).execute(org.mockito.ArgumentMatchers.startsWith("DROP TABLE"));
        verify(statement, never()).execute(org.mockito.ArgumentMatchers.startsWith("create table"));
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(statement, atLeastOnce()).execute(sql.capture());
        assertThat(sql.getAllValues()).noneMatch(value -> value.toUpperCase(Locale.ROOT).contains("CASCADE"));
        verify(targetConnection).commit();
    }

    @Test
    void shouldKeepOwnedCreateNewTargetWhenAppendingFiles() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            snapshotsOwning(7L, "public", "ods_orders"),
            mock(IngestionSourceResolver.class)
        );
        Connection targetConnection = targetConnection(metadataService, true);
        Statement statement = targetConnection.createStatement();
        IngestionTask task = managedFileTask("create_new", false, "append");
        task.setId(7L);
        mockPhysicalColumnNames(targetConnection, "order_no", "amount");

        provisioner.ensureTargetTables(task);

        verify(statement, never()).execute(org.mockito.ArgumentMatchers.startsWith("DROP TABLE"));
        verify(statement, never()).execute(org.mockito.ArgumentMatchers.startsWith("create table"));
        verify(targetConnection).commit();
    }

    @Test
    void shouldRejectConfirmedRecreateBeforeMutatingTableWhenPlatformPolicyIsUnavailable() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        ModelTargetGuard targetGuard = mock(ModelTargetGuard.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            mock(IngestionSchemaSnapshotService.class),
            mock(IngestionSourceResolver.class),
            targetGuard
        );
        Connection target = targetConnection(metadataService, true);
        Statement sql = target.createStatement();
        IngestionTask task = managedFileTask("recreate_existing", true);
        when(targetGuard.checkUnboundTarget(task, target, "public", "ods_orders"))
            .thenReturn(new ModelTargetGuard.UnboundTargetPolicy(true, false, false));

        assertThatThrownBy(() -> provisioner.ensureTargetTables(task))
            .hasMessageContaining("MODEL_INGESTION_TARGET_POLICY_UNAVAILABLE")
            .hasMessageContaining("全量重建");

        verify(sql, never()).execute(any());
        verify(target, never()).commit();
        verify(target).rollback();
    }

    @Test
    void shouldRejectAppendingTogetherWithRecreate() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            snapshotsOwning(7L, "public", "ods_orders"),
            mock(IngestionSourceResolver.class)
        );
        Connection targetConnection = targetConnection(metadataService, true);
        Statement statement = targetConnection.createStatement();
        IngestionTask task = managedFileTask("recreate_existing", true, "append");
        task.setId(7L);

        assertThatThrownBy(() -> provisioner.ensureTargetTables(task))
            .hasMessageContaining("不能与“全量重建原表”同时使用");
        verify(statement, never()).execute(org.mockito.ArgumentMatchers.startsWith("DROP TABLE"));
    }

    @Test
    void shouldRollbackCreateNewDropWhenReplacementCreateFails() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            snapshotsOwning(7L, "public", "ods_orders"),
            mock(IngestionSourceResolver.class)
        );
        Connection targetConnection = targetConnection(metadataService, false);
        Statement statement = targetConnection.createStatement();
        doThrow(new java.sql.SQLException("replacement create failed"))
            .when(statement)
            .execute(org.mockito.ArgumentMatchers.startsWith("create table"));
        IngestionTask task = managedFileTask("create_new", true);
        task.setId(7L);

        assertThatThrownBy(() -> provisioner.ensureTargetTables(task))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("replacement create failed");

        verify(statement, never()).execute(org.mockito.ArgumentMatchers.startsWith("DROP TABLE"));
        verify(targetConnection).rollback();
        verify(targetConnection, never()).commit();
    }

    @Test
    void shouldReconcileExistingTableWithEnsureColumnsInsteadOfRejectingForeignCreateNew() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            snapshotsOwning(7L, "public", "ods_customers"),
            mock(IngestionSourceResolver.class)
        );
        Connection targetConnection = targetConnection(metadataService, true);
        Statement statement = targetConnection.createStatement();
        IngestionTask task = managedFileTask("create_new", false);
        task.setId(7L);
        ((ObjectNode) task.getSourceConfig().path("_fileLanding")).put("structureMode", "manual").remove("referenceTable");

        provisioner.ensureTargetTables(task);

        verify(statement, never()).execute(org.mockito.ArgumentMatchers.startsWith("DROP TABLE"));
        verify(statement).execute(org.mockito.ArgumentMatchers.contains("ADD COLUMN \"order_no\""));
        verify(targetConnection).commit();
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void rejectsUnmappedBusinessFieldsForReferenceReuseOrWriteOnlyFallback(boolean structureAllowed) throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        ModelTargetGuard targetGuard = mock(ModelTargetGuard.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            mock(IngestionSchemaSnapshotService.class),
            mock(IngestionSourceResolver.class),
            targetGuard
        );
        Connection target = targetConnection(metadataService, true);
        Statement sql = target.createStatement();
        PreparedStatement columnQuery = mockPhysicalColumnNames(target, "order_no");
        IngestionTask task = managedFileTask("create_new", false);
        if (!structureAllowed) {
            ((ObjectNode) task.getSourceConfig().path("_fileLanding")).put("structureMode", "manual").remove("referenceTable");
        }
        when(targetGuard.checkUnboundTarget(task, target, "public", "ods_orders"))
            .thenReturn(new ModelTargetGuard.UnboundTargetPolicy(true, structureAllowed, structureAllowed));

        assertThatThrownBy(() -> provisioner.ensureTargetTables(task))
            .hasMessageContaining("MODEL_INGESTION_FIELD_MISMATCH")
            .hasMessageContaining("public.ods_orders")
            .hasMessageContaining("amount")
            .hasMessageContaining("字段映射");

        verify(sql, never()).execute(any());
        verify(columnQuery).setString(1, "\"public\".\"ods_orders\"");
        verify(target, never()).commit();
        verify(target).rollback();
    }

    private PreparedStatement mockPhysicalColumnNames(Connection connection, String... names) throws Exception {
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet rows = mock(ResultSet.class);
        var columns = List.of(names).iterator();
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(rows);
        when(rows.next()).thenAnswer(invocation -> columns.hasNext());
        when(rows.getString(1)).thenAnswer(invocation -> columns.next());
        return statement;
    }

    @Test
    void shouldNotBlockExistingCreateNewTargetAtSaveTime() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            snapshotsOwning(7L, "public", "ods_orders"),
            mock(IngestionSourceResolver.class)
        );
        targetConnection(metadataService, true);
        IngestionTask owner = managedFileTask("create_new", false);
        owner.setId(7L);

        assertThat(provisioner.findForeignCreateNewTarget(managedFileTask("create_new", false))).isNull();
        assertThat(provisioner.findForeignCreateNewTarget(owner)).isNull();
        assertThat(provisioner.findForeignCreateNewTarget(managedFileTask("recreate_existing", true))).isNull();
    }

    @Test
    void shouldRejectManagedFileTargetNamesThatAreNotPlainIdentifiers() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            mock(IngestionSchemaSnapshotService.class),
            mock(IngestionSourceResolver.class)
        );
        IngestionTask task = managedFileTask("create_new", false);
        ((ObjectNode) task.getSourceConfig()).set("_fileColumns", objectMapper.valueToTree(List.of(
            Map.of("name", "dept_name\"", "type", "string"),
            Map.of("name", "Amount", "type", "string"),
            Map.of("name", "amount", "type", "string")
        )));

        assertThatThrownBy(() -> provisioner.ensureTargetTables(task))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("不能以数字开头：dept_name\"")
            .hasMessageContaining("目标字段名不能重复：amount");

        verify(metadataService, never()).openConnection(any());
    }

    @Test
    void shouldRejectManagedFileReplacementOutsideFullRefresh() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            mock(IngestionSchemaSnapshotService.class),
            mock(IngestionSourceResolver.class)
        );
        IngestionTask task = managedFileTask("create_new", true);
        task.setSyncMode("incremental");

        assertThatThrownBy(() -> provisioner.ensureTargetTables(task))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("文件落地仅支持全量导入");

        verify(metadataService, never()).openConnection(any());
    }

    @Test
    void shouldRejectExistingFileTargetReplacementOutsidePostgres() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            mock(IngestionSchemaSnapshotService.class),
            mock(IngestionSourceResolver.class)
        );
        Connection targetConnection = targetConnection(metadataService, true);
        Statement statement = targetConnection.createStatement();
        IngestionTask task = managedFileTask("create_new", true);
        task.setDestinationConfig(objectMapper.valueToTree(Map.of(
            "jdbcUrl", "jdbc:mysql://target-db:3306/lake",
            "username", "writer",
            "password", "writer-password",
            "table", List.of("public.ods_orders")
        )));

        assertThatThrownBy(() -> provisioner.ensureTargetTables(task))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("替换已有文件落地表仅支持 PostgreSQL");

        verify(statement, never()).execute(org.mockito.ArgumentMatchers.startsWith("DROP TABLE"));
    }

    @Test
    void shouldProvisionManagedFileTargetWhenPersistedTableMappingIsEmpty() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            mock(IngestionSchemaSnapshotService.class),
            mock(IngestionSourceResolver.class)
        );
        Connection targetConnection = targetConnection(metadataService, false);
        Statement statement = targetConnection.createStatement();
        IngestionTask task = managedFileTask("create_new", false);
        ObjectNode sourceConfig = (ObjectNode) task.getSourceConfig();
        sourceConfig.put("_originalName", "ods_orders.xlsx");
        ((ObjectNode) sourceConfig.get("_fileLanding")).put("targetTable", "ods_orders");
        task.setTableMapping(null);
        task.setDestinationConfig(objectMapper.valueToTree(Map.of(
            "jdbcUrl", "jdbc:postgresql://target-db:5432/lake",
            "username", "writer",
            "password", "writer-password",
            "connection", List.of(Map.of(
                "jdbcUrl", List.of("jdbc:postgresql://target-db:5432/lake"),
                "table", List.of("${table}")
            )),
            "column", List.of("*")
        )));

        provisioner.ensureTargetTables(task);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(statement, atLeastOnce()).execute(sql.capture());
        assertThat(sql.getAllValues())
            .anyMatch(value -> value.startsWith("create table \"public\".\"ods_orders\""));
    }

    @Test
    void shouldFreezeRecreationPlanWithoutChangingTheOriginalTable() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        IngestionSchemaSnapshotService snapshotService = mock(IngestionSchemaSnapshotService.class);
        IngestionSourceResolver sourceResolver = mock(IngestionSourceResolver.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            snapshotService,
            sourceResolver
        );
        Connection targetConnection = targetConnection(metadataService, true);
        Statement statement = targetConnection.createStatement();
        IngestionTask task = managedFileTask("recreate_existing", true);
        task.setId(7L);
        ((ObjectNode) task.getSourceConfig()).put("_autoId", true);
        UUID dataSourceId = UUID.randomUUID();
        ((ObjectNode) task.getDestinationConfig()).put("targetDataSourceId", dataSourceId.toString());
        when(sourceResolver.resolveJdbcInfo(dataSourceId)).thenReturn(new JdbcMetadataService.JdbcConnectionInfo(
            "jdbc:postgresql://target-db:5432/lake", "writer", "writer-password", null, null, Map.of()));
        when(targetConnection.getCatalog()).thenReturn("lake");
        PreparedStatement oidQuery = mock(PreparedStatement.class);
        ResultSet oid = mock(ResultSet.class);
        when(targetConnection.prepareStatement("SELECT ?::regclass::oid::bigint")).thenReturn(oidQuery);
        when(oidQuery.executeQuery()).thenReturn(oid);
        when(oid.next()).thenReturn(true);
        when(oid.getLong(1)).thenReturn(818L);
        PreparedStatement fingerprintQuery = mock(PreparedStatement.class);
        ResultSet fingerprint = mock(ResultSet.class);
        when(targetConnection.prepareStatement(org.mockito.ArgumentMatchers.startsWith("SELECT md5("))).thenReturn(fingerprintQuery);
        when(fingerprintQuery.executeQuery()).thenReturn(fingerprint);
        when(fingerprint.next()).thenReturn(true);
        when(fingerprint.getString(1)).thenReturn("old-layout");
        IngestionExecution execution = new IngestionExecution();
        execution.setId(24L);

        provisioner.ensureTargetTables(task, null, execution);

        var binding = ManagedFileTargetBinding.get(execution);
        assertThat(ManagedFileTargetBinding.isRecreate(binding)).isTrue();
        assertThat(binding.path("objectId").asLong()).isEqualTo(818L);
        assertThat(binding.path("schemaFingerprint").asText()).isEqualTo("old-layout");
        Map<String, Object> frozen = objectMapper.convertValue(binding, new TypeReference<>() {});
        String sql = AtomicModelRefreshPlan.filePreparationSql(frozen, execution.getId());
        assertThat(sql).contains("CREATE TABLE \"public\".\"_dts_model_refresh_24\"")
            .contains("\"id\" bigint GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY")
            .contains("\"amount\" decimal(18,4)")
            .contains("COMMENT ON COLUMN \"public\".\"_dts_model_refresh_24\".\"order_no\" IS E'订单编号'")
            .contains("REVOKE ALL PRIVILEGES")
            .doesNotContain("ods_orders", "DROP TABLE", "DROP VIEW");
        verify(statement, never()).execute(any());
        verify(targetConnection).commit();
        verify(snapshotService, never()).saveSnapshot(
            any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()
        );

        provisioner.saveRecreatedSchemaSnapshot(task, execution);

        verify(snapshotService).saveSnapshot(
            eq(task), eq(execution), any(), any(), any(), any(), any(), eq("public"), eq("ods_orders"),
            any(), any(), any(), any(), any()
        );
    }

    @Test
    void shouldRejectRecreateWithoutExplicitConfirmation() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            mock(IngestionSchemaSnapshotService.class),
            mock(IngestionSourceResolver.class)
        );
        targetConnection(metadataService, true);

        assertThatThrownBy(() -> provisioner.ensureTargetTables(managedFileTask("recreate_existing", false)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("未确认全量重建");
    }

    @Test
    void shouldRejectRecreationWithoutAStagedExecution() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        IngestionSchemaSnapshotService snapshotService = mock(IngestionSchemaSnapshotService.class);
        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            snapshotService,
            mock(IngestionSourceResolver.class)
        );
        Connection targetConnection = targetConnection(metadataService, true);
        Statement statement = targetConnection.createStatement();
        assertThatThrownBy(() -> provisioner.ensureTargetTables(managedFileTask("recreate_existing", true)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("FILE_RECREATE_EXECUTION_REQUIRED");

        verify(targetConnection).rollback();
        verify(targetConnection, never()).commit();
        verify(statement, never()).execute(any());
        verify(snapshotService, never()).saveSnapshot(
            any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()
        );
    }

    @Test
    void shouldResolveDefaultPostgresSchemaForUnboundDatabaseTargetWhenModelTargetGuardIsInjected() throws Exception {
        JdbcMetadataService metadataService = mock(JdbcMetadataService.class);
        IngestionSchemaSnapshotService snapshotService = mock(IngestionSchemaSnapshotService.class);
        IngestionSourceResolver sourceResolver = mock(IngestionSourceResolver.class);
        com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient platform = mock(
            com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient.class
        );
        UUID targetDataSourceId = UUID.randomUUID();
        when(sourceResolver.resolveJdbcInfo(targetDataSourceId)).thenReturn(new JdbcMetadataService.JdbcConnectionInfo(
            "jdbc:postgresql://dts-pg:5432/biadmin?sslmode=disable",
            "biadmin",
            "managed-password",
            "org.postgresql.Driver",
            null,
            Map.of()
        ));
        Connection connection = targetConnection(metadataService, false);
        when(connection.getCatalog()).thenReturn("biadmin");
        when(connection.getSchema()).thenReturn("public");
        when(metadataService.getTableColumns(any(), eq("orders"))).thenReturn(List.of(column("id")));

        TargetTableProvisioner provisioner = new TargetTableProvisioner(
            metadataService,
            objectMapper,
            snapshotService,
            sourceResolver,
            new ModelTargetGuard(platform)
        );
        IngestionTask task = task(List.of("orders"), List.of("ods_orders"));
        task.setDestinationConfig(objectMapper.valueToTree(Map.of(
            "targetDataSourceId",
            targetDataSourceId.toString()
        )));

        provisioner.ensureTargetTables(task);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient.TargetPolicyQuery>> sent = ArgumentCaptor.forClass(List.class);
        verify(platform).inspectTargetStructurePolicy(eq(targetDataSourceId), sent.capture(), any());
        assertThat(sent.getValue()).hasSize(1);
        assertThat(sent.getValue().get(0).database()).isEqualTo("biadmin");
        assertThat(sent.getValue().get(0).schema()).isEqualTo("public");
        assertThat(sent.getValue().get(0).table()).isEqualTo("ods_orders");
    }

    private IngestionSchemaSnapshotService snapshotsOwning(Long taskId, String schema, String table) {
        IngestionSchemaSnapshotService snapshots = mock(IngestionSchemaSnapshotService.class);
        IngestionSchemaSnapshot snapshot = new IngestionSchemaSnapshot();
        snapshot.setOdsSchema(schema);
        snapshot.setOdsTable(table);
        when(snapshots.findByTask(taskId)).thenReturn(List.of(snapshot));
        return snapshots;
    }

    private Connection targetConnection(JdbcMetadataService metadataService, boolean exists) throws Exception {
        Connection connection = mock(Connection.class);
        DatabaseMetaData databaseMetaData = mock(DatabaseMetaData.class);
        ResultSet tables = mock(ResultSet.class);
        ResultSet columns = mock(ResultSet.class);
        Statement statement = mock(Statement.class);
        when(metadataService.openConnection(any())).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(databaseMetaData);
        when(databaseMetaData.getTables(any(), any(), any(), any())).thenReturn(tables);
        when(databaseMetaData.getColumns(any(), any(), any(), any())).thenReturn(columns);
        when(tables.next()).thenReturn(exists);
        when(columns.next()).thenReturn(false);
        when(connection.createStatement()).thenReturn(statement);
        return connection;
    }

    private IngestionTask task(List<String> sources, List<String> targets) {
        IngestionTask task = new IngestionTask();
        task.setName("managed-ods-copy");
        task.setSourceType("mysqlreader");
        task.setDestinationType("postgresqlwriter");
        task.setSyncMode("full_refresh");
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("jdbcUrl", "jdbc:mysql://source-db:3306/source");
        source.put("username", "reader");
        source.put("password", "reader-password");
        source.put("table", sources);
        source.put("column", List.of("*"));
        task.setSourceConfig(objectMapper.valueToTree(source));
        Map<String, Object> destination = new LinkedHashMap<>();
        destination.put("jdbcUrl", "jdbc:postgresql://target-db:5432/lake");
        destination.put("username", "writer");
        destination.put("password", "writer-password");
        destination.put("table", targets);
        destination.put("column", List.of("*"));
        task.setDestinationConfig(objectMapper.valueToTree(destination));
        List<Map<String, String>> mappings = new ArrayList<>();
        for (int i = 0; i < Math.min(sources.size(), targets.size()); i++) {
            mappings.add(Map.of("source", sources.get(i), "target", targets.get(i)));
        }
        task.setTableMapping(objectMapper.valueToTree(mappings));
        return task;
    }

    private IngestionTask managedFileTask(String landingMode, boolean recreateConfirmed) {
        return managedFileTask(landingMode, recreateConfirmed, null);
    }

    private IngestionTask managedFileTask(String landingMode, boolean recreateConfirmed, String loadMode) {
        IngestionTask task = task(List.of("upload.xlsx"), List.of("public.ods_orders"));
        task.setSourceType("excelreader");
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("_fileId", "file-001");
        source.put("_fileColumns", List.of(
            Map.of(
                "name", "order_no",
                "safeName", "order_no",
                "type", "string",
                "description", "订单编号"
            ),
            Map.of(
                "name", "amount",
                "safeName", "amount",
                "type", "NUMERIC",
                "precision", 18,
                "scale", 4
            )
        ));
        Map<String, Object> landing = new LinkedHashMap<>(Map.of(
            "version", 1,
            "structureMode", "reference_existing",
            "landingMode", landingMode,
            "referenceTable", "public.ods_orders",
            "targetTable", "public.ods_orders",
            "recreateConfirmed", recreateConfirmed
        ));
        if (loadMode != null) landing.put("loadMode", loadMode);
        source.put("_fileLanding", landing);
        task.setSourceConfig(objectMapper.valueToTree(source));
        task.setTableMapping(objectMapper.valueToTree(List.of(
            Map.of("source", "upload.xlsx", "target", "public.ods_orders")
        )));
        return task;
    }

    private List<JdbcMetadataService.ColumnMeta> managedOdsColumns(String... businessColumns) {
        List<JdbcMetadataService.ColumnMeta> columns = new ArrayList<>();
        for (String businessColumn : businessColumns) {
            columns.add(column(businessColumn));
        }
        columns.add(column("_dts_source_system"));
        columns.add(column("_dts_source_table"));
        columns.add(column("_dts_import_time"));
        columns.add(column("_dts_batch_id"));
        columns.add(column("_dts_execution_id"));
        columns.add(column("_dts_task_id"));
        return columns;
    }

    private JdbcMetadataService.ColumnMeta column(String name) {
        return new JdbcMetadataService.ColumnMeta(name, Types.VARCHAR, "VARCHAR", 200, null);
    }

    private int occurrences(String value, String token) {
        return (value.length() - value.replace(token, "").length()) / token.length();
    }
}
