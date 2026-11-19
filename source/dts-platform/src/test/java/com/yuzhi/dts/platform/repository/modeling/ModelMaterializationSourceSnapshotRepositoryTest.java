package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository.InputSnapshot;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class ModelMaterializationSourceSnapshotRepositoryTest {

    private static final UUID GROUP_ID = UUID.fromString(
        "10000000-0000-0000-0000-000000000001"
    );

    @Test
    void operationalInputsUseOnlyThePublishedPipelinePins() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        InputSnapshot first = snapshot("20000000-0000-0000-0000-000000000001");
        InputSnapshot second = snapshot("20000000-0000-0000-0000-000000000002");
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(GROUP_ID))).thenReturn(2);
        when(
            jdbc.query(
                anyString(),
                org.mockito.ArgumentMatchers.<RowMapper<InputSnapshot>>any(),
                eq(GROUP_ID)
            )
        )
            .thenReturn(List.of(first, second));

        List<InputSnapshot> actual = new ModelMaterializationSourceSnapshotRepository(jdbc)
            .findOperationalInputs(GROUP_ID);

        assertThat(actual).containsExactly(first, second);
        ArgumentCaptor<String> select = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(
            select.capture(),
            org.mockito.ArgumentMatchers.<RowMapper<InputSnapshot>>any(),
            eq(GROUP_ID)
        );
        assertThat(select.getValue())
            .contains("modeling_operational_run_dispatch")
            .contains("modeling_pipeline_run pipeline_run")
            .contains("modeling_execution_binding_dispatch_entry_snapshot binding_entry")
            .contains("binding_entry.scope_checksum=dispatch.scope_checksum")
            .contains("binding_entry.model_revision=pipeline_run.model_revision")
            .contains("binding_entry.model_checksum=pipeline_run.model_checksum")
            .contains("binding_entry.implementation_revision=pipeline_run.implementation_revision")
            .contains("binding_entry.implementation_checksum=pipeline_run.implementation_checksum")
            .contains("binding_entry.execution_target_key=dispatch.execution_target_key")
            .contains("pipeline_run.target = dispatch.target_name")
            .doesNotContain("status = 'ACTIVE'");
    }

    @Test
    void operationalInputsRejectWhenAHistoricalPipelineRowCannotBeProven() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(GROUP_ID))).thenReturn(2);
        when(
            jdbc.query(
                anyString(),
                org.mockito.ArgumentMatchers.<RowMapper<InputSnapshot>>any(),
                eq(GROUP_ID)
            )
        )
            .thenReturn(List.of(snapshot("20000000-0000-0000-0000-000000000001")));

        assertThatThrownBy(() ->
            new ModelMaterializationSourceSnapshotRepository(jdbc).findOperationalInputs(GROUP_ID)
        )
            .isInstanceOf(PlanExecutionException.class)
            .extracting(error -> ((PlanExecutionException) error).code())
            .isEqualTo("MODEL_OPERATIONAL_SOURCE_SNAPSHOT_MISMATCH");
    }

    @Test
    void operationalInputsRejectMissingPipelineScope() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq(GROUP_ID))).thenReturn(0);

        assertThatThrownBy(() ->
            new ModelMaterializationSourceSnapshotRepository(jdbc).findOperationalInputs(GROUP_ID)
        )
            .isInstanceOf(PlanExecutionException.class)
            .extracting(error -> ((PlanExecutionException) error).code())
            .isEqualTo("MODEL_OPERATIONAL_SOURCE_SNAPSHOT_MISSING");
    }

    private static InputSnapshot snapshot(String modelSpecId) {
        return new InputSnapshot(
            "tenant-a",
            UUID.fromString("30000000-0000-0000-0000-000000000001"),
            UUID.fromString(modelSpecId),
            4,
            "a".repeat(64),
            "PHYSICAL_ASSET",
            "[]",
            "[]"
        , 4, "c".repeat(64), "model.dts.upstream");
    }
}
