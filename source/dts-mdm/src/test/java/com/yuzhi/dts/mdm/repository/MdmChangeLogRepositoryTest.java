package com.yuzhi.dts.mdm.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * Verifies {@link MdmChangeLogRepository} enforces PostgreSQL {@code pg_snapshot_xmin(pg_current_snapshot())}
 * visibility guards on PostgreSQL while remaining compatible with H2/non-PostgreSQL databases.
 */
class MdmChangeLogRepositoryTest {

    @Test
    @SuppressWarnings("unchecked")
    void postgresQueriesEnforceSnapshotXminVisibilityGuard() throws Exception {
        JdbcTemplate jdbc = mockJdbcForProduct("PostgreSQL");
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any())).thenReturn(List.of());
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(15L);

        MdmChangeLogRepository repo = new MdmChangeLogRepository(jdbc, new ObjectMapper());
        repo.findAfterSeq(10L, null, 50);
        long visible = repo.latestVisibleSeq();

        assertThat(visible).isEqualTo(15L);
        ArgumentCaptor<String> listSql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(listSql.capture(), any(RowMapper.class), eq(10L), eq(50));
        assertThat(listSql.getValue())
            .contains("change_seq > ?")
            .contains("created_xid < pg_snapshot_xmin(pg_current_snapshot())")
            .contains("ORDER BY change_seq ASC LIMIT ?");

        ArgumentCaptor<String> maxSql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(maxSql.capture(), eq(Long.class));
        assertThat(maxSql.getValue()).contains("created_xid < pg_snapshot_xmin(pg_current_snapshot())");
    }

    @Test
    @SuppressWarnings("unchecked")
    void nonPostgresDatabaseSkipsPgSnapshotFunctionsForH2Compatibility() throws Exception {
        JdbcTemplate jdbc = mockJdbcForProduct("H2");
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any(), any())).thenReturn(List.of());
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(9L);

        MdmChangeLogRepository repo = new MdmChangeLogRepository(jdbc, new ObjectMapper());
        repo.findAfterSeq(4L, "person", 20);
        long visible = repo.latestVisibleSeq();

        assertThat(visible).isEqualTo(9L);
        ArgumentCaptor<String> listSql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(listSql.capture(), any(RowMapper.class), eq(4L), eq("PERSON"), eq(20));
        assertThat(listSql.getValue())
            .contains("change_seq > ?")
            .contains("entity_type = ?")
            .doesNotContain("pg_snapshot_xmin");

        ArgumentCaptor<String> maxSql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(maxSql.capture(), eq(Long.class));
        assertThat(maxSql.getValue()).doesNotContain("pg_snapshot_xmin");
    }

    private static JdbcTemplate mockJdbcForProduct(String productName) throws Exception {
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        DatabaseMetaData meta = mock(DatabaseMetaData.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.getMetaData()).thenReturn(meta);
        when(meta.getDatabaseProductName()).thenReturn(productName);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.getDataSource()).thenReturn(ds);
        return jdbc;
    }
}
