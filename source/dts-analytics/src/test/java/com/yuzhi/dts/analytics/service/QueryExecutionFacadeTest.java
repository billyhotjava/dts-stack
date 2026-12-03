package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.service.analysis.AnalysisForbiddenException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class QueryExecutionFacadeTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void prepare_nativeSelect_allowsReadOnlyQuery() throws Exception {
        QueryExecutionFacade service = service();
        JsonNode datasetQuery = objectMapper.readTree("""
                {
                  "database": 1,
                  "type": "native",
                  "native": { "query": "select * from test_table where id = {{id}}" }
                }
                """);
        JsonNode requestBody = objectMapper.readTree("""
                {
                  "parameters": { "id": 42 }
                }
                """);

        QueryExecutionFacade.PreparedQuery prepared =
                service.prepare(datasetQuery, requestBody, null, DatasetQueryService.DatasetConstraints.defaults());

        assertThat(prepared.databaseId()).isEqualTo(1L);
        assertThat(prepared.type()).isEqualTo("native");
        assertThat(prepared.sql()).isEqualTo("select * from test_table where id = ?");
        assertThat(prepared.bindings()).containsExactly(42);
    }

    @Test
    void prepare_nativeUpdate_rejected() throws Exception {
        QueryExecutionFacade service = service();
        JsonNode datasetQuery = objectMapper.readTree("""
                {
                  "database": 1,
                  "type": "native",
                  "native": { "query": "update test_table set name = 'a'" }
                }
                """);

        assertThatThrownBy(() -> service.prepare(datasetQuery, objectMapper.createObjectNode(), null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Only SELECT/WITH read-only SQL is allowed");
    }

    @Test
    void prepare_nativeMultiStatements_rejected() throws Exception {
        QueryExecutionFacade service = service();
        JsonNode datasetQuery = objectMapper.readTree("""
                {
                  "database": 1,
                  "type": "native",
                  "native": { "query": "select 1; select 2" }
                }
                """);

        assertThatThrownBy(() -> service.prepare(datasetQuery, objectMapper.createObjectNode(), null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Multiple SQL statements are not allowed");
    }

    @Test
    void prepare_nativeDangerousKeywordInStringLiteral_allowed() throws Exception {
        QueryExecutionFacade service = service();
        JsonNode datasetQuery = objectMapper.readTree("""
                {
                  "database": 1,
                  "type": "native",
                  "native": { "query": "select 'drop table demo' as msg" }
                }
                """);

        QueryExecutionFacade.PreparedQuery prepared =
                service.prepare(datasetQuery, objectMapper.createObjectNode(), null, null);

        assertThat(prepared.sql()).isEqualTo("select 'drop table demo' as msg");
    }

    @Test
    void prepare_nativeTrailingSemicolonWithComment_allowed() throws Exception {
        QueryExecutionFacade service = service();
        JsonNode datasetQuery = objectMapper.readTree("""
                {
                  "database": 1,
                  "type": "native",
                  "native": { "query": "select 1; -- trailing terminator in comment context" }
                }
                """);

        QueryExecutionFacade.PreparedQuery prepared =
                service.prepare(datasetQuery, objectMapper.createObjectNode(), null, null);

        assertThat(prepared.sql()).contains("select 1;");
    }

    @Test
    void prepare_nativeDollarTemplateTag_renderedWithBindings() throws Exception {
        QueryExecutionFacade service = service();
        JsonNode datasetQuery = objectMapper.readTree("""
                {
                  "database": 1,
                  "type": "native",
                  "native": { "query": "select * from test_table where day = ${day}" }
                }
                """);
        JsonNode requestBody = objectMapper.readTree("""
                {
                  "parameters": { "day": "2026-02-20" }
                }
                """);

        QueryExecutionFacade.PreparedQuery prepared =
                service.prepare(datasetQuery, requestBody, null, DatasetQueryService.DatasetConstraints.defaults());

        assertThat(prepared.sql()).isEqualTo("select * from test_table where day = ?");
        assertThat(prepared.bindings()).containsExactly("2026-02-20");
    }

    @Test
    void prepare_nativeTemplateWithoutParameters_rejected() throws Exception {
        QueryExecutionFacade service = service();
        JsonNode datasetQuery = objectMapper.readTree("""
                {
                  "database": 1,
                  "type": "native",
                  "native": { "query": "select * from test_table where id = {{id}}" }
                }
                """);

        assertThatThrownBy(() -> service.prepare(datasetQuery, objectMapper.createObjectNode(), null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Missing required SQL template parameters");
    }

    @Test
    void checkNativeSqlSafety_identifiesReadOnlyAndDangerousKeyword() {
        QueryExecutionFacade.NativeSqlSafety safe = QueryExecutionFacade.checkNativeSqlSafety("select 1");
        assertThat(safe.readOnlySql()).isTrue();
        assertThat(safe.multipleStatements()).isFalse();
        assertThat(safe.dangerousKeywordMatched()).isFalse();

        QueryExecutionFacade.NativeSqlSafety blocked =
                QueryExecutionFacade.checkNativeSqlSafety("select * from t; delete from t");
        assertThat(blocked.readOnlySql()).isTrue();
        assertThat(blocked.multipleStatements()).isTrue();
    }

    @Test
    void executeWithCompliance_retriesOnceWhenSqlCanBeAutofixed() throws Exception {
        RetryDatasetQueryService datasetQueryService = new RetryDatasetQueryService();
        QueryExecutionFacade service = executionService(datasetQueryService);

        QueryExecutionFacade.PreparedQuery prepared = new QueryExecutionFacade.PreparedQuery(
                1L,
                "native",
                "select 1, from test_table;",
                List.of(),
                null,
                DatasetQueryService.DatasetConstraints.defaults());

        DatasetQueryService.DatasetResult result = service.executeWithCompliance(prepared);

        assertThat(result.rows()).hasSize(1);
        assertThat(datasetQueryService.executedSql).hasSize(2);
        assertThat(datasetQueryService.executedSql.get(0)).isEqualTo("select 1, from test_table;");
        assertThat(datasetQueryService.executedSql.get(1)).isEqualTo("select 1 from test_table");
    }

    @Test
    void executeWithCompliance_doesNotRetryWhenErrorNotRetryable() {
        RetryDatasetQueryService datasetQueryService = new RetryDatasetQueryService();
        datasetQueryService.failWithConnectionRefused = true;
        QueryExecutionFacade service = executionService(datasetQueryService);

        QueryExecutionFacade.PreparedQuery prepared = new QueryExecutionFacade.PreparedQuery(
                1L,
                "native",
                "select 1 from test_table",
                List.of(),
                null,
                DatasetQueryService.DatasetConstraints.defaults());

        assertThatThrownBy(() -> service.executeWithCompliance(prepared))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("connection refused");
        assertThat(datasetQueryService.executedSql).hasSize(1);
    }

    @Test
    void executeWithComplianceOutcome_recordsAutoFixRetryAttempts() throws Exception {
        RetryDatasetQueryService datasetQueryService = new RetryDatasetQueryService();
        QueryExecutionFacade service = executionService(datasetQueryService);

        QueryExecutionFacade.PreparedQuery prepared = new QueryExecutionFacade.PreparedQuery(
                1L,
                "native",
                "select 1, from test_table;",
                List.of(),
                null,
                DatasetQueryService.DatasetConstraints.defaults());

        QueryExecutionFacade.ExecutionOutcome outcome = service.executeWithComplianceOutcome(prepared);

        assertThat(outcome.result().rows()).hasSize(1);
        assertThat(outcome.attempts()).hasSize(2);
        assertThat(outcome.attempts().get(0).success()).isFalse();
        assertThat(outcome.attempts().get(0).errorCategory()).isEqualTo("syntax");
        assertThat(outcome.attempts().get(0).retryPlanned()).isTrue();
        assertThat(outcome.attempts().get(1).success()).isTrue();
        assertThat(outcome.attempts().get(1).fromAutoFix()).isTrue();
    }

    @Test
    void executeWithCompliance_retriesOnCommaBeforeClosingParenthesis() throws Exception {
        RetryDatasetQueryService datasetQueryService = new RetryDatasetQueryService();
        QueryExecutionFacade service = executionService(datasetQueryService);

        QueryExecutionFacade.PreparedQuery prepared = new QueryExecutionFacade.PreparedQuery(
                1L,
                "native",
                "select sum(amount, ) from test_table",
                List.of(),
                null,
                DatasetQueryService.DatasetConstraints.defaults());

        DatasetQueryService.DatasetResult result = service.executeWithCompliance(prepared);

        assertThat(result.rows()).hasSize(1);
        assertThat(datasetQueryService.executedSql).hasSize(2);
        assertThat(datasetQueryService.executedSql.get(1)).isEqualTo("select sum(amount) from test_table");
    }

    @Test
    void executeWithCompliance_enforcesPlatformRowPredicatesAndColumnMasking() throws Exception {
        RetryDatasetQueryService datasetQueryService = new RetryDatasetQueryService();
        datasetQueryService.nextResult = new DatasetQueryService.DatasetResult(
                List.of(List.of("ORD-1", "13812345678", "secret-val")),
                List.of(
                        Map.of("name", "order_no"),
                        Map.of("name", "phone"),
                        Map.of("name", "salary")),
                List.of(),
                "UTC");
        PlatformPermissionClient permissionClient = mock(PlatformPermissionClient.class);
        when(permissionClient.sourceReadPolicy(
                        eq("alice"), eq("ROLE_EMPLOYEE"), eq("D01"), eq("INTERNAL"), eq("orders"), any()))
                .thenReturn(new PlatformPermissionClient.SourcePolicy(
                        true,
                        true,
                        List.of("dept_code = 'D01'", "region = 'EAST'"),
                        List.of("phone", "salary"),
                        Map.of("phone", "MASK_PHONE", "salary", "NULL"),
                        false,
                        "platform-row-filter+masking",
                        "READY"));

        QueryExecutionFacade facade = new QueryExecutionFacade(
                datasetQueryService,
                null,
                new NativeQueryTemplateService(),
                new ScreenComplianceService(objectMapper),
                permissionClient,
                null,
                true);

        QueryExecutionFacade.PreparedQuery prepared = new QueryExecutionFacade.PreparedQuery(
                1L,
                "native",
                "SELECT order_no, phone, salary FROM dws.orders;",
                List.of(),
                null,
                DatasetQueryService.DatasetConstraints.defaults());

        DatasetQueryService.DatasetResult result = facade.executeWithCompliance(
                prepared,
                new QueryExecutionFacade.PolicyContext("alice", "ROLE_EMPLOYEE", "D01", "INTERNAL"));

        assertThat(datasetQueryService.executedSql).singleElement().isEqualTo(
                "SELECT order_no, phone, salary FROM dws.orders WHERE (dept_code = 'D01') AND (region = 'EAST')");
        assertThat(result.rows().get(0)).containsExactly("ORD-1", "138****5678", null);
        verify(permissionClient).sourceReadPolicy("alice", "ROLE_EMPLOYEE", "D01", "INTERNAL", "orders", null);
    }

    @Test
    void executeWithCompliance_skipsRowPredicatesAndMaskingWhenBypassed() throws Exception {
        RetryDatasetQueryService datasetQueryService = new RetryDatasetQueryService();
        datasetQueryService.nextResult = new DatasetQueryService.DatasetResult(
                List.of(List.of("ORD-1", "13812345678")),
                List.of(Map.of("name", "order_no"), Map.of("name", "phone")),
                List.of(),
                "UTC");
        PlatformPermissionClient permissionClient = mock(PlatformPermissionClient.class);
        when(permissionClient.sourceReadPolicy(
                        eq("instowner"), eq("ROLE_INST_DATA_OWNER"), eq("D01"), eq("CONFIDENTIAL"), eq("orders"), any()))
                .thenReturn(new PlatformPermissionClient.SourcePolicy(
                        true,
                        true,
                        List.of("dept_code = 'D01'"),
                        List.of("phone"),
                        Map.of("phone", "MASK_PHONE"),
                        true,
                        "platform-permission",
                        "READY"));

        QueryExecutionFacade facade = new QueryExecutionFacade(
                datasetQueryService,
                null,
                new NativeQueryTemplateService(),
                new ScreenComplianceService(objectMapper),
                permissionClient,
                null,
                true);

        QueryExecutionFacade.PreparedQuery prepared = new QueryExecutionFacade.PreparedQuery(
                1L,
                "native",
                "SELECT order_no, phone FROM dws.orders",
                List.of(),
                null,
                DatasetQueryService.DatasetConstraints.defaults());

        DatasetQueryService.DatasetResult result = facade.executeWithCompliance(
                prepared,
                new QueryExecutionFacade.PolicyContext("instowner", "ROLE_INST_DATA_OWNER", "D01", "CONFIDENTIAL"));

        assertThat(datasetQueryService.executedSql).singleElement().isEqualTo("SELECT order_no, phone FROM dws.orders");
        assertThat(result.rows().get(0)).containsExactly("ORD-1", "13812345678");
    }

    @Test
    void executeWithCompliance_failsClosedWhenPlatformExplicitlyDeniesAccess() {
        RetryDatasetQueryService datasetQueryService = new RetryDatasetQueryService();
        PlatformPermissionClient permissionClient = mock(PlatformPermissionClient.class);
        when(permissionClient.sourceReadPolicy(
                        eq("bob"), eq("ROLE_EMPLOYEE"), eq("D02"), eq("PUBLIC"), eq("orders"), any()))
                .thenReturn(PlatformPermissionClient.SourcePolicy.denied());

        QueryExecutionFacade facade = new QueryExecutionFacade(
                datasetQueryService,
                null,
                new NativeQueryTemplateService(),
                new ScreenComplianceService(objectMapper),
                permissionClient,
                null,
                true);

        QueryExecutionFacade.PreparedQuery prepared = new QueryExecutionFacade.PreparedQuery(
                1L,
                "native",
                "SELECT * FROM dws.orders",
                List.of(),
                null,
                DatasetQueryService.DatasetConstraints.defaults());

        assertThatThrownBy(() -> facade.executeWithCompliance(
                        prepared,
                        new QueryExecutionFacade.PolicyContext("bob", "ROLE_EMPLOYEE", "D02", "PUBLIC")))
                .isInstanceOf(AnalysisForbiddenException.class);
        assertThat(datasetQueryService.executedSql).isEmpty();
    }

    @Test
    void executeWithCompliance_failsClosedWhenPlatformUnavailableNotResolvedOrUserMissing() {
        RetryDatasetQueryService datasetQueryService = new RetryDatasetQueryService();
        PlatformPermissionClient permissionClient = mock(PlatformPermissionClient.class);
        QueryExecutionFacade facade = new QueryExecutionFacade(
                datasetQueryService,
                null,
                new NativeQueryTemplateService(),
                new ScreenComplianceService(objectMapper),
                permissionClient,
                null,
                true);

        QueryExecutionFacade.PreparedQuery prepared = new QueryExecutionFacade.PreparedQuery(
                1L,
                "native",
                "SELECT * FROM dws.orders",
                List.of(),
                null,
                DatasetQueryService.DatasetConstraints.defaults());

        // Missing username / null PolicyContext -> fail closed
        assertThatThrownBy(() -> facade.executeWithCompliance(prepared, (QueryExecutionFacade.PolicyContext) null))
                .isInstanceOf(AnalysisForbiddenException.class);
        assertThatThrownBy(() -> facade.executeWithCompliance(
                        prepared, new QueryExecutionFacade.PolicyContext("   ", "ROLE_EMPLOYEE", "D01", "INTERNAL")))
                .isInstanceOf(AnalysisForbiddenException.class);

        // UNAVAILABLE -> fail closed
        when(permissionClient.sourceReadPolicy(eq("bob"), any(), any(), any(), eq("orders"), any()))
                .thenReturn(PlatformPermissionClient.SourcePolicy.unavailable());
        assertThatThrownBy(() -> facade.executeWithCompliance(
                        prepared, new QueryExecutionFacade.PolicyContext("bob", "ROLE_EMPLOYEE", "D01", "INTERNAL")))
                .isInstanceOf(AnalysisForbiddenException.class);

        // NOT_RESOLVED -> fail closed
        when(permissionClient.sourceReadPolicy(eq("bob"), any(), any(), any(), eq("orders"), any()))
                .thenReturn(PlatformPermissionClient.SourcePolicy.notResolved());
        assertThatThrownBy(() -> facade.executeWithCompliance(
                        prepared, new QueryExecutionFacade.PolicyContext("bob", "ROLE_EMPLOYEE", "D01", "INTERNAL")))
                .isInstanceOf(AnalysisForbiddenException.class);

        assertThat(datasetQueryService.executedSql).isEmpty();
    }

    @Test
    void extractPhysicalTables_blocksSqlBypassPatternsIncludingCommaJoinOnlyLateralAndComments() {
        assertThat(QueryExecutionFacade.extractPhysicalTables(
                        "SELECT * FROM safe_table, secret_table"))
                .containsExactly(
                        new QueryExecutionFacade.TableRef(null, "safe_table"),
                        new QueryExecutionFacade.TableRef(null, "secret_table"));

        assertThat(QueryExecutionFacade.extractPhysicalTables(
                        "SELECT * FROM ONLY dws.safe_table s, ONLY \"dws\".\"secret_table\" AS t WHERE s.id = t.id"))
                .containsExactly(
                        new QueryExecutionFacade.TableRef("dws", "safe_table"),
                        new QueryExecutionFacade.TableRef("dws", "secret_table"));

        assertThat(QueryExecutionFacade.extractPhysicalTables(
                        "SELECT * FROM safe_table a CROSS JOIN LATERAL (SELECT * FROM secret_table WHERE secret_table.id = a.id) b"))
                .containsExactly(
                        new QueryExecutionFacade.TableRef(null, "safe_table"),
                        new QueryExecutionFacade.TableRef(null, "secret_table"));

        assertThat(QueryExecutionFacade.extractPhysicalTables(
                        "SELECT 'FROM ignored_str', * FROM /* FROM fake */ dws /* c */ . /* c */ secret_table -- FROM fake2"))
                .containsExactly(new QueryExecutionFacade.TableRef("dws", "secret_table"));

        assertThat(QueryExecutionFacade.extractPhysicalTables(
                        "SELECT * FROM (safe_table JOIN secret_table ON safe_table.id = secret_table.id)"))
                .containsExactly(
                        new QueryExecutionFacade.TableRef(null, "safe_table"),
                        new QueryExecutionFacade.TableRef(null, "secret_table"));

        assertThat(QueryExecutionFacade.extractPhysicalTables(
                        "WITH cte AS MATERIALIZED (SELECT * FROM dws.orders) SELECT * FROM cte, dws.secret"))
                .containsExactly(
                        new QueryExecutionFacade.TableRef("dws", "orders"),
                        new QueryExecutionFacade.TableRef("dws", "secret"));
    }

    @Test
    void applyRowPredicates_injectsWhereIntoSimpleSelectAndSafelyWrapsComplexQueries() {
        // Simple aggregate without projecting RLS column
        assertThat(QueryExecutionFacade.applyRowPredicates(
                        "SELECT COUNT(*) FROM dws.orders;", List.of("dept_code = 'D01'")))
                .isEqualTo("SELECT COUNT(*) FROM dws.orders WHERE (dept_code = 'D01')");

        // Injects before GROUP BY / ORDER BY / LIMIT
        assertThat(QueryExecutionFacade.applyRowPredicates(
                        "SELECT status, COUNT(*) FROM dws.orders GROUP BY status ORDER BY 2 DESC LIMIT 10; -- trailing",
                        List.of("dept_code = 'D01'")))
                .isEqualTo("SELECT status, COUNT(*) FROM dws.orders WHERE (dept_code = 'D01') GROUP BY status ORDER BY 2 DESC LIMIT 10");

        // Parenthesizes existing OR condition so RLS cannot be bypassed by operator precedence
        assertThat(QueryExecutionFacade.applyRowPredicates(
                        "SELECT id FROM dws.orders WHERE status = 'A' OR status = 'B' ORDER BY id OFFSET 0 ROWS FETCH NEXT 10 ROWS ONLY",
                        List.of("dept_code = 'D01'")))
                .isEqualTo("SELECT id FROM dws.orders WHERE (status = 'A' OR status = 'B') AND (dept_code = 'D01') ORDER BY id OFFSET 0 ROWS FETCH NEXT 10 ROWS ONLY");

        // Oracle FETCH FIRST
        assertThat(QueryExecutionFacade.applyRowPredicates(
                        "SELECT id FROM dws.orders FETCH FIRST 5 ROWS ONLY",
                        List.of("dept_code = 'D01'")))
                .isEqualTo("SELECT id FROM dws.orders WHERE (dept_code = 'D01') FETCH FIRST 5 ROWS ONLY");

        // WITH CTE and UNION fall back to wrapped subquery with newline before ) _dts_rls
        assertThat(QueryExecutionFacade.applyRowPredicates(
                        "WITH c AS (SELECT * FROM dws.orders) SELECT * FROM c -- trailing comment",
                        List.of("dept_code = 'D01'")))
                .isEqualTo("SELECT * FROM (WITH c AS (SELECT * FROM dws.orders) SELECT * FROM c\n) _dts_rls WHERE (dept_code = 'D01')");

        assertThat(QueryExecutionFacade.applyRowPredicates(
                        "SELECT id FROM a UNION SELECT id FROM b; /* trailing */",
                        List.of("dept_code = 'D01'")))
                .isEqualTo("SELECT * FROM (SELECT id FROM a UNION SELECT id FROM b\n) _dts_rls WHERE (dept_code = 'D01')");
    }

    @Test
    void extractPhysicalTables_ignoresCtesFunctionsAndSystemSchemas() {
        String sql = """
                WITH recent_orders AS (
                    SELECT EXTRACT(YEAR FROM created_at) AS yr, o.id
                    FROM "dws"."orders" o
                    JOIN dws.customers c ON o.customer_id = c.id
                )
                SELECT 'from ignored_table', r.id FROM recent_orders r
                """;
        List<QueryExecutionFacade.TableRef> refs = QueryExecutionFacade.extractPhysicalTables(sql);
        assertThat(refs).containsExactly(
                new QueryExecutionFacade.TableRef("dws", "orders"),
                new QueryExecutionFacade.TableRef("dws", "customers"));
        assertThat(QueryExecutionFacade.extractPhysicalTables("SELECT 1 AS one")).isEmpty();
        assertThat(QueryExecutionFacade.extractPhysicalTables("SELECT * FROM information_schema.tables")).isEmpty();
    }

    private QueryExecutionFacade service() {
        NativeQueryTemplateService nativeQueryTemplateService = new NativeQueryTemplateService();
        return new QueryExecutionFacade(
                null,
                null,
                nativeQueryTemplateService,
                null);
    }

    private QueryExecutionFacade executionService(RetryDatasetQueryService datasetQueryService) {
        NativeQueryTemplateService nativeQueryTemplateService = new NativeQueryTemplateService();
        return new QueryExecutionFacade(
                datasetQueryService,
                null,
                nativeQueryTemplateService,
                new ScreenComplianceService(objectMapper));
    }

    private static final class RetryDatasetQueryService extends DatasetQueryService {
        private final List<String> executedSql = new ArrayList<>();
        private boolean failWithConnectionRefused;
        private DatasetResult nextResult;

        private RetryDatasetQueryService() {
            super(null);
        }

        @Override
        public DatasetResult runNative(long databaseId, String sql, DatasetConstraints constraints, List<Object> bindings)
                throws SQLException {
            executedSql.add(sql);
            if (failWithConnectionRefused) {
                throw new SQLException("connection refused");
            }
            if (sql.contains(", from") || sql.contains(", )") || sql.contains(",,") || sql.contains("，") || sql.contains("（")) {
                throw new SQLException("syntax error at or near \"from\"");
            }
            if (nextResult != null) {
                return nextResult;
            }
            return new DatasetResult(List.of(List.of(1)), List.of(), List.of(), "UTC");
        }
    }
}
