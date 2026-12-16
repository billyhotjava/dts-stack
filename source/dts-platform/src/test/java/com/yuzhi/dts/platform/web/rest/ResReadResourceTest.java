package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.ingestion.IngestionAccessDecisionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import com.yuzhi.dts.platform.service.ingestion.ResTargetAccessService;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator.PolicySnapshot;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator;
import com.yuzhi.dts.platform.web.rest.ResReadResource.SeriesRequest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class ResReadResourceTest {
    private final IngestionServiceClient client = mock(IngestionServiceClient.class);
    private final IngestionAccessDecisionService access = mock(IngestionAccessDecisionService.class);
    private final CatalogDatasetRepository assets = mock(CatalogDatasetRepository.class);
    private final AccessChecker checker = mock(AccessChecker.class);
    private final DatasetRowColumnPolicyEvaluator policies = mock(DatasetRowColumnPolicyEvaluator.class);
    private final AuditService audit = mock(AuditService.class);
    private final ResReadResource resource = new ResReadResource(client, access, new ResTargetAccessService(assets, checker, policies, null), audit);
    private final UUID source = UUID.randomUUID(), revision = UUID.randomUUID();
    private final String table = "public.ods_wind_res_series_one";
    private final CatalogDataset dataset = new CatalogDataset();
    private final SeriesRequest request = new SeriesRequest(source, table, List.of(revision), List.of(7L),
        List.of("GenPwr"), "50", "650", "OVERVIEW", null, null);

    private void allowRead() {
        dataset.setClassification("INTERNAL");
        dataset.setHiveDatabase("public");
        dataset.setHiveTable("ods_wind_res_series_one");
        when(assets.findBySourceIdAndHiveTableIgnoreCaseAndEnabledTrue(source, "ods_wind_res_series_one")).thenReturn(List.of(dataset));
        when(checker.canRead(dataset)).thenReturn(true);
        when(policies.evaluate(dataset, null)).thenReturn(PolicySnapshot.EMPTY);
        when(access.requireTaskAccess(7L, true)).thenReturn(Map.of("sourceConfig", Map.of(
            "_fileType", "res", "_resCase", Map.of("revisionId", revision.toString()),
            "_fileLanding", Map.of("targetDataSourceId", source.toString(), "targetTable", table))));
    }

    @Test
    void rejectsMissingCatalogAndCannotReplaceARevisionOrReuseAnotherTable() {
        assertThatThrownBy(() -> resource.query(request)).isInstanceOf(ResponseStatusException.class);
        allowRead();
        assertThatThrownBy(() -> resource.quality(UUID.randomUUID(), 7L)).isInstanceOf(ResponseStatusException.class);
        dataset.setHiveDatabase("other");
        assertThatThrownBy(() -> resource.query(request)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(client);
    }

    @Test
    void hidesDeniedRevisionsButPropagatesUnavailableAccessChecks() {
        allowRead();
        var allowed = Map.of("revisionId",revision.toString(),"taskId",7);
        var denied = Map.of("revisionId",UUID.randomUUID().toString(),"taskId",9);
        when(client.resCatalog(source, table)).thenAnswer(i -> new ApiResponse<>(200, "ok", Map.of("items",List.of(allowed,denied))));
        when(access.requireTaskAccess(9L, true)).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN))
            .thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
        var response = (ApiResponse<?>) resource.catalog(source, table).getBody();
        assertThat(response.getData()).isEqualTo(Map.of("items",List.of(allowed)));
        assertThatThrownBy(() -> resource.catalog(source, table)).isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("503");
    }

    @Test
    void authorizesAgainOnExportAndAuditsBothOutcomesWithoutContent() {
        allowRead();
        when(client.resSeries(request, false)).thenReturn(new ApiResponse<>(200, "ok", Map.of("channels",List.of())));
        assertThat(resource.query(request).getStatusCode().value()).isEqualTo(200);
        when(checker.canPerform(dataset, AssetAction.EXPORT)).thenReturn(true, false);
        when(client.resSeries(request, true)).thenReturn(new ApiResponse<>(200, "ok", Map.of("csv","private-data","rowCount",6001)));
        assertThat(resource.export(request).getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThatThrownBy(() -> resource.export(request)).isInstanceOf(ResponseStatusException.class);
        verify(client).resSeries(request, true);
        verify(audit).auditActionStrict(eq("EXPLORE_RESULTSET_EXPORT"), eq(AuditStage.SUCCESS), eq(source.toString()),
            argThat(details -> details.toString().contains("6001") && !details.toString().contains("private-data")));
        verify(audit).auditActionStrict(eq("EXPLORE_RESULTSET_EXPORT"), eq(AuditStage.FAIL), eq(source.toString()), any());
    }

    @Test
    void readAloneDoesNotAllowImport() {
        allowRead();
        var targets = new ResTargetAccessService(assets, checker, policies, null);
        assertThatThrownBy(() -> targets.requireAsset(source, table, AssetAction.IMPORT)).hasMessageContaining("403");
        when(checker.canPerform(dataset, AssetAction.IMPORT)).thenReturn(true);
        targets.requireAsset(source, table, AssetAction.IMPORT);
        when(checker.canRead(dataset)).thenReturn(false);
        assertThatThrownBy(() -> targets.requireAsset(source, table, AssetAction.IMPORT)).hasMessageContaining("403");
    }

    @Test
    void cannotBypassRowOrColumnRules() {
        allowRead();
        when(checker.canPerform(dataset, AssetAction.EXPORT)).thenReturn(true);
        when(policies.evaluate(dataset, null)).thenReturn(
            new PolicySnapshot(List.of("dept='x'"),List.of(),Map.of(),false),
            new PolicySnapshot(List.of(),List.of("genpwr"),Map.of(),false));
        assertThatThrownBy(() -> resource.query(request)).hasMessageContaining("403");
        assertThatThrownBy(() -> resource.export(request)).hasMessageContaining("403");
        assertThatThrownBy(() -> resource.source(revision,7L,4,"Time")).hasMessageContaining("403");
        assertThatThrownBy(() -> resource.quality(revision,7L)).hasMessageContaining("403");
        verifyNoInteractions(client);
    }

    @Test
    void rejectsSpreadsheetCoordinatesBeforeReadingPhysicalLines() throws Exception {
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(resource).build();
        String path = "/api/ingestion/wind/revisions/" + revision + "/source";
        for (String key : List.of("sheetName", "sheetIndex")) {
            mvc.perform(get(path).param("taskId","7").param("sourceLine","4").param(key,"1"))
                .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(client);
        allowRead();
        when(client.resSource(revision,7L,4,"Time")).thenReturn(new ApiResponse<>(200, "ok", Map.of("raw"," 50.0")));
        mvc.perform(get(path).param("taskId","7").param("sourceLine","4"))
            .andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.raw").value(" 50.0"));
    }

    @Test
    void preservesSourceConflictAndKeepsReviewTextOutOfAudit() {
        allowRead();
        when(client.resSource(revision,7L,4,"Time")).thenReturn(new ApiResponse<>(409,"changed",null));
        assertThat(resource.source(revision,7L,4,"Time").getStatusCode().value()).isEqualTo(409);
        var review = Map.<String,Object>of("comment","private-note");
        when(client.resReviews(revision,7L,review)).thenReturn(new ApiResponse<>(200,"ok",review));
        assertThat(resource.review(revision,7L,review).getStatusCode().value()).isEqualTo(200);
        verify(audit).auditActionStrict(anyString(),eq(AuditStage.FAIL),eq(revision.toString()),any());
        verify(audit).auditActionStrict(anyString(),eq(AuditStage.SUCCESS),eq(revision.toString()),
            argThat(details -> !details.toString().contains("private-note")));
    }
}
