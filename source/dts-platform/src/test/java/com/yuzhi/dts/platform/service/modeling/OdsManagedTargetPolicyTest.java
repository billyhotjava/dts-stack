package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.SqlProvider;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

class OdsManagedTargetPolicyTest {

    @Test
    @SuppressWarnings("unchecked")
    void classifiesModelDerivedVsIngestionAllowedAndReturnsDownstreamSummary() throws Exception {
        JdbcTemplate rawJdbc = mock(JdbcTemplate.class);
        NamedParameterJdbcTemplate namedJdbc = mock(NamedParameterJdbcTemplate.class);
        DbtConfigService dbtConfig = mock(DbtConfigService.class);
        DbtConfigService.DbtWorkspaceConfig workspaceConfig = mock(DbtConfigService.DbtWorkspaceConfig.class);
        UUID lakeId = UUID.randomUUID();
        when(dbtConfig.loadRuntimeConfig()).thenReturn(workspaceConfig);
        when(workspaceConfig.targetDataSourceId()).thenReturn(lakeId);

        ModelMaterializationProperties props = new ModelMaterializationProperties();
        props.setExecutionTargetKey("pg-main");
        OdsManagedTargetPolicy policy = new OdsManagedTargetPolicy(rawJdbc, dbtConfig, props);
        ReflectionTestUtils.setField(policy, "jdbc", namedJdbc);

        when(namedJdbc.query(anyString(), any(java.util.Map.class), any(RowMapper.class))).thenAnswer(inv -> {
            RowMapper<?> mapRow = inv.getArgument(2);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getString("target_key"))
                .thenReturn("biadmin|public|dwd_finance_budget", "biadmin|public|stg_fin__budget", "biadmin|public|ods_finance_budget");
            when(rs.getBoolean("model_derived")).thenReturn(true, true, false);
            when(rs.getBoolean("managed_stg")).thenReturn(false, true, false);
            when(rs.getObject("model_owned_ods", Boolean.class)).thenReturn(false, false, true);
            return List.of(mapRow.mapRow(rs, 0), mapRow.mapRow(rs, 1), mapRow.mapRow(rs, 2));
        });

        doAnswer(inv -> {
            RowCallbackHandler handler = inv.getArgument(2);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getString("table_name")).thenReturn("ods_finance_budget");
            when(rs.getString("model_name")).thenReturn("dwd_finance_budget");
            when(rs.getString("layer")).thenReturn("DWD");
            when(rs.getString("owner_dept")).thenReturn("dept-fin");
            handler.processRow(rs);
            return null;
        }).when(namedJdbc).query(anyString(), any(java.util.Map.class), any(RowCallbackHandler.class));

        OdsManagedTargetPolicy.Decision derived = policy.inspect(new OdsManagedTargetPolicy.Request(
            lakeId,
            List.of(
                new OdsManagedTargetPolicy.Target("biadmin", "public", "dwd_finance_budget"),
                new OdsManagedTargetPolicy.Target("biadmin", "public", "ods_finance_budget"),
                new OdsManagedTargetPolicy.Target("biadmin", "public", "stg_fin__budget")
            ),
            null
        ));

        assertThat(derived.category()).isEqualTo(OdsManagedTargetPolicy.CATEGORY_MODEL_DERIVED);
        assertThat(derived.ingestionAllowed()).isFalse();
        assertThat(derived.structureMutationAllowed()).isFalse();
        assertThat(derived.items()).hasSize(3);
        assertThat(derived.items().get(0).category()).isEqualTo("MODEL_DERIVED");
        assertThat(derived.items().get(0).ingestionAllowed()).isFalse();
        assertThat(derived.items().get(1).category()).isEqualTo("INGESTION_ALLOWED");
        assertThat(derived.items().get(1).ingestionAllowed()).isTrue();
        assertThat(derived.items().get(1).downstreamModels())
            .containsExactly(new OdsManagedTargetPolicy.DownstreamModelSummary("dwd_finance_budget", "DWD", "dept-fin"));
        assertThat(derived.items()).extracting(OdsManagedTargetPolicy.TargetDecision::managedStg)
            .containsExactly(false, false, true);
        assertThat(derived.items()).extracting(OdsManagedTargetPolicy.TargetDecision::modelOwnedOds)
            .containsExactly(false, true, false);

        // Single ODS table request is INGESTION_ALLOWED with downstream summary including ownerDept
        OdsManagedTargetPolicy.Decision allowed = policy.inspect(new OdsManagedTargetPolicy.Request(
            lakeId,
            List.of(new OdsManagedTargetPolicy.Target("biadmin", "public", "ods_finance_budget"))
        ));
        assertThat(allowed.category()).isEqualTo(OdsManagedTargetPolicy.CATEGORY_INGESTION_ALLOWED);
        assertThat(allowed.ingestionAllowed()).isTrue();
        assertThat(allowed.structureMutationAllowed()).isTrue();
        assertThat(allowed.downstreamModels())
            .containsExactly(new OdsManagedTargetPolicy.DownstreamModelSummary("dwd_finance_budget", "DWD", "dept-fin"));
    }

    @Test
    void bindsOneOrManyTableNamesAsArrayElements() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsManagedTargetPolicy policy = new OdsManagedTargetPolicy(jdbc, null, new ModelMaterializationProperties());
        OdsManagedTargetPolicy.Target budget = new OdsManagedTargetPolicy.Target("biadmin", "public", "ods_finance_budget");
        OdsManagedTargetPolicy.Target contract = new OdsManagedTargetPolicy.Target("biadmin", "public", "ods_finance_research_contract");

        policy.inspect(new OdsManagedTargetPolicy.Request(null, List.of(budget)));
        policy.inspect(new OdsManagedTargetPolicy.Request(null, List.of(budget, contract)));

        ArgumentCaptor<PreparedStatementCreator> statements = ArgumentCaptor.forClass(PreparedStatementCreator.class);
        verify(jdbc, times(2)).query(statements.capture(), any(RowCallbackHandler.class));
        assertThat(statements.getAllValues())
            .extracting(statement -> ((SqlProvider) statement).getSql().lines().findFirst().orElseThrow())
            .containsExactly(
                "with requested_tables(table_name) as (select unnest(ARRAY[ ? ]::text[]))",
                "with requested_tables(table_name) as (select unnest(ARRAY[ ?, ? ]::text[]))"
            );
    }

    @Test
    @SuppressWarnings("unchecked")
    void supportsUpTo1000TargetsAndRejectsOver1000() {
        JdbcTemplate rawJdbc = mock(JdbcTemplate.class);
        NamedParameterJdbcTemplate namedJdbc = mock(NamedParameterJdbcTemplate.class);
        DbtConfigService dbtConfig = mock(DbtConfigService.class);
        ModelMaterializationProperties props = new ModelMaterializationProperties();
        OdsManagedTargetPolicy policy = new OdsManagedTargetPolicy(rawJdbc, dbtConfig, props);
        ReflectionTestUtils.setField(policy, "jdbc", namedJdbc);
        when(namedJdbc.query(anyString(), any(java.util.Map.class), any(RowMapper.class))).thenReturn(List.of());

        List<OdsManagedTargetPolicy.Target> exactly1000 = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            exactly1000.add(new OdsManagedTargetPolicy.Target("biadmin", "public", "ods_tbl_" + i));
        }
        OdsManagedTargetPolicy.Decision decision = policy.inspect(new OdsManagedTargetPolicy.Request(null, exactly1000));
        assertThat(decision.items()).hasSize(1000);
        assertThat(decision.ingestionAllowed()).isTrue();

        List<OdsManagedTargetPolicy.Target> over1000 = new ArrayList<>(exactly1000);
        over1000.add(new OdsManagedTargetPolicy.Target("biadmin", "public", "ods_tbl_1000"));
        assertThatThrownBy(() -> policy.inspect(new OdsManagedTargetPolicy.Request(null, over1000)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("ODS_TARGET_IDENTITY_REQUIRED");
    }
}
