package com.yuzhi.dts.platform.service.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogMaskingRule;
import com.yuzhi.dts.platform.domain.catalog.CatalogRowFilterRule;
import com.yuzhi.dts.platform.domain.explore.ExecEnums;
import com.yuzhi.dts.platform.domain.explore.ExploreSavedQuery;
import com.yuzhi.dts.platform.domain.explore.QueryExecution;
import com.yuzhi.dts.platform.domain.explore.QueryExecutionChunk;
import com.yuzhi.dts.platform.domain.explore.ResultSet;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.domain.service.SvcApi;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMaskingRuleRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogRowFilterRuleRepository;
import com.yuzhi.dts.platform.repository.explore.QueryExecutionChunkRepository;
import com.yuzhi.dts.platform.repository.explore.QueryExecutionRepository;
import com.yuzhi.dts.platform.repository.explore.ResultSetRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.repository.service.SvcApiRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.security.policy.DataLevel;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.DatasetJobService;
import com.yuzhi.dts.platform.service.permission.AssetPermissionAuditService;
import com.yuzhi.dts.platform.service.permission.AssetPermissionService;
import com.yuzhi.dts.platform.service.query.QueryGateway;
import com.yuzhi.dts.platform.service.services.DataApiCaller;
import com.yuzhi.dts.platform.service.services.SvcApiMetricService;
import com.yuzhi.dts.platform.service.services.SvcApiQueryService;
import com.yuzhi.dts.platform.service.sql.DataSourceAccessGuard;
import com.yuzhi.dts.platform.service.sql.JdbcSqlExecutor;
import com.yuzhi.dts.platform.service.sql.SqlExecutionExportRateLimiter;
import com.yuzhi.dts.platform.service.sql.SqlExecutionService;
import com.yuzhi.dts.platform.service.sql.SqlResultStreamService;
import com.yuzhi.dts.platform.service.sql.SqlValidationService;
import com.yuzhi.dts.platform.service.sql.dto.ColumnMetaDto;
import com.yuzhi.dts.platform.service.sql.dto.ResultMetaDto;
import com.yuzhi.dts.platform.service.sql.dto.SqlSubmitRequest;
import com.yuzhi.dts.platform.service.sql.dto.SqlSummary;
import com.yuzhi.dts.platform.service.sql.dto.SqlValidateResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.AssetResource;
import com.yuzhi.dts.platform.web.rest.ExploreExecResource;
import com.yuzhi.dts.platform.web.rest.ExploreResource;
import com.yuzhi.dts.platform.web.rest.SqlResource;
import com.yuzhi.dts.platform.repository.explore.ExploreSavedQueryRepository;
import com.yuzhi.dts.platform.web.rest.internal.AssetPermissionInternalResource;
import com.yuzhi.dts.platform.web.rest.sql.SqlIdeExecutionController;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

class DatasetRowColumnPolicyEvaluatorTest {

    private static final UUID DATASET_ID = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final UUID SOURCE_ID = UUID.fromString("22222222-3333-4444-5555-666666666666");
    private static final UUID API_ID = UUID.fromString("33333333-4444-5555-6666-777777777777");
    private static final String ACTIVE_DEPT = "D01";
    private static final String RAW_PHONE = "13812345678";
    private static final String MASKED_PHONE = "138****5678";
    private static final String ROW_FILTER_EXPR = "region = 'EAST'";

    private CatalogDatasetRepository datasetRepository;
    private CatalogRowFilterRuleRepository rowFilterRuleRepository;
    private CatalogMaskingRuleRepository maskingRuleRepository;
    private DatasetSecurityMetadataResolver metadataResolver;
    private AccessChecker accessChecker;
    private DatasetSqlBuilder datasetSqlBuilder;
    private SecuritySqlRewriter securitySqlRewriter;
    private CatalogMaskingService catalogMaskingService;
    private DatasetRowColumnPolicyEvaluator policyEvaluator;
    private CatalogDataset dataset;

    @BeforeEach
    void setUp() {
        datasetRepository = mock(CatalogDatasetRepository.class);
        rowFilterRuleRepository = mock(CatalogRowFilterRuleRepository.class);
        maskingRuleRepository = mock(CatalogMaskingRuleRepository.class);
        metadataResolver = mock(DatasetSecurityMetadataResolver.class);
        accessChecker = mock(AccessChecker.class);

        datasetSqlBuilder = new DatasetSqlBuilder(accessChecker, metadataResolver);
        securitySqlRewriter = new SecuritySqlRewriter(accessChecker, metadataResolver, datasetSqlBuilder);
        catalogMaskingService = new CatalogMaskingService(maskingRuleRepository);
        policyEvaluator = new DatasetRowColumnPolicyEvaluator(
            rowFilterRuleRepository,
            maskingRuleRepository,
            securitySqlRewriter,
            catalogMaskingService,
            metadataResolver,
            datasetSqlBuilder,
            accessChecker
        );

        dataset = new CatalogDataset();
        dataset.setId(DATASET_ID);
        dataset.setSourceId(SOURCE_ID);
        dataset.setName("customer_orders");
        dataset.setType("POSTGRES");
        dataset.setHiveDatabase("dwd");
        dataset.setHiveTable("customer_orders");
        dataset.setClassification("INTERNAL");
        dataset.setOwnerDept(ACTIVE_DEPT);
        dataset.setEnabled(Boolean.TRUE);

        CatalogRowFilterRule rowFilterRule = new CatalogRowFilterRule();
        rowFilterRule.setId(UUID.randomUUID());
        rowFilterRule.setDataset(dataset);
        rowFilterRule.setRoles(AuthoritiesConstants.EMPLOYEE);
        rowFilterRule.setExpression(ROW_FILTER_EXPR);

        CatalogMaskingRule maskingRule = new CatalogMaskingRule();
        maskingRule.setId(UUID.randomUUID());
        maskingRule.setDataset(dataset);
        maskingRule.setColumn("phone");
        maskingRule.setFunction("MASK_PHONE");

        when(datasetRepository.findById(DATASET_ID)).thenReturn(Optional.of(dataset));
        when(
            datasetRepository.findFirstBySourceIdAndHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(
                SOURCE_ID,
                "dwd",
                "customer_orders"
            )
        ).thenReturn(Optional.of(dataset));
        when(datasetRepository.findFirstByHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase("dwd", "customer_orders"))
            .thenReturn(Optional.of(dataset));
        when(datasetRepository.findFirstByHiveTableIgnoreCase("customer_orders")).thenReturn(Optional.of(dataset));

        when(rowFilterRuleRepository.findByDataset(dataset)).thenReturn(List.of(rowFilterRule));
        when(maskingRuleRepository.findByDataset(dataset)).thenReturn(List.of(maskingRule));

        when(metadataResolver.findDataLevelColumn(dataset)).thenReturn(Optional.of("data_level"));
        when(metadataResolver.findDataLevelColumnInfo(dataset))
            .thenReturn(Optional.of(new DatasetSecurityMetadataResolver.ResolvedColumn("data_level", "VARCHAR", false)));
        when(metadataResolver.findDeptColumn(dataset)).thenReturn(Optional.of("dept_code"));

        when(accessChecker.canRead(dataset)).thenReturn(true);
        when(accessChecker.departmentAllowed(eq(dataset), any())).thenReturn(true);
        when(accessChecker.canPerform(dataset, AssetAction.EXPORT)).thenReturn(true);
        when(accessChecker.resolveAllowedDataLevels()).thenReturn(List.of(DataLevel.DATA_PUBLIC, DataLevel.DATA_INTERNAL));
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_INTERNAL);

        authenticateAs("employee1", AuthoritiesConstants.EMPLOYEE);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void evaluatorRewritesSqlWithRowFilterDeptLevelAndMasksColumns() {
        DatasetRowColumnPolicyEvaluator.PolicySnapshot snapshot = policyEvaluator.evaluate(dataset, ACTIVE_DEPT);
        assertThat(snapshot.bypassed()).isFalse();
        assertThat(snapshot.rowPredicates()).anySatisfy(p -> assertThat(p).contains("DATA_INTERNAL"));
        assertThat(snapshot.rowPredicates()).anySatisfy(p -> assertThat(p).contains("'D01'"));
        assertThat(snapshot.rowPredicates()).contains(ROW_FILTER_EXPR);
        assertThat(snapshot.maskedColumns()).containsExactly("phone");
        assertThat(snapshot.maskingStrategies()).containsEntry("phone", "MASK_PHONE");

        String rewritten = policyEvaluator.rewriteSql(
            "SELECT id, phone FROM dwd.customer_orders ORDER BY id LIMIT 20;",
            dataset,
            ACTIVE_DEPT
        );
        assertThat(rewritten).startsWith("SELECT * FROM (");
        assertThat(rewritten).contains("\"region\"");
        assertThat(rewritten).contains("\"data_level\"");
        assertThat(rewritten).contains("\"dept_code\"");
        assertThat(rewritten).contains("ORDER BY id LIMIT 20)");
        assertThat(rewritten).contains("DATA_INTERNAL");
        assertThat(rewritten).contains("'D01'");
        assertThat(rewritten).contains("(" + ROW_FILTER_EXPR + ")");
        assertThat(rewritten).doesNotEndWith(";");

        List<Map<String, Object>> rows = sampleMutableRows();
        policyEvaluator.applyMasking(dataset, List.of("id", "phone", "region", "data_level", "dept_code"), rows);
        assertThat(rows.get(0).get("phone")).isEqualTo(MASKED_PHONE);
    }

    @Test
    void evaluatorIgnoresUnsafeAndUnmatchedRoleFiltersAndSupportsTablesWithoutGuardColumns() {
        CatalogDataset plainDataset = new CatalogDataset();
        plainDataset.setId(UUID.randomUUID());
        plainDataset.setType("POSTGRES");
        plainDataset.setHiveTable("plain_orders");

        CatalogRowFilterRule globalRule = new CatalogRowFilterRule();
        globalRule.setDataset(plainDataset);
        globalRule.setRoles(null);
        globalRule.setExpression("region = 'EAST'");

        CatalogRowFilterRule otherRoleRule = new CatalogRowFilterRule();
        otherRoleRule.setDataset(plainDataset);
        otherRoleRule.setRoles("ROLE_FINANCE");
        otherRoleRule.setExpression("amount < 100");

        CatalogRowFilterRule injectionRule = new CatalogRowFilterRule();
        injectionRule.setDataset(plainDataset);
        injectionRule.setRoles(AuthoritiesConstants.EMPLOYEE);
        injectionRule.setExpression("1 = 1; DROP TABLE users");

        when(rowFilterRuleRepository.findByDataset(plainDataset)).thenReturn(List.of(globalRule, otherRoleRule, injectionRule));
        when(metadataResolver.findDataLevelColumn(plainDataset)).thenReturn(Optional.empty());
        when(metadataResolver.findDeptColumn(plainDataset)).thenReturn(Optional.empty());

        String rewritten = policyEvaluator.rewriteSql("SELECT * FROM plain_orders LIMIT 5", plainDataset, ACTIVE_DEPT);
        assertThat(rewritten).contains("(region = 'EAST')");
        assertThat(rewritten).doesNotContain("amount < 100");
        assertThat(rewritten).doesNotContain("DROP TABLE");
    }

    @Test
    void sqlResourceEnforcesRowFilterDeptLevelAndMasking() {
        QueryGateway queryGateway = mock(QueryGateway.class);
        DatasetDataAccessApprovalService approvalService = mock(DatasetDataAccessApprovalService.class);
        when(approvalService.checkDataAccess(dataset, DatasetDataAccessApprovalService.DataAction.QUERY, ACTIVE_DEPT))
            .thenReturn(DatasetDataAccessApprovalService.Decision.allow());
        when(queryGateway.executeDataset(anyString(), eq(SOURCE_ID), eq(List.of()), anyInt())).thenReturn(sampleQueryResult());

        SqlResource sqlResource = new SqlResource(catalogRead(queryGateway, approvalService), mock(AuditService.class));

        ApiResponse<Map<String, Object>> response = sqlResource.query(
            Map.of("datasetId", DATASET_ID.toString(), "sql", "SELECT * FROM dwd.customer_orders ORDER BY id LIMIT 10"),
            ACTIVE_DEPT
        );

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(queryGateway).executeDataset(sqlCaptor.capture(), eq(SOURCE_ID), eq(List.of()), anyInt());
        assertUnifiedRowGuard(sqlCaptor.getValue());
        assertMaskedPhone(response.getData());
    }

    @Test
    void sqlResourceRequiresReadPermissionForEachAssetInAQuery() {
        QueryGateway gateway = mock(QueryGateway.class);
        DatasetDataAccessApprovalService approvalService = mock(DatasetDataAccessApprovalService.class);
        SqlResource resource = new SqlResource(catalogRead(gateway, approvalService), mock(AuditService.class));
        CatalogDataset refunds = new CatalogDataset();
        refunds.setId(UUID.randomUUID());
        refunds.setSourceId(SOURCE_ID);
        refunds.setHiveDatabase("dwd");
        refunds.setHiveTable("refunds");
        when(datasetRepository.findByHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase("dwd", "refunds")).thenReturn(List.of(refunds));
        when(approvalService.checkDataAccess(dataset, DatasetDataAccessApprovalService.DataAction.QUERY, ACTIVE_DEPT))
            .thenReturn(DatasetDataAccessApprovalService.Decision.allow());
        when(accessChecker.canRead(refunds)).thenReturn(false);

        ApiResponse<Map<String, Object>> response = resource.query(
            Map.of("datasetId", DATASET_ID, "sql", """
                WITH orders AS (SELECT id FROM dwd.customer_orders)
                SELECT orders.id FROM orders JOIN dwd.refunds refunds ON orders.id = refunds.order_id
                """),
            ACTIVE_DEPT
        );

        assertThat(response.getCode()).isEqualTo("FORBIDDEN");
        verify(accessChecker).canRead(refunds);
        verify(gateway, never()).executeDataset(anyString(), any(), anyList(), anyInt());
    }

    @Test
    void exploreExecResourceEnforcesRowFilterDeptLevelAndMaskingOnExecute() {
        QueryGateway queryGateway = mock(QueryGateway.class);
        DatasetDataAccessApprovalService approvalService = mock(DatasetDataAccessApprovalService.class);
        QueryExecutionRepository execRepo = mock(QueryExecutionRepository.class);
        when(approvalService.checkDataAccess(dataset, DatasetDataAccessApprovalService.DataAction.QUERY, ACTIVE_DEPT))
            .thenReturn(DatasetDataAccessApprovalService.Decision.allow());
        when(execRepo.save(any(QueryExecution.class))).thenAnswer(inv -> {
            QueryExecution e = inv.getArgument(0);
            if (e.getId() == null) {
                e.setId(UUID.randomUUID());
            }
            return e;
        });
        when(queryGateway.execute(anyString())).thenReturn(sampleQueryResult());

        ExploreExecResource exploreExecResource = new ExploreExecResource(
            queryGateway,
            mock(AuditService.class),
            datasetRepository,
            accessChecker,
            approvalService,
            execRepo,
            mock(ResultSetRepository.class),
            maskingRuleRepository,
            new ObjectMapper(),
            policyEvaluator
        );

        ApiResponse<Map<String, Object>> response = exploreExecResource.execute(
            new ExploreExecResource.ExecuteRequest(
                "SELECT * FROM dwd.customer_orders ORDER BY id LIMIT 10",
                null,
                "POSTGRESQL",
                DATASET_ID,
                null
            ),
            ACTIVE_DEPT
        );

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(queryGateway).execute(sqlCaptor.capture());
        assertUnifiedRowGuard(sqlCaptor.getValue());
        assertMaskedPhone(response.getData());
    }

    @Test
    void sqlExecutionServiceEnforcesPolicyForGovernedDatasetAndSkipsSystemQueries() throws Exception {
        QueryExecutionRepository execRepo = mock(QueryExecutionRepository.class);
        ResultSetRepository rsRepo = mock(ResultSetRepository.class);
        QueryExecutionChunkRepository chunkRepo = mock(QueryExecutionChunkRepository.class);
        QueryGateway queryGateway = mock(QueryGateway.class);
        SqlValidationService validationService = mock(SqlValidationService.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));

        UUID executionId = UUID.randomUUID();
        QueryExecution savedExec = new QueryExecution();
        savedExec.setId(executionId);
        savedExec.setStatus(ExecEnums.ExecStatus.PENDING);
        savedExec.setDatasource(SOURCE_ID.toString());

        when(execRepo.save(any(QueryExecution.class))).thenAnswer(inv -> {
            QueryExecution e = inv.getArgument(0);
            if (e.getId() == null) {
                e.setId(executionId);
                savedExec.setSqlText(e.getSqlText());
                savedExec.setDatasetId(e.getDatasetId());
                return savedExec;
            }
            return e;
        });
        when(execRepo.findById(executionId)).thenReturn(Optional.of(savedExec));
        when(validationService.validate(any(), any())).thenAnswer(inv -> {
            var req = inv.getArgument(0, com.yuzhi.dts.platform.service.sql.dto.SqlValidateRequest.class);
            return new SqlValidateResponse(true, req.sqlText(), new SqlSummary(List.of(), null, List.of()), List.of(), List.of(), null, null);
        });
        when(queryGateway.execute(anyString(), eq(SOURCE_ID), eq(executionId))).thenReturn(sampleQueryResult());
        List<QueryExecutionChunk> savedChunks = new ArrayList<>();
        when(chunkRepo.save(any(QueryExecutionChunk.class))).thenAnswer(inv -> {
            QueryExecutionChunk c = inv.getArgument(0);
            savedChunks.add(c);
            return c;
        });
        List<ResultSet> savedResultSets = new ArrayList<>();
        when(rsRepo.save(any(ResultSet.class))).thenAnswer(inv -> {
            ResultSet rs = inv.getArgument(0);
            if (rs.getId() == null) {
                rs.setId(UUID.randomUUID());
            }
            savedResultSets.add(rs);
            return rs;
        });

        SqlExecutionService sqlExecutionService = new SqlExecutionService(
            execRepo,
            rsRepo,
            chunkRepo,
            mock(AuditService.class),
            queryGateway,
            mock(JdbcSqlExecutor.class),
            validationService,
            new ObjectMapper(),
            txManager,
            mock(InfraDataSourceRepository.class),
            mock(DataSourceAccessGuard.class),
            datasetRepository,
            policyEvaluator
        );

        sqlExecutionService.submit(
            new SqlSubmitRequest(
                "SELECT id, phone FROM dwd.customer_orders ORDER BY id LIMIT 10",
                SOURCE_ID.toString(),
                null,
                "dwd",
                null,
                100,
                false
            ),
            () -> "employee1",
            ACTIVE_DEPT
        );

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(queryGateway, timeout(2000)).execute(sqlCaptor.capture(), eq(SOURCE_ID), eq(executionId));
        assertUnifiedRowGuard(sqlCaptor.getValue());
        assertEventually(() -> savedExec.getStatus() == ExecEnums.ExecStatus.SUCCESS);
        assertThat(savedExec.getDatasetId()).isEqualTo(DATASET_ID);
        assertThat(savedChunks).isNotEmpty();
        assertThat(savedChunks.get(0).getRowsJson()).contains(MASKED_PHONE).doesNotContain(RAW_PHONE);
        assertThat(savedResultSets).isNotEmpty();
        assertThat(savedResultSets.get(savedResultSets.size() - 1).getPreviewColumns())
            .contains(MASKED_PHONE)
            .doesNotContain(RAW_PHONE);

        // Non-dataset metadata/system query must remain unmodified
        assertThat(
            policyEvaluator.resolveReferencedDatasets(
                "SELECT table_name FROM information_schema.tables",
                SOURCE_ID,
                "public",
                datasetRepository
            )
        ).isEmpty();
    }

    @Test
    void sqlExecutionServiceReMasksPrePersistedJdbcChunks() throws Exception {
        QueryExecutionRepository execRepo = mock(QueryExecutionRepository.class);
        ResultSetRepository rsRepo = mock(ResultSetRepository.class);
        QueryExecutionChunkRepository chunkRepo = mock(QueryExecutionChunkRepository.class);
        QueryGateway queryGateway = mock(QueryGateway.class);
        SqlValidationService validationService = mock(SqlValidationService.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));

        UUID executionId = UUID.randomUUID();
        QueryExecution savedExec = new QueryExecution();
        savedExec.setId(executionId);
        savedExec.setStatus(ExecEnums.ExecStatus.PENDING);
        savedExec.setDatasource(SOURCE_ID.toString());

        when(execRepo.save(any(QueryExecution.class))).thenAnswer(inv -> {
            QueryExecution e = inv.getArgument(0);
            if (e.getId() == null) {
                e.setId(executionId);
                return savedExec;
            }
            return e;
        });
        when(execRepo.findById(executionId)).thenReturn(Optional.of(savedExec));
        when(validationService.validate(any(), any())).thenReturn(
            new SqlValidateResponse(
                true,
                "SELECT * FROM dwd.customer_orders LIMIT 10",
                new SqlSummary(List.of(), 10, List.of()),
                List.of(),
                List.of(),
                null,
                null
            )
        );
        Map<String, Object> prePersistedPayload = new LinkedHashMap<>();
        prePersistedPayload.put("headers", List.of("id", "phone", "region", "data_level", "dept_code"));
        prePersistedPayload.put("rows", List.of());
        prePersistedPayload.put("rowCount", 1L);
        prePersistedPayload.put("chunksPrePersisted", true);
        prePersistedPayload.put("chunkCount", 1);
        when(queryGateway.execute(anyString(), eq(SOURCE_ID), eq(executionId))).thenReturn(prePersistedPayload);

        ObjectMapper mapper = new ObjectMapper();
        QueryExecutionChunk preChunk = new QueryExecutionChunk();
        preChunk.setExecutionId(executionId);
        preChunk.setChunkIndex(0);
        preChunk.setRowStart(0L);
        preChunk.setRowEnd(1L);
        preChunk.setRowsJson(mapper.writeValueAsString(sampleMutableRows()));
        when(chunkRepo.findByExecutionIdOrderByChunkIndexAsc(executionId)).thenReturn(List.of(preChunk));
        when(rsRepo.save(any(ResultSet.class))).thenAnswer(inv -> {
            ResultSet rs = inv.getArgument(0);
            if (rs.getId() == null) {
                rs.setId(UUID.randomUUID());
            }
            return rs;
        });

        SqlExecutionService sqlExecutionService = new SqlExecutionService(
            execRepo,
            rsRepo,
            chunkRepo,
            mock(AuditService.class),
            queryGateway,
            mock(JdbcSqlExecutor.class),
            validationService,
            mapper,
            txManager,
            mock(InfraDataSourceRepository.class),
            mock(DataSourceAccessGuard.class),
            datasetRepository,
            policyEvaluator
        );

        sqlExecutionService.submit(
            new SqlSubmitRequest("SELECT * FROM dwd.customer_orders LIMIT 10", SOURCE_ID.toString(), null, "dwd", null, 100, false),
            () -> "employee1",
            ACTIVE_DEPT
        );

        assertEventually(() -> savedExec.getStatus() == ExecEnums.ExecStatus.SUCCESS);
        verify(chunkRepo).save(preChunk);
        assertThat(preChunk.getRowsJson()).contains(MASKED_PHONE).doesNotContain(RAW_PHONE);
    }

    @Test
    void sqlIdeExecutionControllerMasksExportedCsvAndJson() throws Exception {
        UUID executionId = UUID.randomUUID();
        QueryExecution exec = new QueryExecution();
        exec.setId(executionId);
        exec.setDatasetId(DATASET_ID);
        exec.setSqlText("SELECT id, phone FROM dwd.customer_orders");

        QueryExecutionRepository execRepo = mock(QueryExecutionRepository.class);
        when(execRepo.findById(executionId)).thenReturn(Optional.of(exec));

        SqlResultStreamService streamService = mock(SqlResultStreamService.class);
        ResultMetaDto meta = new ResultMetaDto(
            executionId,
            "SUCCESS",
            List.of(new ColumnMetaDto("id", "int", false), new ColumnMetaDto("phone", "varchar", true)),
            1L,
            false,
            5L,
            100L
        );
        when(streamService.getMeta(executionId)).thenReturn(meta);
        when(streamService.streamRange(executionId, 0, 1L))
            .thenAnswer(inv -> Stream.of(Map.<String, Object>of("id", 1, "phone", RAW_PHONE)));

        SqlExecutionExportRateLimiter rateLimiter = mock(SqlExecutionExportRateLimiter.class);
        when(rateLimiter.tryAcquire(anyString())).thenReturn(true);

        SqlIdeExecutionController controller = new SqlIdeExecutionController(
            streamService,
            mock(AuditService.class),
            rateLimiter,
            execRepo,
            datasetRepository,
            accessChecker,
            policyEvaluator,
            new ObjectMapper()
        );

        ResponseEntity<StreamingResponseBody> csvResponse = controller.export(executionId, "csv");
        ByteArrayOutputStream csvOut = new ByteArrayOutputStream();
        csvResponse.getBody().writeTo(csvOut);
        String csv = csvOut.toString(StandardCharsets.UTF_8);
        assertThat(csv).contains(MASKED_PHONE).doesNotContain(RAW_PHONE);

        ResponseEntity<StreamingResponseBody> jsonResponse = controller.export(executionId, "json");
        ByteArrayOutputStream jsonOut = new ByteArrayOutputStream();
        jsonResponse.getBody().writeTo(jsonOut);
        String json = jsonOut.toString(StandardCharsets.UTF_8);
        assertThat(json).contains(MASKED_PHONE).doesNotContain(RAW_PHONE);
    }

    @Test
    void assetResourcePreviewEnforcesRowFilterDeptLevelAndMasking() {
        QueryGateway queryGateway = mock(QueryGateway.class);
        DatasetDataAccessApprovalService approvalService = mock(DatasetDataAccessApprovalService.class);
        when(approvalService.checkDataAccess(dataset, DatasetDataAccessApprovalService.DataAction.PREVIEW, ACTIVE_DEPT))
            .thenReturn(DatasetDataAccessApprovalService.Decision.allow());
        when(queryGateway.execute(anyString())).thenReturn(sampleQueryResult());

        AssetResource assetResource = new AssetResource(
            datasetRepository,
            rowFilterRuleRepository,
            maskingRuleRepository,
            accessChecker,
            mock(AuditService.class),
            mock(DatasetJobService.class),
            queryGateway,
            datasetSqlBuilder,
            metadataResolver,
            securitySqlRewriter,
            catalogMaskingService,
            approvalService,
            policyEvaluator
        );

        ApiResponse<Map<String, Object>> response = assetResource.preview(DATASET_ID, 50, ACTIVE_DEPT);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(queryGateway).execute(sqlCaptor.capture());
        assertUnifiedRowGuard(sqlCaptor.getValue());
        assertMaskedPhone(response.getData());
        @SuppressWarnings("unchecked")
        Map<String, Object> maskingMeta = (Map<String, Object>) response.getData().get("masking");
        assertThat(maskingMeta.get("bypass")).isEqualTo(Boolean.FALSE);
        @SuppressWarnings("unchecked")
        List<String> previewMaskedCols = (List<String>) maskingMeta.get("maskedColumns");
        assertThat(previewMaskedCols).contains("phone");
    }

    @Test
    void svcApiQueryServiceEnforcesRowFilterDeptLevelAndMaskingAndHandlesExternalAppWithoutDept() {
        SvcApiRepository apiRepo = mock(SvcApiRepository.class);
        QueryGateway queryGateway = mock(QueryGateway.class);
        SvcApiMetricService metricService = mock(SvcApiMetricService.class);

        SvcApi api = new SvcApi();
        api.setId(API_ID);
        api.setCode("orders.list");
        api.setName("客户订单接口");
        api.setStatus("PUBLISHED");
        api.setClassification("INTERNAL");
        api.setDatasetId(DATASET_ID);
        api.setResponseSchemaJson("[{\"name\":\"id\"},{\"name\":\"phone\"},{\"name\":\"region\"}]");

        when(apiRepo.findFirstByCodeIgnoreCase("orders.list")).thenReturn(Optional.of(api));
        when(queryGateway.executeDataset(anyString(), eq(SOURCE_ID), anyList(), anyInt()))
            .thenAnswer(inv -> sampleQueryResult());

        SvcApiQueryService svcApiQueryService = new SvcApiQueryService(
            apiRepo,
            datasetRepository,
            metadataResolver,
            datasetSqlBuilder,
            queryGateway,
            catalogMaskingService,
            metricService,
            new ObjectMapper(),
            null,
            null,
            policyEvaluator
        );

        SvcApiQueryService.QueryResult resWithDept = svcApiQueryService.query(
            "orders.list",
            Map.of("limit", 10),
            new DataApiCaller("oa", DataLevel.DATA_INTERNAL),
            ACTIVE_DEPT
        );
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(queryGateway).executeDataset(sqlCaptor.capture(), eq(SOURCE_ID), anyList(), anyInt());
        assertUnifiedRowGuard(sqlCaptor.getValue());
        assertMaskedPhone(resWithDept.payload());
        @SuppressWarnings("unchecked")
        List<String> svcMaskedCols = (List<String>) resWithDept.payload().get("maskedColumns");
        assertThat(svcMaskedCols).contains("phone");

        // External app without dept header / dept claim succeeds gracefully while still enforcing global row filter & masking
        SecurityContextHolder.clearContext();
        CatalogRowFilterRule globalRule = new CatalogRowFilterRule();
        globalRule.setDataset(dataset);
        globalRule.setRoles(null);
        globalRule.setExpression(ROW_FILTER_EXPR);
        when(rowFilterRuleRepository.findByDataset(dataset)).thenReturn(List.of(globalRule));

        SvcApiQueryService.QueryResult externalRes = svcApiQueryService.query(
            "orders.list",
            Map.of("limit", 10),
            new DataApiCaller("external-erp", DataLevel.DATA_INTERNAL)
        );
        ArgumentCaptor<String> allSqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(queryGateway, org.mockito.Mockito.times(2)).executeDataset(allSqlCaptor.capture(), eq(SOURCE_ID), anyList(), anyInt());
        String externalSql = allSqlCaptor.getAllValues().get(1);
        assertThat(externalSql).contains(ROW_FILTER_EXPR).contains("DATA_INTERNAL").doesNotContain("'D01'");
        assertMaskedPhone(externalRes.payload());
    }

    @Test
    void internalPolicyEndpointReturnsMergedPredicatesAndMaskingStrategiesForNonPrivilegedUser() {
        AssetPermissionService permissionService = mock(AssetPermissionService.class);
        when(permissionService.checkAction(any()))
            .thenReturn(
                new AssetPermissionService.PermissionDecision(
                    true,
                    "READ",
                    "explicit_grant",
                    "READ",
                    "READ",
                    "DATASET",
                    DATASET_ID.toString(),
                    null,
                    "ALLOWED",
                    "explicit_grant"
                )
            );

        AssetPermissionInternalResource resource = new AssetPermissionInternalResource(
            permissionService,
            mock(AssetPermissionAuditService.class),
            datasetRepository,
            rowFilterRuleRepository,
            maskingRuleRepository,
            new SimpleMeterRegistry(),
            null,
            null,
            policyEvaluator
        );

        AssetPermissionInternalResource.PolicyResponse body = resource
            .policy(
                new AssetPermissionInternalResource.CheckRequest(
                    "employee1",
                    List.of(AuthoritiesConstants.EMPLOYEE),
                    ACTIVE_DEPT,
                    "INTERNAL",
                    "INTERNAL",
                    "READ",
                    new AssetPermissionInternalResource.AssetRefDto("DATASET", DATASET_ID.toString(), null)
                )
            )
            .getBody();

        assertThat(body).isNotNull();
        assertThat(body.applyRls()).isTrue();
        assertThat(body.bypassed()).isFalse();
        assertThat(body.predicates()).anySatisfy(p -> assertThat(p).contains("DATA_INTERNAL"));
        assertThat(body.predicates()).anySatisfy(p -> assertThat(p).contains("'D01'"));
        assertThat(body.predicates()).contains(ROW_FILTER_EXPR);
        assertThat(body.maskedColumns()).containsExactly("phone");
        assertThat(body.maskingStrategies()).containsEntry("phone", "MASK_PHONE");
        assertThat(body.policySource()).isEqualTo("platform-row-filter+masking");
    }

    @Test
    void privilegedRoleBypassIsConsistentAcrossDirectExecutionAndInternalPolicy() {
        authenticateAs("instowner", AuthoritiesConstants.INST_DATA_OWNER);

        // Global rule that would otherwise match everyone must still be bypassed for privileged role
        CatalogRowFilterRule globalRule = new CatalogRowFilterRule();
        globalRule.setDataset(dataset);
        globalRule.setRoles(null);
        globalRule.setExpression(ROW_FILTER_EXPR);
        when(rowFilterRuleRepository.findByDataset(dataset)).thenReturn(List.of(globalRule));

        // 1) Evaluator direct evaluation & SQL rewrite & masking
        DatasetRowColumnPolicyEvaluator.PolicySnapshot snapshot = policyEvaluator.evaluate(dataset, ACTIVE_DEPT);
        assertThat(snapshot.bypassed()).isTrue();
        assertThat(snapshot.maskedColumns()).isEmpty();
        assertThat(snapshot.maskingStrategies()).isEmpty();
        assertThat(snapshot.rowPredicates()).noneMatch(p -> p.contains(ROW_FILTER_EXPR) || p.contains("'D01'"));

        String rewritten = policyEvaluator.rewriteSql("SELECT * FROM dwd.customer_orders LIMIT 10", dataset, ACTIVE_DEPT);
        assertThat(rewritten).doesNotContain(ROW_FILTER_EXPR);
        assertThat(rewritten).doesNotContain("'D01'");

        List<Map<String, Object>> rows = sampleMutableRows();
        policyEvaluator.applyMasking(dataset, List.of("id", "phone", "region", "data_level", "dept_code"), rows);
        assertThat(rows.get(0).get("phone")).isEqualTo(RAW_PHONE);

        // 2) SqlResource direct execution
        QueryGateway sqlGateway = mock(QueryGateway.class);
        DatasetDataAccessApprovalService approvalService = mock(DatasetDataAccessApprovalService.class);
        when(approvalService.checkDataAccess(dataset, DatasetDataAccessApprovalService.DataAction.QUERY, ACTIVE_DEPT))
            .thenReturn(DatasetDataAccessApprovalService.Decision.allow());
        when(sqlGateway.executeDataset(anyString(), eq(SOURCE_ID), eq(List.of()), anyInt())).thenReturn(sampleQueryResult());

        SqlResource sqlResource = new SqlResource(catalogRead(sqlGateway, approvalService), mock(AuditService.class));
        ApiResponse<Map<String, Object>> sqlResp = sqlResource.query(
            Map.of("datasetId", DATASET_ID.toString(), "sql", "SELECT * FROM dwd.customer_orders LIMIT 10"),
            ACTIVE_DEPT
        );
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(sqlGateway).executeDataset(sqlCaptor.capture(), eq(SOURCE_ID), eq(List.of()), anyInt());
        assertThat(sqlCaptor.getValue()).doesNotContain(ROW_FILTER_EXPR).doesNotContain("'D01'");
        assertUnmaskedPhone(sqlResp.getData());

        // 3) AssetPermissionInternalResource /policy
        AssetPermissionService permissionService = mock(AssetPermissionService.class);
        when(permissionService.checkAction(any()))
            .thenReturn(
                new AssetPermissionService.PermissionDecision(
                    true,
                    "READ",
                    "inst_manage",
                    "READ",
                    "READ",
                    "DATASET",
                    DATASET_ID.toString(),
                    null,
                    "ALLOWED",
                    "inst_manage"
                )
            );
        AssetPermissionInternalResource internalResource = new AssetPermissionInternalResource(
            permissionService,
            mock(AssetPermissionAuditService.class),
            datasetRepository,
            rowFilterRuleRepository,
            maskingRuleRepository,
            new SimpleMeterRegistry(),
            null,
            null,
            policyEvaluator
        );

        AssetPermissionInternalResource.PolicyResponse policyBody = internalResource
            .policy(
                new AssetPermissionInternalResource.CheckRequest(
                    "instowner",
                    List.of(AuthoritiesConstants.INST_DATA_OWNER),
                    ACTIVE_DEPT,
                    "INTERNAL",
                    "INTERNAL",
                    "READ",
                    new AssetPermissionInternalResource.AssetRefDto("DATASET", DATASET_ID.toString(), null)
                )
            )
            .getBody();

        assertThat(policyBody).isNotNull();
        assertThat(policyBody.bypassed()).isTrue();
        assertThat(policyBody.maskedColumns()).isEmpty();
        assertThat(policyBody.maskingStrategies()).isEmpty();
        assertThat(policyBody.predicates()).noneMatch(p -> p.contains(ROW_FILTER_EXPR) || p.contains("'D01'"));
    }

    @Test
    void exploreResourcePreviewAndExecuteEnforceRowFilterAndMaskingEvenWithoutSecurityColumns() {
        QueryGateway queryGateway = mock(QueryGateway.class);
        DatasetDataAccessApprovalService approvalService = mock(DatasetDataAccessApprovalService.class);
        when(approvalService.checkDataAccess(eq(dataset), any(), eq(ACTIVE_DEPT)))
            .thenReturn(DatasetDataAccessApprovalService.Decision.allow());
        when(queryGateway.execute(anyString())).thenAnswer(inv -> sampleQueryResult());
        QueryExecutionRepository execRepo = mock(QueryExecutionRepository.class);
        when(execRepo.save(any(QueryExecution.class))).thenAnswer(inv -> {
            QueryExecution e = inv.getArgument(0);
            if (e.getId() == null) {
                e.setId(UUID.randomUUID());
            }
            return e;
        });
        ResultSetRepository rsRepo = mock(ResultSetRepository.class);
        when(rsRepo.save(any(ResultSet.class))).thenAnswer(inv -> {
            ResultSet rs = inv.getArgument(0);
            if (rs.getId() == null) {
                rs.setId(UUID.randomUUID());
            }
            return rs;
        });

        // Simulate a dataset without data_level/dept_code metadata columns so SecuritySqlRewriter.guard would have thrown
        when(metadataResolver.findDataLevelColumn(dataset)).thenReturn(Optional.empty());
        when(metadataResolver.findDataLevelColumnInfo(dataset)).thenReturn(Optional.empty());
        when(metadataResolver.findDeptColumn(dataset)).thenReturn(Optional.empty());

        ExploreResource exploreResource = new ExploreResource(
            mock(ExploreSavedQueryRepository.class),
            execRepo,
            rsRepo,
            datasetRepository,
            accessChecker,
            mock(AuditService.class),
            new ObjectMapper(),
            queryGateway,
            datasetSqlBuilder,
            metadataResolver,
            securitySqlRewriter,
            catalogMaskingService,
            approvalService,
            policyEvaluator
        );

        Map<String, Object> body = Map.of(
            "datasetId",
            DATASET_ID.toString(),
            "sql",
            "SELECT id, phone, region FROM dwd.customer_orders"
        );
        ApiResponse<Map<String, Object>> previewResp = exploreResource.preview(body, ACTIVE_DEPT);
        ApiResponse<Map<String, Object>> execResp = exploreResource.execute(body, ACTIVE_DEPT);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(queryGateway, org.mockito.Mockito.times(2)).execute(sqlCaptor.capture());
        assertThat(sqlCaptor.getAllValues()).allSatisfy(rewritten -> assertThat(rewritten).contains(ROW_FILTER_EXPR));
        assertMaskedPhone(previewResp.getData());
        assertMaskedPhone(execResp.getData());
    }

    @Test
    void sqlExecutionServiceRejectsUnauthorizedOrUnapprovedGovernedDataset() {
        QueryExecutionRepository execRepo = mock(QueryExecutionRepository.class);
        ResultSetRepository rsRepo = mock(ResultSetRepository.class);
        QueryExecutionChunkRepository chunkRepo = mock(QueryExecutionChunkRepository.class);
        QueryGateway queryGateway = mock(QueryGateway.class);
        SqlValidationService validationService = mock(SqlValidationService.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));

        UUID executionId = UUID.randomUUID();
        QueryExecution savedExec = new QueryExecution();
        savedExec.setId(executionId);
        savedExec.setStatus(ExecEnums.ExecStatus.PENDING);
        savedExec.setDatasource(SOURCE_ID.toString());

        when(execRepo.save(any(QueryExecution.class))).thenAnswer(inv -> {
            QueryExecution e = inv.getArgument(0);
            if (e.getId() == null) {
                e.setId(executionId);
                savedExec.setSqlText(e.getSqlText());
                savedExec.setDatasetId(e.getDatasetId());
                return savedExec;
            }
            return e;
        });
        when(execRepo.findById(executionId)).thenReturn(Optional.of(savedExec));
        when(validationService.validate(any(), any())).thenAnswer(inv -> {
            var req = inv.getArgument(0, com.yuzhi.dts.platform.service.sql.dto.SqlValidateRequest.class);
            return new SqlValidateResponse(true, req.sqlText(), new SqlSummary(List.of(), null, List.of()), List.of(), List.of(), null, null);
        });

        DatasetDataAccessApprovalService approvalService = mock(DatasetDataAccessApprovalService.class);
        when(approvalService.checkDataAccess(dataset, DatasetDataAccessApprovalService.DataAction.QUERY, ACTIVE_DEPT))
            .thenReturn(DatasetDataAccessApprovalService.Decision.deny("TEMP_PERMIT_REQUIRED", "需要审批授权后才能访问数据内容"));
        AuditService audit = mock(AuditService.class);

        SqlExecutionService sqlExecutionService = new SqlExecutionService(
            execRepo,
            rsRepo,
            chunkRepo,
            audit,
            queryGateway,
            mock(JdbcSqlExecutor.class),
            validationService,
            new ObjectMapper(),
            txManager,
            mock(InfraDataSourceRepository.class),
            mock(DataSourceAccessGuard.class),
            datasetRepository,
            policyEvaluator,
            accessChecker,
            approvalService
        );

        sqlExecutionService.submit(
            new SqlSubmitRequest(
                "SELECT id, phone FROM dwd.customer_orders",
                SOURCE_ID.toString(),
                null,
                "dwd",
                null,
                100,
                false
            ),
            () -> "employee1",
            ACTIVE_DEPT
        );

        assertEventually(() -> savedExec.getStatus() == ExecEnums.ExecStatus.FAILED);
        assertThat(savedExec.getErrorMessage()).contains("需要审批授权后才能访问数据内容");
        verify(queryGateway, never()).execute(anyString(), any(), any());
        verify(audit, org.mockito.Mockito.atLeastOnce()).auditAction(
            eq("SQL_IDE_EXECUTE_EXECUTE"),
            eq(com.yuzhi.dts.common.audit.AuditStage.FAIL),
            eq(executionId.toString()),
            any()
        );
    }

    @Test
    void exploreExecResourceSaveResultEnforcesAssetExportAction() {
        QueryGateway queryGateway = mock(QueryGateway.class);
        DatasetDataAccessApprovalService approvalService = mock(DatasetDataAccessApprovalService.class);
        QueryExecutionRepository execRepo = mock(QueryExecutionRepository.class);
        ResultSetRepository rsRepo = mock(ResultSetRepository.class);
        AuditService audit = mock(AuditService.class);

        UUID execId = UUID.randomUUID();
        QueryExecution exec = new QueryExecution();
        exec.setId(execId);
        exec.setCreatedBy("employee1");
        exec.setSqlText("SELECT id, phone FROM dwd.customer_orders");
        exec.setDatasource(SOURCE_ID.toString());
        exec.setRowCount(1L);
        when(execRepo.findById(execId)).thenReturn(Optional.of(exec));
        when(accessChecker.canPerform(dataset, AssetAction.EXPORT)).thenReturn(false);

        ExploreExecResource exploreExecResource = new ExploreExecResource(
            queryGateway,
            audit,
            datasetRepository,
            accessChecker,
            approvalService,
            execRepo,
            rsRepo,
            maskingRuleRepository,
            new ObjectMapper(),
            policyEvaluator
        );

        ApiResponse<ResultSet> denied = exploreExecResource.saveResult(execId, new ExploreExecResource.SaveResultRequest(7), ACTIVE_DEPT);
        assertThat(denied.getStatus()).isEqualTo(-1);
        assertThat(denied.getCode()).isEqualTo(com.yuzhi.dts.platform.security.policy.PolicyErrorCodes.RBAC_DENY);
        assertThat(denied.getMessage()).contains("asset_action_not_allowed:EXPORT");
        verify(rsRepo, never()).save(any());
        verify(queryGateway, never()).execute(anyString());
    }

    @Test
    void exploreAndExploreExecRejectCrossTableUncataloguedSystemTableAndTableFunctionQueries() {
        UUID secretId = UUID.randomUUID();
        CatalogDataset secretPayroll = new CatalogDataset();
        secretPayroll.setId(secretId);
        secretPayroll.setSourceId(SOURCE_ID);
        secretPayroll.setName("secret_payroll");
        secretPayroll.setType("POSTGRES");
        secretPayroll.setHiveDatabase("dwd");
        secretPayroll.setHiveTable("secret_payroll");
        secretPayroll.setEnabled(Boolean.TRUE);
        when(
            datasetRepository.findFirstBySourceIdAndHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(
                SOURCE_ID,
                "dwd",
                "secret_payroll"
            )
        ).thenReturn(Optional.of(secretPayroll));

        QueryGateway queryGateway = mock(QueryGateway.class);
        DatasetDataAccessApprovalService approvalService = mock(DatasetDataAccessApprovalService.class);
        when(approvalService.checkDataAccess(eq(dataset), any(), eq(ACTIVE_DEPT)))
            .thenReturn(DatasetDataAccessApprovalService.Decision.allow());
        ExploreSavedQueryRepository savedQueryRepo = mock(ExploreSavedQueryRepository.class);
        UUID savedId = UUID.randomUUID();
        ExploreSavedQuery savedQuery = new ExploreSavedQuery();
        savedQuery.setId(savedId);
        savedQuery.setName("sneaky_saved");
        savedQuery.setDatasetId(DATASET_ID);
        savedQuery.setSqlText("SELECT emp_id, salary FROM dwd.secret_payroll");
        when(savedQueryRepo.findById(savedId)).thenReturn(Optional.of(savedQuery));

        ExploreResource exploreResource = new ExploreResource(
            savedQueryRepo,
            mock(QueryExecutionRepository.class),
            mock(ResultSetRepository.class),
            datasetRepository,
            accessChecker,
            mock(AuditService.class),
            new ObjectMapper(),
            queryGateway,
            datasetSqlBuilder,
            metadataResolver,
            securitySqlRewriter,
            catalogMaskingService,
            approvalService,
            policyEvaluator
        );
        ExploreExecResource exploreExecResource = new ExploreExecResource(
            queryGateway,
            mock(AuditService.class),
            datasetRepository,
            accessChecker,
            approvalService,
            mock(QueryExecutionRepository.class),
            mock(ResultSetRepository.class),
            maskingRuleRepository,
            new ObjectMapper(),
            policyEvaluator
        );

        List<String> forbiddenSqls = List.of(
            "SELECT emp_id, salary FROM dwd.secret_payroll",
            "SELECT a.id, b.salary FROM dwd.customer_orders a JOIN dwd.secret_payroll b ON a.id = b.emp_id",
            "WITH c AS (SELECT emp_id, salary FROM dwd.secret_payroll) SELECT emp_id, salary FROM c",
            "SELECT * FROM uncatalogued_external_table",
            "SELECT * FROM pg_shadow",
            "SELECT * FROM information_schema.tables",
            "SELECT * FROM pg_read_file('/etc/passwd')",
            "SELECT * FROM dwd.customer_orders, LATERAL (SELECT * FROM dwd.secret_payroll) s"
        );
        for (String sql : forbiddenSqls) {
            Map<String, Object> body = Map.of("datasetId", DATASET_ID.toString(), "sql", sql);
            assertThat(exploreResource.preview(body, ACTIVE_DEPT).getStatus()).as("preview %s", sql).isEqualTo(-1);
            assertThat(exploreResource.execute(body, ACTIVE_DEPT).getStatus()).as("execute %s", sql).isEqualTo(-1);
            assertThat(
                exploreExecResource
                    .execute(new ExploreExecResource.ExecuteRequest(sql, null, "POSTGRESQL", DATASET_ID, null), ACTIVE_DEPT)
                    .getStatus()
            )
                .as("exploreExec %s", sql)
                .isEqualTo(-1);
        }
        assertThat(exploreResource.runSaved(savedId, ACTIVE_DEPT).getStatus()).isEqualTo(-1);
        verify(queryGateway, never()).execute(anyString());
    }

    @Test
    void resolveReferencedDatasetsIncludesDisabledAssetsAndPrefersEnabledWhenBothExist() {
        CatalogDataset retired = new CatalogDataset();
        retired.setId(UUID.randomUUID());
        retired.setSourceId(SOURCE_ID);
        retired.setName("retired_secret");
        retired.setHiveDatabase("dwd");
        retired.setHiveTable("retired_secret");
        retired.setEnabled(Boolean.FALSE);
        when(datasetRepository.findBySourceIdAndHiveTableIgnoreCase(SOURCE_ID, "retired_secret"))
            .thenReturn(List.of(retired));

        List<CatalogDataset> disabledResult = policyEvaluator.resolveReferencedDatasets(
            "SELECT * FROM retired_secret",
            SOURCE_ID,
            null,
            datasetRepository
        );
        assertThat(disabledResult).containsExactly(retired);

        CatalogDataset activeDuplicate = new CatalogDataset();
        activeDuplicate.setId(UUID.randomUUID());
        activeDuplicate.setSourceId(SOURCE_ID);
        activeDuplicate.setName("retired_secret");
        activeDuplicate.setHiveDatabase("dwd");
        activeDuplicate.setHiveTable("retired_secret");
        activeDuplicate.setEnabled(Boolean.TRUE);
        when(datasetRepository.findBySourceIdAndHiveTableIgnoreCase(SOURCE_ID, "retired_secret"))
            .thenReturn(List.of(retired, activeDuplicate));

        List<CatalogDataset> preferredResult = policyEvaluator.resolveReferencedDatasets(
            "SELECT * FROM retired_secret",
            SOURCE_ID,
            null,
            datasetRepository
        );
        assertThat(preferredResult).containsExactly(activeDuplicate);
    }

    @Test
    void rewriteSqlRewritesCteQueriesInsideCteScanAndFailsClosedOnInvalidOrUnmatchedCte() {
        String rewritten = policyEvaluator.rewriteSql(
            "WITH c AS (SELECT id, phone FROM dwd.customer_orders) SELECT id, phone FROM c",
            dataset,
            ACTIVE_DEPT
        );
        assertThat(rewritten).startsWith("WITH c AS (");
        assertThat(rewritten).contains("FROM (SELECT * FROM dwd.customer_orders WHERE");
        assertThat(rewritten).contains("DATA_INTERNAL");
        assertThat(rewritten).contains("'D01'");
        assertThat(rewritten).contains("(" + ROW_FILTER_EXPR + ")");
        assertThat(rewritten).endsWith("SELECT id, phone FROM c");

        assertThatThrownBy(() ->
            policyEvaluator.rewriteSql("WITH c AS (SELECT 1 AS x) SELECT x FROM c", dataset, ACTIVE_DEPT)
        ).isInstanceOf(SecurityGuardException.class);
        assertThatThrownBy(() ->
            policyEvaluator.rewriteSql("WITH c AS (SELECT * FROM", dataset, ACTIVE_DEPT)
        ).isInstanceOf(SecurityGuardException.class);
    }

    @Test
    void sqlIdeExecutionControllerChecksAllJoinedDatasetsForExportReadAndMergesMasking() throws Exception {
        UUID secondId = UUID.randomUUID();
        CatalogDataset secondTable = new CatalogDataset();
        secondTable.setId(secondId);
        secondTable.setSourceId(SOURCE_ID);
        secondTable.setName("secret_notes");
        secondTable.setType("POSTGRES");
        secondTable.setHiveDatabase("dwd");
        secondTable.setHiveTable("secret_notes");
        secondTable.setEnabled(Boolean.TRUE);

        CatalogMaskingRule secondMask = new CatalogMaskingRule();
        secondMask.setId(UUID.randomUUID());
        secondMask.setDataset(secondTable);
        secondMask.setColumn("secret_note");
        secondMask.setFunction("REDACT");
        when(maskingRuleRepository.findByDataset(secondTable)).thenReturn(List.of(secondMask));
        when(
            datasetRepository.findFirstBySourceIdAndHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(
                SOURCE_ID,
                "dwd",
                "secret_notes"
            )
        ).thenReturn(Optional.of(secondTable));

        UUID executionId = UUID.randomUUID();
        QueryExecution exec = new QueryExecution();
        exec.setId(executionId);
        exec.setDatasetId(DATASET_ID);
        exec.setDatasource(SOURCE_ID.toString());
        exec.setSqlText("SELECT a.id, a.phone, b.secret_note FROM dwd.customer_orders a JOIN dwd.secret_notes b ON a.id = b.id");
        QueryExecutionRepository execRepo = mock(QueryExecutionRepository.class);
        when(execRepo.findById(executionId)).thenReturn(Optional.of(exec));

        SqlResultStreamService streamService = mock(SqlResultStreamService.class);
        when(streamService.getMeta(executionId)).thenReturn(
            new ResultMetaDto(
                executionId,
                "SUCCESS",
                List.of(
                    new ColumnMetaDto("id", "int", false),
                    new ColumnMetaDto("phone", "varchar", true),
                    new ColumnMetaDto("secret_note", "varchar", true)
                ),
                1L,
                false,
                5L,
                100L
            )
        );
        when(streamService.streamRange(executionId, 0, 1L))
            .thenAnswer(inv -> Stream.of(Map.<String, Object>of("id", 1, "phone", RAW_PHONE, "secret_note", "TOP_SECRET")));

        SqlExecutionExportRateLimiter rateLimiter = mock(SqlExecutionExportRateLimiter.class);
        when(rateLimiter.tryAcquire(anyString())).thenReturn(true);

        SqlIdeExecutionController controller = new SqlIdeExecutionController(
            streamService,
            mock(AuditService.class),
            rateLimiter,
            execRepo,
            datasetRepository,
            accessChecker,
            policyEvaluator,
            new ObjectMapper()
        );

        // 1. Second table EXPORT denied -> rejected even though first table (datasetId) is allowed
        when(accessChecker.canRead(secondTable)).thenReturn(true);
        when(accessChecker.canPerform(secondTable, AssetAction.EXPORT)).thenReturn(false);
        assertThatThrownBy(() -> controller.export(executionId, "csv")).isInstanceOf(AccessDeniedException.class);

        // 2. Second table canRead denied -> rejected
        when(accessChecker.canPerform(secondTable, AssetAction.EXPORT)).thenReturn(true);
        when(accessChecker.canRead(secondTable)).thenReturn(false);
        assertThatThrownBy(() -> controller.export(executionId, "csv")).isInstanceOf(AccessDeniedException.class);

        // 3. Both tables allowed -> export masks columns from BOTH tables
        when(accessChecker.canRead(secondTable)).thenReturn(true);
        ResponseEntity<StreamingResponseBody> csvResponse = controller.export(executionId, "csv");
        ByteArrayOutputStream csvOut = new ByteArrayOutputStream();
        csvResponse.getBody().writeTo(csvOut);
        String csv = csvOut.toString(StandardCharsets.UTF_8);
        assertThat(csv).contains(MASKED_PHONE).doesNotContain(RAW_PHONE).doesNotContain("TOP_SECRET");

        // 4. Aliased and disambiguated duplicate columns must still be masked on export
        QueryExecution aliasExec = new QueryExecution();
        aliasExec.setId(executionId);
        aliasExec.setDatasetId(DATASET_ID);
        aliasExec.setDatasource(SOURCE_ID.toString());
        aliasExec.setSqlText(
            "SELECT a.id, a.phone AS customer_phone, b.phone AS phone_1, b.secret_note AS note_alias " +
            "FROM dwd.customer_orders a JOIN dwd.secret_notes b ON a.id = b.id"
        );
        when(execRepo.findById(executionId)).thenReturn(Optional.of(aliasExec));
        CatalogMaskingRule secondPhoneMask = new CatalogMaskingRule();
        secondPhoneMask.setId(UUID.randomUUID());
        secondPhoneMask.setDataset(secondTable);
        secondPhoneMask.setColumn("phone");
        secondPhoneMask.setFunction("MASK_PHONE");
        when(maskingRuleRepository.findByDataset(secondTable)).thenReturn(List.of(secondMask, secondPhoneMask));
        when(streamService.getMeta(executionId)).thenReturn(
            new ResultMetaDto(
                executionId,
                "SUCCESS",
                List.of(
                    new ColumnMetaDto("id", "int", false),
                    new ColumnMetaDto("customer_phone", "varchar", true),
                    new ColumnMetaDto("phone_1", "varchar", true),
                    new ColumnMetaDto("note_alias", "varchar", true)
                ),
                1L,
                false,
                5L,
                100L
            )
        );
        when(streamService.streamRange(executionId, 0, 1L)).thenAnswer(inv ->
            Stream.of(
                Map.<String, Object>of(
                    "id",
                    1,
                    "customer_phone",
                    RAW_PHONE,
                    "phone_1",
                    "13999998888",
                    "note_alias",
                    "TOP_SECRET"
                )
            )
        );
        ResponseEntity<StreamingResponseBody> aliasCsvResponse = controller.export(executionId, "csv");
        ByteArrayOutputStream aliasOut = new ByteArrayOutputStream();
        aliasCsvResponse.getBody().writeTo(aliasOut);
        String aliasCsv = aliasOut.toString(StandardCharsets.UTF_8);
        assertThat(aliasCsv)
            .contains(MASKED_PHONE)
            .contains("139****8888")
            .doesNotContain(RAW_PHONE)
            .doesNotContain("13999998888")
            .doesNotContain("TOP_SECRET");

        // 5. Duplicate unaliased columns where gateway disambiguates second column as phone_1
        QueryExecution dupExec = new QueryExecution();
        dupExec.setId(executionId);
        dupExec.setDatasetId(DATASET_ID);
        dupExec.setDatasource(SOURCE_ID.toString());
        dupExec.setSqlText("SELECT a.phone, b.phone FROM dwd.customer_orders a JOIN dwd.secret_notes b ON a.id = b.id");
        when(execRepo.findById(executionId)).thenReturn(Optional.of(dupExec));
        when(streamService.getMeta(executionId)).thenReturn(
            new ResultMetaDto(
                executionId,
                "SUCCESS",
                List.of(new ColumnMetaDto("phone", "varchar", true), new ColumnMetaDto("phone_1", "varchar", true)),
                1L,
                false,
                5L,
                100L
            )
        );
        when(streamService.streamRange(executionId, 0, 1L)).thenAnswer(inv ->
            Stream.of(Map.<String, Object>of("phone", RAW_PHONE, "phone_1", "13999998888"))
        );
        ResponseEntity<StreamingResponseBody> dupCsvResponse = controller.export(executionId, "csv");
        ByteArrayOutputStream dupOut = new ByteArrayOutputStream();
        dupCsvResponse.getBody().writeTo(dupOut);
        String dupCsv = dupOut.toString(StandardCharsets.UTF_8);
        assertThat(dupCsv)
            .contains(MASKED_PHONE)
            .contains("139****8888")
            .doesNotContain(RAW_PHONE)
            .doesNotContain("13999998888");

        // 6. Opaque expression over masked column -> AccessDeniedException before streaming
        QueryExecution opaqueExec = new QueryExecution();
        opaqueExec.setId(executionId);
        opaqueExec.setDatasetId(DATASET_ID);
        opaqueExec.setDatasource(SOURCE_ID.toString());
        opaqueExec.setSqlText("SELECT SUBSTR(phone, 1, 11) AS p FROM dwd.customer_orders");
        when(execRepo.findById(executionId)).thenReturn(Optional.of(opaqueExec));
        assertThatThrownBy(() -> controller.export(executionId, "csv")).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void assertSqlScopedToDatasetRejectsThreePartCatalogMismatchAndSchemalessCrossSchemaTable() {
        // 3-part catalog prefix rejected when dataset trinoCatalog is null or mismatched
        assertThatThrownBy(() ->
            policyEvaluator.assertSqlScopedToDataset(
                "SELECT * FROM other_catalog.dwd.customer_orders",
                dataset,
                datasetRepository
            )
        ).isInstanceOf(SecurityGuardException.class);

        dataset.setTrinoCatalog("hive");
        assertThatThrownBy(() ->
            policyEvaluator.assertSqlScopedToDataset(
                "SELECT * FROM other_catalog.dwd.customer_orders",
                dataset,
                datasetRepository
            )
        ).isInstanceOf(SecurityGuardException.class);
        policyEvaluator.assertSqlScopedToDataset(
            "SELECT * FROM hive.dwd.customer_orders",
            dataset,
            datasetRepository
        );

        // Schemaless boundDataset (hiveDatabase=null) must NOT accept arbitrary schema.table
        CatalogDataset schemalessDataset = new CatalogDataset();
        schemalessDataset.setId(UUID.randomUUID());
        schemalessDataset.setSourceId(SOURCE_ID);
        schemalessDataset.setName("public_orders");
        schemalessDataset.setHiveTable("public_orders");
        schemalessDataset.setHiveDatabase(null);
        schemalessDataset.setEnabled(Boolean.TRUE);

        assertThatThrownBy(() ->
            policyEvaluator.assertSqlScopedToDataset(
                "SELECT * FROM secret_schema.public_orders",
                schemalessDataset,
                datasetRepository
            )
        ).isInstanceOf(SecurityGuardException.class);
        policyEvaluator.assertSqlScopedToDataset(
            "SELECT * FROM public_orders",
            schemalessDataset,
            datasetRepository
        );
    }

    @Test
    void rewriteSqlMultiDatasetIsolatesEachTableScanWithoutLosingInnerProjections() {
        CatalogDataset secondTable = new CatalogDataset();
        secondTable.setId(UUID.randomUUID());
        secondTable.setSourceId(SOURCE_ID);
        secondTable.setName("secret_notes");
        secondTable.setType("POSTGRES");
        secondTable.setHiveDatabase("dwd");
        secondTable.setHiveTable("secret_notes");
        secondTable.setEnabled(Boolean.TRUE);

        CatalogRowFilterRule secondRule = new CatalogRowFilterRule();
        secondRule.setId(UUID.randomUUID());
        secondRule.setDataset(secondTable);
        secondRule.setRoles(AuthoritiesConstants.EMPLOYEE);
        secondRule.setExpression("clearance = 'LOW'");
        when(rowFilterRuleRepository.findByDataset(secondTable)).thenReturn(List.of(secondRule));

        String rewritten = policyEvaluator.rewriteSql(
            "SELECT a.id, a.phone, b.secret_note FROM dwd.customer_orders a JOIN dwd.secret_notes b ON a.id = b.id",
            List.of(dataset, secondTable),
            ACTIVE_DEPT
        );
        assertThat(rewritten).contains("FROM (SELECT * FROM dwd.customer_orders WHERE");
        assertThat(rewritten).contains("(region = 'EAST')");
        assertThat(rewritten).contains("JOIN (SELECT * FROM dwd.secret_notes WHERE (clearance = 'LOW'))");
        assertThat(rewritten).doesNotContain("secret_notes_");
    }

    @Test
    void resolveProjectionPolicyHandlesCtesUnionsAndRejectsOpaqueOrUnparseableSqlWhenMaskingActive() {
        DatasetRowColumnPolicyEvaluator.PolicySnapshot cteSnap = policyEvaluator.resolveProjectionPolicy(
            "WITH c AS (SELECT id, phone AS customer_phone FROM dwd.customer_orders) SELECT id, customer_phone FROM c",
            List.of(dataset),
            List.of("id", "customer_phone"),
            ACTIVE_DEPT
        );
        assertThat(cteSnap.maskingStrategies()).containsEntry("customer_phone", "MASK_PHONE");

        assertThatThrownBy(() ->
            policyEvaluator.resolveProjectionPolicy(
                "SELECT CONCAT(phone, '') AS leaked FROM dwd.customer_orders",
                List.of(dataset),
                List.of("leaked"),
                ACTIVE_DEPT
            )
        ).isInstanceOf(SecurityGuardException.class);

        assertThatThrownBy(() ->
            policyEvaluator.resolveProjectionPolicy(
                "SELECT * FROM dwd.customer_orders WHERE (",
                List.of(dataset),
                null,
                ACTIVE_DEPT
            )
        ).isInstanceOf(SecurityGuardException.class);
    }

    private void authenticateAs(String username, String... roles) {
        List<SimpleGrantedAuthority> authorities = List.of(roles).stream().map(SimpleGrantedAuthority::new).toList();
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(username, "N/A", authorities)
        );
    }

    private Map<String, Object> sampleQueryResult() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("headers", List.of("id", "phone", "region", "data_level", "dept_code"));
        result.put("rows", sampleMutableRows());
        result.put("rowCount", 1L);
        return result;
    }

    private List<Map<String, Object>> sampleMutableRows() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 1);
        row.put("phone", RAW_PHONE);
        row.put("region", "EAST");
        row.put("data_level", "INTERNAL");
        row.put("dept_code", ACTIVE_DEPT);
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(row);
        return rows;
    }

    private CatalogBoundReadService catalogRead(QueryGateway gateway, DatasetDataAccessApprovalService approvals) {
        InfraDataSourceRepository sources = mock(InfraDataSourceRepository.class);
        InfraDataSource source = new InfraDataSource();
        source.setId(SOURCE_ID);
        source.setType("POSTGRESQL");
        source.setStatus("ACTIVE");
        when(sources.findById(SOURCE_ID)).thenReturn(Optional.of(source));
        when(datasetRepository.findByHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase("dwd", "customer_orders"))
            .thenReturn(List.of(dataset));
        return new CatalogBoundReadService(datasetRepository, sources, accessChecker, approvals, policyEvaluator, gateway);
    }

    private void assertUnifiedRowGuard(String sql) {
        assertThat(sql).contains(ROW_FILTER_EXPR);
        assertThat(sql).contains("'D01'");
        assertThat(sql).contains("DATA_INTERNAL");
    }

    @SuppressWarnings("unchecked")
    private void assertMaskedPhone(Map<String, Object> payload) {
        assertThat(payload).isNotNull();
        List<Map<String, Object>> rows = (List<Map<String, Object>>) payload.get("rows");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("phone")).isEqualTo(MASKED_PHONE);
    }

    @SuppressWarnings("unchecked")
    private void assertUnmaskedPhone(Map<String, Object> payload) {
        assertThat(payload).isNotNull();
        List<Map<String, Object>> rows = (List<Map<String, Object>>) payload.get("rows");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("phone")).isEqualTo(RAW_PHONE);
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
