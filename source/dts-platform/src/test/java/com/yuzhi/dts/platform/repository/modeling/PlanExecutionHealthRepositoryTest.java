package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.modeling.PlanExecutionHealthRepository.BindingHealthRecord;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class PlanExecutionHealthRepositoryTest {

    @Test
    void readsBindingDatesWithNoOperationalRun() throws SQLException {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ResultSet row = mock(ResultSet.class);
        Instant taskCreated = Instant.parse("2026-11-22T09:00:00Z");
        Instant taskDeployed = Instant.parse("2026-11-22T09:01:00Z");
        when(row.getTimestamp("binding_created_at")).thenReturn(Timestamp.from(taskCreated));
        when(row.getTimestamp("last_deployment_at")).thenReturn(Timestamp.from(taskDeployed));
        when(row.getBoolean("default_binding")).thenReturn(true);
        when(jdbc.query(
            anyString(), org.mockito.ArgumentMatchers.<RowMapper<BindingHealthRecord>>any(), any(), any()
        )).thenAnswer(invocation -> {
            RowMapper<BindingHealthRecord> mapper = invocation.getArgument(1);
            return List.of(mapper.mapRow(row, 0));
        });

        var result = new PlanExecutionHealthRepository(jdbc).findByPlan("default", UUID.randomUUID()).getFirst();

        assertThat(result.createdAt()).isEqualTo(taskCreated);
        assertThat(result.lastDeploymentAt()).isEqualTo(taskDeployed);
        assertThat(result.defaultBinding()).isTrue();
        assertThat(result.latestRunCreatedAt()).isNull();
    }

    @Test
    void relationObservationOnlySelectsColumnsProjectedByItsLateralQuery() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(
            jdbc.query(
                anyString(),
                org.mockito.ArgumentMatchers.<RowMapper<BindingHealthRecord>>any(),
                any(),
                any()
            )
        )
            .thenReturn(List.of());
        UUID planId = UUID.fromString(
            "10000000-0000-0000-0000-000000000001"
        );

        new PlanExecutionHealthRepository(jdbc).findByPlan("default", planId);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(
            sql.capture(),
            org.mockito.ArgumentMatchers.<RowMapper<BindingHealthRecord>>any(),
            eq("default"),
            eq(planId)
        );
        assertThat(sql.getValue())
            .contains("observation.relation_name")
            .doesNotContain(
                "observation.schema_name",
                "observation.identifier"
            );
    }
}
