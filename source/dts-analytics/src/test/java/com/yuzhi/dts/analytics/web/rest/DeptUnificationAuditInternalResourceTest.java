package com.yuzhi.dts.analytics.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.analytics.web.rest.DeptUnificationAuditInternalResource.DeptUnificationAuditSummary;
import com.yuzhi.dts.analytics.web.rest.DeptUnificationAuditInternalResource.TableAuditSummary;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

class DeptUnificationAuditInternalResourceTest {

    @Test
    void scansScreenAccessTemplateAndDashboardDeptColumnsReadOnly() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(contains("information_schema.columns"), eq(Integer.class), anyString(), anyString()))
            .thenReturn(1);
        when(jdbc.queryForObject(contains("information_schema.columns"), eq(Integer.class), eq("analytics_dashboard"), eq("dept_codes")))
            .thenReturn(0);

        List<String> screenDepts = new ArrayList<>();
        for (int i = 100; i < 123; i++) {
            screenDepts.add(String.valueOf(i));
        }
        screenDepts.add("DTS-SCREEN01");
        screenDepts.add("D01");

        when(jdbc.queryForList("SELECT owner_dept_code FROM analytics_screen WHERE owner_dept_code IS NOT NULL", String.class))
            .thenReturn(screenDepts);
        when(jdbc.queryForList("SELECT extra_dept_codes FROM analytics_screen_access WHERE extra_dept_codes IS NOT NULL", String.class))
            .thenReturn(List.of("501,DTS-01", "D01,D02", "   "));
        when(jdbc.queryForList("SELECT owner_dept FROM analytics_screen_template WHERE owner_dept IS NOT NULL", String.class))
            .thenReturn(List.of("DTS-TPL", "601"));
        when(jdbc.queryForList("SELECT dept FROM analytics_public_link WHERE dept IS NOT NULL", String.class))
            .thenReturn(List.of("D02"));
        when(jdbc.queryForList("SELECT dept FROM analytics_explore_session WHERE dept IS NOT NULL", String.class))
            .thenReturn(List.of());

        DeptUnificationAuditInternalResource resource = new DeptUnificationAuditInternalResource(jdbc);
        ResponseEntity<DeptUnificationAuditSummary> response = resource.auditSummary();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        DeptUnificationAuditSummary body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.service()).isEqualTo("dts-analytics");
        assertThat(body.readOnly()).isTrue();
        assertThat(body.totalTables()).isEqualTo(6);
        assertThat(body.availableTables()).isEqualTo(5);

        TableAuditSummary screen = findTable(body, "analytics_screen");
        assertThat(screen.totalNonEmpty()).isEqualTo(25L);
        assertThat(screen.legacyNumericPatternCount()).isEqualTo(23L);
        assertThat(screen.canonicalCount()).isEqualTo(2L);
        assertThat(screen.legacySamples()).hasSize(20);
        assertThat(screen.legacySamples().getFirst()).isEqualTo("100");

        TableAuditSummary access = findTable(body, "analytics_screen_access");
        assertThat(access.multiValue()).isTrue();
        assertThat(access.totalNonEmpty()).isEqualTo(2L);
        assertThat(access.legacyNumericPatternCount()).isEqualTo(1L);
        assertThat(access.canonicalCount()).isEqualTo(1L);
        assertThat(access.legacySamples()).containsExactly("501");

        TableAuditSummary dashboard = findTable(body, "analytics_dashboard");
        assertThat(dashboard.tableAvailable()).isFalse();
        assertThat(dashboard.totalNonEmpty()).isZero();

        assertThat(body.totalLegacyNumericPatternCount()).isEqualTo(25L);
        assertThat(body.totalCanonicalCount()).isEqualTo(5L);

        verify(jdbc, never()).update(anyString());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void scansDashboardDeptCodesWhenColumnExists() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(contains("information_schema.columns"), eq(Integer.class), anyString(), anyString()))
            .thenReturn(0);
        when(jdbc.queryForObject(contains("information_schema.columns"), eq(Integer.class), eq("analytics_dashboard"), eq("dept_codes")))
            .thenReturn(1);
        when(jdbc.queryForList("SELECT dept_codes FROM analytics_dashboard WHERE dept_codes IS NOT NULL", String.class))
            .thenReturn(List.of("[\"701\", \"D02\"]", "DTS-DASH01"));

        DeptUnificationAuditInternalResource resource = new DeptUnificationAuditInternalResource(jdbc);
        DeptUnificationAuditSummary body = resource.auditSummary().getBody();

        assertThat(body).isNotNull();
        assertThat(body.availableTables()).isEqualTo(1);
        TableAuditSummary dashboard = findTable(body, "analytics_dashboard");
        assertThat(dashboard.tableAvailable()).isTrue();
        assertThat(dashboard.legacyNumericPatternCount()).isEqualTo(1L);
        assertThat(dashboard.canonicalCount()).isEqualTo(1L);
        assertThat(dashboard.legacySamples()).containsExactly("701");
    }

    private static TableAuditSummary findTable(DeptUnificationAuditSummary summary, String table) {
        return summary.tables().stream().filter(t -> table.equals(t.table())).findFirst().orElseThrow();
    }
}
