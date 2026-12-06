package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.catalog.CatalogManagedCopyDestructionAdapter.DestructionResult;
import com.yuzhi.dts.platform.service.sql.JdbcSqlExecutor;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ManagedCopyDestructionAdapterTest {

    private InfraDataSourceRepository dataSourceRepository;
    private JdbcSqlExecutor jdbcSqlExecutor;
    private ManagedPostgresCopyDestructionAdapter pgAdapter;
    private ManagedDbtCopyDestructionAdapter dbtAdapter;

    @BeforeEach
    void setUp() {
        dataSourceRepository = mock(InfraDataSourceRepository.class);
        jdbcSqlExecutor = mock(JdbcSqlExecutor.class);
        pgAdapter = new ManagedPostgresCopyDestructionAdapter(dataSourceRepository, jdbcSqlExecutor, true);
        dbtAdapter = new ManagedDbtCopyDestructionAdapter(pgAdapter);
    }

    @Test
    void blocksWhenDisabledOrMissingSourceIdOrUnknownSourceOrNonPostgresDialect() {
        ManagedPostgresCopyDestructionAdapter disabled = new ManagedPostgresCopyDestructionAdapter(
            dataSourceRepository,
            jdbcSqlExecutor,
            false
        );
        CatalogDataset managed = dataset(UUID.randomUUID(), "public", "t_copy", "dts-managed-copy");
        assertThat(disabled.destroy(managed, "act-1").completed()).isFalse();
        verifyNoInteractions(dataSourceRepository, jdbcSqlExecutor);

        CatalogDataset missingSource = dataset(null, "public", "t_copy", "dts-managed-copy");
        DestructionResult noSourceResult = pgAdapter.destroy(missingSource, "act-2");
        assertThat(noSourceResult.completed()).isFalse();
        assertThat(noSourceResult.failureMessage()).contains("sourceId");

        UUID unknownId = UUID.randomUUID();
        when(dataSourceRepository.findById(unknownId)).thenReturn(Optional.empty());
        DestructionResult unknownResult = pgAdapter.destroy(
            dataset(unknownId, "public", "t_copy", "dts-managed-copy"),
            "act-3"
        );
        assertThat(unknownResult.completed()).isFalse();
        assertThat(unknownResult.failureMessage()).contains("does not exist");

        UUID mysqlId = UUID.randomUUID();
        InfraDataSource mysql = new InfraDataSource();
        mysql.setId(mysqlId);
        mysql.setType("MYSQL");
        mysql.setJdbcUrl("jdbc:mysql://localhost:3306/ods");
        when(dataSourceRepository.findById(mysqlId)).thenReturn(Optional.of(mysql));
        DestructionResult mysqlResult = pgAdapter.destroy(
            dataset(mysqlId, "ods", "t_copy", "dts-managed-copy"),
            "act-4"
        );
        assertThat(mysqlResult.completed()).isFalse();
        assertThat(mysqlResult.failureMessage()).contains("not PostgreSQL-compatible");
        verifyNoInteractions(jdbcSqlExecutor);
    }

    @Test
    void blocksForbiddenSystemSchemasAndDisallowedSchemasBeforeOpeningConnection() {
        UUID pgId = UUID.randomUUID();
        InfraDataSource pg = pgSource(pgId);
        when(dataSourceRepository.findById(pgId)).thenReturn(Optional.of(pg));

        DestructionResult pgCatalogResult = pgAdapter.destroy(
            dataset(pgId, "pg_catalog", "pg_class", "dts-managed-copy"),
            "act-sys"
        );
        assertThat(pgCatalogResult.completed()).isFalse();
        assertThat(pgCatalogResult.failureMessage()).contains("system or control schema");

        DestructionResult controlResult = pgAdapter.destroy(
            dataset(pgId, "__dts_control", "audit_state", "dts-managed-copy"),
            "act-ctrl"
        );
        assertThat(controlResult.completed()).isFalse();
        assertThat(controlResult.failureMessage()).contains("system or control schema");

        DestructionResult unallowedResult = pgAdapter.destroy(
            dataset(pgId, "raw_external", "customer", "dts-managed-copy"),
            "act-schema"
        );
        assertThat(unallowedResult.completed()).isFalse();
        assertThat(unallowedResult.failureMessage()).contains("allowlist");

        verifyNoInteractions(jdbcSqlExecutor);
    }

    @Test
    void failsClosedWhenTargetRelationDoesNotExistInBoundPostgresDatabase() throws Exception {
        UUID pgId = UUID.randomUUID();
        InfraDataSource pg = pgSource(pgId);
        when(dataSourceRepository.findById(pgId)).thenReturn(Optional.of(pg));

        Connection conn = mock(Connection.class);
        DatabaseMetaData meta = mock(DatabaseMetaData.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        when(jdbcSqlExecutor.getConnection(pg)).thenReturn(conn);
        when(conn.getMetaData()).thenReturn(meta);
        when(meta.getDatabaseProductName()).thenReturn("PostgreSQL");
        when(conn.getAutoCommit()).thenReturn(true, false, false);
        when(conn.prepareStatement(org.mockito.ArgumentMatchers.anyString())).thenReturn(ps);
        when(ps.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(false);

        DestructionResult result = pgAdapter.destroy(
            dataset(pgId, "ods", "missing_table", "dts-managed-copy"),
            "act-missing"
        );

        assertThat(result.completed()).isFalse();
        assertThat(result.failureMessage()).contains("does not exist");
        verify(conn).rollback();
        verify(conn, never()).commit();
        verify(conn, never()).createStatement();
    }

    @Test
    void dropsExistingRelationInExplicitTransactionAndRequiresBothTagsForDbtAdapter() throws Exception {
        CatalogDataset onlyDbtTag = dataset(UUID.randomUUID(), "dwd", "fct_orders", "{\"dbt-materialization\":true}");
        assertThat(dbtAdapter.supports(onlyDbtTag)).isFalse();
        DestructionResult missingCopyTag = dbtAdapter.destroy(onlyDbtTag, "act-dbt-missing");
        assertThat(missingCopyTag.completed()).isFalse();
        assertThat(missingCopyTag.adapterCode()).isEqualTo(ManagedDbtCopyDestructionAdapter.ADAPTER_CODE);

        UUID pgId = UUID.randomUUID();
        InfraDataSource pg = pgSource(pgId);
        when(dataSourceRepository.findById(pgId)).thenReturn(Optional.of(pg));

        Connection conn = mock(Connection.class);
        DatabaseMetaData meta = mock(DatabaseMetaData.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        ResultSet rsBefore = mock(ResultSet.class);
        ResultSet rsAfter = mock(ResultSet.class);
        Statement stmt = mock(Statement.class);

        when(jdbcSqlExecutor.getConnection(pg)).thenReturn(conn);
        when(conn.getMetaData()).thenReturn(meta);
        when(meta.getDatabaseProductName()).thenReturn("PostgreSQL");
        when(conn.getAutoCommit()).thenReturn(true, false, false);
        when(conn.prepareStatement(org.mockito.ArgumentMatchers.anyString())).thenReturn(ps);
        when(ps.executeQuery()).thenReturn(rsBefore, rsAfter);
        when(rsBefore.next()).thenReturn(true);
        when(rsBefore.getString(1)).thenReturn("r");
        when(rsAfter.next()).thenReturn(false);
        when(conn.createStatement()).thenReturn(stmt);

        CatalogDataset dbtCopy = dataset(
            pgId,
            "dwd",
            "fct_orders",
            "{\"dts-managed-copy\":true,\"dbt-materialization\":true}"
        );
        assertThat(dbtAdapter.supports(dbtCopy)).isTrue();

        DestructionResult result = dbtAdapter.destroy(dbtCopy, "act-dbt-ok");
        assertThat(result.completed()).isTrue();
        assertThat(result.adapterCode()).isEqualTo(ManagedDbtCopyDestructionAdapter.ADAPTER_CODE);
        assertThat(result.externalSourceTouched()).isFalse();
        verify(stmt).execute("drop table \"dwd\".\"fct_orders\"");
        verify(conn).commit();
    }

    @Test
    void tagSupportPreservesExistingJsonCsvAndSemicolonFormats() throws Exception {
        ObjectMapper mapper = new ObjectMapper();

        String jsonMerged = ManagedCopyTagSupport.appendManagedTags(
            "{\"businessTag\":\"retained\"}",
            mapper,
            true
        );
        Map<?, ?> parsed = mapper.readValue(jsonMerged, Map.class);
        assertThat(parsed.get("businessTag")).isEqualTo("retained");
        assertThat(parsed.get("dts-managed-copy")).isEqualTo(true);
        assertThat(parsed.get("dbt-materialization")).isEqualTo(true);

        String csvMerged = ManagedCopyTagSupport.appendManagedTags("tier=gold,pii", mapper, false);
        assertThat(csvMerged).isEqualTo("tier=gold,pii,dts-managed-copy");

        String semiMerged = ManagedCopyTagSupport.appendManagedTags("origin=API;taskId=12", mapper, false);
        assertThat(semiMerged).isEqualTo("origin=API;taskId=12;dts-managed-copy");

        String upgradedJson = ManagedCopyTagSupport.mergeJsonTags(
            "dts-managed-copy,legacy-tag",
            Map.of("dbtUniqueId", "model.dts.fct_orders"),
            mapper
        );
        Map<?, ?> upgradedMap = mapper.readValue(upgradedJson, Map.class);
        assertThat(upgradedMap.get("dts-managed-copy")).isEqualTo(true);
        assertThat(upgradedMap.get("dbtUniqueId")).isEqualTo("model.dts.fct_orders");
        assertThat(upgradedMap.get("preservedTags")).isNotNull();
    }

    @Test
    void strictTagParsingBlocksFalsePrefixAndMalformedTagsAcrossAdapters() {
        ExternalJdbcCopyDestructionAdapter externalAdapter = new ExternalJdbcCopyDestructionAdapter();
        UUID pgId = UUID.randomUUID();
        when(dataSourceRepository.findById(pgId)).thenReturn(Optional.of(pgSource(pgId)));

        List<String> nonManagedCases = List.of(
            "{\"dts-managed-copy\":false}",
            "{\"dts-managed-copy\":\"false\"}",
            "{malformed dts-managed-copy",
            "origin=API;dts-managed-copy=false",
            "dts-managed-copy=false,tier=gold",
            "tier=gold dts-managed-copy = false",
            "tier=gold dts-managed-copy=false",
            "origin=API; dts-managed-copy = false",
            "dts-managed-copy-legacy,tier=gold",
            "[\"dts-managed-copy-legacy\"]",
            "[malformed dts-managed-copy",
            "{\"preservedTags\":[\"dts-managed-copy\"]}"
        );
        for (String tag : nonManagedCases) {
            CatalogDataset ds = dataset(pgId, "ods", "external_tbl", tag);
            assertThat(ManagedCopyTagSupport.hasManagedCopyTag(tag)).as("tag=%s", tag).isFalse();
            assertThat(externalAdapter.supports(ds)).as("external supports tag=%s", tag).isTrue();
            assertThat(pgAdapter.supports(ds)).as("pg supports tag=%s", tag).isFalse();
            assertThat(pgAdapter.destroy(ds, "act-reject").completed()).as("pg destroy tag=%s", tag).isFalse();
            assertThat(dbtAdapter.supports(ds)).as("dbt supports tag=%s", tag).isFalse();
        }

        CatalogDataset dbtFalse = dataset(
            pgId,
            "dwd",
            "external_view",
            "{\"dts-managed-copy\":true,\"dbt-materialization\":false}"
        );
        assertThat(ManagedCopyTagSupport.hasManagedCopyTag(dbtFalse.getTags())).isTrue();
        assertThat(ManagedCopyTagSupport.hasDbtMaterializationTag(dbtFalse.getTags())).isFalse();
        assertThat(dbtAdapter.supports(dbtFalse)).isFalse();
        assertThat(dbtAdapter.destroy(dbtFalse, "act-dbt-false").completed()).isFalse();

        assertThat(ManagedCopyTagSupport.hasManagedCopyTag("[\"dts-managed-copy\"]")).isTrue();
        assertThat(ManagedCopyTagSupport.hasManagedCopyTag("origin=API;dts-managed-copy=true")).isTrue();
        assertThat(ManagedCopyTagSupport.hasManagedCopyTag("tier=gold dts-managed-copy")).isTrue();

        String repairedSemi = ManagedCopyTagSupport.appendManagedTags(
            "origin=API;dts-managed-copy=false",
            new ObjectMapper(),
            false
        );
        assertThat(repairedSemi).isEqualTo("origin=API;dts-managed-copy");
        assertThat(ManagedCopyTagSupport.hasManagedCopyTag(repairedSemi)).isTrue();

        String repairedCsv = ManagedCopyTagSupport.appendManagedTags(
            "dts-managed-copy=false,tier=gold",
            new ObjectMapper(),
            false
        );
        assertThat(repairedCsv).isEqualTo("tier=gold,dts-managed-copy");
        assertThat(ManagedCopyTagSupport.hasManagedCopyTag(repairedCsv)).isTrue();

        String repairedSpaceEq = ManagedCopyTagSupport.appendManagedTags(
            "tier=gold dts-managed-copy=false",
            new ObjectMapper(),
            false
        );
        assertThat(repairedSpaceEq).doesNotContain("=false");
        assertThat(ManagedCopyTagSupport.hasManagedCopyTag(repairedSpaceEq)).isTrue();

        String repairedSpacedEquals = ManagedCopyTagSupport.appendManagedTags(
            "tier=gold dts-managed-copy = false",
            new ObjectMapper(),
            true
        );
        assertThat(repairedSpacedEquals).doesNotContain("=false").doesNotContain("= false");
        assertThat(ManagedCopyTagSupport.hasManagedCopyTag(repairedSpacedEquals)).isTrue();
        assertThat(ManagedCopyTagSupport.hasDbtMaterializationTag(repairedSpacedEquals)).isTrue();

        verifyNoInteractions(jdbcSqlExecutor);
    }

    private static InfraDataSource pgSource(UUID id) {
        InfraDataSource ds = new InfraDataSource();
        ds.setId(id);
        ds.setName("warehouse-pg");
        ds.setType("POSTGRESQL");
        ds.setJdbcUrl("jdbc:postgresql://warehouse:5432/analytics");
        return ds;
    }

    private static CatalogDataset dataset(UUID sourceId, String schema, String table, String tags) {
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(UUID.randomUUID());
        dataset.setName(table);
        dataset.setType("postgresql");
        dataset.setSourceId(sourceId);
        dataset.setHiveDatabase(schema);
        dataset.setHiveTable(table);
        dataset.setTags(tags);
        return dataset;
    }
}
