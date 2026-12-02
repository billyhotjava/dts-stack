package com.yuzhi.dts.ingestion.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.ingestion.web.rest.DeptUnificationAuditInternalResource.DeptUnificationAuditSummary;
import com.yuzhi.dts.ingestion.web.rest.DeptUnificationAuditInternalResource.TableAuditSummary;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;

class DeptUnificationAuditInternalResourceTest {

    @Test
    void scansIngestionTaskOwnerDeptReadOnlyAndCapsLegacySamplesAtTwenty() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(contains("information_schema.columns"), eq(Integer.class), eq("ingestion_task"), eq("owner_dept")))
            .thenReturn(1);

        List<String> values = new ArrayList<>();
        for (int i = 1; i <= 24; i++) {
            values.add(String.valueOf(i));
        }
        values.add("DTS-ING01");
        values.add("D01");
        values.add("  ");

        when(jdbc.queryForList("SELECT owner_dept FROM ingestion_task WHERE owner_dept IS NOT NULL", String.class))
            .thenReturn(values);

        DeptUnificationAuditInternalResource resource = new DeptUnificationAuditInternalResource(jdbc);
        ResponseEntity<DeptUnificationAuditSummary> response = resource.auditSummary();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        DeptUnificationAuditSummary body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.service()).isEqualTo("dts-ingestion");
        assertThat(body.readOnly()).isTrue();
        assertThat(body.totalTables()).isEqualTo(1);
        assertThat(body.availableTables()).isEqualTo(1);
        assertThat(body.totalNonEmpty()).isEqualTo(26L);
        assertThat(body.totalLegacyNumericPatternCount()).isEqualTo(24L);
        assertThat(body.totalCanonicalCount()).isEqualTo(2L);

        TableAuditSummary taskTable = body.tables().getFirst();
        assertThat(taskTable.table()).isEqualTo("ingestion_task");
        assertThat(taskTable.column()).isEqualTo("owner_dept");
        assertThat(taskTable.legacySamples()).hasSize(20);
        assertThat(taskTable.legacySamples().getFirst()).isEqualTo("1");
        assertThat(taskTable.legacySamples().getLast()).isEqualTo("20");

        verify(jdbc, never()).update(anyString());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void degradesGracefullyWhenIngestionTaskTableOrColumnMissing() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(contains("information_schema.columns"), eq(Integer.class), eq("ingestion_task"), eq("owner_dept")))
            .thenThrow(new BadSqlGrammarException("schema", "SELECT COUNT(*)", new java.sql.SQLException("unsupported")));
        when(jdbc.queryForList("SELECT owner_dept FROM ingestion_task WHERE owner_dept IS NOT NULL", String.class))
            .thenThrow(new BadSqlGrammarException("audit", "SELECT owner_dept", new java.sql.SQLException("missing")));

        DeptUnificationAuditInternalResource resource = new DeptUnificationAuditInternalResource(jdbc);
        DeptUnificationAuditSummary body = resource.auditSummary().getBody();

        assertThat(body).isNotNull();
        assertThat(body.availableTables()).isZero();
        assertThat(body.tables().getFirst().tableAvailable()).isFalse();
        assertThat(body.totalLegacyNumericPatternCount()).isZero();
    }
}
