package com.yuzhi.dts.platform.service.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.governance.GovCleansingFunction;
import com.yuzhi.dts.platform.domain.governance.GovDataEditLog;
import com.yuzhi.dts.platform.domain.governance.GovQualityRun;
import com.yuzhi.dts.platform.domain.governance.GovRule;
import com.yuzhi.dts.platform.domain.governance.GovRuleBinding;
import com.yuzhi.dts.platform.domain.governance.GovRuleVersion;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.governance.GovCleansingFunctionRepository;
import com.yuzhi.dts.platform.repository.governance.GovDataEditLogRepository;
import com.yuzhi.dts.platform.repository.governance.GovQualityRunRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleBindingRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleVersionRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.governance.QualityRuleCleansingService.CleansingFunctionDto;
import com.yuzhi.dts.platform.service.governance.QualityRuleCleansingService.InvalidCleansingRequestException;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.sql.JdbcSqlExecutor;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class QualityRuleCleansingServiceTest {

    private static final UUID RUN_ID = UUID.fromString("10000000-0000-0000-0000-000000000033");
    private static final UUID DATASET_ID = UUID.fromString("20000000-0000-0000-0000-000000000033");
    private static final UUID SOURCE_ID = UUID.fromString("30000000-0000-0000-0000-000000000033");
    private static final UUID RULE_ID = UUID.fromString("40000000-0000-0000-0000-000000000033");
    private static final UUID VERSION_ID = UUID.fromString("50000000-0000-0000-0000-000000000033");
    private static final UUID EDIT_LOG_ID = UUID.fromString("60000000-0000-0000-0000-000000000033");

    @Mock
    private GovCleansingFunctionRepository functionRepository;

    @Mock
    private GovQualityRunRepository runRepository;

    @Mock
    private GovRuleVersionRepository ruleVersionRepository;

    @Mock
    private GovRuleBindingRepository ruleBindingRepository;

    @Mock
    private GovDataEditLogRepository editLogRepository;

    @Mock
    private CatalogDatasetRepository datasetRepository;

    @Mock
    private InfraDataSourceRepository dataSourceRepository;

    @Mock
    private QualityRunService qualityRunService;

    @Mock
    private AccessChecker accessChecker;

    @Mock
    private QualityEffectiveDepartmentResolver departmentResolver;

    @Mock
    private JdbcSqlExecutor jdbcSqlExecutor;

    @Mock
    private DataSource defaultDataSource;

    private GovernanceProperties governanceProperties;
    private QualityRuleCleansingService service;

    @BeforeEach
    void setUp() {
        governanceProperties = new GovernanceProperties();
        service = new QualityRuleCleansingService(
            functionRepository,
            runRepository,
            ruleVersionRepository,
            ruleBindingRepository,
            editLogRepository,
            datasetRepository,
            dataSourceRepository,
            qualityRunService,
            accessChecker,
            departmentResolver,
            jdbcSqlExecutor,
            defaultDataSource,
            governanceProperties,
            new ObjectMapper()
        );
    }

    @Test
    void listsEnabledCleansingFunctionsWithDerivedMetadataAndRequiredParams() {
        GovCleansingFunction trim = cleansingFn(
            "TRIM_SPACES",
            "首尾及多余空格",
            "regexp_replace(TRIM(BOTH FROM {{column}}), '\\s{2,}', ' ', 'g')",
            10
        );
        GovCleansingFunction fill = cleansingFn(
            "FILL_DEFAULT",
            "空值填充默认值",
            "COALESCE(NULLIF(TRIM({{column}}), ''), '{{default_value}}')",
            20
        );
        GovCleansingFunction enumMap = cleansingFn(
            "ENUM_MAP",
            "枚举值映射",
            "CASE WHEN {{column}} IN ({{aliases}}) THEN '{{target}}' ELSE {{column}} END",
            30
        );
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(trim, fill, enumMap));

        List<CleansingFunctionDto> functions = service.listCleansingFunctions();

        assertThat(functions).hasSize(3);
        assertThat(functions.get(0).code()).isEqualTo("TRIM_SPACES");
        assertThat(functions.get(0).category()).isEqualTo("WHITESPACE");
        assertThat(functions.get(0).requiredParams()).isEmpty();
        assertThat(functions.get(0).parameterless()).isTrue();

        assertThat(functions.get(1).code()).isEqualTo("FILL_DEFAULT");
        assertThat(functions.get(1).category()).isEqualTo("COMPLETENESS");
        assertThat(functions.get(1).requiredParams()).containsExactly("default_value");
        assertThat(functions.get(1).parameterless()).isFalse();

        assertThat(functions.get(2).code()).isEqualTo("ENUM_MAP");
        assertThat(functions.get(2).category()).isEqualTo("ENUM");
        assertThat(functions.get(2).requiredParams()).containsExactly("aliases", "target");
    }

    @Test
    void ruleMatchHitForTrimPreviewsSamplesAndExecutesTransactionallyWithAuditAndFlag() throws Exception {
        GovCleansingFunction trimFn = cleansingFn("TRIM", "去首尾空格", "TRIM({{column}})", 10);
        CatalogDataset dataset = odsDataset("public", "ods_customer", SOURCE_ID);
        GovQualityRun run = qualityRun(
            dataset,
            "TRIM_WHITESPACE",
            "{\"sql\":\"SELECT id FROM public.ods_customer WHERE customer_name != TRIM(customer_name)\",\"column\":\"customer_name\"}",
            "customer_name"
        );
        stubAuthorizedRun(run, dataset, "D01");
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(trimFn));

        InfraDataSource source = new InfraDataSource();
        source.setId(SOURCE_ID);
        source.setJdbcUrl("jdbc:postgresql://localhost:5432/lake");
        when(dataSourceRepository.findById(SOURCE_ID)).thenReturn(Optional.of(source));

        // Preview JDBC mocks
        Connection previewConn = mock(Connection.class);
        Statement countStmt = mock(Statement.class);
        ResultSet countRs = mock(ResultSet.class);
        Statement sampleStmt = mock(Statement.class);
        ResultSet sampleRs = mock(ResultSet.class);
        when(countRs.next()).thenReturn(true);
        when(countRs.getLong(1)).thenReturn(2L);
        when(countStmt.executeQuery(
            "SELECT count(*) FROM public.ods_customer WHERE (TRIM(customer_name) IS DISTINCT FROM customer_name)"
        )).thenReturn(countRs);

        when(sampleRs.next()).thenReturn(true, true, false);
        when(sampleRs.getObject("before_val")).thenReturn("  Alice  ", " Bob ");
        when(sampleRs.getObject("after_val")).thenReturn("Alice", "Bob");
        when(sampleStmt.executeQuery(
            "SELECT customer_name AS before_val, TRIM(customer_name) AS after_val FROM public.ods_customer "
                + "WHERE (TRIM(customer_name) IS DISTINCT FROM customer_name) LIMIT 10"
        )).thenReturn(sampleRs);
        when(previewConn.createStatement()).thenReturn(countStmt, sampleStmt);

        // Execute JDBC mocks
        Connection execConn = mock(Connection.class);
        Statement updateStmt = mock(Statement.class);
        when(execConn.createStatement()).thenReturn(updateStmt);
        // Copying 5 ODS rows must not count as cleansed rows; only the 2 corrected rows do.
        when(updateStmt.executeUpdate(anyString())).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            return sql.startsWith("INSERT ") ? 5 : sql.startsWith("UPDATE ") ? 2 : 0;
        });

        when(jdbcSqlExecutor.getConnection(source)).thenReturn(previewConn, execConn);
        when(editLogRepository.save(any(GovDataEditLog.class))).thenAnswer(inv -> {
            GovDataEditLog entry = inv.getArgument(0);
            entry.setId(EDIT_LOG_ID);
            return entry;
        });

        Map<String, Object> preview = service.preview(RUN_ID, Map.of("sampleLimit", 10), "alice", "D01");

        assertThat(preview).containsEntry("matched", true);
        assertThat(preview).containsEntry("status", "PREVIEWED");
        assertThat(preview).containsEntry("affectedRows", 2L);
        assertThat(preview).containsEntry("targetTable", "public.ods_customer");
        assertThat(preview).containsEntry("outputTable", "public.dwd_customer_cleansed");
        String checksum = (String) preview.get("previewChecksum");
        assertThat(checksum).hasSize(64);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> samples = (List<Map<String, Object>>) preview.get("samples");
        assertThat(samples).hasSize(2);
        assertThat(samples.get(0)).containsEntry("column", "customer_name").containsEntry("beforeVal", "  Alice  ").containsEntry("afterVal", "Alice");
        verify(previewConn).setReadOnly(true);

        Map<String, Object> executed = service.execute(
            RUN_ID,
            Map.of("previewChecksum", checksum),
            "alice",
            "D01"
        );

        assertThat(executed).containsEntry("matched", true);
        assertThat(executed).containsEntry("status", "EXECUTED");
        assertThat(executed).containsEntry("updatedRows", 2L);
        assertThat(executed).containsEntry("targetTable", "public.ods_customer");
        assertThat(executed).containsEntry("outputTable", "public.dwd_customer_cleansed");
        assertThat(executed).containsEntry("editLogId", EDIT_LOG_ID.toString());
        assertThat(executed).containsEntry("previewChecksum", checksum);
        assertThat(run.getCleansingApplied()).isTrue();

        verify(execConn).setAutoCommit(false);
        // The processing-layer copy is rebuilt from ODS and cleansed; ODS itself is never rewritten.
        InOrder sqlOrder = inOrder(updateStmt);
        sqlOrder.verify(updateStmt).executeUpdate("DROP TABLE IF EXISTS public.dwd_customer_cleansed");
        sqlOrder.verify(updateStmt).executeUpdate(
            "CREATE TABLE public.dwd_customer_cleansed (LIKE public.ods_customer)"
        );
        sqlOrder.verify(updateStmt).executeUpdate("INSERT INTO public.dwd_customer_cleansed SELECT * FROM public.ods_customer");
        sqlOrder.verify(updateStmt).executeUpdate(
            "UPDATE public.dwd_customer_cleansed SET customer_name = TRIM(customer_name) "
                + "WHERE (TRIM(customer_name) IS DISTINCT FROM customer_name)"
        );
        verify(updateStmt, never()).executeUpdate(startsWith("UPDATE public.ods_customer"));
        InOrder commitOrder = inOrder(runRepository, execConn);
        commitOrder.verify(runRepository).saveAndFlush(run);
        commitOrder.verify(execConn).commit();

        ArgumentCaptor<GovDataEditLog> logCaptor = ArgumentCaptor.forClass(GovDataEditLog.class);
        verify(editLogRepository).save(logCaptor.capture());
        GovDataEditLog savedLog = logCaptor.getValue();
        assertThat(savedLog.getTableName()).isEqualTo("public.dwd_customer_cleansed");
        assertThat(savedLog.getOldValue()).contains("\"sourceTable\":\"public.ods_customer\"");
        assertThat(savedLog.getRowId()).isEqualTo("RUN:" + RUN_ID);
        assertThat(savedLog.getColumnName()).isEqualTo("customer_name");
        assertThat(savedLog.getEditType()).isEqualTo("CLEANSING");
        assertThat(savedLog.getEditedBy()).isEqualTo("alice");
    }

    @Test
    void ruleMatchHitForNotNullWithDefaultParamEscapesSqlLiteralsAndUsesLocalPostgresFallback() throws Exception {
        GovCleansingFunction fillFn = cleansingFn(
            "FILL_DEFAULT",
            "空值填充默认值",
            "COALESCE(NULLIF(TRIM({{column}}), ''), '{{default_value}}')",
            100
        );
        CatalogDataset dataset = odsDataset("ods", "ods_orders", null);
        dataset.setType("postgresql");
        GovQualityRun run = qualityRun(
            dataset,
            "NOT_NULL",
            "{\"sql\":\"SELECT id FROM ods.ods_orders WHERE vendor_name IS NULL\",\"column\":\"vendor_name\"}",
            "vendor_name"
        );
        stubAuthorizedRun(run, dataset, "D01");
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(fillFn));

        Connection conn = mock(Connection.class);
        DatabaseMetaData meta = mock(DatabaseMetaData.class);
        Statement countStmt = mock(Statement.class);
        ResultSet countRs = mock(ResultSet.class);
        when(defaultDataSource.getConnection()).thenReturn(conn);
        when(conn.getMetaData()).thenReturn(meta);
        when(meta.getDatabaseProductName()).thenReturn("PostgreSQL");
        when(conn.createStatement()).thenReturn(countStmt);
        when(countRs.next()).thenReturn(true);
        when(countRs.getLong(1)).thenReturn(0L);
        String expectedExpr = "COALESCE(NULLIF(TRIM(vendor_name), ''), 'O''Brien')";
        when(countStmt.executeQuery(
            "SELECT count(*) FROM ods.ods_orders WHERE (" + expectedExpr + " IS DISTINCT FROM vendor_name)"
        )).thenReturn(countRs);

        Map<String, Object> preview = service.preview(
            RUN_ID,
            Map.of("params", Map.of("default_value", "O'Brien")),
            "alice",
            "D01"
        );

        assertThat(preview).containsEntry("matched", true);
        assertThat(preview).containsEntry("status", "PREVIEWED");
        assertThat(preview).containsEntry("affectedRows", 0L);
        verifyNoInteractions(jdbcSqlExecutor);
    }

    @Test
    void ruleWithNoMatchingCleansingModelReturnsNoMatchingModelWithZeroSqlUpdates() {
        GovCleansingFunction trimFn = cleansingFn("TRIM", "去首尾空格", "TRIM({{column}})", 10);
        CatalogDataset dataset = odsDataset("public", "ods_orders", SOURCE_ID);
        GovQualityRun run = qualityRun(
            dataset,
            "NUMERIC_RANGE",
            "{\"sql\":\"SELECT id FROM public.ods_orders WHERE amount < 0\",\"column\":\"amount\"}",
            "amount"
        );
        stubAuthorizedRun(run, dataset, "D01");
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(trimFn));

        Map<String, Object> preview = service.preview(RUN_ID, Map.of(), "alice", "D01");
        assertThat(preview).containsEntry("matched", false);
        assertThat(preview).containsEntry("status", "NO_MATCHING_MODEL");
        assertThat(preview).containsEntry("affectedRows", 0L);
        assertThat(preview.get("previewChecksum")).isNull();

        Map<String, Object> executed = service.execute(RUN_ID, Map.of(), "alice", "D01");
        assertThat(executed).containsEntry("matched", false);
        assertThat(executed).containsEntry("status", "NO_MATCHING_MODEL");
        assertThat(executed).containsEntry("updatedRows", 0L);
        assertThat(run.getCleansingApplied()).isNull();

        verifyNoInteractions(jdbcSqlExecutor, defaultDataSource, editLogRepository);
        verify(runRepository, never()).save(any());
    }

    @Test
    void rejectsUnauthorizedUserWithForbiddenAccessDenied() {
        CatalogDataset dataset = odsDataset("public", "ods_orders", SOURCE_ID);
        GovQualityRun run = qualityRun(dataset, "TRIM_WHITESPACE", "{\"column\":\"name\"}", "name");
        when(runRepository.findById(RUN_ID)).thenReturn(Optional.of(run));
        when(datasetRepository.findById(DATASET_ID)).thenReturn(Optional.of(dataset));
        when(accessChecker.canPerform(dataset, AssetAction.UPDATE)).thenReturn(false);

        assertThatThrownBy(() -> service.preview(RUN_ID, Map.of(), "bob", "D01"))
            .isInstanceOf(AccessDeniedException.class)
            .hasMessageContaining("UPDATE");

        verifyNoInteractions(jdbcSqlExecutor, editLogRepository);
    }

    @Test
    void rejectsDepartmentOutOfScopeWithForbiddenAccessDenied() {
        CatalogDataset dataset = odsDataset("public", "ods_orders", SOURCE_ID);
        dataset.setOwnerDept("D02");
        GovQualityRun run = qualityRun(dataset, "TRIM_WHITESPACE", "{\"column\":\"name\"}", "name");
        when(runRepository.findById(RUN_ID)).thenReturn(Optional.of(run));
        when(datasetRepository.findById(DATASET_ID)).thenReturn(Optional.of(dataset));
        when(accessChecker.canPerform(dataset, AssetAction.UPDATE)).thenReturn(true);
        when(departmentResolver.resolve("D01")).thenReturn("D01");
        when(accessChecker.departmentAllowed(dataset, "D01")).thenReturn(false);

        assertThatThrownBy(() -> service.execute(RUN_ID, Map.of(), "bob", "D01"))
            .isInstanceOf(AccessDeniedException.class)
            .hasMessageContaining("部门");

        verifyNoInteractions(jdbcSqlExecutor, editLogRepository);
    }

    @Test
    void rejectsNonOdsTableAndSystemSchemasWithBadRequest() {
        assertThat(InvalidCleansingRequestException.class.getAnnotation(ResponseStatus.class).value())
            .isEqualTo(HttpStatus.BAD_REQUEST);

        CatalogDataset dwdDataset = odsDataset("public", "dwd_orders", SOURCE_ID);
        GovQualityRun dwdRun = qualityRun(dwdDataset, "TRIM_WHITESPACE", "{\"column\":\"name\"}", "name");
        stubAuthorizedRun(dwdRun, dwdDataset, "D01");

        assertThatThrownBy(() -> service.preview(RUN_ID, Map.of(), "alice", "D01"))
            .isInstanceOf(InvalidCleansingRequestException.class)
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("ods_*");

        CatalogDataset sysDataset = odsDataset("pg_catalog", "ods_tables", SOURCE_ID);
        GovQualityRun sysRun = qualityRun(sysDataset, "TRIM_WHITESPACE", "{\"column\":\"name\"}", "name");
        stubAuthorizedRun(sysRun, sysDataset, "D01");

        assertThatThrownBy(() -> service.preview(RUN_ID, Map.of(), "alice", "D01"))
            .isInstanceOf(InvalidCleansingRequestException.class)
            .hasMessageContaining("系统 Schema");

        // The processing-layer name dwd_<name>_cleansed must still fit a PostgreSQL identifier.
        CatalogDataset longDataset = odsDataset("public", "ods_" + "x".repeat(55), SOURCE_ID);
        GovQualityRun longRun = qualityRun(longDataset, "TRIM_WHITESPACE", "{\"column\":\"name\"}", "name");
        stubAuthorizedRun(longRun, longDataset, "D01");

        assertThatThrownBy(() -> service.preview(RUN_ID, Map.of(), "alice", "D01"))
            .isInstanceOf(InvalidCleansingRequestException.class)
            .hasMessageContaining("加工层");

        verifyNoInteractions(jdbcSqlExecutor, defaultDataSource);
    }

    @Test
    void rejectsMissingRequiredPlaceholderParameterWithBadRequest() {
        GovCleansingFunction fillFn = cleansingFn(
            "FILL_DEFAULT",
            "空值填充默认值",
            "COALESCE(NULLIF(TRIM({{column}}), ''), '{{default_value}}')",
            100
        );
        CatalogDataset dataset = odsDataset("public", "ods_orders", SOURCE_ID);
        GovQualityRun run = qualityRun(dataset, "NOT_NULL", "{\"column\":\"vendor_name\"}", "vendor_name");
        stubAuthorizedRun(run, dataset, "D01");
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(fillFn));

        assertThatThrownBy(() ->
            service.preview(
                RUN_ID,
                Map.of("functionCodes", List.of("FILL_DEFAULT"), "targetColumns", List.of("vendor_name")),
                "alice",
                "D01"
            )
        )
            .isInstanceOf(InvalidCleansingRequestException.class)
            .hasMessageContaining("default_value");

        verifyNoInteractions(jdbcSqlExecutor);
    }

    @Test
    void rejectsMismatchedPreviewChecksumWithConflict409() {
        GovCleansingFunction trimFn = cleansingFn("TRIM", "去首尾空格", "TRIM({{column}})", 10);
        CatalogDataset dataset = odsDataset("public", "ods_orders", SOURCE_ID);
        GovQualityRun run = qualityRun(dataset, "TRIM_WHITESPACE", "{\"column\":\"vendor_name\"}", "vendor_name");
        stubAuthorizedRun(run, dataset, "D01");
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(trimFn));

        assertThatThrownBy(() ->
            service.execute(RUN_ID, Map.of("previewChecksum", "deadbeef0000"), "alice", "D01")
        )
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT)
            );

        verifyNoInteractions(jdbcSqlExecutor, editLogRepository);
        assertThat(run.getCleansingApplied()).isNull();
    }

    @Test
    void rejectsMissingOrBlankPreviewChecksumWithBadRequest() {
        GovCleansingFunction trimFn = cleansingFn("TRIM", "去首尾空格", "TRIM({{column}})", 10);
        CatalogDataset dataset = odsDataset("public", "ods_orders", SOURCE_ID);
        GovQualityRun run = qualityRun(dataset, "TRIM_WHITESPACE", "{\"column\":\"vendor_name\"}", "vendor_name");
        stubAuthorizedRun(run, dataset, "D01");
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(trimFn));

        assertThatThrownBy(() -> service.execute(RUN_ID, Map.of(), "alice", "D01"))
            .isInstanceOf(InvalidCleansingRequestException.class)
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("执行数据清洗前必须先完成只读预览并提交有效的 previewChecksum");

        assertThatThrownBy(() -> service.execute(RUN_ID, Map.of("previewChecksum", "   "), "alice", "D01"))
            .isInstanceOf(InvalidCleansingRequestException.class)
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("执行数据清洗前必须先完成只读预览并提交有效的 previewChecksum");

        verifyNoInteractions(jdbcSqlExecutor, editLogRepository);
        assertThat(run.getCleansingApplied()).isNull();
    }

    @Test
    void sqlExecutionFailureRollsBackAndNeverMarksCleansingApplied() throws Exception {
        GovCleansingFunction trimFn = cleansingFn("TRIM", "去首尾空格", "TRIM({{column}})", 10);
        CatalogDataset dataset = odsDataset("public", "ods_orders", SOURCE_ID);
        GovQualityRun run = qualityRun(dataset, "TRIM_WHITESPACE", "{\"column\":\"vendor_name\"}", "vendor_name");
        stubAuthorizedRun(run, dataset, "D01");
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(trimFn));

        InfraDataSource source = new InfraDataSource();
        source.setId(SOURCE_ID);
        source.setJdbcUrl("jdbc:postgresql://localhost:5432/lake");
        when(dataSourceRepository.findById(SOURCE_ID)).thenReturn(Optional.of(source));

        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        when(jdbcSqlExecutor.getConnection(source)).thenReturn(conn);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeUpdate(anyString())).thenThrow(new SQLException("permission denied for table ods_orders"));

        String validChecksum = service.matchCleansingPlan(
            RUN_ID,
            QualityRuleCleansingService.CleansingRequest.empty(),
            "D01"
        ).previewChecksum();

        assertThatThrownBy(() -> service.execute(RUN_ID, Map.of("previewChecksum", validChecksum), "alice", "D01"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("permission denied");

        verify(conn).rollback();
        verify(conn, never()).commit();
        verifyNoInteractions(editLogRepository);
        verify(runRepository, never()).saveAndFlush(any());
        assertThat(run.getCleansingApplied()).isNull();
    }

    @Test
    void failedPlatformLedgerWriteRollsBackExternalUpdatesBeforeCommit() throws Exception {
        governanceProperties.getQuality().setAutoCleanseEnabled(true);
        GovCleansingFunction trim = cleansingFn("TRIM", "去首尾空格", "TRIM({{column}})", 10);
        CatalogDataset dataset = odsDataset("public", "ods_orders", SOURCE_ID);
        GovQualityRun run = qualityRun(dataset, "TRIM_WHITESPACE", "{\"column\":\"vendor_name\"}", "vendor_name");
        stubAuthorizedRun(run, dataset, "D01");
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(trim));

        InfraDataSource source = new InfraDataSource();
        source.setId(SOURCE_ID);
        source.setJdbcUrl("jdbc:postgresql://localhost:5432/lake");
        when(dataSourceRepository.findById(SOURCE_ID)).thenReturn(Optional.of(source));
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        when(jdbcSqlExecutor.getConnection(source)).thenReturn(conn);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeUpdate(anyString())).thenReturn(2);
        when(runRepository.saveAndFlush(run)).thenThrow(new IllegalStateException("ledger unavailable"));

        assertThatThrownBy(() -> service.autoCleanseIfEligible(RUN_ID, "alice", "D01"))
            .hasMessage("ledger unavailable");
        verify(conn).rollback();
        verify(conn, never()).commit();
    }

    @Test
    void seededNormalizePunctuationExpressionWithSemicolonInsideQuotesPassesSafetyCheck() throws Exception {
        GovCleansingFunction punctFn = cleansingFn(
            "NORMALIZE_PUNCTUATION",
            "中文标点规范化",
            "translate({{column}}, '，；：！？“”‘’', ',;:!?\"\"''''' )",
            30
        );
        CatalogDataset dataset = odsDataset("public", "ods_notes", SOURCE_ID);
        GovQualityRun run = qualityRun(
            dataset,
            "FORMAT",
            "{\"cleansingFunctionCode\":\"NORMALIZE_PUNCTUATION\",\"column\":\"remark\"}",
            "remark"
        );
        stubAuthorizedRun(run, dataset, "D01");
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(punctFn));

        QualityRuleCleansingService.CleansingPlan plan = service.matchCleansingPlan(
            RUN_ID,
            QualityRuleCleansingService.CleansingRequest.empty(),
            "D01"
        );
        assertThat(plan.matched()).isTrue();
        assertThat(plan.matchSource()).isEqualTo("RULE_DEFINITION");
        assertThat(plan.previewChecksum()).hasSize(64);
    }

    @Test
    void autoTriggerRespectsDisabledFlagMatchingRuleAndNoMatchRule() throws Exception {
        // 1. Disabled feature flag -> DISABLED with zero DB/JDBC interactions
        governanceProperties.getQuality().setAutoCleanseEnabled(false);
        Map<String, Object> disabled = service.autoCleanseIfEligible(RUN_ID, "alice", "D01");
        assertThat(disabled).containsEntry("matched", false).containsEntry("status", "DISABLED");
        verifyNoInteractions(runRepository, jdbcSqlExecutor, editLogRepository);

        // 2. Enabled + matching parameterless rule -> executes cleanly
        governanceProperties.getQuality().setAutoCleanseEnabled(true);
        GovCleansingFunction trimSpaces = cleansingFn(
            "TRIM_SPACES",
            "首尾及多余空格",
            "regexp_replace(TRIM(BOTH FROM {{column}}), '\\s{2,}', ' ', 'g')",
            70
        );
        GovCleansingFunction fillDefault = cleansingFn(
            "FILL_DEFAULT",
            "空值填充默认值",
            "COALESCE(NULLIF(TRIM({{column}}), ''), '{{default_value}}')",
            100
        );
        CatalogDataset dataset = odsDataset("public", "ods_orders", SOURCE_ID);
        GovQualityRun matchingRun = qualityRun(
            dataset,
            "WHITESPACE",
            "{\"column\":\"customer_name\"}",
            "customer_name"
        );
        stubAuthorizedRun(matchingRun, dataset, "D01");
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(trimSpaces, fillDefault));

        InfraDataSource source = new InfraDataSource();
        source.setId(SOURCE_ID);
        source.setJdbcUrl("jdbc:postgresql://localhost:5432/lake");
        when(dataSourceRepository.findById(SOURCE_ID)).thenReturn(Optional.of(source));
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        when(jdbcSqlExecutor.getConnection(source)).thenReturn(conn);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeUpdate(anyString())).thenReturn(4);
        when(editLogRepository.save(any(GovDataEditLog.class))).thenAnswer(inv -> {
            GovDataEditLog entry = inv.getArgument(0);
            entry.setId(EDIT_LOG_ID);
            return entry;
        });

        Map<String, Object> autoExecuted = service.autoCleanseIfEligible(RUN_ID, "alice", "D01");
        assertThat(autoExecuted).containsEntry("matched", true);
        assertThat(autoExecuted).containsEntry("status", "EXECUTED");
        assertThat(autoExecuted).containsEntry("updatedRows", 4L);
        assertThat(matchingRun.getCleansingApplied()).isTrue();

        // 3. Enabled + parameterized model bound in rule -> skipped cleanly as NO_MATCHING_MODEL (never auto-runs)
        GovQualityRun paramRun = qualityRun(
            dataset,
            "NOT_NULL",
            "{\"cleansingFunctionCode\":\"FILL_DEFAULT\",\"column\":\"customer_name\"}",
            "customer_name"
        );
        when(runRepository.findById(RUN_ID)).thenReturn(Optional.of(paramRun));

        Map<String, Object> skippedParam = service.autoCleanseIfEligible(RUN_ID, "alice", "D01");
        assertThat(skippedParam).containsEntry("matched", false);
        assertThat(skippedParam).containsEntry("status", "NO_MATCHING_MODEL");
        assertThat(skippedParam).containsEntry("reason", "model-requires-parameters");
        assertThat(paramRun.getCleansingApplied()).isNull();

        // 4. Enabled + unmatched rule -> NO_MATCHING_MODEL
        GovQualityRun unmatchedRun = qualityRun(dataset, "CUSTOM_SQL", "{\"sql\":\"SELECT 1\"}", "customer_name");
        when(runRepository.findById(RUN_ID)).thenReturn(Optional.of(unmatchedRun));

        Map<String, Object> unmatched = service.autoCleanseIfEligible(RUN_ID, "alice", "D01");
        assertThat(unmatched).containsEntry("matched", false);
        assertThat(unmatched).containsEntry("status", "NO_MATCHING_MODEL");
        assertThat(unmatchedRun.getCleansingApplied()).isNull();
    }

    @Test
    void trimInvisibleNormalizesLegacyUtf8NbspBytesToUnicodeNbspWithoutCorruptingLatinACircumflex() throws Exception {
        // Exact historical Liquibase seed (20260404_05_gov_cleansing_function_seed.xml, never mutated)
        String legacySeedExpr =
            "regexp_replace({{column}}, E'[\\\\x00-\\\\x1f\\\\x7f\\\\xc2\\\\xa0]|\\\\" +
            "u200b|\\\\" +
            "ufeff', '', 'g')";
        String expectedNormalizedTemplate =
            "regexp_replace({{column}}, E'[\\\\x00-\\\\x1f\\\\x7f\\\\" +
            "u00a0]|\\\\" +
            "u200b|\\\\" +
            "ufeff', '', 'g')";
        String expectedRenderedExpr =
            "regexp_replace(customer_name, E'[\\\\x00-\\\\x1f\\\\x7f\\\\" +
            "u00a0]|\\\\" +
            "u200b|\\\\" +
            "ufeff', '', 'g')";

        GovCleansingFunction trimInvisible = cleansingFn("TRIM_INVISIBLE", "去不可见字符", legacySeedExpr, 20);
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(trimInvisible));

        // 1. Catalog listing exposes the normalized expression (no \xc2\xa0 byte-level bug)
        List<CleansingFunctionDto> functions = service.listCleansingFunctions();
        assertThat(functions).hasSize(1);
        assertThat(functions.get(0).template()).isEqualTo(expectedNormalizedTemplate);
        assertThat(functions.get(0).expression()).isEqualTo(expectedNormalizedTemplate);
        assertThat(functions.get(0).expression()).doesNotContain("xc2");

        // 2. Plan rendering, preview, and update SQL use the normalized PostgreSQL UTF-8 regex
        CatalogDataset dataset = odsDataset("public", "ods_customer", SOURCE_ID);
        GovQualityRun run = qualityRun(
            dataset,
            "FORMAT",
            "{\"formatType\":\"TRIM_INVISIBLE\",\"column\":\"customer_name\"}",
            "customer_name"
        );
        stubAuthorizedRun(run, dataset, "D01");

        QualityRuleCleansingService.CleansingPlan plan = service.matchCleansingPlan(
            RUN_ID,
            QualityRuleCleansingService.CleansingRequest.empty(),
            "D01"
        );
        assertThat(plan.matched()).isTrue();
        assertThat(plan.steps()).hasSize(1);
        String renderedExpr = plan.steps().get(0).renderedExpression();
        assertThat(renderedExpr).isEqualTo(expectedRenderedExpr);
        assertThat(renderedExpr).doesNotContain("xc2");

        // 3. Extract the PostgreSQL E'...' regex pattern and verify Unicode character semantics:
        //    strips control chars (\t, \n, \x7f), NBSP (U+00A0), ZWSP (U+200B), BOM (U+FEFF)
        //    while preserving Â (U+00C2) and normal CJK/ASCII text.
        Matcher regexLiteralMatcher = Pattern.compile("E'([^']+)'").matcher(renderedExpr);
        assertThat(regexLiteralMatcher.find()).isTrue();
        String pgUnescapedRegex = regexLiteralMatcher.group(1).replace("\\\\", "\\");
        Pattern compiled = Pattern.compile(pgUnescapedRegex);
        String sampleInput = "A\u00c2B\u00a0C\tD\nE\u200bF\ufeffG\u007fH中文\u00c2测试";
        assertThat(compiled.matcher(sampleInput).replaceAll("")).isEqualTo("A\u00c2BCDEFGH中文\u00c2测试");

        // 4. Single-backslash variant, idempotency, and unrelated function isolation
        String singleBsLegacy =
            "regexp_replace({{column}}, '[\\x00-\\x1f\\x7f\\xc2\\xa0]|\\" + "u200b|\\" + "ufeff', '', 'g')";
        String singleBsExpected =
            "regexp_replace({{column}}, '[\\x00-\\x1f\\x7f\\" + "u00a0]|\\" + "u200b|\\" + "ufeff', '', 'g')";
        assertThat(QualityRuleCleansingService.normalizeBuiltinSqlExpression("TRIM_INVISIBLE", singleBsLegacy))
            .isEqualTo(singleBsExpected);
        assertThat(
            QualityRuleCleansingService.normalizeBuiltinSqlExpression("TRIM_INVISIBLE", expectedNormalizedTemplate)
        ).isEqualTo(expectedNormalizedTemplate);
        assertThat(QualityRuleCleansingService.normalizeBuiltinSqlExpression("CUSTOM_FN", legacySeedExpr))
            .isEqualTo(legacySeedExpr);
    }

    @Test
    void rejectsExternalNonPostgresDatasourceWithBadRequest() throws Exception {
        GovCleansingFunction trimFn = cleansingFn("TRIM", "去首尾空格", "TRIM({{column}})", 10);
        CatalogDataset dataset = odsDataset("public", "ods_orders", SOURCE_ID);
        GovQualityRun run = qualityRun(dataset, "TRIM_WHITESPACE", "{\"column\":\"vendor_name\"}", "vendor_name");
        stubAuthorizedRun(run, dataset, "D01");
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(trimFn));

        for (String[] nonPg : List.of(
            new String[] { "MYSQL", "jdbc:mysql://mysql:3306/ods", null },
            new String[] { "INCEPTOR", "jdbc:hive2://inceptor:10000/default", null },
            new String[] { "ORACLE", "jdbc:oracle:thin:@ora:1521:orcl", null },
            new String[] { "JDBC", null, "kafka" }
        )) {
            InfraDataSource source = new InfraDataSource();
            source.setId(SOURCE_ID);
            source.setType(nonPg[0]);
            source.setJdbcUrl(nonPg[1]);
            source.setConnectorKey(nonPg[2]);
            when(dataSourceRepository.findById(SOURCE_ID)).thenReturn(Optional.of(source));

            assertThatThrownBy(() -> service.preview(RUN_ID, Map.of(), "alice", "D01"))
                .isInstanceOf(InvalidCleansingRequestException.class)
                .hasMessageContaining("PostgreSQL");
        }
        verifyNoInteractions(jdbcSqlExecutor);

        // Even if jdbcUrl is PG, non-PG DatabaseMetaData product name must also fail closed and close connection.
        InfraDataSource pgMetadataCheck = new InfraDataSource();
        pgMetadataCheck.setId(SOURCE_ID);
        pgMetadataCheck.setJdbcUrl("jdbc:postgresql://pg:5432/lake");
        when(dataSourceRepository.findById(SOURCE_ID)).thenReturn(Optional.of(pgMetadataCheck));
        Connection nonPgConn = mock(Connection.class);
        DatabaseMetaData meta = mock(DatabaseMetaData.class);
        when(nonPgConn.getMetaData()).thenReturn(meta);
        when(meta.getDatabaseProductName()).thenReturn("MySQL");
        when(jdbcSqlExecutor.getConnection(pgMetadataCheck)).thenReturn(nonPgConn);

        assertThatThrownBy(() -> service.preview(RUN_ID, Map.of(), "alice", "D01"))
            .isInstanceOf(InvalidCleansingRequestException.class)
            .hasMessageContaining("MySQL");
        verify(nonPgConn).close();
    }

    @Test
    void rejectsSubstringPostgresConnectorKeyWithoutCallingJdbcExecutor() throws Exception {
        GovCleansingFunction trimFn = cleansingFn("TRIM", "去首尾空格", "TRIM({{column}})", 10);
        CatalogDataset dataset = odsDataset("public", "ods_orders", SOURCE_ID);
        GovQualityRun run = qualityRun(dataset, "TRIM_WHITESPACE", "{\"column\":\"vendor_name\"}", "vendor_name");
        stubAuthorizedRun(run, dataset, "D01");
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(trimFn));

        for (String[] nonPg : List.of(
            new String[] { "jdbc", "non-postgres", null },
            new String[] { "jdbc", "not-postgresql", "jdbc:postgresql://pg:5432/lake" }
        )) {
            InfraDataSource source = new InfraDataSource();
            source.setId(SOURCE_ID);
            source.setType(nonPg[0]);
            source.setConnectorKey(nonPg[1]);
            source.setJdbcUrl(nonPg[2]);
            when(dataSourceRepository.findById(SOURCE_ID)).thenReturn(Optional.of(source));

            assertThatThrownBy(() -> service.preview(RUN_ID, Map.of(), "alice", "D01"))
                .isInstanceOf(InvalidCleansingRequestException.class)
                .hasMessageContaining("PostgreSQL");
        }
        verify(jdbcSqlExecutor, never()).getConnection(any());
    }

    @Test
    void failsClosedWithBadRequestWhenExternalConnectionIsNull() throws Exception {
        GovCleansingFunction trimFn = cleansingFn("TRIM", "去首尾空格", "TRIM({{column}})", 10);
        CatalogDataset dataset = odsDataset("public", "ods_orders", SOURCE_ID);
        GovQualityRun run = qualityRun(dataset, "TRIM_WHITESPACE", "{\"column\":\"vendor_name\"}", "vendor_name");
        stubAuthorizedRun(run, dataset, "D01");
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(trimFn));

        InfraDataSource source = new InfraDataSource();
        source.setId(SOURCE_ID);
        source.setType("jdbc");
        source.setConnectorKey("postgresql");
        source.setJdbcUrl("jdbc:postgresql://pg:5432/lake");
        when(dataSourceRepository.findById(SOURCE_ID)).thenReturn(Optional.of(source));
        when(jdbcSqlExecutor.getConnection(source)).thenReturn(null);

        assertThatThrownBy(() -> service.preview(RUN_ID, Map.of(), "alice", "D01"))
            .isInstanceOf(InvalidCleansingRequestException.class)
            .hasMessageContaining("连接不可用");
    }

    @Test
    void autoMatchPreviewForParameterizedTemplateReturnsRequiredParamsWithout400() {
        GovCleansingFunction fillFn = cleansingFn(
            "FILL_DEFAULT",
            "空值填充默认值",
            "COALESCE(NULLIF(TRIM({{column}}), ''), '{{default_value}}')",
            100
        );
        GovCleansingFunction enumFn = cleansingFn(
            "ENUM_MAP",
            "枚举值映射",
            "CASE WHEN {{column}} IN ({{aliases}}) THEN '{{target}}' ELSE {{column}} END",
            110
        );
        CatalogDataset dataset = odsDataset("public", "ods_orders", SOURCE_ID);
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(fillFn, enumFn));

        GovQualityRun notNullRun = qualityRun(
            dataset,
            "COMPLETENESS",
            "{\"templateCode\":\"NOT_NULL\",\"column\":\"vendor_name\"}",
            "vendor_name"
        );
        stubAuthorizedRun(notNullRun, dataset, "D01");
        Map<String, Object> notNullPreview = service.preview(RUN_ID, Map.of(), "alice", "D01");
        assertThat(notNullPreview)
            .containsEntry("matched", false)
            .containsEntry("status", "NO_MATCHING_MODEL")
            .containsEntry("reason", "model-requires-parameters")
            .containsEntry("matchSource", "RULE_TEMPLATE");
        assertThat(notNullPreview.get("requiredParams")).isEqualTo(List.of("default_value"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> recommended = (List<Map<String, Object>>) notNullPreview.get("recommendedModels");
        assertThat(recommended).singleElement().satisfies(m -> assertThat(m.get("code")).isEqualTo("FILL_DEFAULT"));

        GovQualityRun enumRun = qualityRun(
            dataset,
            "ACCURACY",
            "{\"templateCode\":\"ENUM_CHECK\",\"column\":\"status\"}",
            "status"
        );
        stubAuthorizedRun(enumRun, dataset, "D01");
        Map<String, Object> enumPreview = service.preview(RUN_ID, Map.of(), "alice", "D01");
        assertThat(enumPreview)
            .containsEntry("matched", false)
            .containsEntry("status", "NO_MATCHING_MODEL")
            .containsEntry("reason", "model-requires-parameters");
        assertThat(enumPreview.get("requiredParams")).isEqualTo(List.of("aliases", "target"));

        GovQualityRun defBoundRun = qualityRun(
            dataset,
            "COMPLETENESS",
            "{\"cleansingFunctions\":[\"FILL_DEFAULT\"],\"column\":\"vendor_name\"}",
            "vendor_name"
        );
        stubAuthorizedRun(defBoundRun, dataset, "D01");
        Map<String, Object> defPreview = service.preview(RUN_ID, Map.of(), "alice", "D01");
        assertThat(defPreview)
            .containsEntry("matched", false)
            .containsEntry("reason", "model-requires-parameters")
            .containsEntry("matchSource", "RULE_DEFINITION");
        assertThat(defPreview.get("requiredParams")).isEqualTo(List.of("default_value"));
        verifyNoInteractions(jdbcSqlExecutor);
    }

    @Test
    void incrementalCleansingSkipsDropAndPreservesPriorColumnsWhenOutputMatchesOdsSchema() throws Exception {
        GovCleansingFunction trimFn = cleansingFn("TRIM", "去首尾空格", "TRIM({{column}})", 10);
        CatalogDataset dataset = odsDataset("public", "ods_customer", SOURCE_ID);
        GovQualityRun run = qualityRun(dataset, "TRIM_WHITESPACE", "{\"column\":\"phone\"}", "phone");
        stubAuthorizedRun(run, dataset, "D01");
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(trimFn));

        InfraDataSource source = new InfraDataSource();
        source.setId(SOURCE_ID);
        source.setJdbcUrl("jdbc:postgresql://localhost:5432/lake");
        when(dataSourceRepository.findById(SOURCE_ID)).thenReturn(Optional.of(source));

        Connection previewConn = mock(Connection.class);
        PreparedStatement previewSchemaPs1 = schemaPs("customer_name", "character varying", "phone", "character varying");
        PreparedStatement previewSchemaPs2 = schemaPs("customer_name", "character varying", "phone", "character varying");
        PreparedStatement previewExistsPs = singleRowExistsPs(true);
        when(previewConn.prepareStatement(anyString())).thenReturn(previewSchemaPs1, previewSchemaPs2, previewExistsPs);

        Statement countStmt = mock(Statement.class);
        ResultSet countRs = mock(ResultSet.class);
        when(countRs.next()).thenReturn(true);
        when(countRs.getLong(1)).thenReturn(1L);
        when(countStmt.executeQuery(
            "SELECT count(*) FROM public.dwd_customer_cleansed WHERE (TRIM(phone) IS DISTINCT FROM phone)"
        )).thenReturn(countRs);
        Statement sampleStmt = mock(Statement.class);
        ResultSet sampleRs = mock(ResultSet.class);
        when(sampleRs.next()).thenReturn(true, false);
        when(sampleRs.getObject("before_val")).thenReturn(" 13800138000 ");
        when(sampleRs.getObject("after_val")).thenReturn("13800138000");
        when(sampleStmt.executeQuery(
            "SELECT phone AS before_val, TRIM(phone) AS after_val FROM public.dwd_customer_cleansed " +
            "WHERE (TRIM(phone) IS DISTINCT FROM phone) LIMIT 20"
        )).thenReturn(sampleRs);
        when(previewConn.createStatement()).thenReturn(countStmt, sampleStmt);

        Connection execConn = mock(Connection.class);
        PreparedStatement execSchemaPs1 = schemaPs("customer_name", "character varying", "phone", "character varying");
        PreparedStatement execSchemaPs2 = schemaPs("customer_name", "character varying", "phone", "character varying");
        PreparedStatement execExistsPs = singleRowExistsPs(true);
        when(execConn.prepareStatement(anyString())).thenReturn(execSchemaPs1, execSchemaPs2, execExistsPs);
        Statement updateStmt = mock(Statement.class);
        when(execConn.createStatement()).thenReturn(updateStmt);
        when(updateStmt.executeUpdate(anyString())).thenReturn(1);

        when(jdbcSqlExecutor.getConnection(source)).thenReturn(previewConn, execConn);
        when(editLogRepository.save(any(GovDataEditLog.class))).thenAnswer(inv -> {
            GovDataEditLog entry = inv.getArgument(0);
            entry.setId(EDIT_LOG_ID);
            return entry;
        });

        Map<String, Object> preview = service.preview(RUN_ID, Map.of(), "alice", "D01");
        assertThat(preview)
            .containsEntry("cleansingMode", "INCREMENTAL")
            .containsEntry("rebuildFromOds", false)
            .containsEntry("affectedRows", 1L);

        String checksum = (String) preview.get("previewChecksum");
        // Flipping rebuildFromOds after preview must fail checksum validation with 409 CONFLICT
        assertThatThrownBy(() ->
            service.execute(RUN_ID, Map.of("previewChecksum", checksum, "rebuildFromOds", true), "alice", "D01")
        ).isInstanceOfSatisfying(ResponseStatusException.class, ex ->
            assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT)
        );

        Map<String, Object> executed = service.execute(
            RUN_ID,
            Map.of("previewChecksum", checksum, "rebuildFromOds", false),
            "alice",
            "D01"
        );
        assertThat(executed)
            .containsEntry("cleansingMode", "INCREMENTAL")
            .containsEntry("rebuildFromOds", false)
            .containsEntry("updatedRows", 1L);

        verify(updateStmt, never()).executeUpdate(startsWith("DROP TABLE"));
        verify(updateStmt, never()).executeUpdate(startsWith("CREATE TABLE"));
        verify(updateStmt, never()).executeUpdate(startsWith("INSERT INTO"));
        verify(updateStmt).executeUpdate(
            "UPDATE public.dwd_customer_cleansed SET phone = TRIM(phone) WHERE (TRIM(phone) IS DISTINCT FROM phone)"
        );
    }

    @Test
    void rebuildFromOdsForcesFullRebuildFromOds() throws Exception {
        GovCleansingFunction trimFn = cleansingFn("TRIM", "去首尾空格", "TRIM({{column}})", 10);
        CatalogDataset dataset = odsDataset("public", "ods_customer", SOURCE_ID);
        GovQualityRun run = qualityRun(dataset, "TRIM_WHITESPACE", "{\"column\":\"phone\"}", "phone");
        stubAuthorizedRun(run, dataset, "D01");
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc()).thenReturn(List.of(trimFn));

        InfraDataSource source = new InfraDataSource();
        source.setId(SOURCE_ID);
        source.setJdbcUrl("jdbc:postgresql://localhost:5432/lake");
        when(dataSourceRepository.findById(SOURCE_ID)).thenReturn(Optional.of(source));

        Connection execConn = mock(Connection.class);
        Statement updateStmt = mock(Statement.class);
        when(execConn.createStatement()).thenReturn(updateStmt);
        when(updateStmt.executeUpdate(anyString())).thenReturn(2);
        when(jdbcSqlExecutor.getConnection(source)).thenReturn(execConn);
        when(editLogRepository.save(any(GovDataEditLog.class))).thenAnswer(inv -> {
            GovDataEditLog entry = inv.getArgument(0);
            entry.setId(EDIT_LOG_ID);
            return entry;
        });

        String rebuildChecksum = service.matchCleansingPlan(
            RUN_ID,
            new QualityRuleCleansingService.CleansingRequest(
                List.of(),
                List.of(),
                List.of(),
                Map.of(),
                20,
                null,
                null,
                true
            ),
            "D01"
        ).previewChecksum();

        Map<String, Object> executed = service.execute(
            RUN_ID,
            Map.of("previewChecksum", rebuildChecksum, "rebuildFromOds", true),
            "alice",
            "D01"
        );
        assertThat(executed)
            .containsEntry("cleansingMode", "REBUILD")
            .containsEntry("rebuildFromOds", true);

        InOrder order = inOrder(updateStmt);
        order.verify(updateStmt).executeUpdate("DROP TABLE IF EXISTS public.dwd_customer_cleansed");
        order.verify(updateStmt).executeUpdate("CREATE TABLE public.dwd_customer_cleansed (LIKE public.ods_customer)");
        order.verify(updateStmt).executeUpdate("INSERT INTO public.dwd_customer_cleansed SELECT * FROM public.ods_customer");
        order.verify(updateStmt).executeUpdate(
            "UPDATE public.dwd_customer_cleansed SET phone = TRIM(phone) WHERE (TRIM(phone) IS DISTINCT FROM phone)"
        );
    }

    private static PreparedStatement schemaPs(String col1, String type1, String col2, String type2) throws SQLException {
        PreparedStatement ps = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        when(rs.next()).thenReturn(true, true, false);
        when(rs.getString(1)).thenReturn(col1, col2);
        when(rs.getString(2)).thenReturn(type1, type2);
        when(ps.executeQuery()).thenReturn(rs);
        return ps;
    }

    private static PreparedStatement singleRowExistsPs(boolean exists) throws SQLException {
        PreparedStatement ps = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        when(rs.next()).thenReturn(exists);
        when(ps.executeQuery()).thenReturn(rs);
        return ps;
    }

    // ---- Test fixtures ------------------------------------------------------

    private void stubAuthorizedRun(GovQualityRun run, CatalogDataset dataset, String dept) {
        when(runRepository.findById(RUN_ID)).thenReturn(Optional.of(run));
        when(datasetRepository.findById(DATASET_ID)).thenReturn(Optional.of(dataset));
        when(accessChecker.canPerform(dataset, AssetAction.UPDATE)).thenReturn(true);
        when(departmentResolver.resolve(dept)).thenReturn(dept);
        when(accessChecker.departmentAllowed(dataset, dept)).thenReturn(true);
    }

    private CatalogDataset odsDataset(String schema, String table, UUID sourceId) {
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(DATASET_ID);
        dataset.setName(table);
        dataset.setHiveDatabase(schema);
        dataset.setHiveTable(table);
        dataset.setSourceId(sourceId);
        dataset.setOwnerDept("D01");
        return dataset;
    }

    private GovQualityRun qualityRun(CatalogDataset dataset, String ruleType, String definitionJson, String fieldRefs) {
        GovRule rule = new GovRule();
        rule.setId(RULE_ID);
        rule.setCode("RULE_" + ruleType);
        rule.setName("规则-" + ruleType);
        rule.setType(ruleType);
        rule.setDatasetId(dataset.getId());

        GovRuleVersion version = new GovRuleVersion();
        version.setId(VERSION_ID);
        version.setRule(rule);
        version.setVersion(1);
        version.setStatus("PUBLISHED");
        version.setDefinition(definitionJson);
        rule.setLatestVersion(version);

        GovRuleBinding binding = new GovRuleBinding();
        binding.setRuleVersion(version);
        binding.setDatasetId(dataset.getId());
        binding.setFieldRefs(fieldRefs);

        GovQualityRun run = new GovQualityRun();
        run.setId(RUN_ID);
        run.setRule(rule);
        run.setRuleVersion(version);
        run.setBinding(binding);
        run.setDatasetId(dataset.getId());
        run.setStatus("FAILED");
        return run;
    }

    private GovCleansingFunction cleansingFn(String code, String name, String sqlExpr, int order) {
        GovCleansingFunction fn = new GovCleansingFunction();
        fn.setId(UUID.randomUUID());
        fn.setCode(code);
        fn.setName(name);
        fn.setDescription(name + "说明");
        fn.setSqlExpression(sqlExpr);
        fn.setDisplayOrder(order);
        fn.setBuiltin(Boolean.TRUE);
        fn.setEnabled(Boolean.TRUE);
        return fn;
    }
}
