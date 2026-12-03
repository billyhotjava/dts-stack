package com.yuzhi.dts.analytics.service.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.service.DatasetQueryService;
import com.yuzhi.dts.analytics.service.PlatformPermissionClient;
import com.yuzhi.dts.analytics.service.QueryCacheService;
import com.yuzhi.dts.analytics.service.QueryExecutionFacade;
import com.yuzhi.dts.analytics.service.audit.AnalyticsAuditForwarderService;
import static org.mockito.Mockito.times;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class AnalysisQueryGatewayTest {

    @Test
    void executesThroughFacadeTruncatesAndWritesPolicyScopedCache() throws Exception {
        QueryExecutionFacade executionFacade = mock(QueryExecutionFacade.class);
        QueryCacheService cacheService = mock(QueryCacheService.class);
        AnalyticsAuditForwarderService auditService = mock(AnalyticsAuditForwarderService.class);
        AnalysisSqlCompiler compiler = mock(AnalysisSqlCompiler.class);
        GovernedAnalysisDatasetContractProvider contractProvider = mock(GovernedAnalysisDatasetContractProvider.class);
        AnalyticsDatabaseBindingResolver bindingResolver = mock(AnalyticsDatabaseBindingResolver.class);
        AnalysisQueryGateway gateway = new AnalysisQueryGateway(
            contractProvider,
            bindingResolver,
            compiler,
            new AnalysisPolicyPlanner(),
            executionFacade,
            cacheService,
            new AnalysisQueryBudget(3, 20, 100),
            auditService,
            new ObjectMapper()
        );
        GovernedAnalysisDatasetContract contract = contract();
        AnalysisQuerySpec spec = spec(contract);
        DatasetQueryService.DatasetConstraints constraints = new DatasetQueryService.DatasetConstraints(3, 30, "UTC");
        AnalysisSqlCompiler.CompiledAnalysisQuery compiled = new AnalysisSqlCompiler.CompiledAnalysisQuery(
            11L,
            "select project_code from governed_dataset limit 3",
            List.of(),
            constraints,
            2,
            spec
        );
        when(contractProvider.get(contract.datasetId(), 1, "checksum")).thenReturn(contract);
        when(bindingResolver.requireDatabaseId(contract.sourceDatasourceId())).thenReturn(11L);
        when(compiler.compile(eq(spec), eq(contract), eq(11L), any())).thenReturn(compiled);
        when(executionFacade.prepare(any(), any(), any(), any())).thenReturn(new QueryExecutionFacade.PreparedQuery(
            11L,
            "native",
            compiled.sql(),
            List.of(),
            null,
            constraints
        ));
        when(cacheService.get(eq(11L), any(), eq(7L))).thenReturn(Optional.empty());
        List<List<Object>> rows = new ArrayList<>();
        rows.add(List.of("P1"));
        rows.add(List.of("P2"));
        rows.add(List.of("P3"));
        when(executionFacade.executeWithCompliance(any())).thenReturn(new DatasetQueryService.DatasetResult(
            rows,
            List.of(Map.of("name", "project_code")),
            List.of(),
            "UTC"
        ));
        AnalyticsUser actor = actor();

        MockHttpServletRequest servletRequest = new MockHttpServletRequest("POST", "/api/analysis/preview");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(servletRequest));
        AnalysisQueryGateway.AnalysisQueryResult result;
        try {
            result = gateway.preview(
                actor,
                spec,
                new AnalysisRequestContext("D1", "INTERNAL", "ROLE_ANALYST", "request-1", "/api/analysis/preview", null)
            );
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }

        assertThat(result.rows()).hasSize(2);
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.truncated()).isTrue();
        assertThat(result.contractChecksum()).isEqualTo("checksum");
        verify(executionFacade).executeWithCompliance(any(QueryExecutionFacade.PreparedQuery.class));
        verify(cacheService).put(eq(11L), any(), eq(7L), any());
        verify(auditService).record(any());
        assertThat(servletRequest.getAttribute(AnalysisRequestContext.SPECIALIZED_AUDIT_RECORDED_ATTRIBUTE))
            .isEqualTo(Boolean.TRUE);
    }

    @Test
    void cancellationIsScopedToTheOwningActorAndInterruptsTheActiveQuery() throws Exception {
        QueryExecutionFacade executionFacade = mock(QueryExecutionFacade.class);
        QueryCacheService cacheService = mock(QueryCacheService.class);
        AnalysisSqlCompiler compiler = mock(AnalysisSqlCompiler.class);
        GovernedAnalysisDatasetContractProvider contractProvider = mock(GovernedAnalysisDatasetContractProvider.class);
        AnalyticsDatabaseBindingResolver bindingResolver = mock(AnalyticsDatabaseBindingResolver.class);
        AnalysisQueryGateway gateway = new AnalysisQueryGateway(
            contractProvider, bindingResolver, compiler, new AnalysisPolicyPlanner(), executionFacade, cacheService,
            new AnalysisQueryBudget(3, 20, 100), mock(AnalyticsAuditForwarderService.class), new ObjectMapper()
        );
        CountDownLatch entered = new CountDownLatch(1);
        when(cacheService.get(any(Long.class), any(), any(Long.class))).thenReturn(Optional.empty());
        when(executionFacade.executeWithCompliance(any())).thenAnswer(invocation -> {
            entered.countDown();
            try {
                Thread.sleep(30_000);
                return new DatasetQueryService.DatasetResult(List.of(), List.of(), List.of(), "UTC");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new java.sql.SQLException("cancelled", "57014", interrupted);
            }
        });
        QueryExecutionFacade.PreparedQuery prepared = new QueryExecutionFacade.PreparedQuery(
            11L, "native", "select 1", List.of(), null,
            new DatasetQueryService.DatasetConstraints(2, 30, "UTC")
        );
        AnalyticsUser actor = actor();
        var executor = Executors.newSingleThreadExecutor();
        try {
            var future = executor.submit(() -> gateway.executePrepared(
                actor,
                prepared,
                new AnalysisRequestContext("D1", "INTERNAL", "ROLE_ANALYST", "cancel-1", "/api/analysis/1/query", null),
                "checksum",
                1
            ));
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();

            assertThat(gateway.cancelQuery("cancel-1", actor)).isTrue();
            assertThatThrownBy(() -> future.get(2, TimeUnit.SECONDS))
                .hasCauseInstanceOf(AnalysisQueryCancelledException.class);
            assertThat(gateway.cancelQuery("cancel-1", actor)).isFalse();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void databaseRejectedSqlIsAnAuthoringErrorNotADependencyOutage() throws Exception {
        QueryExecutionFacade executionFacade = mock(QueryExecutionFacade.class);
        QueryCacheService cacheService = mock(QueryCacheService.class);
        AnalysisQueryGateway gateway = legacyGateway(executionFacade, cacheService);
        when(cacheService.get(any(Long.class), any(), any(Long.class))).thenReturn(Optional.empty());
        when(executionFacade.executeWithCompliance(any())).thenThrow(new java.sql.SQLException(
            "ERROR: column \"node_nam\" does not exist\n  Hint: Perhaps you meant node_name.\n  Position: 8",
            "42703"
        ));

        assertThatThrownBy(() -> gateway.executePrepared(actor(), prepared("select node_nam from t"), null, "legacy-dataset", 10, false))
            .isInstanceOf(AnalysisQueryRejectedException.class)
            .satisfies(failure -> {
                AnalysisQueryRejectedException rejected = (AnalysisQueryRejectedException) failure;
                assertThat(rejected.getErrorCode()).isEqualTo("ANALYSIS_SQL_INVALID");
                assertThat(rejected.getReason()).isEqualTo("column \"node_nam\" does not exist");
            });
    }

    @Test
    void connectionFailuresStayRetryableDependencyErrorsWithAReadableReason() throws Exception {
        QueryExecutionFacade executionFacade = mock(QueryExecutionFacade.class);
        QueryCacheService cacheService = mock(QueryCacheService.class);
        AnalysisQueryGateway gateway = legacyGateway(executionFacade, cacheService);
        when(cacheService.get(any(Long.class), any(), any(Long.class))).thenReturn(Optional.empty());
        when(executionFacade.executeWithCompliance(any())).thenThrow(new java.sql.SQLException("Connection refused", "08001"));

        assertThatThrownBy(() -> gateway.executePrepared(actor(), prepared("select 1"), null, "legacy-dataset", 10, false))
            .isInstanceOf(AnalysisDependencyException.class)
            .hasMessageContaining("ANALYSIS_DATASOURCE_UNAVAILABLE")
            .hasMessageContaining("Connection refused");
    }

    @Test
    void classifiesSqlFailuresBySqlStateClassWithMessageFallback() {
        assertThat(AnalysisQueryGateway.isQueryRejected(new java.sql.SQLException("syntax error at end of input", "42601"))).isTrue();
        assertThat(AnalysisQueryGateway.isQueryRejected(new java.sql.SQLException("invalid input syntax for type integer", "22P02"))).isTrue();
        assertThat(AnalysisQueryGateway.isQueryRejected(new java.sql.SQLException("cannot execute in a read-only transaction", "25006"))).isTrue();
        assertThat(AnalysisQueryGateway.isQueryRejected(new java.sql.SQLException("terminating connection", "57P01"))).isFalse();
        assertThat(AnalysisQueryGateway.isQueryRejected(new java.sql.SQLException("too many connections", "53300"))).isFalse();
        assertThat(AnalysisQueryGateway.isQueryRejected(new java.sql.SQLException("Table default.x doesn't exist"))).isTrue();
        assertThat(AnalysisQueryGateway.isQueryRejected(new java.sql.SQLException("I/O error"))).isFalse();
    }

    @Test
    void checksLiveSourcePolicyBeforeCacheAndMixesLivePolicyDigestIntoCacheKey() throws Exception {
        QueryExecutionFacade executionFacade = mock(QueryExecutionFacade.class);
        QueryCacheService realCache = new QueryCacheService(new ObjectMapper());
        AnalysisQueryGateway gateway = legacyGateway(executionFacade, realCache);

        PlatformPermissionClient.SourcePolicy phonePolicy = new PlatformPermissionClient.SourcePolicy(
            true, true, List.of("dept = 'D1'"), List.of("phone"), Map.of("phone", "PHONE_MASK"), false, "platform", "READY"
        );
        PlatformPermissionClient.SourcePolicy nullifyPolicy = new PlatformPermissionClient.SourcePolicy(
            true, true, List.of("dept = 'D1'"), List.of("phone"), Map.of("phone", "NULLIFY"), false, "platform", "READY"
        );

        when(executionFacade.isPlatformSourceEnabled()).thenReturn(true);
        when(executionFacade.resolveLiveSourcePolicy(any()))
            .thenReturn(phonePolicy)
            .thenReturn(phonePolicy)
            .thenReturn(nullifyPolicy)
            .thenThrow(new AnalysisForbiddenException("Access revoked"));
        when(executionFacade.executeWithCompliance(any()))
            .thenReturn(new DatasetQueryService.DatasetResult(
                List.of(List.of("138****5678")), List.of(Map.of("name", "phone")), List.of(), "UTC"
            ))
            .thenReturn(new DatasetQueryService.DatasetResult(
                List.of(java.util.Collections.singletonList((Object) null)), List.of(Map.of("name", "phone")), List.of(), "UTC"
            ));

        AnalyticsUser actor = actor();
        AnalysisRequestContext ctx = new AnalysisRequestContext("D1", "INTERNAL", "ROLE_ANALYST", null, "/api/card/1/query", null);
        QueryExecutionFacade.PreparedQuery query = prepared("SELECT phone FROM customers");

        // 1st call: cache miss, executes query
        AnalysisQueryGateway.GatewayExecution first = gateway.executePrepared(actor, query, ctx, "legacy-card:1", 10, false);
        assertThat(first.result().cacheHit()).isFalse();
        assertThat(first.result().rows().get(0)).containsExactly("138****5678");

        // 2nd call with identical live policy: cache hit
        AnalysisQueryGateway.GatewayExecution second = gateway.executePrepared(actor, query, ctx, "legacy-card:1", 10, false);
        assertThat(second.result().cacheHit()).isTrue();
        assertThat(second.result().rows().get(0)).containsExactly("138****5678");

        // 3rd call after masking policy tightened: cache key digest changes -> cache miss -> re-executes!
        AnalysisQueryGateway.GatewayExecution third = gateway.executePrepared(actor, query, ctx, "legacy-card:1", 10, false);
        assertThat(third.result().cacheHit()).isFalse();
        assertThat(third.result().rows().get(0)).containsExactly((Object) null);

        // 4th call after access revoked: fails immediately BEFORE returning cached result!
        assertThatThrownBy(() -> gateway.executePrepared(actor, query, ctx, "legacy-card:1", 10, false))
            .isInstanceOf(AnalysisForbiddenException.class)
            .hasMessageContaining("Access revoked");

        verify(executionFacade, times(2)).executeWithCompliance(any());
    }

    private AnalysisQueryGateway legacyGateway(QueryExecutionFacade executionFacade, QueryCacheService cacheService) {
        return new AnalysisQueryGateway(
            mock(GovernedAnalysisDatasetContractProvider.class),
            mock(AnalyticsDatabaseBindingResolver.class),
            mock(AnalysisSqlCompiler.class),
            new AnalysisPolicyPlanner(),
            executionFacade,
            cacheService,
            new AnalysisQueryBudget(3, 20, 100),
            mock(AnalyticsAuditForwarderService.class),
            new ObjectMapper()
        );
    }

    private QueryExecutionFacade.PreparedQuery prepared(String sql) {
        return new QueryExecutionFacade.PreparedQuery(
            11L, "native", sql, List.of(), null,
            new DatasetQueryService.DatasetConstraints(10, 30, "UTC")
        );
    }

    private AnalyticsUser actor() {
        AnalyticsUser actor = new AnalyticsUser();
        actor.setId(7L);
        actor.setEmail("analyst@example.test");
        actor.setActive(true);
        return actor;
    }

    private GovernedAnalysisDatasetContract contract() {
        return new GovernedAnalysisDatasetContract(
            UUID.randomUUID(), 1, "PUBLISHED", UUID.randomUUID(), "select project_code from ads_demo",
            List.of(new GovernedAnalysisDatasetContract.Dimension("project_code", "项目", "text", List.of(), null, List.of("EQ"))),
            List.of(), List.of(), List.of("classification:s1"), "DATA_INTERNAL", "r1", "checksum"
        );
    }

    private AnalysisQuerySpec spec(GovernedAnalysisDatasetContract contract) {
        return new AnalysisQuerySpec(
            "dts.analysis/v1",
            new AnalysisQuerySpec.DatasetRef(contract.datasetId(), 1, "r1", "checksum"),
            List.of(new AnalysisQuerySpec.DimensionSelection("project_code", null)),
            List.of(), List.of(), List.of(), null, List.of(), 2,
            new AnalysisQuerySpec.Visualization("table", Map.of())
        );
    }
}
