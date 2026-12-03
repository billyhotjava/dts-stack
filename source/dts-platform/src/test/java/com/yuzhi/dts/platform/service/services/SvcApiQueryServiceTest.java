package com.yuzhi.dts.platform.service.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogRowFilterRule;
import com.yuzhi.dts.platform.domain.service.SvcApi;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogRowFilterRuleRepository;
import com.yuzhi.dts.platform.repository.service.SvcApiRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.policy.DataLevel;
import com.yuzhi.dts.platform.service.query.QueryGateway;
import com.yuzhi.dts.platform.service.security.CatalogMaskingService;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator;
import com.yuzhi.dts.platform.service.security.DatasetSecurityMetadataResolver;
import com.yuzhi.dts.platform.service.security.DatasetSqlBuilder;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/** Sprint110 F6 T01: data API queries run for an external application with an optional highest data level (D1). */
class SvcApiQueryServiceTest {

    private static final UUID API_ID = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID DATASET_ID = UUID.fromString("20000000-0000-0000-0000-000000000002");

    private SvcApiRepository apiRepository;
    private CatalogDatasetRepository datasetRepository;
    private DatasetSecurityMetadataResolver metadataResolver;
    private QueryGateway queryGateway;
    private SvcApiMetricService metricService;
    private SvcApiQueryService service;
    private SvcApi api;

    @BeforeEach
    void setUp() {
        apiRepository = mock(SvcApiRepository.class);
        datasetRepository = mock(CatalogDatasetRepository.class);
        metadataResolver = mock(DatasetSecurityMetadataResolver.class);
        DatasetSqlBuilder sqlBuilder = mock(DatasetSqlBuilder.class);
        queryGateway = mock(QueryGateway.class);
        CatalogMaskingService maskingService = mock(CatalogMaskingService.class);
        metricService = mock(SvcApiMetricService.class);
        service = new SvcApiQueryService(
            apiRepository,
            datasetRepository,
            metadataResolver,
            sqlBuilder,
            queryGateway,
            maskingService,
            metricService,
            new ObjectMapper()
        );

        api = new SvcApi();
        api.setId(API_ID);
        api.setCode("contract.subjects");
        api.setName("合同主体");
        api.setStatus("PUBLISHED");
        api.setClassification("INTERNAL");
        api.setDatasetId(DATASET_ID);
        api.setResponseSchemaJson("[{\"name\":\"subject_name\"},{\"name\":\"level\"}]");
        when(apiRepository.findFirstByCodeIgnoreCase("contract.subjects")).thenReturn(Optional.of(api));
        when(apiRepository.findById(API_ID)).thenReturn(Optional.of(api));

        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(DATASET_ID);
        dataset.setType("POSTGRES");
        dataset.setHiveDatabase("dws");
        dataset.setHiveTable("contract_subjects");
        when(datasetRepository.findById(DATASET_ID)).thenReturn(Optional.of(dataset));
        when(sqlBuilder.quoteColumn(any(), anyString())).thenAnswer(inv -> "\"" + inv.getArgument(1) + "\"");
        when(queryGateway.executeDataset(anyString(), any(), anyList(), anyInt())).thenReturn(
            Map.of("headers", List.of("subject_name", "level"), "rows", List.of(), "rowCount", 0)
        );
        when(metadataResolver.findDataLevelColumnInfo(any())).thenReturn(
            Optional.of(new DatasetSecurityMetadataResolver.ResolvedColumn("level", "int4", true))
        );
    }

    @Test
    void unpublishedApiIsNotFoundForExternalCalls() {
        api.setStatus("DRAFT");

        assertThatThrownBy(() -> service.query("contract.subjects", Map.of(), new DataApiCaller("oa", null)))
            .isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.status()).isEqualTo(404));
        verify(queryGateway, never()).executeDataset(anyString(), any(), anyList(), anyInt());
    }

    @Test
    void apiAboveTheApplicationsHighestLevelIsRejected() {
        api.setClassification("SECRET");

        assertThatThrownBy(() ->
            service.query("contract.subjects", Map.of(), new DataApiCaller("oa", DataLevel.DATA_INTERNAL))
        )
            .isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.code()).isEqualTo("LEVEL_NOT_ALLOWED"));
        verify(queryGateway, never()).executeDataset(anyString(), any(), anyList(), anyInt());
    }

    @Test
    void highestLevelFiltersRowsAndResponseHasNoSql() {
        QueryResultCapture capture = run(new DataApiCaller("oa", DataLevel.DATA_INTERNAL), Map.of());

        assertThat(capture.sql()).contains("\"level\" <= " + DataLevel.DATA_INTERNAL.rank());
        assertThat(capture.sql()).endsWith("LIMIT 100");
        assertThat(capture.payload()).containsOnlyKeys("code", "name", "headers", "rows", "rowCount", "maskedColumns");
        verify(metricService).recordCall(API_ID, 0, false);
    }

    @Test
    void withoutHighestLevelNothingIsFilteredByLevel() {
        api.setClassification("SECRET");

        QueryResultCapture capture = run(new DataApiCaller("oa", null), Map.of());

        assertThat(capture.sql()).doesNotContain("WHERE");
        verify(metadataResolver, never()).findDataLevelColumnInfo(any());
    }

    @Test
    void previewRunsAnyStatusAndReturnsAtMostTenRowsWithoutCounting() {
        api.setStatus("DRAFT");

        service.preview(API_ID, Map.of("limit", 500), DataApiCaller.preview(DataLevel.DATA_SECRET));

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(queryGateway).executeDataset(sql.capture(), any(), anyList(), anyInt());
        assertThat(sql.getValue()).endsWith("LIMIT 10");
        verify(metricService, never()).recordCall(any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void apiWithoutResponseFieldsIsNotReady() {
        api.setResponseSchemaJson(null);

        assertThatThrownBy(() -> service.query("contract.subjects", Map.of(), new DataApiCaller("oa", null)))
            .isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.status()).isEqualTo(409));
    }

    private QueryResultCapture run(DataApiCaller caller, Map<String, Object> request) {
        SvcApiQueryService.QueryResult result = service.query("contract.subjects", request, caller);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(queryGateway).executeDataset(sql.capture(), any(), anyList(), anyInt());
        return new QueryResultCapture(sql.getValue(), result.payload());
    }

    private record QueryResultCapture(String sql, Map<String, Object> payload) {}

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void filtersPreserveLiteralValuesAndUsePlaceholders() {
        var capture = run(new DataApiCaller("oa", null), Map.of("filters", Map.of("subject_name", " O'Brien ")));
        verify(queryGateway).executeDataset(anyString(), isNull(), eq(List.of(" O'Brien ")), eq(100));
        assertThat(capture.sql()).contains("t.\"subject_name\" = ?").doesNotContain("O'Brien", "UPPER", "TRIM");
    }

    @Test
    void internalServiceCallDoesNotSkipNonPrivilegedRoleScopedRowFilters() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "service:dts-dataservice",
                "n/a",
                List.of(new SimpleGrantedAuthority(AuthoritiesConstants.SERVICE_INTERNAL))
            )
        );
        CatalogRowFilterRuleRepository rowFilterRepo = mock(CatalogRowFilterRuleRepository.class);
        DatasetSqlBuilder sqlBuilder = mock(DatasetSqlBuilder.class);
        when(sqlBuilder.quoteColumn(any(), anyString())).thenAnswer(inv -> "\"" + inv.getArgument(1) + "\"");

        CatalogRowFilterRule globalRule = new CatalogRowFilterRule();
        globalRule.setRoles(null);
        globalRule.setExpression("status = 'ACTIVE'");

        CatalogRowFilterRule employeeRule = new CatalogRowFilterRule();
        employeeRule.setRoles(AuthoritiesConstants.EMPLOYEE);
        employeeRule.setExpression("region = 'EAST'");

        CatalogRowFilterRule customConsumerRule = new CatalogRowFilterRule();
        customConsumerRule.setRoles("ROLE_FINANCE_VIEWER");
        customConsumerRule.setExpression("amount <= 10000");

        CatalogRowFilterRule adminOnlyRule = new CatalogRowFilterRule();
        adminOnlyRule.setRoles(AuthoritiesConstants.ADMIN);
        adminOnlyRule.setExpression("admin_only_flag = 1");

        when(rowFilterRepo.findByDataset(any()))
            .thenReturn(List.of(globalRule, employeeRule, customConsumerRule, adminOnlyRule));

        DatasetRowColumnPolicyEvaluator evaluator = new DatasetRowColumnPolicyEvaluator(
            rowFilterRepo, null, null, null, metadataResolver, sqlBuilder, null
        );
        SvcApiQueryService governedService = new SvcApiQueryService(
            apiRepository,
            datasetRepository,
            metadataResolver,
            sqlBuilder,
            queryGateway,
            mock(CatalogMaskingService.class),
            metricService,
            new ObjectMapper(),
            null,
            null,
            evaluator,
            rowFilterRepo
        );

        governedService.query("contract.subjects", Map.of(), new DataApiCaller("oa", DataLevel.DATA_INTERNAL));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(queryGateway).executeDataset(sqlCaptor.capture(), any(), anyList(), anyInt());
        String sql = sqlCaptor.getValue();
        assertThat(sql)
            .contains("(status = 'ACTIVE')")
            .contains("((region = 'EAST') OR (amount <= 10000))")
            .doesNotContain("admin_only_flag = 1");
    }

    @Test
    void mutuallyExclusiveRoleScopedRowFiltersCombineWithOrWhileGlobalRulesCombineWithAnd() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "service:dts-dataservice",
                "n/a",
                List.of(new SimpleGrantedAuthority(AuthoritiesConstants.SERVICE_INTERNAL))
            )
        );
        CatalogRowFilterRuleRepository rowFilterRepo = mock(CatalogRowFilterRuleRepository.class);
        DatasetSqlBuilder sqlBuilder = mock(DatasetSqlBuilder.class);
        when(sqlBuilder.quoteColumn(any(), anyString())).thenAnswer(inv -> "\"" + inv.getArgument(1) + "\"");

        CatalogRowFilterRule globalRule = new CatalogRowFilterRule();
        globalRule.setRoles(null);
        globalRule.setExpression("status = 'ACTIVE'");

        CatalogRowFilterRule deptARule = new CatalogRowFilterRule();
        deptARule.setRoles("ROLE_DEPT_A");
        deptARule.setExpression("dept_code = 'D01'");

        CatalogRowFilterRule deptBRule = new CatalogRowFilterRule();
        deptBRule.setRoles("ROLE_DEPT_B");
        deptBRule.setExpression("dept_code = 'D02'");

        when(rowFilterRepo.findByDataset(any())).thenReturn(List.of(globalRule, deptARule, deptBRule));

        DatasetRowColumnPolicyEvaluator evaluator = new DatasetRowColumnPolicyEvaluator(
            rowFilterRepo, null, null, null, metadataResolver, sqlBuilder, null
        );
        SvcApiQueryService governedService = new SvcApiQueryService(
            apiRepository,
            datasetRepository,
            metadataResolver,
            sqlBuilder,
            queryGateway,
            mock(CatalogMaskingService.class),
            metricService,
            new ObjectMapper(),
            null,
            null,
            evaluator,
            rowFilterRepo
        );

        governedService.query("contract.subjects", Map.of(), new DataApiCaller("oa", DataLevel.DATA_INTERNAL));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(queryGateway).executeDataset(sqlCaptor.capture(), any(), anyList(), anyInt());
        String sql = sqlCaptor.getValue();
        assertThat(sql)
            .contains("(status = 'ACTIVE') AND ((dept_code = 'D01') OR (dept_code = 'D02'))")
            .doesNotContain("(dept_code = 'D01') AND (dept_code = 'D02')");
    }

}
