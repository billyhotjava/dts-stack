package com.yuzhi.dts.platform.service.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.governance.GovQualityFailingRow;
import com.yuzhi.dts.platform.domain.governance.GovQualityRun;
import com.yuzhi.dts.platform.domain.governance.GovRule;
import com.yuzhi.dts.platform.domain.governance.GovRuleBinding;
import com.yuzhi.dts.platform.domain.governance.GovRuleVersion;
import com.yuzhi.dts.platform.domain.governance.StdCodeDirectory;
import com.yuzhi.dts.platform.domain.governance.StdCodeValue;
import com.yuzhi.dts.platform.domain.modeling.DataStandard;
import com.yuzhi.dts.platform.domain.modeling.DataStandardStatus;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.governance.GovQualityFailingRowRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleBindingRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleVersionRepository;
import com.yuzhi.dts.platform.repository.governance.StdCodeDirectoryRepository;
import com.yuzhi.dts.platform.repository.governance.StdCodeValueRepository;
import com.yuzhi.dts.platform.repository.modeling.DataStandardRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.governance.dto.QualityRuleDto;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.OrganizationVisibilityService;
import com.yuzhi.dts.platform.service.security.dto.StatementExecutionResult;
import com.yuzhi.dts.platform.service.sql.JdbcSqlExecutor;
import com.yuzhi.dts.platform.service.sql.SqlValidationService;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

class QualityRuleStandardSyncServiceTest {

    private static final UUID STD_ID = UUID.fromString("11000000-0000-0000-0000-000000000001");
    private static final UUID DATASET_ID = UUID.fromString("22000000-0000-0000-0000-000000000002");
    private static final UUID SOURCE_ID = UUID.fromString("33000000-0000-0000-0000-000000000003");

    private DataStandardRepository standardRepo;
    private CatalogDatasetRepository datasetRepo;
    private GovRuleRepository ruleRepo;
    private GovRuleVersionRepository versionRepo;
    private GovRuleBindingRepository bindingRepo;
    private StdCodeDirectoryRepository codeDirectoryRepo;
    private StdCodeValueRepository codeValueRepo;
    private ObjectMapper objectMapper;
    private QualityRuleStandardSyncService syncService;

    @BeforeEach
    void setUp() {
        standardRepo = mock(DataStandardRepository.class);
        datasetRepo = mock(CatalogDatasetRepository.class);
        ruleRepo = mock(GovRuleRepository.class);
        versionRepo = mock(GovRuleVersionRepository.class);
        bindingRepo = mock(GovRuleBindingRepository.class);
        codeDirectoryRepo = mock(StdCodeDirectoryRepository.class);
        codeValueRepo = mock(StdCodeValueRepository.class);
        objectMapper = new ObjectMapper();
        syncService = new QualityRuleStandardSyncService(
            standardRepo,
            datasetRepo,
            ruleRepo,
            versionRepo,
            bindingRepo,
            objectMapper,
            codeDirectoryRepo,
            codeValueRepo
        );

        when(ruleRepo.save(any(GovRule.class))).thenAnswer(inv -> {
            GovRule r = inv.getArgument(0);
            if (r.getId() == null) r.setId(UUID.randomUUID());
            return r;
        });
        when(versionRepo.save(any(GovRuleVersion.class))).thenAnswer(inv -> {
            GovRuleVersion v = inv.getArgument(0);
            if (v.getId() == null) v.setId(UUID.randomUUID());
            return v;
        });
        when(bindingRepo.save(any(GovRuleBinding.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    @DisplayName("S7/T01: 非空标准生成违规明细 SQL，通过作用域校验；0违规行->PASSED，N违规行->FAILED")
    void generatedNonNullRuleReturnsViolationRowsAndWorksWithExecutor() throws Exception {
        DataStandard std = standard("STD_ORDER_NO", "订单号", false, null, "v1", DataStandardStatus.ACTIVE);
        CatalogDataset dataset = dataset("public", "ods_orders");
        when(standardRepo.findById(STD_ID)).thenReturn(Optional.of(std));
        when(datasetRepo.findById(DATASET_ID)).thenReturn(Optional.of(dataset));

        QualityRuleDto created = syncService.generateFromStandard(STD_ID, DATASET_ID, "order_no", true, true, "alice", "admin");
        assertThat(created.getLatestVersion()).isNotNull();
        String sql = QualityRuleStatements.resolve(created.getLatestVersion().getDefinition()).get("sql");

        assertThat(sql).doesNotContainIgnoringCase("count(*)");
        assertThat(sql).doesNotContainIgnoringCase("coalesce");
        assertThat(sql).doesNotContainIgnoringCase("LIMIT ");
        assertThat(sql).contains("\"order_no\" IS NULL");
        assertThat(sql).contains("TRIM(CAST(\"order_no\" AS TEXT)) = ''");
        assertThat(QualitySqlScopeValidator.checkScope(sql, "public", "ods_orders", "POSTGRESQL").allowed()).isTrue();

        // 1) All-compliant sample -> 0 rows -> PASSED (failingRowCount = 0)
        QualityDatasetStatementExecutor.Execution compliantExec = executeSql(dataset, sql, 10L, 0L, List.of());
        assertThat(compliantExec.rowsTotal()).isEqualTo(10);
        assertThat(compliantExec.failingRowCount()).isZero();
        assertThat(compliantExec.outcome().qualityOutcome()).isEqualTo("PASSED");
        assertThat(compliantExec.results()).singleElement().satisfies(r ->
            assertThat(r.status()).isEqualTo(StatementExecutionResult.Status.SUCCEEDED)
        );

        // 2) Partially violating sample -> 3 rows -> FAILED / VIOLATION (failingRowCount = 3)
        QualityDatasetStatementExecutor.Execution violatingExec = executeSql(dataset, sql, 10L, 3L, List.of("", "   ", ""));
        assertThat(violatingExec.rowsTotal()).isEqualTo(10);
        assertThat(violatingExec.failingRowCount()).isEqualTo(3);
        assertThat(violatingExec.outcome().qualityOutcome()).isEqualTo("VIOLATION");
        assertThat(violatingExec.results()).singleElement().satisfies(r -> {
            assertThat(r.status()).isEqualTo(StatementExecutionResult.Status.FAILED);
            assertThat(r.errorCode()).isEqualTo("QUALITY_VIOLATION");
        });
    }

    @Test
    @DisplayName("S7/T01: 码表标准内联有效码值生成 NOT IN 规则（无跨表子查询），通过作用域校验并拒绝空码表")
    void generatedCodeSetRuleInlinesDictionaryValuesAndValidatesScope() {
        DataStandard std = standard("STD_STATUS", "状态码", true, "ORDER_STATUS", "v1", DataStandardStatus.ACTIVE);
        CatalogDataset dataset = dataset("public", "ods_orders");
        when(standardRepo.findById(STD_ID)).thenReturn(Optional.of(std));
        when(datasetRepo.findById(DATASET_ID)).thenReturn(Optional.of(dataset));

        StdCodeDirectory dir = new StdCodeDirectory();
        dir.setCodeTypeId("ct-status");
        dir.setCodeTypeCode("ORDER_STATUS");
        when(codeDirectoryRepo.findByCodeTypeCodeIgnoreCase("ORDER_STATUS")).thenReturn(Optional.of(dir));
        when(codeValueRepo.findByCodeTypeIdOrderBySortNumAscCodeValueAsc("ct-status"))
            .thenReturn(List.of(codeValue("ct-status", "OPEN"), codeValue("ct-status", "CLOSED")));

        QualityRuleDto created = syncService.generateFromStandard(STD_ID, DATASET_ID, "status", true, true, "alice", "admin");
        String sql = QualityRuleStatements.resolve(created.getLatestVersion().getDefinition()).get("sql");

        assertThat(sql).doesNotContain("std_code_value");
        assertThat(sql).contains("NOT IN ('OPEN', 'CLOSED')");
        assertThat(QualitySqlScopeValidator.checkScope(sql, "public", "ods_orders", "POSTGRESQL").allowed()).isTrue();

        // Missing/empty code set must fail generation cleanly instead of producing broken SQL
        DataStandard badStd = standard("STD_BAD", "缺失码表", true, "MISSING_CODE_SET", "v1", DataStandardStatus.ACTIVE);
        UUID badStdId = UUID.randomUUID();
        badStd.setId(badStdId);
        when(standardRepo.findById(badStdId)).thenReturn(Optional.of(badStd));
        when(codeDirectoryRepo.findByCodeTypeCodeIgnoreCase("MISSING_CODE_SET")).thenReturn(Optional.empty());
        when(codeDirectoryRepo.findById("MISSING_CODE_SET")).thenReturn(Optional.empty());
        when(codeValueRepo.findByCodeTypeIdOrderBySortNumAscCodeValueAsc("MISSING_CODE_SET")).thenReturn(List.of());

        assertThatThrownBy(() -> syncService.generateFromStandard(badStdId, DATASET_ID, "status", true, true, "alice", "admin"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST)
            );
    }

    @Test
    @DisplayName("S7/T01: 标准变更同步更新规则 SQL 并归档旧版本；标准停用后自动停用规则并拒绝从停用标准新建规则")
    void standardChangeSyncsSqlArchivesPreviousVersionAndDisablesOnStandardRetirement() {
        DataStandard std = standard("STD_STATUS", "状态码", false, null, "v1", DataStandardStatus.ACTIVE);
        CatalogDataset dataset = dataset("public", "ods_orders");
        when(standardRepo.findById(STD_ID)).thenReturn(Optional.of(std));
        when(datasetRepo.findById(DATASET_ID)).thenReturn(Optional.of(dataset));

        GovRule rule = new GovRule();
        rule.setId(UUID.randomUUID());
        rule.setCode("STD-ORDER-001");
        rule.setName("标准校验：状态码 (status)");
        rule.setDatasetId(DATASET_ID);
        rule.setEnabled(Boolean.TRUE);
        rule.setSourceStandardId(STD_ID);
        rule.setSourceStandardVersion("v1");
        rule.setAutoSyncStandard(Boolean.TRUE);

        GovRuleVersion v1 = new GovRuleVersion();
        v1.setId(UUID.randomUUID());
        v1.setRule(rule);
        v1.setVersion(1);
        v1.setStatus("PUBLISHED");
        v1.setDefinition("{\"sql\":\"SELECT \\\"status\\\" FROM \\\"public\\\".\\\"ods_orders\\\" WHERE \\\"status\\\" IS NULL\",\"column\":\"status\"}");
        rule.setLatestVersion(v1);

        GovRuleBinding b1 = new GovRuleBinding();
        b1.setRuleVersion(v1);
        b1.setDatasetId(DATASET_ID);
        b1.setFieldRefs("status");

        when(ruleRepo.findAll()).thenReturn(List.of(rule));
        when(bindingRepo.findByRuleVersionId(v1.getId())).thenReturn(List.of(b1));
        when(versionRepo.findByRuleIdOrderByVersionDesc(rule.getId())).thenReturn(List.of(v1));

        // 1) Update standard to v2 with codeSet
        std.setCurrentVersion("v2");
        std.setCodeSet("ORDER_STATUS");
        StdCodeDirectory dir = new StdCodeDirectory();
        dir.setCodeTypeId("ct-status");
        dir.setCodeTypeCode("ORDER_STATUS");
        when(codeDirectoryRepo.findByCodeTypeCodeIgnoreCase("ORDER_STATUS")).thenReturn(Optional.of(dir));
        when(codeValueRepo.findByCodeTypeIdOrderBySortNumAscCodeValueAsc("ct-status"))
            .thenReturn(List.of(codeValue("ct-status", "NEW"), codeValue("ct-status", "DONE")));

        Map<String, Object> syncRes = syncService.syncDriftedStandards(null, false, "tester");
        assertThat(syncRes.get("updated")).isEqualTo(1);
        assertThat(v1.getStatus()).isEqualTo("ARCHIVED");
        assertThat(rule.getSourceStandardVersion()).isEqualTo("v2");
        assertThat(rule.getLatestVersion().getVersion()).isEqualTo(2);
        assertThat(rule.getLatestVersion().getStatus()).isEqualTo("PUBLISHED");
        String v2Sql = QualityRuleStatements.resolve(rule.getLatestVersion().getDefinition()).get("sql");
        assertThat(v2Sql).contains("NOT IN ('NEW', 'DONE')");
        assertThat(QualitySqlScopeValidator.checkScope(v2Sql, "public", "ods_orders", "POSTGRESQL").allowed()).isTrue();

        // 2) Retire standard -> drift detects retirement, sync disables rule and archives v2
        GovRuleVersion v2 = rule.getLatestVersion();
        when(versionRepo.findByRuleIdOrderByVersionDesc(rule.getId())).thenReturn(List.of(v2, v1));
        std.setStatus(DataStandardStatus.RETIRED);

        List<Map<String, Object>> drift = syncService.listStandardDrift();
        assertThat(drift).singleElement().satisfies(item -> {
            assertThat(item.get("drifted")).isEqualTo(true);
            assertThat(item.get("standardStatus")).isEqualTo("RETIRED");
        });

        Map<String, Object> retireSync = syncService.syncDriftedStandards(null, false, "tester");
        assertThat(retireSync.get("disabled")).isEqualTo(1);
        assertThat(rule.getEnabled()).isFalse();
        assertThat(v2.getStatus()).isEqualTo("ARCHIVED");

        // 3) Generating from retired standard must be rejected
        assertThatThrownBy(() -> syncService.generateFromStandard(STD_ID, DATASET_ID, "status", true, true, "alice", "admin"))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST)
            );
    }

    @Test
    @DisplayName("GAP-17/GAP-39: 遗留 STANDARD_DERIVED 规则尾随 LIMIT 1000 被识别为漂移并自动刷新，自定义规则不受影响")
    void legacyStandardDerivedLimitRuleIsDetectedAsDriftedAndRefreshedWithoutBreakingCustomRules() {
        DataStandard std = standard("STD_ORDER_NO", "订单号", false, null, "v1", DataStandardStatus.ACTIVE);
        CatalogDataset dataset = dataset("public", "ods_orders");
        when(standardRepo.findById(STD_ID)).thenReturn(Optional.of(std));
        when(datasetRepo.findById(DATASET_ID)).thenReturn(Optional.of(dataset));

        GovRule legacyRule = new GovRule();
        legacyRule.setId(UUID.randomUUID());
        legacyRule.setCode("STD-ORDER-LEGACY");
        legacyRule.setName("标准校验：订单号 (order_no)");
        legacyRule.setType("STANDARD_DERIVED");
        legacyRule.setDatasetId(DATASET_ID);
        legacyRule.setEnabled(Boolean.TRUE);
        legacyRule.setSourceStandardId(STD_ID);
        legacyRule.setSourceStandardVersion("v1");
        legacyRule.setAutoSyncStandard(Boolean.TRUE);

        GovRuleVersion legacyV1 = new GovRuleVersion();
        legacyV1.setId(UUID.randomUUID());
        legacyV1.setRule(legacyRule);
        legacyV1.setVersion(1);
        legacyV1.setStatus("PUBLISHED");
        legacyV1.setDefinition(
            "{\"sql\":\"SELECT \\\"order_no\\\" AS actual_value FROM \\\"public\\\".\\\"ods_orders\\\" WHERE \\\"order_no\\\" IS NULL LIMIT 1000\",\"column\":\"order_no\"}"
        );
        legacyRule.setLatestVersion(legacyV1);

        GovRuleBinding legacyBinding = new GovRuleBinding();
        legacyBinding.setRuleVersion(legacyV1);
        legacyBinding.setDatasetId(DATASET_ID);
        legacyBinding.setFieldRefs("order_no");

        GovRule customRule = new GovRule();
        customRule.setId(UUID.randomUUID());
        customRule.setCode("CUSTOM-ORDER-001");
        customRule.setName("自定义规则");
        customRule.setType("CUSTOM");
        customRule.setDatasetId(DATASET_ID);
        customRule.setEnabled(Boolean.TRUE);
        customRule.setSourceStandardId(STD_ID);
        customRule.setSourceStandardVersion("v1");
        customRule.setAutoSyncStandard(Boolean.TRUE);

        GovRuleVersion customV1 = new GovRuleVersion();
        customV1.setId(UUID.randomUUID());
        customV1.setRule(customRule);
        customV1.setVersion(1);
        customV1.setStatus("PUBLISHED");
        customV1.setDefinition(
            "{\"sql\":\"SELECT \\\"order_no\\\" FROM \\\"public\\\".\\\"ods_orders\\\" WHERE \\\"order_no\\\" IS NULL LIMIT 1000\",\"column\":\"order_no\"}"
        );
        customRule.setLatestVersion(customV1);

        when(ruleRepo.findAll()).thenReturn(List.of(legacyRule, customRule));
        when(bindingRepo.findByRuleVersionId(legacyV1.getId())).thenReturn(List.of(legacyBinding));
        when(versionRepo.findByRuleIdOrderByVersionDesc(legacyRule.getId())).thenReturn(List.of(legacyV1));

        List<Map<String, Object>> driftBefore = syncService.listStandardDrift();
        assertThat(driftBefore).hasSize(2);
        assertThat(driftBefore.get(0).get("drifted")).isEqualTo(true);
        assertThat(driftBefore.get(0).get("legacyLimitDrifted")).isEqualTo(true);
        assertThat(driftBefore.get(1).get("drifted")).isEqualTo(false);
        assertThat(driftBefore.get(1).get("legacyLimitDrifted")).isEqualTo(false);

        Map<String, Object> syncRes = syncService.syncDriftedStandards(null, false, "scheduler");
        assertThat(syncRes.get("drifted")).isEqualTo(1);
        assertThat(syncRes.get("updated")).isEqualTo(1);
        assertThat(legacyV1.getStatus()).isEqualTo("ARCHIVED");
        assertThat(legacyRule.getLatestVersion().getVersion()).isEqualTo(2);
        String refreshedSql = QualityRuleStatements.resolve(legacyRule.getLatestVersion().getDefinition()).get("sql");
        assertThat(refreshedSql).doesNotContainIgnoringCase("LIMIT ");
        assertThat(customRule.getLatestVersion()).isSameAs(customV1);
        assertThat(customV1.getStatus()).isEqualTo("PUBLISHED");

        // Second drift check must be clean (idempotent)
        List<Map<String, Object>> driftAfter = syncService.listStandardDrift();
        assertThat(driftAfter).allSatisfy(item -> {
            assertThat(item.get("drifted")).isEqualTo(false);
            assertThat(item.get("legacyLimitDrifted")).isEqualTo(false);
        });
    }

    @Test
    @DisplayName("GAP-17: 标准生成 SQL 支持超过 1000 条违规的精确计数且样本采集仍限制在 1000 条以内")
    void generatedSqlCountsOverOneThousandViolationsAccurately() throws Exception {
        DataStandard std = standard("STD_ORDER_NO", "订单号", false, null, "v1", DataStandardStatus.ACTIVE);
        CatalogDataset dataset = dataset("public", "ods_orders");
        when(standardRepo.findById(STD_ID)).thenReturn(Optional.of(std));
        when(datasetRepo.findById(DATASET_ID)).thenReturn(Optional.of(dataset));

        QualityRuleDto created = syncService.generateFromStandard(STD_ID, DATASET_ID, "order_no", true, true, "alice", "admin");
        String sql = QualityRuleStatements.resolve(created.getLatestVersion().getDefinition()).get("sql");
        assertThat(sql).doesNotContainIgnoringCase("LIMIT ");

        QualityDatasetStatementExecutor.Execution exec = executeSql(dataset, sql, 5000L, 2500L, List.of("", ""));
        assertThat(exec.rowsTotal()).isEqualTo(5000);
        assertThat(exec.failingRowCount()).isEqualTo(2500);
        assertThat(exec.outcome().qualityOutcome()).isEqualTo("VIOLATION");
        assertThat(exec.outcome().statisticsStatus()).isEqualTo("EXACT");
        assertThat(exec.outcome().violationOccurrences()).isEqualTo(2500L);
    }

    @Test
    @DisplayName("T042: 同版本标准属性/码值变更通过 SQL 差异检测识别并同步，CUSTOM 规则不受影响")
    void sameVersionStandardPropertyOrCodeValueChangeIsDetectedAsDefinitionDriftedAndSyncedWithoutTouchingCustomRules() {
        DataStandard std = standard("STD_STATUS", "状态码", false, "ORDER_STATUS", "v1", DataStandardStatus.ACTIVE);
        CatalogDataset dataset = dataset("public", "ods_orders");
        when(standardRepo.findById(STD_ID)).thenReturn(Optional.of(std));
        when(datasetRepo.findById(DATASET_ID)).thenReturn(Optional.of(dataset));

        StdCodeDirectory dir = new StdCodeDirectory();
        dir.setCodeTypeId("ct-status");
        dir.setCodeTypeCode("ORDER_STATUS");
        when(codeDirectoryRepo.findByCodeTypeCodeIgnoreCase("ORDER_STATUS")).thenReturn(Optional.of(dir));
        when(codeValueRepo.findByCodeTypeIdOrderBySortNumAscCodeValueAsc("ct-status"))
            .thenReturn(List.of(codeValue("ct-status", "OPEN"), codeValue("ct-status", "CLOSED")));

        String initialSql = syncService.buildStandardCheckSql(std, "\"public\".\"ods_orders\"", "status");
        GovRule stdRule = new GovRule();
        stdRule.setId(UUID.randomUUID());
        stdRule.setCode("STD-ORDER-001");
        stdRule.setName("标准校验：状态码 (status)");
        stdRule.setType("STANDARD_DERIVED");
        stdRule.setDatasetId(DATASET_ID);
        stdRule.setEnabled(Boolean.TRUE);
        stdRule.setSourceStandardId(STD_ID);
        stdRule.setSourceStandardVersion("v1");
        stdRule.setAutoSyncStandard(Boolean.TRUE);

        GovRuleVersion stdV1 = new GovRuleVersion();
        stdV1.setId(UUID.randomUUID());
        stdV1.setRule(stdRule);
        stdV1.setVersion(1);
        stdV1.setStatus("PUBLISHED");
        stdV1.setDefinition(
            "{\"sql\":\"" + initialSql.replace("\"", "\\\"") + ";  \",\"column\":\"status\"}"
        );
        stdRule.setLatestVersion(stdV1);
        GovRuleBinding stdBinding = new GovRuleBinding();
        stdBinding.setRuleVersion(stdV1);
        stdBinding.setDatasetId(DATASET_ID);
        stdBinding.setFieldRefs("status");

        GovRule customRule = new GovRule();
        customRule.setId(UUID.randomUUID());
        customRule.setCode("CUSTOM-ORDER-002");
        customRule.setName("自定义规则");
        customRule.setType("CUSTOM");
        customRule.setDatasetId(DATASET_ID);
        customRule.setEnabled(Boolean.TRUE);
        customRule.setSourceStandardId(STD_ID);
        customRule.setSourceStandardVersion("v1");
        customRule.setAutoSyncStandard(Boolean.TRUE);
        GovRuleVersion customV1 = new GovRuleVersion();
        customV1.setId(UUID.randomUUID());
        customV1.setRule(customRule);
        customV1.setVersion(1);
        customV1.setStatus("PUBLISHED");
        customV1.setDefinition("{\"sql\":\"SELECT status FROM public.ods_orders WHERE status = 'X'\",\"column\":\"status\"}");
        customRule.setLatestVersion(customV1);

        when(ruleRepo.findAll()).thenReturn(List.of(stdRule, customRule));
        when(bindingRepo.findByRuleVersionId(stdV1.getId())).thenReturn(List.of(stdBinding));
        when(versionRepo.findByRuleIdOrderByVersionDesc(stdRule.getId())).thenReturn(List.of(stdV1));

        // Before change: trailing semicolon/whitespace normalization matches -> no drift
        List<Map<String, Object>> driftClean = syncService.listStandardDrift();
        assertThat(driftClean).allSatisfy(item -> {
            assertThat(item.get("drifted")).isEqualTo(false);
            assertThat(item.get("definitionDrifted")).isEqualTo(false);
        });

        // Mutate standard nullable + code values WITHOUT bumping currentVersion ("v1" -> "v1")
        std.setNullable(Boolean.TRUE);
        when(codeValueRepo.findByCodeTypeIdOrderBySortNumAscCodeValueAsc("ct-status"))
            .thenReturn(List.of(codeValue("ct-status", "OPEN"), codeValue("ct-status", "CLOSED"), codeValue("ct-status", "CANCELLED")));

        List<Map<String, Object>> driftDetected = syncService.listStandardDrift();
        assertThat(driftDetected.get(0))
            .containsEntry("drifted", true)
            .containsEntry("definitionDrifted", true)
            .containsEntry("driftReason", "DEFINITION_CHANGED");
        assertThat(driftDetected.get(1))
            .containsEntry("drifted", false)
            .containsEntry("definitionDrifted", false);

        Map<String, Object> syncRes = syncService.syncDriftedStandards(null, false, "tester");
        assertThat(syncRes).containsEntry("drifted", 1).containsEntry("updated", 1);
        assertThat(stdV1.getStatus()).isEqualTo("ARCHIVED");
        assertThat(stdRule.getLatestVersion().getVersion()).isEqualTo(2);
        String v2Sql = QualityRuleStatements.resolve(stdRule.getLatestVersion().getDefinition()).get("sql");
        assertThat(v2Sql).contains("'CANCELLED'").doesNotContain("IS NULL OR TRIM");
        assertThat(customRule.getLatestVersion()).isSameAs(customV1);

        List<Map<String, Object>> driftAfter = syncService.listStandardDrift();
        assertThat(driftAfter).allSatisfy(item -> {
            assertThat(item.get("drifted")).isEqualTo(false);
            assertThat(item.get("definitionDrifted")).isEqualTo(false);
        });
    }

    @Test
    @DisplayName("T042: Inceptor 数据源生成反引号与 CAST(... AS STRING) SQL，并通过 Inceptor 作用域校验")
    void generatesAndSyncsInceptorBacktickAndStringCastWhenDatasetIsInceptor() {
        InfraDataSourceRepository infraRepo = mock(InfraDataSourceRepository.class);
        InfraDataSource inceptor = new InfraDataSource();
        inceptor.setId(SOURCE_ID);
        inceptor.setType("INCEPTOR");
        inceptor.setJdbcUrl("jdbc:hive2://inceptor:10000/default");
        when(infraRepo.findById(SOURCE_ID)).thenReturn(Optional.of(inceptor));

        QualityRuleStandardSyncService inceptorSync = new QualityRuleStandardSyncService(
            standardRepo,
            datasetRepo,
            ruleRepo,
            versionRepo,
            bindingRepo,
            objectMapper,
            codeDirectoryRepo,
            codeValueRepo,
            null,
            null,
            null,
            null,
            infraRepo,
            null,
            null
        );

        DataStandard std = standard("STD_ORDER_NO", "订单号", false, null, "v1", DataStandardStatus.ACTIVE);
        CatalogDataset dataset = dataset("default", "ods_orders");
        dataset.setType("INCEPTOR");
        when(standardRepo.findById(STD_ID)).thenReturn(Optional.of(std));
        when(datasetRepo.findById(DATASET_ID)).thenReturn(Optional.of(dataset));

        QualityRuleDto created = inceptorSync.generateFromStandard(
            STD_ID,
            DATASET_ID,
            "order_no",
            true,
            true,
            "alice",
            "admin",
            "D01"
        );
        assertThat(created.getExecutor()).isEqualTo("INCEPTOR");
        String sql = QualityRuleStatements.resolve(created.getLatestVersion().getDefinition()).get("sql");
        assertThat(sql)
            .contains("`default`.`ods_orders`")
            .contains("`order_no`")
            .contains("CAST(`order_no` AS STRING)")
            .doesNotContain("AS TEXT");
        assertThat(QualitySqlScopeValidator.checkScope(sql, "default", "ods_orders", "INCEPTOR").allowed()).isTrue();
    }

    @Test
    @DisplayName("T042: 校验 QualityDatasetReadGuard、部门隔离、Preflight 门禁及无上下文定时自动同步")
    void enforcesReadGuardDepartmentScopePreflightAndAllowsSchedulerWithoutSecurityContext() {
        QualityDatasetReadGuard readGuard = mock(QualityDatasetReadGuard.class);
        DefaultLakeDatasetGuard lakeGuard = mock(DefaultLakeDatasetGuard.class);
        QualityRulePreflightService preflight = mock(QualityRulePreflightService.class);
        QualityEffectiveDepartmentResolver deptResolver = mock(QualityEffectiveDepartmentResolver.class);
        InfraDataSourceRepository infraRepo = mock(InfraDataSourceRepository.class);
        AccessChecker accessChecker = mock(AccessChecker.class);
        OrganizationVisibilityService orgVis = mock(OrganizationVisibilityService.class);

        QualityRuleStandardSyncService guardedService = new QualityRuleStandardSyncService(
            standardRepo,
            datasetRepo,
            ruleRepo,
            versionRepo,
            bindingRepo,
            objectMapper,
            codeDirectoryRepo,
            codeValueRepo,
            readGuard,
            lakeGuard,
            preflight,
            deptResolver,
            infraRepo,
            accessChecker,
            orgVis
        );

        try {
            SecurityContextHolder
                .getContext()
                .setAuthentication(
                    new TestingAuthenticationToken("dept_owner", "n/a", AuthoritiesConstants.DEPT_DATA_OWNER)
                );

            DataStandard std = standard("STD_ORDER_NO", "订单号", false, null, "v1", DataStandardStatus.ACTIVE);
            CatalogDataset d01Dataset = dataset("public", "ods_orders");
            UUID d02DatasetId = UUID.fromString("22000000-0000-0000-0000-000000000099");
            CatalogDataset d02Dataset = dataset("public", "ods_secret");
            d02Dataset.setId(d02DatasetId);
            d02Dataset.setOwnerDept("D02");

            when(standardRepo.findById(STD_ID)).thenReturn(Optional.of(std));
            when(readGuard.requireReadable(DATASET_ID, "D01")).thenReturn(d01Dataset);
            when(deptResolver.resolve("D01")).thenReturn("D01");
            when(lakeGuard.currentDefaultLakeSourceId()).thenReturn(Optional.of(SOURCE_ID));
            when(lakeGuard.isDefaultLakeDataset(d01Dataset, SOURCE_ID)).thenReturn(true);
            when(lakeGuard.isDefaultLakeDataset(d02Dataset, SOURCE_ID)).thenReturn(true);
            when(datasetRepo.findById(DATASET_ID)).thenReturn(Optional.of(d01Dataset));
            when(datasetRepo.findById(d02DatasetId)).thenReturn(Optional.of(d02Dataset));
            when(accessChecker.canRead(d01Dataset)).thenReturn(true);
            when(accessChecker.canRead(d02Dataset)).thenReturn(true);
            when(accessChecker.departmentAllowed(d01Dataset, "D01")).thenReturn(true);
            when(accessChecker.departmentAllowed(d02Dataset, "D01")).thenReturn(false);

            InfraDataSource pgSource = new InfraDataSource();
            pgSource.setId(SOURCE_ID);
            pgSource.setJdbcUrl("jdbc:postgresql://pg:5432/lake");
            when(infraRepo.findById(SOURCE_ID)).thenReturn(Optional.of(pgSource));

            QualityRuleDto created = guardedService.generateFromStandard(
                STD_ID,
                DATASET_ID,
                "order_no",
                true,
                true,
                "alice",
                "dept_owner",
                "D01"
            );
            verify(readGuard).requireReadable(DATASET_ID, "D01");
            verify(preflight).requireValid(org.mockito.ArgumentMatchers.eq(DATASET_ID), any(), org.mockito.ArgumentMatchers.eq("D01"));
            assertThat(created.getOwnerDept()).isEqualTo("D01");

            GovRule d01Rule = new GovRule();
            d01Rule.setId(UUID.randomUUID());
            d01Rule.setCode("STD-D01");
            d01Rule.setType("STANDARD_DERIVED");
            d01Rule.setDatasetId(DATASET_ID);
            d01Rule.setOwnerDept("D01");
            d01Rule.setEnabled(Boolean.TRUE);
            d01Rule.setSourceStandardId(STD_ID);
            d01Rule.setSourceStandardVersion("v0");
            d01Rule.setAutoSyncStandard(Boolean.TRUE);
            GovRuleVersion d01V1 = new GovRuleVersion();
            d01V1.setId(UUID.randomUUID());
            d01V1.setVersion(1);
            d01V1.setStatus("PUBLISHED");
            d01V1.setDefinition("{\"sql\":\"SELECT 1\",\"column\":\"order_no\"}");
            d01Rule.setLatestVersion(d01V1);
            GovRuleBinding d01B1 = new GovRuleBinding();
            d01B1.setDatasetId(DATASET_ID);
            d01B1.setFieldRefs("order_no");

            GovRule d02Rule = new GovRule();
            d02Rule.setId(UUID.randomUUID());
            d02Rule.setCode("STD-D02");
            d02Rule.setType("STANDARD_DERIVED");
            d02Rule.setDatasetId(d02DatasetId);
            d02Rule.setOwnerDept("D02");
            d02Rule.setEnabled(Boolean.TRUE);
            d02Rule.setSourceStandardId(STD_ID);
            d02Rule.setSourceStandardVersion("v0");
            d02Rule.setAutoSyncStandard(Boolean.TRUE);

            when(ruleRepo.findAll()).thenReturn(List.of(d01Rule, d02Rule));
            when(bindingRepo.findByRuleVersionId(d01V1.getId())).thenReturn(List.of(d01B1));
            when(versionRepo.findByRuleIdOrderByVersionDesc(d01Rule.getId())).thenReturn(List.of(d01V1));

            // Department D01 sees only d01Rule
            List<Map<String, Object>> driftList = guardedService.listStandardDrift("D01");
            assertThat(driftList).singleElement().satisfies(item -> assertThat(item.get("ruleCode")).isEqualTo("STD-D01"));

            // Attempting to sync D02 rule as D01 dept_owner must fail with AccessDeniedException
            assertThatThrownBy(() -> guardedService.syncDriftedStandards(d02Rule.getId(), true, "dept_owner", "D01"))
                .isInstanceOf(AccessDeniedException.class);

            // Scheduled auto-sync runs with NO SecurityContext and succeeds without AccessDeniedException
            SecurityContextHolder.clearContext();
            guardedService.scheduledAutoSync();
            assertThat(d01Rule.getSourceStandardVersion()).isEqualTo("v1");
            assertThat(d01Rule.getLatestVersion().getVersion()).isEqualTo(2);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private QualityDatasetStatementExecutor.Execution executeSql(
        CatalogDataset dataset,
        String sql,
        long totalRows,
        long failingCount,
        List<String> sampleValues
    ) throws Exception {
        DefaultLakeDatasetGuard datasetGuard = mock(DefaultLakeDatasetGuard.class);
        InfraDataSourceRepository dataSourceRepository = mock(InfraDataSourceRepository.class);
        JdbcSqlExecutor jdbcSqlExecutor = mock(JdbcSqlExecutor.class);
        GovQualityFailingRowRepository failingRowRepository = mock(GovQualityFailingRowRepository.class);

        InfraDataSource source = new InfraDataSource();
        source.setId(SOURCE_ID);
        source.setName("lake");
        source.setType("POSTGRESQL");
        source.setStatus("ACTIVE");
        source.setJdbcUrl("jdbc:postgresql://pg:5432/biadmin");

        Connection conn = mock(Connection.class);
        Statement roStmt = mock(Statement.class);
        Statement totalStmt = mock(Statement.class);
        PreparedStatement failCountStmt = mock(PreparedStatement.class);
        PreparedStatement sampleStmt = mock(PreparedStatement.class);
        ResultSet totalRs = singleLongRs(totalRows);
        ResultSet failCountRs = singleLongRs(failingCount);
        ResultSet sampleRs = mock(ResultSet.class);

        when(datasetGuard.requireDefaultLakeDataset(DATASET_ID)).thenReturn(dataset);
        when(dataSourceRepository.findById(SOURCE_ID)).thenReturn(Optional.of(source));
        when(jdbcSqlExecutor.getConnection(source)).thenReturn(conn);
        when(conn.getAutoCommit()).thenReturn(true);
        when(conn.createStatement()).thenReturn(roStmt, totalStmt);
        when(totalStmt.executeQuery("SELECT count(*) FROM public.ods_orders")).thenReturn(totalRs);
        when(conn.prepareStatement("SELECT count(*) FROM (" + sql + ") quality_failures")).thenReturn(failCountStmt);
        when(failCountStmt.executeQuery()).thenReturn(failCountRs);
        when(conn.prepareStatement(sql)).thenReturn(sampleStmt);
        when(sampleStmt.executeQuery()).thenReturn(sampleRs);

        if (sampleValues.isEmpty()) {
            when(sampleRs.next()).thenReturn(false);
        } else {
            Boolean[] nextSeq = new Boolean[sampleValues.size()];
            for (int i = 0; i < sampleValues.size() - 1; i++) {
                nextSeq[i] = true;
            }
            nextSeq[sampleValues.size() - 1] = false;
            when(sampleRs.next()).thenReturn(true, nextSeq);
            when(sampleRs.getObject("id")).thenThrow(new java.sql.SQLException("no id"));
            when(sampleRs.getObject("fail_column")).thenReturn("order_no");
            when(sampleRs.getObject("actual_value")).thenReturn(sampleValues.get(0));
            when(sampleRs.getObject("fail_reason")).thenReturn("不符合数据标准校验规则");
        }

        GovRule rule = new GovRule();
        rule.setId(UUID.randomUUID());
        GovQualityRun run = new GovQualityRun();
        run.setId(UUID.randomUUID());
        run.setRule(rule);
        run.setDatasetId(DATASET_ID);

        QualityDatasetStatementExecutor executor = new QualityDatasetStatementExecutor(
            datasetGuard,
            dataSourceRepository,
            jdbcSqlExecutor,
            new SqlValidationService(),
            failingRowRepository,
            new GovernanceProperties()
        );
        QualityDatasetStatementExecutor.Execution result = executor.execute(run, Map.of("sql", sql));
        if (failingCount > 0 && !sampleValues.isEmpty()) {
            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<GovQualityFailingRow>> captor = ArgumentCaptor.forClass(List.class);
            verify(failingRowRepository).saveAll(captor.capture());
            assertThat(captor.getValue()).hasSize(sampleValues.size());
            assertThat(captor.getValue().get(0).getColumnName()).isEqualTo("order_no");
        }
        return result;
    }

    private static ResultSet singleLongRs(long value) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.next()).thenReturn(true, false);
        when(rs.getLong(1)).thenReturn(value);
        return rs;
    }

    private static DataStandard standard(
        String code,
        String name,
        Boolean nullable,
        String codeSet,
        String version,
        DataStandardStatus status
    ) {
        DataStandard std = new DataStandard();
        std.setId(STD_ID);
        std.setCode(code);
        std.setName(name);
        std.setNullable(nullable);
        std.setCodeSet(codeSet);
        std.setCurrentVersion(version);
        std.setStatus(status);
        std.setOwner("alice");
        return std;
    }

    private static CatalogDataset dataset(String db, String table) {
        CatalogDataset ds = new CatalogDataset();
        ds.setId(DATASET_ID);
        ds.setName(table);
        ds.setSourceId(SOURCE_ID);
        ds.setType("POSTGRESQL");
        ds.setHiveDatabase(db);
        ds.setHiveTable(table);
        ds.setOwnerDept("D01");
        ds.setClassification("INTERNAL");
        return ds;
    }

    private static StdCodeValue codeValue(String typeId, String val) {
        StdCodeValue v = new StdCodeValue();
        v.setCodeTypeId(typeId);
        v.setCodeValue(val);
        v.setCodeName(val);
        return v;
    }
}
