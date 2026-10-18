package com.yuzhi.dts.platform.service.modeling.imports.sources;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.catalog.CatalogSourceReferenceReadPort;
import com.yuzhi.dts.platform.service.catalog.CatalogSourceReferenceReadPort.SourceSnapshot;
import com.yuzhi.dts.platform.service.catalog.CatalogSourceReferenceReadPort.SourceStatus;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.SourceBindingSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.sources.ModelImportSourceCandidateService.Candidate;
import com.yuzhi.dts.platform.service.modeling.imports.sources.ModelImportSourceCandidateService.SourceQuery;
import com.yuzhi.dts.platform.service.modeling.imports.sources.ModelImportSourceCandidateService.Status;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.sql.ResultSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;

class ModelImportSourceCandidateServiceTest {

    private static final UUID PLAN = UUID.randomUUID();
    private static final UUID CONFIRMED_TABLE = UUID.randomUUID();
    private static final UUID KIT_TABLE = UUID.randomUUID();
    private static final UUID BUDGET = UUID.randomUUID();
    private static final UUID RISK_A = UUID.randomUUID();
    private static final UUID RISK_B = UUID.randomUUID();
    private static final UUID HIDDEN = UUID.randomUUID();

    private final ModelSpecImportPreviewRepository previews = mock(ModelSpecImportPreviewRepository.class);
    private final CatalogSourceReferenceReadPort catalog = mock(CatalogSourceReferenceReadPort.class);
    private final ModelSpecPlanWriteAccessPort access = mock(ModelSpecPlanWriteAccessPort.class);
    private final WarehousePlanActorProvider actors = mock(WarehousePlanActorProvider.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ModelImportSourceCandidateService service = new ModelImportSourceCandidateService(
        previews, catalog, access, actors, jdbc, new ObjectMapper(), "t"
    );

    private static SourceSnapshot snapshot(SourceStatus status) {
        return status == SourceStatus.AVAILABLE
            ? SourceSnapshot.available(com.yuzhi.dts.platform.service.catalog.CatalogAssetType.DATASET, "k", "t", "f")
            : SourceSnapshot.forbidden();
    }

    @SuppressWarnings("unchecked")
    @Test
    void groupsSourcesByConfirmationStateAndHidesInvisibleTablesAsMissing() throws Exception {
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
        when(access.canMaintain("t", PLAN, "alice")).thenReturn(true);
        UUID binding = UUID.randomUUID();
        when(previews.findSourceBindings("t", PLAN)).thenReturn(List.of(
            new SourceBindingSnapshot(binding, "CATALOG_TABLE", CONFIRMED_TABLE.toString(), "v1",
                "{\"assetId\":\"" + CONFIRMED_TABLE + "\",\"namespace\":\"ods\",\"objectName\":\"ods_done\"}", "CONFIRMED", "AVAILABLE", null)
        ));
        List<Candidate> rows = List.of(
            new Candidate(BUDGET, "ods", "ods_budget", "预算"),
            new Candidate(RISK_A, "ods", "ods_risk", "风险A"),
            new Candidate(RISK_B, "ods", "ods_risk", "风险B"),
            new Candidate(HIDDEN, "crm", "secret", "隐藏")
        );
        doAnswer(invocation -> {
            RowCallbackHandler handler = invocation.getArgument(1);
            for (Candidate row : rows) {
                ResultSet rs = mock(ResultSet.class);
                when(rs.getObject("id", UUID.class)).thenReturn(row.tableId());
                when(rs.getString("hive_database")).thenReturn(row.namespace());
                when(rs.getString("table_name")).thenReturn(row.tableName());
                when(rs.getString("dataset_name")).thenReturn(row.displayName());
                handler.processRow(rs);
            }
            return null;
        }).when(jdbc).query(contains("unnest"), any(RowCallbackHandler.class), any(String[].class), any(String[].class));
        when(jdbc.query(contains("where t.id = ?"), any(RowMapper.class), eq(KIT_TABLE)))
            .thenReturn(List.of(new Candidate(KIT_TABLE, "ods", "ods_kit", "开发包")));
        when(catalog.resolveTable(any(), eq("dept"))).thenReturn(snapshot(SourceStatus.AVAILABLE));
        when(catalog.resolveTable(HIDDEN, "dept")).thenReturn(snapshot(SourceStatus.FORBIDDEN));

        var resolution = service.resolve(PLAN, List.of(
            new SourceQuery("source.pm.ods.ods_done", "ods", "ods_done", null),
            new SourceQuery("source.pm.ods.kit", "ods", "ods_kit", KIT_TABLE.toString()),
            new SourceQuery("source.pm.ods.ods_budget", "ODS", "ODS_BUDGET", null),
            new SourceQuery("source.pm.ods.ods_risk", "ods", "ods_risk", null),
            new SourceQuery("source.pm.crm.secret", "crm", "secret", null),
            new SourceQuery("source.pm.crm.lost", "crm", "lost", null),
            new SourceQuery("source.pm.erp.gone", "erp", "gone", null)
        ));

        assertThat(resolution.sources()).extracting(item -> item.status()).containsExactly(
            Status.CONFIRMED, Status.MATCHED, Status.MATCHED, Status.AMBIGUOUS, Status.NOT_FOUND, Status.NOT_FOUND, Status.NOT_FOUND
        );
        assertThat(resolution.sources().get(0).bindingId()).isEqualTo(binding);
        assertThat(resolution.sources().get(2).candidates()).extracting(Candidate::tableId).containsExactly(BUDGET);
        assertThat(resolution.sources().get(3).candidates()).extracting(Candidate::tableId).containsExactly(RISK_A, RISK_B);
        assertThat(resolution.sources().get(4).candidates()).isEmpty();
        assertThat(resolution.notFound()).extracting(cause -> cause.sourceName(), cause -> cause.sources())
            .containsExactly(org.assertj.core.groups.Tuple.tuple("crm", 2), org.assertj.core.groups.Tuple.tuple("erp", 1));
        assertThat(resolution.counts()).containsEntry(Status.MATCHED, 2).containsEntry(Status.NOT_FOUND, 3);
    }

    @Test
    void actorsWhoCannotMaintainThePlanSeeItAsMissing() {
        when(actors.currentActor()).thenReturn(new WarehousePlanActor("mallory", "dept"));
        when(access.canMaintain(anyString(), eq(PLAN), eq("mallory"))).thenReturn(false);

        assertThatThrownBy(() -> service.resolve(PLAN, List.of()))
            .isInstanceOfSatisfying(ModelSpecException.class, error -> assertThat(error.kind()).isEqualTo(ModelSpecException.Kind.NOT_FOUND));
    }
}
