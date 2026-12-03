package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

@SuppressWarnings("removal")
class ScreenWarmupServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void skipsRawWarmupWhenPlatformSourcePolicyIsEnabled() {
        DatasetQueryService datasetQueryService = mock(DatasetQueryService.class);
        QueryCacheService queryCacheService = new QueryCacheService(objectMapper);
        QueryPermissionService queryPermissionService = mock(QueryPermissionService.class);
        QueryExecutionFacade queryExecutionFacade = mock(QueryExecutionFacade.class);

        when(queryPermissionService.checkQueryPermission(anyLong(), anyLong(), any()))
                .thenReturn(QueryPermissionService.QueryPermissionCheck.allow());

        ScreenWarmupService service = new ScreenWarmupService(
                objectMapper,
                datasetQueryService,
                queryCacheService,
                queryPermissionService,
                queryExecutionFacade,
                true);

        AnalyticsScreen screen = sampleScreen();
        ScreenWarmupService.WarmupSummary summary = service.warmupForPublishedScreen(screen, 7L);

        assertThat(summary.totalDatabaseSources()).isEqualTo(1);
        assertThat(summary.warmed()).isEqualTo(0);
        assertThat(summary.skipped()).isEqualTo(1);
        assertThat(summary.failed()).isEqualTo(0);
        verifyNoInteractions(datasetQueryService);
        verifyNoInteractions(queryExecutionFacade);
        assertThat(queryCacheService.getStats().size()).isZero();
    }

    @Test
    void routesThroughQueryExecutionFacadeWhenPlatformSourceDisabledAndFacadePresent() throws Exception {
        DatasetQueryService datasetQueryService = mock(DatasetQueryService.class);
        QueryCacheService queryCacheService = new QueryCacheService(objectMapper);
        QueryPermissionService queryPermissionService = mock(QueryPermissionService.class);
        QueryExecutionFacade queryExecutionFacade = mock(QueryExecutionFacade.class);

        when(queryPermissionService.checkQueryPermission(anyLong(), anyLong(), any()))
                .thenReturn(QueryPermissionService.QueryPermissionCheck.allow());

        QueryExecutionFacade.PreparedQuery prepared = new QueryExecutionFacade.PreparedQuery(
                1L, "native", "SELECT phone FROM customers", List.of(), null,
                DatasetQueryService.DatasetConstraints.defaults());
        DatasetQueryService.DatasetResult maskedResult = new DatasetQueryService.DatasetResult(
                List.of(List.of("138****5678")), List.of(Map.of("name", "phone")), List.of(), "UTC");
        when(queryExecutionFacade.prepare(any(), any(), any(), any())).thenReturn(prepared);
        when(queryExecutionFacade.executeWithCompliance(prepared)).thenReturn(maskedResult);

        ScreenWarmupService service = new ScreenWarmupService(
                objectMapper,
                datasetQueryService,
                queryCacheService,
                queryPermissionService,
                queryExecutionFacade,
                false);

        ScreenWarmupService.WarmupSummary summary = service.warmupForPublishedScreen(sampleScreen(), 7L);

        assertThat(summary.warmed()).isEqualTo(1);
        assertThat(summary.failed()).isEqualTo(0);
        verify(queryExecutionFacade).prepare(any(), any(), any(), any());
        verify(queryExecutionFacade).executeWithCompliance(prepared);
        verifyNoInteractions(datasetQueryService);
    }

    private AnalyticsScreen sampleScreen() {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(5L);
        screen.setComponentsJson("""
                [
                  {
                    "id": "c1",
                    "name": "Customer Table",
                    "dataSource": {
                      "sourceType": "sql",
                      "sqlConfig": {
                        "databaseId": 1,
                        "query": "SELECT phone FROM customers"
                      }
                    }
                  }
                ]
                """);
        return screen;
    }
}
