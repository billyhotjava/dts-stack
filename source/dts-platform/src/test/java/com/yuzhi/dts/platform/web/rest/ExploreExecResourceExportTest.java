package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogMaskingRule;
import com.yuzhi.dts.platform.domain.catalog.CatalogRowFilterRule;
import com.yuzhi.dts.platform.domain.explore.QueryExecution;
import com.yuzhi.dts.platform.domain.explore.ResultSet;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMaskingRuleRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogRowFilterRuleRepository;
import com.yuzhi.dts.platform.repository.explore.QueryExecutionRepository;
import com.yuzhi.dts.platform.repository.explore.ResultSetRepository;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.security.policy.PolicyErrorCodes;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.query.QueryGateway;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.CatalogMaskingService;
import com.yuzhi.dts.platform.service.security.DatasetDataAccessApprovalService;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator;
import com.yuzhi.dts.platform.service.security.DatasetSecurityMetadataResolver;
import com.yuzhi.dts.platform.service.security.DatasetSqlBuilder;
import com.yuzhi.dts.platform.service.security.SecuritySqlRewriter;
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

class ExploreExecResourceExportTest {

    private QueryGateway queryGateway;
    private AuditService auditService;
    private CatalogDatasetRepository datasetRepo;
    private AccessChecker accessChecker;
    private DatasetDataAccessApprovalService approvalService;
    private QueryExecutionRepository executionRepo;
    private ResultSetRepository resultSetRepo;
    private CatalogMaskingRuleRepository maskingRuleRepo;
    private DatasetRowColumnPolicyEvaluator policyEvaluator;
    private ExploreExecResource resource;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("analyst1", "N/A", List.of(new SimpleGrantedAuthority("ROLE_INTERNAL")))
        );
        queryGateway = mock(QueryGateway.class);
        auditService = mock(AuditService.class);
        datasetRepo = mock(CatalogDatasetRepository.class);
        accessChecker = mock(AccessChecker.class);
        approvalService = mock(DatasetDataAccessApprovalService.class);
        executionRepo = mock(QueryExecutionRepository.class);
        resultSetRepo = mock(ResultSetRepository.class);
        maskingRuleRepo = mock(CatalogMaskingRuleRepository.class);
        DatasetSecurityMetadataResolver metadataResolver = mock(DatasetSecurityMetadataResolver.class);
        DatasetSqlBuilder sqlBuilder = new DatasetSqlBuilder(accessChecker, metadataResolver);
        SecuritySqlRewriter rewriter = new SecuritySqlRewriter(accessChecker, metadataResolver, sqlBuilder);
        CatalogMaskingService maskingService = new CatalogMaskingService(maskingRuleRepo);
        policyEvaluator = new DatasetRowColumnPolicyEvaluator(
            mock(CatalogRowFilterRuleRepository.class),
            maskingRuleRepo,
            rewriter,
            maskingService,
            metadataResolver,
            sqlBuilder,
            accessChecker
        );
        resource = new ExploreExecResource(
            queryGateway,
            auditService,
            datasetRepo,
            accessChecker,
            approvalService,
            executionRepo,
            resultSetRepo,
            maskingRuleRepo,
            new ObjectMapper(),
            policyEvaluator
        );
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void saveResultRejectsWhenExportActionDeniedEvenWithSqlFallbackDataset() {
        UUID execId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        CatalogDataset dataset = dataset(sourceId);

        QueryExecution exec = new QueryExecution();
        exec.setId(execId);
        exec.setCreatedBy("analyst1");
        exec.setDatasource(sourceId.toString());
        exec.setSqlText("SELECT id, phone FROM dwd.customer_orders");
        exec.setRowCount(1L);

        when(executionRepo.findById(execId)).thenReturn(Optional.of(exec));
        when(datasetRepo.findFirstBySourceIdAndHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(sourceId, "dwd", "customer_orders"))
            .thenReturn(Optional.of(dataset));
        when(accessChecker.canRead(dataset)).thenReturn(true);
        when(accessChecker.departmentAllowed(dataset, "D01")).thenReturn(true);
        when(accessChecker.canPerform(dataset, AssetAction.EXPORT)).thenReturn(false);

        ApiResponse<ResultSet> response = resource.saveResult(execId, new ExploreExecResource.SaveResultRequest(7), "D01");

        assertThat(response.getStatus()).isEqualTo(-1);
        assertThat(response.getCode()).isEqualTo(PolicyErrorCodes.RBAC_DENY);
        assertThat(response.getMessage()).isEqualTo("asset_action_not_allowed:EXPORT");
        verify(auditService).auditAction(
            eq("EXPLORE_RESULTSET_EXPORT"),
            eq(AuditStage.FAIL),
            eq(execId.toString()),
            any()
        );
        verify(resultSetRepo, never()).save(any());
        verify(queryGateway, never()).execute(any());
    }

    @Test
    void saveResultSucceedsAndMasksRowsWhenExportActionAllowed() {
        UUID execId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        CatalogDataset dataset = dataset(sourceId);

        CatalogMaskingRule rule = new CatalogMaskingRule();
        rule.setDataset(dataset);
        rule.setColumn("phone");
        rule.setFunction("PHONE_MASK");
        when(maskingRuleRepo.findByDataset(dataset)).thenReturn(List.of(rule));

        QueryExecution exec = new QueryExecution();
        exec.setId(execId);
        exec.setCreatedBy("analyst1");
        exec.setDatasetId(dataset.getId());
        exec.setSqlText("SELECT id, phone FROM dwd.customer_orders");
        exec.setRowCount(1L);

        when(executionRepo.findById(execId)).thenReturn(Optional.of(exec));
        when(datasetRepo.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        when(accessChecker.canRead(dataset)).thenReturn(true);
        when(accessChecker.departmentAllowed(dataset, "D01")).thenReturn(true);
        when(accessChecker.canPerform(dataset, AssetAction.EXPORT)).thenReturn(true);
        when(queryGateway.execute(exec.getSqlText())).thenReturn(
            Map.of(
                "headers",
                List.of("id", "phone"),
                "rows",
                List.of(Map.of("id", 1, "phone", "13812345678"))
            )
        );
        when(resultSetRepo.save(any(ResultSet.class))).thenAnswer(inv -> {
            ResultSet rs = inv.getArgument(0);
            if (rs.getId() == null) {
                rs.setId(UUID.randomUUID());
            }
            return rs;
        });

        ApiResponse<ResultSet> response = resource.saveResult(execId, new ExploreExecResource.SaveResultRequest(7), "D01");

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getData().getPreviewColumns()).contains("138****5678").doesNotContain("13812345678");
        verify(auditService).auditAction("EXPLORE_RESULTSET_EXPORT", AuditStage.SUCCESS, execId.toString(), null);
    }

    @Test
    void saveResultRewritesRawSqlAndPassesDatasourceIdWithoutExecutionId() {
        UUID execId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        CatalogDataset dataset = dataset(sourceId);
        CatalogRowFilterRule rowRule = new CatalogRowFilterRule();
        rowRule.setDataset(dataset);
        rowRule.setRoles("ROLE_INTERNAL");
        rowRule.setExpression("region = 'EAST'");

        CatalogRowFilterRuleRepository rowFilterRepo = mock(CatalogRowFilterRuleRepository.class);
        when(rowFilterRepo.findByDataset(dataset)).thenReturn(List.of(rowRule));
        DatasetSecurityMetadataResolver metadataResolver = mock(DatasetSecurityMetadataResolver.class);
        DatasetSqlBuilder sqlBuilder = new DatasetSqlBuilder(accessChecker, metadataResolver);
        SecuritySqlRewriter rewriter = new SecuritySqlRewriter(accessChecker, metadataResolver, sqlBuilder);
        CatalogMaskingService maskingService = new CatalogMaskingService(maskingRuleRepo);
        DatasetRowColumnPolicyEvaluator rowEvaluator = new DatasetRowColumnPolicyEvaluator(
            rowFilterRepo,
            maskingRuleRepo,
            rewriter,
            maskingService,
            metadataResolver,
            sqlBuilder,
            accessChecker
        );
        ExploreExecResource exportResource = new ExploreExecResource(
            queryGateway,
            auditService,
            datasetRepo,
            accessChecker,
            approvalService,
            executionRepo,
            resultSetRepo,
            maskingRuleRepo,
            new ObjectMapper(),
            rowEvaluator
        );

        QueryExecution exec = new QueryExecution();
        exec.setId(execId);
        exec.setCreatedBy("analyst1");
        exec.setDatasetId(dataset.getId());
        exec.setDatasource(sourceId.toString());
        exec.setSqlText("SELECT id, region FROM dwd.customer_orders");
        exec.setRowCount(1L);

        when(executionRepo.findById(execId)).thenReturn(Optional.of(exec));
        when(datasetRepo.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        when(accessChecker.canRead(dataset)).thenReturn(true);
        when(accessChecker.departmentAllowed(dataset, "D01")).thenReturn(true);
        when(accessChecker.canPerform(dataset, AssetAction.EXPORT)).thenReturn(true);
        when(queryGateway.execute(any(String.class), eq(sourceId))).thenAnswer(inv -> {
            String executedSql = inv.getArgument(0);
            assertThat(executedSql).contains("region = 'EAST'");
            return Map.of(
                "headers",
                List.of("id", "region"),
                "rows",
                List.of(Map.of("id", 1, "region", "EAST"))
            );
        });
        when(resultSetRepo.save(any(ResultSet.class))).thenAnswer(inv -> {
            ResultSet rs = inv.getArgument(0);
            if (rs.getId() == null) {
                rs.setId(UUID.randomUUID());
            }
            return rs;
        });

        ApiResponse<ResultSet> response = exportResource.saveResult(execId, new ExploreExecResource.SaveResultRequest(7), "D01");

        assertThat(response.getStatus()).isEqualTo(200);
        verify(queryGateway).execute(any(String.class), eq(sourceId));
        verify(queryGateway, never()).execute(any(String.class), eq(sourceId), any());
    }

    @Test
    void saveResultChecksAllJoinedTablesAndMasksBothWhenAllowed() {
        UUID execId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        CatalogDataset publicOrders = dataset(sourceId);
        CatalogDataset secretNotes = new CatalogDataset();
        secretNotes.setId(UUID.randomUUID());
        secretNotes.setName("secret_notes");
        secretNotes.setSourceId(sourceId);
        secretNotes.setHiveDatabase("dwd");
        secretNotes.setHiveTable("secret_notes");
        secretNotes.setOwnerDept("D01");
        secretNotes.setClassification("INTERNAL");
        secretNotes.setEnabled(true);

        CatalogMaskingRule maskOrder = new CatalogMaskingRule();
        maskOrder.setDataset(publicOrders);
        maskOrder.setColumn("phone");
        maskOrder.setFunction("PHONE_MASK");
        when(maskingRuleRepo.findByDataset(publicOrders)).thenReturn(List.of(maskOrder));

        CatalogMaskingRule maskSecret = new CatalogMaskingRule();
        maskSecret.setDataset(secretNotes);
        maskSecret.setColumn("secret_note");
        maskSecret.setFunction("REDACT");
        when(maskingRuleRepo.findByDataset(secretNotes)).thenReturn(List.of(maskSecret));

        QueryExecution exec = new QueryExecution();
        exec.setId(execId);
        exec.setCreatedBy("analyst1");
        exec.setDatasetId(publicOrders.getId());
        exec.setDatasource(sourceId.toString());
        exec.setSqlText("SELECT a.id, a.phone, b.secret_note FROM dwd.customer_orders a JOIN dwd.secret_notes b ON a.id = b.id");
        exec.setRowCount(1L);

        when(executionRepo.findById(execId)).thenReturn(Optional.of(exec));
        when(datasetRepo.findById(publicOrders.getId())).thenReturn(Optional.of(publicOrders));
        when(datasetRepo.findFirstBySourceIdAndHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(sourceId, "dwd", "customer_orders"))
            .thenReturn(Optional.of(publicOrders));
        when(datasetRepo.findFirstBySourceIdAndHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(sourceId, "dwd", "secret_notes"))
            .thenReturn(Optional.of(secretNotes));
        when(accessChecker.canRead(publicOrders)).thenReturn(true);
        when(accessChecker.departmentAllowed(publicOrders, "D01")).thenReturn(true);
        when(accessChecker.canPerform(publicOrders, AssetAction.EXPORT)).thenReturn(true);
        when(accessChecker.canRead(secretNotes)).thenReturn(true);
        when(accessChecker.departmentAllowed(secretNotes, "D01")).thenReturn(true);
        when(accessChecker.canPerform(secretNotes, AssetAction.EXPORT)).thenReturn(false);

        ApiResponse<ResultSet> denied = resource.saveResult(execId, new ExploreExecResource.SaveResultRequest(7), "D01");
        assertThat(denied.getStatus()).isEqualTo(-1);
        assertThat(denied.getCode()).isEqualTo(PolicyErrorCodes.RBAC_DENY);
        verify(queryGateway, never()).execute(any(), any());

        when(accessChecker.canPerform(secretNotes, AssetAction.EXPORT)).thenReturn(true);
        when(queryGateway.execute(exec.getSqlText(), sourceId)).thenReturn(
            Map.of(
                "headers",
                List.of("id", "phone", "secret_note"),
                "rows",
                List.of(Map.of("id", 1, "phone", "13812345678", "secret_note", "TOP_SECRET"))
            )
        );
        when(resultSetRepo.save(any(ResultSet.class))).thenAnswer(inv -> {
            ResultSet rs = inv.getArgument(0);
            if (rs.getId() == null) {
                rs.setId(UUID.randomUUID());
            }
            return rs;
        });

        ApiResponse<ResultSet> allowed = resource.saveResult(execId, new ExploreExecResource.SaveResultRequest(7), "D01");
        assertThat(allowed.getStatus()).isEqualTo(200);
        assertThat(allowed.getData().getPreviewColumns())
            .contains("138****5678")
            .doesNotContain("13812345678")
            .doesNotContain("TOP_SECRET");
    }

    @Test
    void saveResultMasksAliasedAndDisambiguatedDuplicateColumnsAndRejectsOpaqueExpressions() {
        UUID execId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        CatalogDataset publicOrders = dataset(sourceId);
        CatalogDataset secretNotes = new CatalogDataset();
        secretNotes.setId(UUID.randomUUID());
        secretNotes.setName("secret_notes");
        secretNotes.setSourceId(sourceId);
        secretNotes.setHiveDatabase("dwd");
        secretNotes.setHiveTable("secret_notes");
        secretNotes.setOwnerDept("D01");
        secretNotes.setClassification("INTERNAL");
        secretNotes.setEnabled(true);

        CatalogMaskingRule maskOrder = new CatalogMaskingRule();
        maskOrder.setDataset(publicOrders);
        maskOrder.setColumn("phone");
        maskOrder.setFunction("PHONE_MASK");
        when(maskingRuleRepo.findByDataset(publicOrders)).thenReturn(List.of(maskOrder));

        CatalogMaskingRule maskSecret = new CatalogMaskingRule();
        maskSecret.setDataset(secretNotes);
        maskSecret.setColumn("secret_note");
        maskSecret.setFunction("REDACT");
        when(maskingRuleRepo.findByDataset(secretNotes)).thenReturn(List.of(maskSecret));

        CatalogMaskingRule maskSecretPhone = new CatalogMaskingRule();
        maskSecretPhone.setDataset(secretNotes);
        maskSecretPhone.setColumn("phone");
        maskSecretPhone.setFunction("PHONE_MASK");

        when(datasetRepo.findById(publicOrders.getId())).thenReturn(Optional.of(publicOrders));
        when(datasetRepo.findFirstBySourceIdAndHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(sourceId, "dwd", "customer_orders"))
            .thenReturn(Optional.of(publicOrders));
        when(datasetRepo.findFirstBySourceIdAndHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(sourceId, "dwd", "secret_notes"))
            .thenReturn(Optional.of(secretNotes));
        when(accessChecker.canRead(publicOrders)).thenReturn(true);
        when(accessChecker.departmentAllowed(publicOrders, "D01")).thenReturn(true);
        when(accessChecker.canPerform(publicOrders, AssetAction.EXPORT)).thenReturn(true);
        when(accessChecker.canRead(secretNotes)).thenReturn(true);
        when(accessChecker.departmentAllowed(secretNotes, "D01")).thenReturn(true);
        when(accessChecker.canPerform(secretNotes, AssetAction.EXPORT)).thenReturn(true);
        when(resultSetRepo.save(any(ResultSet.class))).thenAnswer(inv -> {
            ResultSet rs = inv.getArgument(0);
            if (rs.getId() == null) {
                rs.setId(UUID.randomUUID());
            }
            return rs;
        });

        // 1) Aliased columns: customer_phone + note_alias
        QueryExecution aliasExec = new QueryExecution();
        aliasExec.setId(execId);
        aliasExec.setCreatedBy("analyst1");
        aliasExec.setDatasetId(publicOrders.getId());
        aliasExec.setDatasource(sourceId.toString());
        aliasExec.setSqlText(
            "SELECT a.id, a.phone AS customer_phone, b.secret_note AS note_alias " +
            "FROM dwd.customer_orders a JOIN dwd.secret_notes b ON a.id = b.id"
        );
        aliasExec.setRowCount(1L);
        when(executionRepo.findById(execId)).thenReturn(Optional.of(aliasExec));
        when(queryGateway.execute(aliasExec.getSqlText(), sourceId)).thenReturn(
            Map.of(
                "headers",
                List.of("id", "customer_phone", "note_alias"),
                "rows",
                List.of(Map.of("id", 1, "customer_phone", "13812345678", "note_alias", "TOP_SECRET"))
            )
        );

        ApiResponse<ResultSet> aliasResp = resource.saveResult(execId, new ExploreExecResource.SaveResultRequest(7), "D01");
        assertThat(aliasResp.getStatus()).isEqualTo(200);
        assertThat(aliasResp.getData().getPreviewColumns())
            .contains("138****5678")
            .doesNotContain("13812345678")
            .doesNotContain("TOP_SECRET");

        // 2) Duplicate disambiguated columns (SELECT a.phone, b.phone -> headers [phone, phone_1])
        when(maskingRuleRepo.findByDataset(secretNotes)).thenReturn(List.of(maskSecret, maskSecretPhone));
        QueryExecution dupExec = new QueryExecution();
        dupExec.setId(execId);
        dupExec.setCreatedBy("analyst1");
        dupExec.setDatasetId(publicOrders.getId());
        dupExec.setDatasource(sourceId.toString());
        dupExec.setSqlText("SELECT a.phone, b.phone FROM dwd.customer_orders a JOIN dwd.secret_notes b ON a.id = b.id");
        dupExec.setRowCount(1L);
        when(executionRepo.findById(execId)).thenReturn(Optional.of(dupExec));
        when(queryGateway.execute(dupExec.getSqlText(), sourceId)).thenReturn(
            Map.of(
                "headers",
                List.of("phone", "phone_1"),
                "rows",
                List.of(Map.of("phone", "13812345678", "phone_1", "13999998888"))
            )
        );

        ApiResponse<ResultSet> dupResp = resource.saveResult(execId, new ExploreExecResource.SaveResultRequest(7), "D01");
        assertThat(dupResp.getStatus()).isEqualTo(200);
        assertThat(dupResp.getData().getPreviewColumns())
            .contains("138****5678")
            .contains("139****8888")
            .doesNotContain("13812345678")
            .doesNotContain("13999998888");

        // 3) Opaque expression over masked column (COALESCE(phone, '')) -> fail-closed
        QueryExecution opaqueExec = new QueryExecution();
        opaqueExec.setId(execId);
        opaqueExec.setCreatedBy("analyst1");
        opaqueExec.setDatasetId(publicOrders.getId());
        opaqueExec.setDatasource(sourceId.toString());
        opaqueExec.setSqlText("SELECT COALESCE(phone, '') AS safe_phone FROM dwd.customer_orders");
        opaqueExec.setRowCount(1L);
        when(executionRepo.findById(execId)).thenReturn(Optional.of(opaqueExec));

        ApiResponse<ResultSet> opaqueResp = resource.saveResult(execId, new ExploreExecResource.SaveResultRequest(7), "D01");
        assertThat(opaqueResp.getStatus()).isEqualTo(-1);
        assertThat(opaqueResp.getMessage()).contains("脱敏列");
    }

    @Test
    void saveResultRewritesBothJoinedTablesWithRowFiltersWithoutLosingInnerProjections() {
        UUID execId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        CatalogDataset publicOrders = dataset(sourceId);
        CatalogDataset secretNotes = new CatalogDataset();
        secretNotes.setId(UUID.randomUUID());
        secretNotes.setName("secret_notes");
        secretNotes.setSourceId(sourceId);
        secretNotes.setHiveDatabase("dwd");
        secretNotes.setHiveTable("secret_notes");
        secretNotes.setOwnerDept("D01");
        secretNotes.setClassification("INTERNAL");
        secretNotes.setEnabled(true);

        CatalogRowFilterRule orderRule = new CatalogRowFilterRule();
        orderRule.setDataset(publicOrders);
        orderRule.setRoles("ROLE_INTERNAL");
        orderRule.setExpression("region = 'EAST'");

        CatalogRowFilterRule noteRule = new CatalogRowFilterRule();
        noteRule.setDataset(secretNotes);
        noteRule.setRoles("ROLE_INTERNAL");
        noteRule.setExpression("clearance = 'LOW'");

        CatalogRowFilterRuleRepository rowFilterRepo = mock(CatalogRowFilterRuleRepository.class);
        when(rowFilterRepo.findByDataset(publicOrders)).thenReturn(List.of(orderRule));
        when(rowFilterRepo.findByDataset(secretNotes)).thenReturn(List.of(noteRule));
        DatasetSecurityMetadataResolver metadataResolver = mock(DatasetSecurityMetadataResolver.class);
        DatasetSqlBuilder sqlBuilder = new DatasetSqlBuilder(accessChecker, metadataResolver);
        SecuritySqlRewriter rewriter = new SecuritySqlRewriter(accessChecker, metadataResolver, sqlBuilder);
        CatalogMaskingService maskingService = new CatalogMaskingService(maskingRuleRepo);
        DatasetRowColumnPolicyEvaluator rowEvaluator = new DatasetRowColumnPolicyEvaluator(
            rowFilterRepo,
            maskingRuleRepo,
            rewriter,
            maskingService,
            metadataResolver,
            sqlBuilder,
            accessChecker
        );
        ExploreExecResource exportResource = new ExploreExecResource(
            queryGateway,
            auditService,
            datasetRepo,
            accessChecker,
            approvalService,
            executionRepo,
            resultSetRepo,
            maskingRuleRepo,
            new ObjectMapper(),
            rowEvaluator
        );

        QueryExecution exec = new QueryExecution();
        exec.setId(execId);
        exec.setCreatedBy("analyst1");
        exec.setDatasetId(publicOrders.getId());
        exec.setDatasource(sourceId.toString());
        exec.setSqlText("SELECT a.id, a.phone, b.secret_note FROM dwd.customer_orders a JOIN dwd.secret_notes b ON a.id = b.id");
        exec.setRowCount(1L);

        when(executionRepo.findById(execId)).thenReturn(Optional.of(exec));
        when(datasetRepo.findById(publicOrders.getId())).thenReturn(Optional.of(publicOrders));
        when(datasetRepo.findFirstBySourceIdAndHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(sourceId, "dwd", "customer_orders"))
            .thenReturn(Optional.of(publicOrders));
        when(datasetRepo.findFirstBySourceIdAndHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(sourceId, "dwd", "secret_notes"))
            .thenReturn(Optional.of(secretNotes));
        when(accessChecker.canRead(publicOrders)).thenReturn(true);
        when(accessChecker.departmentAllowed(publicOrders, "D01")).thenReturn(true);
        when(accessChecker.canPerform(publicOrders, AssetAction.EXPORT)).thenReturn(true);
        when(accessChecker.canRead(secretNotes)).thenReturn(true);
        when(accessChecker.departmentAllowed(secretNotes, "D01")).thenReturn(true);
        when(accessChecker.canPerform(secretNotes, AssetAction.EXPORT)).thenReturn(true);
        when(queryGateway.execute(any(String.class), eq(sourceId))).thenReturn(
            Map.of(
                "headers",
                List.of("id", "phone", "secret_note"),
                "rows",
                List.of(Map.of("id", 1, "phone", "13812345678", "secret_note", "OK"))
            )
        );
        when(resultSetRepo.save(any(ResultSet.class))).thenAnswer(inv -> {
            ResultSet rs = inv.getArgument(0);
            if (rs.getId() == null) {
                rs.setId(UUID.randomUUID());
            }
            return rs;
        });

        ApiResponse<ResultSet> resp = exportResource.saveResult(execId, new ExploreExecResource.SaveResultRequest(7), "D01");
        assertThat(resp.getStatus()).isEqualTo(200);
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(queryGateway).execute(sqlCaptor.capture(), eq(sourceId));
        String rewritten = sqlCaptor.getValue();
        assertThat(rewritten).contains("FROM (SELECT * FROM dwd.customer_orders WHERE (region = 'EAST'))");
        assertThat(rewritten).contains("JOIN (SELECT * FROM dwd.secret_notes WHERE (clearance = 'LOW'))");
    }

    private CatalogDataset dataset(UUID sourceId) {
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(UUID.randomUUID());
        dataset.setName("customer_orders");
        dataset.setSourceId(sourceId);
        dataset.setHiveDatabase("dwd");
        dataset.setHiveTable("customer_orders");
        dataset.setOwnerDept("D01");
        dataset.setClassification("INTERNAL");
        dataset.setEnabled(true);
        return dataset;
    }
}
