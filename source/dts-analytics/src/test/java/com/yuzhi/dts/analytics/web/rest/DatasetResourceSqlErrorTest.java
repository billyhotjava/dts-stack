package com.yuzhi.dts.analytics.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.DatasetQueryService;
import com.yuzhi.dts.analytics.service.QueryCacheService;
import com.yuzhi.dts.analytics.service.QueryExecutionFacade;
import com.yuzhi.dts.analytics.service.QueryPermissionService;
import com.yuzhi.dts.analytics.service.analysis.AnalysisDependencyException;
import com.yuzhi.dts.analytics.service.analysis.AnalysisQueryGateway;
import com.yuzhi.dts.analytics.service.analysis.AnalysisQueryRejectedException;
import com.yuzhi.dts.analytics.web.rest.errors.ApiError;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

/** S10DC-179: SQL the database rejects must be a 400 authoring error, not a retryable 503. */
class DatasetResourceSqlErrorTest {

    private final AnalyticsSessionService sessionService = mock(AnalyticsSessionService.class);
    private final QueryPermissionService permissionService = mock(QueryPermissionService.class);
    private final QueryExecutionFacade executionFacade = mock(QueryExecutionFacade.class);
    private final AnalysisQueryGateway gateway = mock(AnalysisQueryGateway.class);
    private DatasetResource resource;
    private JsonNode body;

    @BeforeEach
    void setUp() throws Exception {
        resource = new DatasetResource(sessionService, mock(QueryCacheService.class), permissionService, executionFacade, gateway);
        AnalyticsUser user = new AnalyticsUser();
        user.setId(7L);
        user.setActive(true);
        when(sessionService.resolveUser(any())).thenReturn(Optional.of(user));
        when(permissionService.checkQueryPermission(any(), anyLong(), any()))
            .thenReturn(QueryPermissionService.QueryPermissionCheck.allow());
        when(executionFacade.prepare(any(), any(), any(), any())).thenReturn(new QueryExecutionFacade.PreparedQuery(
            3L, "native", "select node_nam from t", List.of(), null, DatasetQueryService.DatasetConstraints.defaults()));
        body = new ObjectMapper().readTree("{\"database\":3,\"type\":\"native\",\"native\":{\"query\":\"select node_nam from t\"}}");
    }

    @Test
    void databaseRejectedSqlIsNonRetryable400WithTheDatabaseReason() {
        when(gateway.executePrepared(any(), any(), any(), anyString(), anyInt(), anyBoolean())).thenThrow(
            new AnalysisQueryRejectedException("column \"node_nam\" does not exist", new SQLException("x", "42703")));

        ResponseEntity<?> response = resource.run(body, new MockHttpServletRequest("POST", "/api/dataset"));

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getHeaders().getFirst("X-Error-Retryable")).isEqualTo("false");
        ApiError error = (ApiError) response.getBody();
        assertThat(error.code()).isEqualTo("ANALYSIS_SQL_INVALID");
        assertThat(error.message()).isEqualTo("column \"node_nam\" does not exist");
        assertThat(error.retryable()).isFalse();
    }

    @Test
    void datasourceOutageStaysRetryable503WithAReadableReason() {
        when(gateway.executePrepared(any(), any(), any(), anyString(), anyInt(), anyBoolean())).thenThrow(
            new AnalysisDependencyException(
                "ANALYSIS_DATASOURCE_UNAVAILABLE",
                "query datasource is unavailable: Connection refused",
                new SQLException("Connection refused", "08001")));

        ResponseEntity<?> response = resource.run(body, new MockHttpServletRequest("POST", "/api/dataset"));

        assertThat(response.getStatusCode().value()).isEqualTo(503);
        ApiError error = (ApiError) response.getBody();
        assertThat(error.code()).isEqualTo("ANALYSIS_DATASOURCE_UNAVAILABLE");
        assertThat(error.message()).isEqualTo("query datasource is unavailable: Connection refused");
        assertThat(error.retryable()).isTrue();
    }
}
