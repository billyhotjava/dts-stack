package com.yuzhi.dts.platform.service.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogRowFilterRule;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.domain.service.SvcApi;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogRowFilterRuleRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.repository.service.SvcApiRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.policy.DataLevel;
import com.yuzhi.dts.platform.service.query.QueryGateway;
import com.yuzhi.dts.platform.service.security.CatalogMaskingService;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator;
import com.yuzhi.dts.platform.service.security.DatasetSecurityMetadataResolver;
import com.yuzhi.dts.platform.service.security.DatasetSqlBuilder;
import com.yuzhi.dts.platform.service.sql.JdbcSqlExecutor;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class SvcApiControlledWriteTest {

    private static final UUID API_ID = UUID.fromString("10000000-0000-0000-0000-000000000101");
    private static final UUID DATASET_ID = UUID.fromString("20000000-0000-0000-0000-000000000202");
    private static final UUID DS_A_ID = UUID.fromString("30000000-0000-0000-0000-000000000301");
    private static final UUID DS_B_ID = UUID.fromString("30000000-0000-0000-0000-000000000302");

    private SvcApiRepository apiRepository;
    private CatalogDatasetRepository datasetRepository;
    private InfraDataSourceRepository infraDataSourceRepository;
    private JdbcSqlExecutor jdbcSqlExecutor;
    private SvcApiMetricService metricService;
    private SvcApiQueryService service;

    private SvcApi api;
    private CatalogDataset dataset;
    private InfraDataSource dsA;
    private InfraDataSource dsB;
    private List<String> dsAExecutedSqls;
    private List<String> dsBExecutedSqls;
    private Connection connA;
    private Connection connB;

    @BeforeEach
    void setUp() throws Exception {
        apiRepository = mock(SvcApiRepository.class);
        datasetRepository = mock(CatalogDatasetRepository.class);
        infraDataSourceRepository = mock(InfraDataSourceRepository.class);
        jdbcSqlExecutor = mock(JdbcSqlExecutor.class);
        metricService = mock(SvcApiMetricService.class);
        DatasetSqlBuilder sqlBuilder = mock(DatasetSqlBuilder.class);
        when(sqlBuilder.quoteColumn(any(), anyString())).thenAnswer(inv -> "\"" + inv.getArgument(1) + "\"");

        service = new SvcApiQueryService(
            apiRepository,
            datasetRepository,
            mock(DatasetSecurityMetadataResolver.class),
            sqlBuilder,
            mock(QueryGateway.class),
            mock(CatalogMaskingService.class),
            metricService,
            new ObjectMapper(),
            infraDataSourceRepository,
            jdbcSqlExecutor
        );

        dsA = activePostgres(DS_A_ID, "warehouse-a", "jdbc:postgresql://db-a:5432/app");
        dsB = activePostgres(DS_B_ID, "warehouse-b", "jdbc:postgresql://db-b:5432/app");
        when(infraDataSourceRepository.findById(DS_A_ID)).thenReturn(Optional.of(dsA));
        when(infraDataSourceRepository.findById(DS_B_ID)).thenReturn(Optional.of(dsB));

        dsAExecutedSqls = new ArrayList<>();
        dsBExecutedSqls = new ArrayList<>();
        connA = recordingConnection(dsAExecutedSqls);
        connB = recordingConnection(dsBExecutedSqls);
        when(jdbcSqlExecutor.getConnection(dsA)).thenReturn(connA);
        when(jdbcSqlExecutor.getConnection(dsB)).thenReturn(connB);

        dataset = new CatalogDataset();
        dataset.setId(DATASET_ID);
        dataset.setSourceId(DS_A_ID);
        dataset.setType("POSTGRESQL");
        dataset.setHiveDatabase("dws");
        dataset.setHiveTable("orders");
        when(datasetRepository.findById(DATASET_ID)).thenReturn(Optional.of(dataset));

        api = new SvcApi();
        api.setId(API_ID);
        api.setCode("orders.sync");
        api.setName("订单写入接口");
        api.setStatus("PUBLISHED");
        api.setClassification("INTERNAL");
        api.setDatasetId(DATASET_ID);
        api.setAllowWrite(Boolean.TRUE);
        api.setWritableColumnsJson("[\"order_no\",\"status\",\"amount\"]");
        api.setWritePrimaryKey("order_no");
        when(apiRepository.findFirstByCodeIgnoreCase("orders.sync")).thenReturn(Optional.of(api));
    }

    @Test
    @DisplayName("S8/T04: 受控写入仅更新绑定的目标数据源 dsA，同名表所在另一数据源 dsB 零写入")
    void controlledWriteTargetsOnlyBoundDatasourceAndNeverTouchesOtherDatasource() throws Exception {
        Map<String, Object> insertBody = new LinkedHashMap<>();
        insertBody.put("mode", "INSERT");
        insertBody.put("row", Map.of("order_no", "ORD-001", "status", "OPEN", "amount", 120));

        Map<String, Object> insertResp = service.write("orders.sync", insertBody, new DataApiCaller("erp", DataLevel.DATA_INTERNAL));

        assertThat(insertResp.get("affectedRows")).isEqualTo(1);
        assertThat(insertResp.get("datasourceId")).isEqualTo(DS_A_ID.toString());
        assertThat(dsAExecutedSqls).singleElement().asString().startsWith("INSERT INTO \"dws\".\"orders\"");
        assertThat(dsBExecutedSqls).isEmpty();
        verify(connA).commit();
        verify(jdbcSqlExecutor, never()).getConnection(dsB);

        // Now UPDATE on bound dsA
        Map<String, Object> updateBody = new LinkedHashMap<>();
        updateBody.put("mode", "UPDATE");
        updateBody.put("row", Map.of("order_no", "ORD-001", "status", "CLOSED"));

        Map<String, Object> updateResp = service.write("orders.sync", updateBody, new DataApiCaller("erp", DataLevel.DATA_INTERNAL));
        assertThat(updateResp.get("affectedRows")).isEqualTo(1);
        assertThat(dsAExecutedSqls).hasSize(2);
        assertThat(dsAExecutedSqls.get(1)).startsWith("UPDATE \"dws\".\"orders\" SET \"status\" = ? WHERE \"order_no\" = ?");
        assertThat(dsBExecutedSqls).isEmpty();
        verify(jdbcSqlExecutor, never()).getConnection(dsB);
    }

    @Test
    @DisplayName("S8/T04: 未绑定数据源、非活跃数据源或不支持的引擎类型直接拒绝并保证零写入（不回退平台默认库）")
    void rejectsUnboundInactiveOrUnsupportedDatasourceWithZeroWrites() throws Exception {
        // 1) Dataset has no bound sourceId
        dataset.setSourceId(null);
        assertThatThrownBy(() ->
            service.write("orders.sync", Map.of("mode", "INSERT", "row", Map.of("order_no", "ORD-1")), new DataApiCaller("erp", null))
        ).isInstanceOfSatisfying(DataApiQueryException.class, ex -> {
            assertThat(ex.status()).isEqualTo(409);
            assertThat(ex.getMessage()).contains("未绑定目标数据源");
        });

        // 2) Bound datasource is disabled
        dataset.setSourceId(DS_A_ID);
        dsA.setStatus("DISABLED");
        assertThatThrownBy(() ->
            service.write("orders.sync", Map.of("mode", "INSERT", "row", Map.of("order_no", "ORD-1")), new DataApiCaller("erp", null))
        ).isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.status()).isEqualTo(409));

        // 3) Bound datasource is unsupported non-writable type (HIVE)
        dsA.setStatus("ACTIVE");
        dsA.setType("HIVE");
        assertThatThrownBy(() ->
            service.write("orders.sync", Map.of("mode", "INSERT", "row", Map.of("order_no", "ORD-1")), new DataApiCaller("erp", null))
        ).isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.status()).isEqualTo(409));

        assertThat(dsAExecutedSqls).isEmpty();
        assertThat(dsBExecutedSqls).isEmpty();
        verify(jdbcSqlExecutor, never()).getConnection(any());
        verify(metricService, never()).recordCall(any(), anyInt(), anyBoolean());
    }

    @Test
    @DisplayName("S8/T04: 无写入权限、越级密级或批量中存在非白名单字段时整批拒绝且零写入")
    void rejectsUnauthorizedOrInvalidBatchWithZeroWrites() throws Exception {
        // 1) allowWrite = false
        api.setAllowWrite(Boolean.FALSE);
        assertThatThrownBy(() ->
            service.write("orders.sync", Map.of("mode", "INSERT", "row", Map.of("order_no", "ORD-1")), new DataApiCaller("erp", null))
        ).isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.code()).isEqualTo(DataApiQueryException.WRITE_NOT_ALLOWED));

        // 2) Level exceeds caller maxLevel
        api.setAllowWrite(Boolean.TRUE);
        api.setClassification("SECRET");
        assertThatThrownBy(() ->
            service.write("orders.sync", Map.of("mode", "INSERT", "row", Map.of("order_no", "ORD-1")), new DataApiCaller("erp", DataLevel.DATA_INTERNAL))
        ).isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.code()).isEqualTo(DataApiQueryException.LEVEL_NOT_ALLOWED));

        // 3) Batch row 2 has forbidden column -> rejected BEFORE opening connection (zero writes even for row 1)
        api.setClassification("INTERNAL");
        Map<String, Object> badBatch = Map.of(
            "mode", "INSERT",
            "rows", List.of(
                Map.of("order_no", "ORD-1", "status", "OPEN"),
                Map.of("order_no", "ORD-2", "secret_col", "hack")
            )
        );
        assertThatThrownBy(() -> service.write("orders.sync", badBatch, new DataApiCaller("erp", DataLevel.DATA_INTERNAL)))
            .isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.status()).isEqualTo(400));

        assertThat(dsAExecutedSqls).isEmpty();
        verify(jdbcSqlExecutor, never()).getConnection(any());
    }

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("GAP-19: UPDATE 强制行级 data_level 约束与 CatalogRowFilterRule 谓词；命中受保护主键时 403 并回滚整批零写入")
    void updateEnforcesRowDataLevelAndRowFiltersAndRejectsProtectedPkWithRollback() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "service:dts-dataservice",
                "n/a",
                List.of(new SimpleGrantedAuthority(AuthoritiesConstants.SERVICE_INTERNAL))
            )
        );
        DatasetSecurityMetadataResolver resolver = mock(DatasetSecurityMetadataResolver.class);
        when(resolver.findDataLevelColumnInfo(dataset))
            .thenReturn(Optional.of(new DatasetSecurityMetadataResolver.ResolvedColumn("data_level", "varchar", false)));

        CatalogRowFilterRuleRepository rowFilterRepo = mock(CatalogRowFilterRuleRepository.class);
        CatalogRowFilterRule roleRule = new CatalogRowFilterRule();
        roleRule.setRoles(AuthoritiesConstants.EMPLOYEE);
        roleRule.setExpression("dept_code = 'D01'");
        when(rowFilterRepo.findByDataset(dataset)).thenReturn(List.of(roleRule));

        DatasetSqlBuilder sqlBuilder = mock(DatasetSqlBuilder.class);
        when(sqlBuilder.quoteColumn(any(), anyString())).thenAnswer(inv -> "\"" + inv.getArgument(1) + "\"");

        DatasetRowColumnPolicyEvaluator evaluator = new DatasetRowColumnPolicyEvaluator(
            rowFilterRepo, null, null, null, resolver, sqlBuilder, null
        );
        SvcApiQueryService guardedService = new SvcApiQueryService(
            apiRepository,
            datasetRepository,
            resolver,
            sqlBuilder,
            mock(QueryGateway.class),
            mock(CatalogMaskingService.class),
            metricService,
            new ObjectMapper(),
            infraDataSourceRepository,
            jdbcSqlExecutor,
            evaluator,
            rowFilterRepo
        );

        List<String> executedSqls = new ArrayList<>();
        Connection guardedConn = mock(Connection.class);
        when(guardedConn.getAutoCommit()).thenReturn(true);
        when(guardedConn.prepareStatement(anyString())).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            PreparedStatement ps = mock(PreparedStatement.class);
            if (sql.startsWith("UPDATE ")) {
                when(ps.executeUpdate()).thenAnswer(execInv -> {
                    executedSqls.add(sql);
                    return 0; // Blocked by data_level or row filter
                });
            } else if (sql.startsWith("SELECT 1 ")) {
                ResultSet rs = mock(ResultSet.class);
                when(rs.next()).thenReturn(true); // PK exists with higher level / blocked by filter!
                when(ps.executeQuery()).thenReturn(rs);
            }
            return ps;
        });
        when(jdbcSqlExecutor.getConnection(dsA)).thenReturn(guardedConn);

        Map<String, Object> updateBody = Map.of(
            "mode", "UPDATE",
            "row", Map.of("order_no", "ORD-SECRET-1", "status", "TAMPERED")
        );

        assertThatThrownBy(() ->
            guardedService.write("orders.sync", updateBody, new DataApiCaller("erp", DataLevel.DATA_INTERNAL))
        ).isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.status()).isEqualTo(403));

        assertThat(executedSqls).singleElement().asString()
            .contains("WHERE \"order_no\" = ?")
            .contains("(\"data_level\" IS NULL OR UPPER(TRIM(\"data_level\")) IN (")
            .contains("DATA_INTERNAL")
            .doesNotContain("DATA_SECRET")
            .contains("(dept_code = 'D01')");
        verify(guardedConn).rollback();
        verify(guardedConn, never()).commit();
        verify(metricService, never()).recordCall(any(), anyInt(), anyBoolean());
    }

    @Test
    @DisplayName("GAP-19: UPDATE 主键不存在时（0 行更新且 PK 查询无记录）正常返回 affectedRows=0 不误报 403")
    void updateMissingPkReturnsZeroAffectedWithoutFalseForbidden() throws Exception {
        DatasetSecurityMetadataResolver resolver = mock(DatasetSecurityMetadataResolver.class);
        when(resolver.findDataLevelColumnInfo(dataset))
            .thenReturn(Optional.of(new DatasetSecurityMetadataResolver.ResolvedColumn("data_level", "varchar", false)));
        DatasetSqlBuilder sqlBuilder = mock(DatasetSqlBuilder.class);
        when(sqlBuilder.quoteColumn(any(), anyString())).thenAnswer(inv -> "\"" + inv.getArgument(1) + "\"");

        SvcApiQueryService guardedService = new SvcApiQueryService(
            apiRepository,
            datasetRepository,
            resolver,
            sqlBuilder,
            mock(QueryGateway.class),
            mock(CatalogMaskingService.class),
            metricService,
            new ObjectMapper(),
            infraDataSourceRepository,
            jdbcSqlExecutor
        );

        Connection guardedConn = mock(Connection.class);
        when(guardedConn.getAutoCommit()).thenReturn(true);
        when(guardedConn.prepareStatement(anyString())).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            PreparedStatement ps = mock(PreparedStatement.class);
            if (sql.startsWith("UPDATE ")) {
                when(ps.executeUpdate()).thenReturn(0);
            } else if (sql.startsWith("SELECT 1 ")) {
                ResultSet rs = mock(ResultSet.class);
                when(rs.next()).thenReturn(false); // PK truly does not exist
                when(ps.executeQuery()).thenReturn(rs);
            }
            return ps;
        });
        when(jdbcSqlExecutor.getConnection(dsA)).thenReturn(guardedConn);

        Map<String, Object> resp = guardedService.write(
            "orders.sync",
            Map.of("mode", "UPDATE", "row", Map.of("order_no", "ORD-NONE", "status", "CLOSED")),
            new DataApiCaller("erp", DataLevel.DATA_INTERNAL)
        );

        assertThat(resp.get("affectedRows")).isEqualTo(0);
        verify(guardedConn).commit();
    }

    @Test
    @DisplayName("GAP-19(a): 写入无法识别的 data_level 密级值时拒绝 (400) 不跳过密级校验")
    void rejectsUnrecognizedDataLevelValueInsteadOfSkippingClearanceCheck() throws Exception {
        api.setWritableColumnsJson("[\"order_no\",\"status\",\"data_level\"]");
        DatasetSecurityMetadataResolver resolver = mock(DatasetSecurityMetadataResolver.class);
        when(resolver.findDataLevelColumnInfo(dataset))
            .thenReturn(Optional.of(new DatasetSecurityMetadataResolver.ResolvedColumn("data_level", "varchar", false)));
        DatasetSqlBuilder sqlBuilder = mock(DatasetSqlBuilder.class);
        when(sqlBuilder.quoteColumn(any(), anyString())).thenAnswer(inv -> "\"" + inv.getArgument(1) + "\"");

        SvcApiQueryService guardedService = new SvcApiQueryService(
            apiRepository,
            datasetRepository,
            resolver,
            sqlBuilder,
            mock(QueryGateway.class),
            mock(CatalogMaskingService.class),
            metricService,
            new ObjectMapper(),
            infraDataSourceRepository,
            jdbcSqlExecutor
        );

        assertThatThrownBy(() ->
            guardedService.write(
                "orders.sync",
                Map.of("mode", "INSERT", "row", Map.of("order_no", "ORD-1", "status", "OPEN", "data_level", "UNKNOWN_TOP_SECRET")),
                new DataApiCaller("erp", DataLevel.DATA_INTERNAL)
            )
        ).isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.status()).isEqualTo(400));

        assertThatThrownBy(() ->
            guardedService.write(
                "orders.sync",
                Map.of("mode", "UPDATE", "row", Map.of("order_no", "ORD-1", "data_level", "BOGUS_LEVEL")),
                new DataApiCaller("erp", DataLevel.DATA_INTERNAL)
            )
        ).isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.status()).isEqualTo(400));

        verify(jdbcSqlExecutor, never()).getConnection(any());
    }

    @Test
    @DisplayName("GAP-19(b): INSERT 模式校验 CatalogRowFilterRule (= / IN / 全局+角色组合)，越界或缺失约束列 403 拒绝且零写入")
    void insertModeEnforcesRowFilterPredicatesAndRejectsOutOfScopeRows() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "service:dts-dataservice",
                "n/a",
                List.of(new SimpleGrantedAuthority(AuthoritiesConstants.SERVICE_INTERNAL))
            )
        );
        api.setWritableColumnsJson("[\"order_no\",\"status\",\"dept_code\",\"region\"]");

        CatalogRowFilterRuleRepository rowFilterRepo = mock(CatalogRowFilterRuleRepository.class);
        CatalogRowFilterRule globalRule = new CatalogRowFilterRule();
        globalRule.setRoles(null);
        globalRule.setExpression("t.status = 'ACTIVE'");

        CatalogRowFilterRule roleRuleA = new CatalogRowFilterRule();
        roleRuleA.setRoles(AuthoritiesConstants.EMPLOYEE);
        roleRuleA.setExpression("dept_code = 'D01'");

        CatalogRowFilterRule roleRuleB = new CatalogRowFilterRule();
        roleRuleB.setRoles("ROLE_REGIONAL_EDITOR");
        roleRuleB.setExpression("dept_code IN ('D02', 'D03')");

        when(rowFilterRepo.findByDataset(dataset)).thenReturn(List.of(globalRule, roleRuleA, roleRuleB));

        DatasetSqlBuilder sqlBuilder = mock(DatasetSqlBuilder.class);
        when(sqlBuilder.quoteColumn(any(), anyString())).thenAnswer(inv -> "\"" + inv.getArgument(1) + "\"");

        SvcApiQueryService guardedService = new SvcApiQueryService(
            apiRepository,
            datasetRepository,
            mock(DatasetSecurityMetadataResolver.class),
            sqlBuilder,
            mock(QueryGateway.class),
            mock(CatalogMaskingService.class),
            metricService,
            new ObjectMapper(),
            infraDataSourceRepository,
            jdbcSqlExecutor,
            null,
            rowFilterRepo
        );

        // Out-of-scope dept_code 'D99' -> 403
        assertThatThrownBy(() ->
            guardedService.write(
                "orders.sync",
                Map.of("mode", "INSERT", "row", Map.of("order_no", "ORD-1", "status", "ACTIVE", "dept_code", "D99")),
                new DataApiCaller("erp", DataLevel.DATA_INTERNAL)
            )
        ).isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.status()).isEqualTo(403));

        // Missing constrained dept_code column -> 403
        assertThatThrownBy(() ->
            guardedService.write(
                "orders.sync",
                Map.of("mode", "INSERT", "row", Map.of("order_no", "ORD-2", "status", "ACTIVE")),
                new DataApiCaller("erp", DataLevel.DATA_INTERNAL)
            )
        ).isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.status()).isEqualTo(403));

        // Violates global rule status = 'ACTIVE' -> 403
        assertThatThrownBy(() ->
            guardedService.write(
                "orders.sync",
                Map.of("mode", "INSERT", "row", Map.of("order_no", "ORD-3", "status", "DRAFT", "dept_code", "D01")),
                new DataApiCaller("erp", DataLevel.DATA_INTERNAL)
            )
        ).isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.status()).isEqualTo(403));

        verify(jdbcSqlExecutor, never()).getConnection(any());

        // Matches global rule AND roleRuleB ('D02' in ('D02','D03')) -> allowed!
        Map<String, Object> resp = guardedService.write(
            "orders.sync",
            Map.of("mode", "INSERT", "row", Map.of("order_no", "ORD-4", "status", "ACTIVE", "dept_code", "D02")),
            new DataApiCaller("erp", DataLevel.DATA_INTERNAL)
        );
        assertThat(resp.get("affectedRows")).isEqualTo(1);
        assertThat(dsAExecutedSqls).singleElement().asString().startsWith("INSERT INTO \"dws\".\"orders\"");
    }

    @Test
    @DisplayName("GAP-19(c)(d): UPDATE 剥离谓词前导 t. 别名且将多角色行过滤以 OR 组合而非矛盾 AND")
    void updateStripsLeadingTableAliasAndCombinesRoleRulesWithOr() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "service:dts-dataservice",
                "n/a",
                List.of(new SimpleGrantedAuthority(AuthoritiesConstants.SERVICE_INTERNAL))
            )
        );
        CatalogRowFilterRuleRepository rowFilterRepo = mock(CatalogRowFilterRuleRepository.class);
        CatalogRowFilterRule globalRule = new CatalogRowFilterRule();
        globalRule.setRoles(null);
        globalRule.setExpression("t.status = 't.OPEN'");

        CatalogRowFilterRule roleRuleA = new CatalogRowFilterRule();
        roleRuleA.setRoles("ROLE_DEPT_A");
        roleRuleA.setExpression("t.\"dept_code\" = 'D01'");

        CatalogRowFilterRule roleRuleB = new CatalogRowFilterRule();
        roleRuleB.setRoles("ROLE_DEPT_B");
        roleRuleB.setExpression("UPPER(TRIM(t.dept_code)) = 'D02'");

        when(rowFilterRepo.findByDataset(dataset)).thenReturn(List.of(globalRule, roleRuleA, roleRuleB));

        DatasetSqlBuilder sqlBuilder = mock(DatasetSqlBuilder.class);
        when(sqlBuilder.quoteColumn(any(), anyString())).thenAnswer(inv -> "\"" + inv.getArgument(1) + "\"");

        SvcApiQueryService guardedService = new SvcApiQueryService(
            apiRepository,
            datasetRepository,
            mock(DatasetSecurityMetadataResolver.class),
            sqlBuilder,
            mock(QueryGateway.class),
            mock(CatalogMaskingService.class),
            metricService,
            new ObjectMapper(),
            infraDataSourceRepository,
            jdbcSqlExecutor,
            null,
            rowFilterRepo
        );

        Map<String, Object> resp = guardedService.write(
            "orders.sync",
            Map.of("mode", "UPDATE", "row", Map.of("order_no", "ORD-1", "status", "CLOSED")),
            new DataApiCaller("erp", DataLevel.DATA_INTERNAL)
        );

        assertThat(resp.get("affectedRows")).isEqualTo(1);
        assertThat(dsAExecutedSqls).singleElement().asString()
            .contains("(status = 't.OPEN')")
            .contains("((\"dept_code\" = 'D01') OR (UPPER(TRIM(dept_code)) = 'D02'))")
            .doesNotContain("t.status")
            .doesNotContain("t.\"dept_code\"")
            .doesNotContain("t.dept_code");
    }

    @Test
    @DisplayName("GAP-19(e): originalAutoCommit=false 时仍正确 commit / rollback，并拒绝含空白或方括号的字段标识符")
    void commitsAndRollsBackWhenOriginalAutoCommitIsFalseAndRejectsUnsafeIdentifiers() throws Exception {
        // 1) Success path with originalAutoCommit = false -> must still commit(), must not toggle setAutoCommit
        Connection manualCommitConn = mock(Connection.class);
        when(manualCommitConn.getAutoCommit()).thenReturn(false);
        when(manualCommitConn.prepareStatement(anyString())).thenAnswer(inv -> {
            PreparedStatement ps = mock(PreparedStatement.class);
            when(ps.executeUpdate()).thenReturn(1);
            return ps;
        });
        when(jdbcSqlExecutor.getConnection(dsA)).thenReturn(manualCommitConn);

        Map<String, Object> okResp = service.write(
            "orders.sync",
            Map.of("mode", "INSERT", "row", Map.of("order_no", "ORD-10", "status", "OPEN")),
            new DataApiCaller("erp", DataLevel.DATA_INTERNAL)
        );
        assertThat(okResp.get("affectedRows")).isEqualTo(1);
        verify(manualCommitConn).commit();
        verify(manualCommitConn, never()).setAutoCommit(anyBoolean());

        // 2) Failure path with originalAutoCommit = false -> must still rollback()
        Connection failingManualConn = mock(Connection.class);
        when(failingManualConn.getAutoCommit()).thenReturn(false);
        when(failingManualConn.prepareStatement(anyString())).thenThrow(new java.sql.SQLException("constraint violation"));
        when(jdbcSqlExecutor.getConnection(dsA)).thenReturn(failingManualConn);

        assertThatThrownBy(() ->
            service.write(
                "orders.sync",
                Map.of("mode", "INSERT", "row", Map.of("order_no", "ORD-11", "status", "OPEN")),
                new DataApiCaller("erp", DataLevel.DATA_INTERNAL)
            )
        ).isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.status()).isEqualTo(409));
        verify(failingManualConn).rollback();
        verify(failingManualConn, never()).commit();
        verify(failingManualConn, never()).setAutoCommit(anyBoolean());

        // 3) Unsafe identifiers with whitespace or ']' rejected with 400
        api.setWritableColumnsJson("[\"order no\",\"bad]col\",\"order_no\"]");
        assertThatThrownBy(() ->
            service.write(
                "orders.sync",
                Map.of("mode", "INSERT", "row", Map.of("order no", "1")),
                new DataApiCaller("erp", DataLevel.DATA_INTERNAL)
            )
        ).isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.status()).isEqualTo(400));

        assertThatThrownBy(() ->
            service.write(
                "orders.sync",
                Map.of("mode", "INSERT", "row", Map.of("bad]col", "1")),
                new DataApiCaller("erp", DataLevel.DATA_INTERNAL)
            )
        ).isInstanceOfSatisfying(DataApiQueryException.class, ex -> assertThat(ex.status()).isEqualTo(400));
    }

    private static InfraDataSource activePostgres(UUID id, String name, String jdbcUrl) {
        InfraDataSource ds = new InfraDataSource();
        ds.setId(id);
        ds.setName(name);
        ds.setType("POSTGRESQL");
        ds.setStatus("ACTIVE");
        ds.setJdbcUrl(jdbcUrl);
        return ds;
    }

    private static Connection recordingConnection(List<String> executedSqls) throws Exception {
        Connection conn = mock(Connection.class);
        when(conn.getAutoCommit()).thenReturn(true);
        when(conn.prepareStatement(anyString())).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            PreparedStatement ps = mock(PreparedStatement.class);
            when(ps.executeUpdate()).thenAnswer(execInv -> {
                executedSqls.add(sql);
                return 1;
            });
            return ps;
        });
        return conn;
    }
}
