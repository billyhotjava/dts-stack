package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateView;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.UpsertResult;
import com.yuzhi.dts.platform.web.rest.OdsTemplateMigrationResource;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.access.prepost.PreAuthorize;

class OdsTemplateMigrationServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void migrationResourceExcludesInstDataOwnerAndRequiresAdminOrOpAdmin() {
        PreAuthorize preAuthorize = OdsTemplateMigrationResource.class.getAnnotation(PreAuthorize.class);
        assertThat(preAuthorize).isNotNull();
        assertThat(preAuthorize.value())
            .contains(AuthoritiesConstants.ADMIN)
            .contains(AuthoritiesConstants.OP_ADMIN)
            .doesNotContain(AuthoritiesConstants.INST_DATA_OWNER);
    }

    @Test
    @SuppressWarnings("unchecked")
    void previewDetectsActiveOdsOperationsAndBlocksExecution() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsTemplateService templateService = mock(OdsTemplateService.class);
        OdsTemplateRepository templateRepo = mock(OdsTemplateRepository.class);
        OdsTemplateMigrationService migration = new OdsTemplateMigrationService(jdbc, templateService, templateRepo, mapper, "default");

        when(jdbc.queryForObject(anyString(), eq(Boolean.class), anyString())).thenReturn(true);
        UUID odsId = UUID.randomUUID();
        when(jdbc.query(anyString(), any(RowMapper.class), eq("default"))).thenAnswer(inv -> {
            RowMapper<Object> rm = inv.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getObject("id", UUID.class)).thenReturn(odsId);
            when(rs.getString("name")).thenReturn("ods_finance_budget");
            when(rs.getString("dbt_project_key")).thenReturn("finance");
            when(rs.getString("table_name")).thenReturn("ods_finance_budget");
            when(rs.getString("status")).thenReturn("PUBLISHED");
            when(rs.getInt("revision")).thenReturn(2);
            return List.of(rm.mapRow(rs, 0));
        });
        when(templateRepo.findByPackageAndTable("default", "finance", "ods_finance_budget")).thenReturn(Optional.empty());
        // Simulate 1 active ODS rebuild blocking migration
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any())).thenReturn(1, 0, 0, 0, 1, 1, 1, 1);

        var preview = migration.preview("default");
        assertThat(preview.canExecute()).isFalse();
        assertThat(preview.activeOperationCount()).isGreaterThan(0);
        assertThat(preview.blockers()).isNotEmpty();

        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any())).thenReturn(1, 0, 0);
        assertThatThrownBy(() -> migration.execute("default", "admin"))
            .isInstanceOf(ModelSpecException.class)
            .hasMessageContaining("运行中的 ODS 构建或重建任务");
    }

    @Test
    @SuppressWarnings("unchecked")
    void executeRetiresOdsToTemplatePreservesConfirmedReadinessAndEmptyRepeatDoesNotWipeTenantTables() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsTemplateService templateService = mock(OdsTemplateService.class);
        OdsTemplateRepository templateRepo = mock(OdsTemplateRepository.class);
        OdsTemplateMigrationService migration = new OdsTemplateMigrationService(jdbc, templateService, templateRepo, mapper, "default");

        when(jdbc.queryForObject(anyString(), eq(Boolean.class), anyString())).thenReturn(true);
        UUID odsId = UUID.randomUUID();
        UUID dataSourceId = UUID.randomUUID();
        when(jdbc.query(anyString(), any(RowMapper.class), eq("default"))).thenAnswer(inv -> {
            RowMapper<Object> rm = inv.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getObject("id", UUID.class)).thenReturn(odsId);
            when(rs.getString("name")).thenReturn("ods_finance_budget");
            when(rs.getString("dbt_project_key")).thenReturn("finance");
            when(rs.getString("table_name")).thenReturn("ods_finance_budget");
            when(rs.getString("target_schema")).thenReturn("public");
            when(rs.getString("status")).thenReturn("PUBLISHED");
            when(rs.getInt("revision")).thenReturn(1);
            return List.of(rm.mapRow(rs, 0));
        });
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any())).thenReturn(0);
        when(jdbc.queryForList(anyString(), eq(String.class), eq(odsId))).thenReturn(List.of());
        when(jdbc.queryForList(anyString(), eq("default"), any())).thenReturn(List.of(
            Map.of(
                "data_source_id", dataSourceId,
                "database_name", "biadmin",
                "schema_name", "public",
                "identifier", "ods_finance_budget",
                "object_id", 42L,
                "confirmed_by", "owner1",
                "confirmed_at", Timestamp.from(Instant.now())
            )
        ));
        when(templateService.upsert(any())).thenReturn(new UpsertResult(
            new OdsTemplateView(UUID.randomUUID(), "finance:ods_finance_budget", "finance", "public", "ods_finance_budget",
                "ods_finance_budget", null, null, null, null, null, 1, List.of(), List.of(), List.of(), "LEGACY_MIGRATION", null, null, Instant.now()),
            true, true, null
        ));
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);

        var result = migration.execute("default", "admin");
        assertThat(result.success()).isTrue();
        assertThat(result.templatesCreated()).isEqualTo(1);
        assertThat(result.readinessConfirmationsPreserved()).isEqualTo(1);
        assertThat(result.odsModelsRetired()).isEqualTo(1);

        verify(templateRepo).upsertTableReadinessConfirmation(
            eq("default"), eq(dataSourceId), eq("biadmin"), eq("public"), eq("ods_finance_budget"),
            eq(42L), eq("owner1"), any(Instant.class), eq("LEGACY_MIGRATION")
        );

        // Repeat call with 0 active ODS models must scope strictly to SOURCE/ODS and never run unscoped tenant deletes
        JdbcTemplate emptyJdbc = mock(JdbcTemplate.class);
        when(emptyJdbc.queryForObject(anyString(), eq(Boolean.class), anyString())).thenReturn(true);
        when(emptyJdbc.query(anyString(), any(RowMapper.class), eq("default"))).thenReturn(List.of());
        when(emptyJdbc.query(anyString(), any(RowMapper.class), eq("default"), eq(OdsTemplateMigrationService.RETIRED_STATUS)))
            .thenReturn(List.of());
        OdsTemplateMigrationService emptyMigration = new OdsTemplateMigrationService(emptyJdbc, templateService, templateRepo, mapper, "default");
        var emptyResult = emptyMigration.execute("default", "admin");
        assertThat(emptyResult.success()).isTrue();
        assertThat(emptyResult.odsModelsRemoved()).isZero();
        verify(emptyJdbc, never()).update(anyString(), eq("default"));

        // Verify passes when 0 remaining ODS artifacts and 0 dangling downstream refs
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq("default"))).thenReturn(0, 0, 0, 0, 1, 1, 0);
        var verifyResult = migration.verify("default");
        assertThat(verifyResult.passed()).isTrue();
        assertThat(verifyResult.remainingOdsModels()).isZero();
        assertThat(verifyResult.danglingDownstreamRefs()).isZero();
        assertThat(verifyResult.migratedTemplateCount()).isEqualTo(1);
        assertThat(verifyResult.preservedReadinessConfirmations()).isEqualTo(1);
    }
}
