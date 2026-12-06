package com.yuzhi.dts.platform.service.sql;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.explore.ExecEnums;
import com.yuzhi.dts.platform.domain.explore.QueryExecution;
import com.yuzhi.dts.platform.domain.explore.ResultSet;
import com.yuzhi.dts.platform.repository.explore.QueryExecutionRepository;
import com.yuzhi.dts.platform.repository.explore.ResultSetRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.query.QueryGateway;
import com.yuzhi.dts.platform.service.sql.dto.ColumnMetaDto;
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

    @Mock
    private SqlSubqueryService subqueryService;

    private SqlExecutionService service;

    @BeforeEach
    void setUp() {
        // Make TransactionTemplate execute the callback synchronously
        TransactionStatus txStatus = org.mockito.Mockito.mock(TransactionStatus.class);
        when(transactionManager.getTransaction(any())).thenReturn(txStatus);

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
            accessGuard,
            subqueryService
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

    @Test
    void subqueryUsesSourceAuthorizationAndSavesTypedResultForPaging() {
        var source = new QueryExecution();
        source.setId(UUID.randomUUID());
        source.setDatasource(UUID.randomUUID().toString());
        source.setDatasetId(UUID.randomUUID());
        UUID executionId = UUID.randomUUID();
        String viewName = "sqlide_view_test";
        String sql = "SELECT payload FROM " + viewName + " LIMIT 5";
        when(subqueryService.sourceExecutionId(viewName)).thenReturn(source.getId());
        when(queryExecutionRepository.findById(source.getId())).thenReturn(Optional.of(source));
        var executionRef = new java.util.concurrent.atomic.AtomicReference<QueryExecution>();
        when(queryExecutionRepository.save(any(QueryExecution.class))).thenAnswer(invocation -> {
            QueryExecution execution = invocation.getArgument(0);
            execution.setId(executionId);
            executionRef.set(execution);
            return execution;
        });
        when(queryExecutionRepository.findById(executionId)).thenAnswer(ignored -> Optional.of(executionRef.get()));
        when(validationService.validate(any(), any())).thenReturn(
            new SqlValidateResponse(true, sql, new SqlSummary(List.of(), null, List.of()), List.of(), List.of(), null, null)
        );
        when(subqueryService.executeOnView(viewName, sql, "anonymous")).thenReturn(Map.of(
            "headers", List.of("payload"), "columnMeta", List.of(new ColumnMetaDto("payload", "jsonb", true)),
            "rows", List.of(Map.of("payload", "{\"id\":9007199254740993}"))
        ));
        when(resultSetRepository.save(any(ResultSet.class))).thenAnswer(invocation -> {
            ResultSet resultSet = invocation.getArgument(0);
            resultSet.setId(UUID.randomUUID());
            return resultSet;
        });

        service.submit(new SqlSubmitRequest(sql, "ignored", null, null, null, null, null, viewName), null, "dept-a");

        verify(accessGuard).assertReadable(source.getDatasource(), "dept-a");
        verify(subqueryService, timeout(2000)).executeOnView(viewName, sql, "anonymous");
        var result = org.mockito.ArgumentCaptor.forClass(ResultSet.class);
        verify(resultSetRepository, timeout(2000).atLeastOnce()).save(result.capture());
        assertThat(result.getValue().getPreviewColumns()).contains("\"dataType\":\"jsonb\"", "9007199254740993");
        assertThat(executionRef.get().getDatasetId()).isEqualTo(source.getDatasetId());
    }

    @FunctionalInterface
    private interface Check {
        boolean matches();
    }
}
