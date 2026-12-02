package com.yuzhi.dts.platform.web.rest.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.web.rest.internal.DeptUnificationAuditInternalResource.DeptUnificationAuditSummary;
import com.yuzhi.dts.platform.web.rest.internal.DeptUnificationAuditInternalResource.TableAuditSummary;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;

class DeptUnificationAuditInternalResourceTest {

    @Test
    void aggregatesLegacyAndCanonicalCountsAcrossCorePlatformTablesWithoutWrites() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(contains("information_schema.columns"), eq(Integer.class), anyString(), anyString()))
            .thenReturn(1);

        List<String> manyLegacyIds = new ArrayList<>();
        for (int i = 1; i <= 25; i++) {
            manyLegacyIds.add(String.valueOf(i));
        }
        manyLegacyIds.add("DTS-ENG01");
        manyLegacyIds.add("   ");

        when(jdbc.queryForList("SELECT owner_dept FROM catalog_dataset WHERE owner_dept IS NOT NULL", String.class))
            .thenReturn(manyLegacyIds);
        when(jdbc.queryForList("SELECT owner_dept FROM gov_rule WHERE owner_dept IS NOT NULL", String.class))
            .thenReturn(List.of("901201", "DTS-GOV01", "D02"));
        when(jdbc.queryForList("SELECT dept_codes FROM bi_report_link WHERE dept_codes IS NOT NULL", String.class))
            .thenReturn(List.of("101,DTS-LAB01", "[\"202\",\"203\"]", "D01,D02", "[]"));
        when(jdbc.queryForList("SELECT assignee_dept FROM fill_task WHERE assignee_dept IS NOT NULL", String.class))
            .thenReturn(List.of("DTS-FILL01", "404"));
        when(jdbc.queryForList("SELECT owner_dept FROM fill_form WHERE owner_dept IS NOT NULL", String.class))
            .thenReturn(List.of());
        when(jdbc.queryForList("SELECT owner_dept_code FROM asset_ownership WHERE owner_dept_code IS NOT NULL", String.class))
            .thenReturn(List.of("D01"));
        when(jdbc.queryForList("SELECT extra_dept_codes FROM asset_grant WHERE extra_dept_codes IS NOT NULL", String.class))
            .thenReturn(List.of("D01,DTS-02"));
        when(jdbc.queryForList("SELECT owner_dept FROM gov_indicator_definition WHERE owner_dept IS NOT NULL", String.class))
            .thenReturn(List.of());
        when(jdbc.queryForList("SELECT owner_dept FROM infra_data_source WHERE owner_dept IS NOT NULL", String.class))
            .thenReturn(List.of("D09"));

        DeptUnificationAuditInternalResource resource = new DeptUnificationAuditInternalResource(jdbc);
        ResponseEntity<DeptUnificationAuditSummary> response = resource.auditSummary();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        DeptUnificationAuditSummary body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.service()).isEqualTo("dts-platform");
        assertThat(body.readOnly()).isTrue();
        assertThat(body.totalTables()).isEqualTo(9);
        assertThat(body.availableTables()).isEqualTo(9);

        TableAuditSummary dataset = findTable(body, "catalog_dataset");
        assertThat(dataset.totalNonEmpty()).isEqualTo(26L);
        assertThat(dataset.legacyNumericPatternCount()).isEqualTo(25L);
        assertThat(dataset.canonicalCount()).isEqualTo(1L);
        assertThat(dataset.legacySamples()).hasSize(20);
        assertThat(dataset.legacySamples().getFirst()).isEqualTo("1");
        assertThat(dataset.legacySamples().getLast()).isEqualTo("20");

        TableAuditSummary reportLink = findTable(body, "bi_report_link");
        assertThat(reportLink.multiValue()).isTrue();
        assertThat(reportLink.totalNonEmpty()).isEqualTo(3L);
        assertThat(reportLink.legacyNumericPatternCount()).isEqualTo(2L);
        assertThat(reportLink.canonicalCount()).isEqualTo(1L);
        assertThat(reportLink.legacySamples()).containsExactly("101", "202", "203");

        TableAuditSummary fillTask = findTable(body, "fill_task");
        assertThat(fillTask.legacyNumericPatternCount()).isEqualTo(1L);
        assertThat(fillTask.canonicalCount()).isEqualTo(1L);

        assertThat(body.totalLegacyNumericPatternCount()).isEqualTo(29L);
        assertThat(body.totalNonEmpty()).isEqualTo(body.totalLegacyNumericPatternCount() + body.totalCanonicalCount());

        verify(jdbc, never()).update(anyString());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void handlesMissingTablesAndQueryErrorsGracefully() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(contains("information_schema.columns"), eq(Integer.class), anyString(), anyString()))
            .thenReturn(0);
        when(jdbc.queryForObject(contains("information_schema.columns"), eq(Integer.class), eq("catalog_dataset"), eq("owner_dept")))
            .thenReturn(1);
        when(jdbc.queryForObject(contains("information_schema.columns"), eq(Integer.class), eq("gov_rule"), eq("owner_dept")))
            .thenReturn(1);
        when(jdbc.queryForList("SELECT owner_dept FROM catalog_dataset WHERE owner_dept IS NOT NULL", String.class))
            .thenReturn(List.of("DTS-01"));
        when(jdbc.queryForList("SELECT owner_dept FROM gov_rule WHERE owner_dept IS NOT NULL", String.class))
            .thenThrow(new BadSqlGrammarException("audit", "SELECT owner_dept FROM gov_rule", new java.sql.SQLException("missing")));

        DeptUnificationAuditInternalResource resource = new DeptUnificationAuditInternalResource(jdbc);
        DeptUnificationAuditSummary body = resource.auditSummary().getBody();

        assertThat(body).isNotNull();
        assertThat(body.availableTables()).isEqualTo(1);
        assertThat(findTable(body, "catalog_dataset").tableAvailable()).isTrue();
        assertThat(findTable(body, "catalog_dataset").canonicalCount()).isEqualTo(1L);
        assertThat(findTable(body, "gov_rule").tableAvailable()).isFalse();
        assertThat(findTable(body, "fill_task").tableAvailable()).isFalse();
        assertThat(body.totalLegacyNumericPatternCount()).isZero();
    }

    private static TableAuditSummary findTable(DeptUnificationAuditSummary summary, String table) {
        return summary.tables().stream().filter(t -> table.equals(t.table())).findFirst().orElseThrow();
    }
}
