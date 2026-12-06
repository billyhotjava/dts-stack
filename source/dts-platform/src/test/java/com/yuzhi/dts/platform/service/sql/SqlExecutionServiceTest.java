package com.yuzhi.dts.platform.service.sql;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.explore.ExecEnums;
import com.yuzhi.dts.platform.domain.explore.QueryExecution;
import com.yuzhi.dts.platform.domain.explore.ResultSet;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.explore.QueryExecutionRepository;
import com.yuzhi.dts.platform.repository.explore.ResultSetRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.query.QueryGateway;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.DatasetDataAccessApprovalService;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator;
import com.yuzhi.dts.platform.service.sql.dto.SqlSubmitRequest;
import com.yuzhi.dts.platform.service.sql.dto.SqlSummary;
import com.yuzhi.dts.platform.service.sql.dto.SqlValidateResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

@ExtendWith(MockitoExtension.class)
class SqlExecutionServiceTest {

    @Mock
    private QueryExecutionRepository queryExecutionRepository;

    @Mock
    private ResultSetRepository resultSetRepository;

    @Mock
    private com.yuzhi.dts.platform.repository.explore.QueryExecutionChunkRepository chunkRepository;

    @Mock
    private AuditService auditService;

    @Mock
    private QueryGateway queryGateway;

    @Mock
    private JdbcSqlExecutor jdbcSqlExecutor;

    @Mock
    private SqlValidationService validationService;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Mock
    private InfraDataSourceRepository infraDataSourceRepository;

    @Mock
    private DataSourceAccessGuard accessGuard;

    private SqlExecutionService service;

    @BeforeEach
    void setUp() {
        // Make TransactionTemplate execute the callback synchronously
        TransactionStatus txStatus = org.mockito.Mockito.mock(TransactionStatus.class);
        lenient().when(transactionManager.getTransaction(any())).thenReturn(txStatus);

        service = new SqlExecutionService(
            queryExecutionRepository,
            resultSetRepository,
            chunkRepository,
            auditService,
            queryGateway,
            jdbcSqlExecutor,
            validationService,
            new ObjectMapper(),
            transactionManager,
            infraDataSourceRepository,
            accessGuard
        );
    }

    @Test
    void submit_shouldRetryAsyncStartupWhenExecutionIsNotVisibleOnFirstLoad() {
        UUID executionId = UUID.randomUUID();
        QueryExecution saved = new QueryExecution();
        saved.setId(executionId);
        saved.setStatus(ExecEnums.ExecStatus.PENDING);
        saved.setSqlText("select 1");
        saved.setDatasource(UUID.randomUUID().toString());

        AtomicInteger loadCount = new AtomicInteger();
        when(queryExecutionRepository.save(any(QueryExecution.class))).thenAnswer(invocation -> {
            QueryExecution execution = invocation.getArgument(0);
            if (execution.getId() == null) {
                execution.setId(executionId);
            }
            return execution;
        });
        when(queryExecutionRepository.findById(executionId)).thenAnswer(invocation ->
            loadCount.getAndIncrement() == 0 ? Optional.empty() : Optional.of(saved)
        );
        when(validationService.validate(any(), any())).thenReturn(
            new SqlValidateResponse(true, "select 1", new SqlSummary(List.of(), null, List.of()), List.of(), List.of(), null, null)
        );
        when(queryGateway.execute(eq("select 1"), any(), any())).thenReturn(
            Map.of(
                "headers",
                List.of("value"),
                "rows",
                List.of(Map.of("value", 1L)),
                "rowCount",
                1L,
                "queryMillis",
                5L
            )
        );
        when(resultSetRepository.save(any(ResultSet.class))).thenAnswer(invocation -> {
            ResultSet resultSet = invocation.getArgument(0);
            if (resultSet.getId() == null) {
                resultSet.setId(UUID.randomUUID());
            }
            return resultSet;
        });

        service.submit(new SqlSubmitRequest("select 1", saved.getDatasource(), null, null, null, 100, false), null);

        verify(queryGateway, timeout(2000)).execute(eq("select 1"), any(), any());
        assertEventually(() -> saved.getStatus() == ExecEnums.ExecStatus.SUCCESS);
    }

    @Test
    void submit_shouldBlockGovernedDatasetWhenCanReadDenied() {
        UUID executionId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        CatalogDataset governed = new CatalogDataset();
        governed.setId(UUID.randomUUID());
        governed.setName("customer_orders");
        governed.setSourceId(sourceId);
        governed.setHiveDatabase("dwd");
        governed.setHiveTable("customer_orders");
        governed.setEnabled(true);

        QueryExecution saved = new QueryExecution();
        saved.setId(executionId);
        saved.setStatus(ExecEnums.ExecStatus.PENDING);
        saved.setSqlText("select * from dwd.customer_orders");
        saved.setDatasource(sourceId.toString());

        when(queryExecutionRepository.save(any(QueryExecution.class))).thenAnswer(invocation -> {
            QueryExecution execution = invocation.getArgument(0);
            if (execution.getId() == null) {
                execution.setId(executionId);
            }
            return execution;
        });
        when(queryExecutionRepository.findById(executionId)).thenReturn(Optional.of(saved));
        when(validationService.validate(any(), any())).thenReturn(
            new SqlValidateResponse(true, "select * from dwd.customer_orders", new SqlSummary(List.of(), null, List.of()), List.of(), List.of(), null, null)
        );

        CatalogDatasetRepository datasetRepo = mock(CatalogDatasetRepository.class);
        DatasetRowColumnPolicyEvaluator evaluator = mock(DatasetRowColumnPolicyEvaluator.class);
        AccessChecker checker = mock(AccessChecker.class);
        DatasetDataAccessApprovalService approvalService = mock(DatasetDataAccessApprovalService.class);
        when(evaluator.resolveReferencedDatasets("select * from dwd.customer_orders", sourceId, "dwd", datasetRepo))
            .thenReturn(List.of(governed));
        when(checker.canRead(governed)).thenReturn(false);

        SqlExecutionService securedService = new SqlExecutionService(
            queryExecutionRepository,
            resultSetRepository,
            chunkRepository,
            auditService,
            queryGateway,
            jdbcSqlExecutor,
            validationService,
            new ObjectMapper(),
            transactionManager,
            infraDataSourceRepository,
            accessGuard,
            datasetRepo,
            evaluator,
            checker,
            approvalService
        );

        securedService.submit(
            new SqlSubmitRequest("select * from dwd.customer_orders", sourceId.toString(), null, "dwd", null, 100, false),
            null,
            "D01"
        );

        assertEventually(() -> saved.getStatus() == ExecEnums.ExecStatus.FAILED);
        assertThat(saved.getErrorMessage()).contains("无权访问数据集");
        verify(queryGateway, never()).execute(any(), any(), any());
    }

    @Test
    void submit_shouldBlockDisabledDatasetResolvedFromSql() {
        UUID executionId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        CatalogDataset disabled = new CatalogDataset();
        disabled.setId(UUID.randomUUID());
        disabled.setName("retired_secret");
        disabled.setSourceId(sourceId);
        disabled.setHiveDatabase("dwd");
        disabled.setHiveTable("retired_secret");
        disabled.setEnabled(Boolean.FALSE);

        QueryExecution saved = new QueryExecution();
        saved.setId(executionId);
        saved.setStatus(ExecEnums.ExecStatus.PENDING);
        saved.setSqlText("select * from dwd.retired_secret");
        saved.setDatasource(sourceId.toString());

        when(queryExecutionRepository.save(any(QueryExecution.class))).thenAnswer(invocation -> {
            QueryExecution execution = invocation.getArgument(0);
            if (execution.getId() == null) {
                execution.setId(executionId);
            }
            return execution;
        });
        when(queryExecutionRepository.findById(executionId)).thenReturn(Optional.of(saved));
        when(validationService.validate(any(), any())).thenReturn(
            new SqlValidateResponse(true, "select * from dwd.retired_secret", new SqlSummary(List.of(), null, List.of()), List.of(), List.of(), null, null)
        );

        CatalogDatasetRepository datasetRepo = mock(CatalogDatasetRepository.class);
        when(datasetRepo.findBySourceIdAndHiveTableIgnoreCase(sourceId, "retired_secret")).thenReturn(List.of(disabled));
        DatasetRowColumnPolicyEvaluator realEvaluator = new DatasetRowColumnPolicyEvaluator(
            null,
            null,
            null,
            null,
            null,
            null,
            null
        );
        AccessChecker checker = mock(AccessChecker.class);
        when(checker.canRead(disabled)).thenReturn(true);
        DatasetDataAccessApprovalService approvalService = mock(DatasetDataAccessApprovalService.class);
        when(approvalService.checkDataAccess(disabled, DatasetDataAccessApprovalService.DataAction.QUERY, "D01"))
            .thenReturn(DatasetDataAccessApprovalService.Decision.deny("RESOURCE_NOT_VISIBLE", "只能查询已启用且可访问的数据资产"));

        SqlExecutionService securedService = new SqlExecutionService(
            queryExecutionRepository,
            resultSetRepository,
            chunkRepository,
            auditService,
            queryGateway,
            jdbcSqlExecutor,
            validationService,
            new ObjectMapper(),
            transactionManager,
            infraDataSourceRepository,
            accessGuard,
            datasetRepo,
            realEvaluator,
            checker,
            approvalService
        );

        securedService.submit(
            new SqlSubmitRequest("select * from dwd.retired_secret", sourceId.toString(), null, "dwd", null, 100, false),
            null,
            "D01"
        );

        assertEventually(() -> saved.getStatus() == ExecEnums.ExecStatus.FAILED);
        assertThat(saved.getErrorMessage()).contains("只能查询已启用且可访问的数据资产");
        verify(queryGateway, never()).execute(any(), any(), any());
    }

    private void assertEventually(Check condition) {
        AssertionError last = null;
        for (int attempt = 0; attempt < 40; attempt++) {
            try {
                assertThat(condition.matches()).isTrue();
                return;
            } catch (AssertionError error) {
                last = error;
            }
            try {
                Thread.sleep(50L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (last != null) {
            throw last;
        }
    }

    @FunctionalInterface
    private interface Check {
        boolean matches();
    }
}
