package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import java.time.Duration;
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

    @Test
    void warmupSkipsComponentsConfiguredWithSkipCacheWhileWarmingCacheableOnes() throws Exception {
        DatasetQueryService datasetQueryService = mock(DatasetQueryService.class);
        QueryCacheService queryCacheService = mock(QueryCacheService.class);
        QueryPermissionService queryPermissionService = mock(QueryPermissionService.class);

        when(queryCacheService.getCacheStrategy(2L))
                .thenReturn(new QueryCacheService.CacheStrategy(true, Duration.ofSeconds(300), true));
        when(queryPermissionService.checkQueryPermission(eq(9L), eq(2L), any()))
                .thenReturn(QueryPermissionService.QueryPermissionCheck.allow());
        when(datasetQueryService.runNative(eq(2L), eq("SELECT 1 AS v"), any(), eq(List.of())))
                .thenReturn(new DatasetQueryService.DatasetResult(
                        List.of(List.of(1)), List.of(Map.of("name", "v")), List.of(), "Asia/Shanghai"));

        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(55L);
        screen.setComponentsJson("""
            [
              {
                "id": "eqp-milestone-bar",
                "name": "节点执行情况",
                "dataSource": {
                  "type": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT CURRENT_DATE AS d",
                    "skipCache": true
                  }
                }
              },
              {
                "id": "legacy-skip",
                "name": "旧配置跳过缓存",
                "dataSource": {
                  "type": "database",
                  "databaseConfig": {
                    "databaseId": 2,
                    "query": "SELECT CURRENT_DATE AS d2",
                    "skipCache": true
                  }
                }
              },
              {
                "id": "static-dropdown",
                "name": "可缓存组件",
                "dataSource": {
                  "type": "sql",
                  "sqlConfig": {
                    "databaseId": 2,
                    "query": "SELECT 1 AS v"
                  }
                }
              }
            ]
            """);

        ScreenWarmupService service = new ScreenWarmupService(
                objectMapper, datasetQueryService, queryCacheService, queryPermissionService);

        ScreenWarmupService.WarmupSummary summary = service.warmupForPublishedScreen(screen, 9L);

        assertThat(summary.totalDatabaseSources()).isEqualTo(3);
        assertThat(summary.warmed()).isEqualTo(1);
        assertThat(summary.skipped()).isEqualTo(2);
        assertThat(summary.failed()).isEqualTo(0);
        assertThat(summary.items())
                .filteredOn(item -> "skipped".equals(item.get("status")))
                .extracting(item -> item.get("reason"))
                .containsOnly("skipCache enabled");
        verify(datasetQueryService, times(1)).runNative(eq(2L), eq("SELECT 1 AS v"), any(), eq(List.of()));
        verify(queryCacheService, times(1)).put(eq(2L), any(), eq(9L), any());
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
