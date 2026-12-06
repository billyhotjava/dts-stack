package com.yuzhi.dts.platform.service.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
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
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.sql.JdbcSqlExecutor;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class QualityRuleCleansingPostgresIT {

    private static final UUID DATASET_ID = UUID.fromString("10000000-0000-0000-0000-000000000101");
    private static final UUID SOURCE_ID = UUID.fromString("20000000-0000-0000-0000-000000000101");
    private static final UUID RUN_1 = UUID.fromString("30000000-0000-0000-0000-000000000101");
    private static final UUID RUN_2 = UUID.fromString("30000000-0000-0000-0000-000000000102");
    private static final UUID RUN_3 = UUID.fromString("30000000-0000-0000-0000-000000000103");

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withDatabaseName("quality_cleansing_it")
        .withUsername("cleansing_test")
        .withPassword("cleansing_test");

    private GovCleansingFunctionRepository functionRepository;
    private GovQualityRunRepository runRepository;
    private GovRuleVersionRepository ruleVersionRepository;
    private GovRuleBindingRepository ruleBindingRepository;
    private GovDataEditLogRepository editLogRepository;
    private CatalogDatasetRepository datasetRepository;
    private InfraDataSourceRepository dataSourceRepository;
    private QualityRunService qualityRunService;
    private AccessChecker accessChecker;
    private QualityEffectiveDepartmentResolver departmentResolver;
    private JdbcSqlExecutor jdbcSqlExecutor;
    private QualityRuleCleansingService service;

    @BeforeEach
    void setUp() throws Exception {
        functionRepository = mock(GovCleansingFunctionRepository.class);
        runRepository = mock(GovQualityRunRepository.class);
        ruleVersionRepository = mock(GovRuleVersionRepository.class);
        ruleBindingRepository = mock(GovRuleBindingRepository.class);
        editLogRepository = mock(GovDataEditLogRepository.class);
        datasetRepository = mock(CatalogDatasetRepository.class);
        dataSourceRepository = mock(InfraDataSourceRepository.class);
        qualityRunService = mock(QualityRunService.class);
        accessChecker = mock(AccessChecker.class);
        departmentResolver = mock(QualityEffectiveDepartmentResolver.class);
        jdbcSqlExecutor = mock(JdbcSqlExecutor.class);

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
            null,
            new GovernanceProperties(),
            new ObjectMapper()
        );

        try (Connection conn = POSTGRES.createConnection(""); Statement stmt = conn.createStatement()) {
            stmt.execute("DROP TABLE IF EXISTS public.dwd_orders_cleansed");
            stmt.execute("DROP TABLE IF EXISTS public.ods_orders");
            stmt.execute(
                "CREATE TABLE public.ods_orders (" +
                "id INT PRIMARY KEY, " +
                "customer_name VARCHAR(100), " +
                "phone VARCHAR(100), " +
                "vendor VARCHAR(100))"
            );
            stmt.execute(
                "INSERT INTO public.ods_orders (id, customer_name, phone, vendor) VALUES " +
                "(1, '  Alice  ', 'A\u00c2\u00a0B\u200b', NULL), " +
                "(2, 'Bob', ' 13800138000 ', '   ')"
            );
        }

        InfraDataSource source = new InfraDataSource();
        source.setId(SOURCE_ID);
        source.setType("POSTGRESQL");
        source.setJdbcUrl(POSTGRES.getJdbcUrl());
        when(dataSourceRepository.findById(SOURCE_ID)).thenReturn(Optional.of(source));
        when(jdbcSqlExecutor.getConnection(source)).thenAnswer(inv -> POSTGRES.createConnection(""));
        when(editLogRepository.save(any(GovDataEditLog.class))).thenAnswer(inv -> {
            GovDataEditLog logEntry = inv.getArgument(0);
            if (logEntry.getId() == null) {
                logEntry.setId(UUID.randomUUID());
            }
            return logEntry;
        });
    }

    @Test
    void sequentialMultiRuleCleansingPreservesPriorCleansedColumnsAndSupportsRebuildAndSchemaEvolution()
        throws Exception {
        GovCleansingFunction trimFn = cleansingFn("TRIM", "去首尾空格", "TRIM({{column}})", 10);
        GovCleansingFunction trimInvisibleFn = cleansingFn(
            "TRIM_INVISIBLE",
            "去不可见字符",
            "regexp_replace({{column}}, E'[\\\\x00-\\\\x1f\\\\x7f\\\\xc2\\\\xa0]|\\\\u200b|\\\\ufeff', '', 'g')",
            20
        );
        GovCleansingFunction fillDefaultFn = cleansingFn(
            "FILL_DEFAULT",
            "空值填充默认值",
            "COALESCE(NULLIF(TRIM({{column}}), ''), '{{default_value}}')",
            30
        );
        when(functionRepository.findByEnabledTrueOrderByDisplayOrderAsc())
            .thenReturn(List.of(trimFn, trimInvisibleFn, fillDefaultFn));

        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(DATASET_ID);
        dataset.setName("ods_orders");
        dataset.setHiveDatabase("public");
        dataset.setHiveTable("ods_orders");
        dataset.setSourceId(SOURCE_ID);
        dataset.setOwnerDept("D01");
        when(datasetRepository.findById(DATASET_ID)).thenReturn(Optional.of(dataset));
        when(accessChecker.canPerform(dataset, AssetAction.UPDATE)).thenReturn(true);
        when(departmentResolver.resolve("D01")).thenReturn("D01");
        when(accessChecker.departmentAllowed(dataset, "D01")).thenReturn(true);

        GovQualityRun run1 = run(RUN_1, dataset, "TRIM_WHITESPACE", "{\"column\":\"customer_name\"}", "customer_name");
        GovQualityRun run2 = run(
            RUN_2,
            dataset,
            "FORMAT",
            "{\"cleansingFunctions\":[\"TRIM_INVISIBLE\"],\"column\":\"phone\"}",
            "phone"
        );
        GovQualityRun run3 = run(
            RUN_3,
            dataset,
            "NOT_NULL",
            "{\"templateCode\":\"NOT_NULL\",\"column\":\"vendor\"}",
            "vendor"
        );
        when(runRepository.findById(RUN_1)).thenReturn(Optional.of(run1));
        when(runRepository.findById(RUN_2)).thenReturn(Optional.of(run2));
        when(runRepository.findById(RUN_3)).thenReturn(Optional.of(run3));

        // 1. First rule cleanses customer_name -> REBUILD creates public.dwd_orders_cleansed
        Map<String, Object> preview1 = service.preview(RUN_1, Map.of(), "alice", "D01");
        assertThat(preview1).containsEntry("cleansingMode", "REBUILD").containsEntry("affectedRows", 1L);
        Map<String, Object> exec1 = service.execute(
            RUN_1,
            Map.of("previewChecksum", preview1.get("previewChecksum")),
            "alice",
            "D01"
        );
        assertThat(exec1).containsEntry("cleansingMode", "REBUILD").containsEntry("updatedRows", 1L);

        // 2. Second rule cleanses phone -> INCREMENTAL updates dwd_orders_cleansed without dropping customer_name
        Map<String, Object> preview2 = service.preview(RUN_2, Map.of(), "alice", "D01");
        assertThat(preview2).containsEntry("cleansingMode", "INCREMENTAL").containsEntry("affectedRows", 1L);
        Map<String, Object> exec2 = service.execute(
            RUN_2,
            Map.of("previewChecksum", preview2.get("previewChecksum")),
            "alice",
            "D01"
        );
        assertThat(exec2).containsEntry("cleansingMode", "INCREMENTAL").containsEntry("updatedRows", 1L);

        // 3. Third rule (auto-matched NOT_NULL -> FILL_DEFAULT) without default_value returns requiredParams
        Map<String, Object> unmatched3 = service.preview(RUN_3, Map.of(), "alice", "D01");
        assertThat(unmatched3)
            .containsEntry("matched", false)
            .containsEntry("reason", "model-requires-parameters");
        assertThat(unmatched3.get("requiredParams")).isEqualTo(List.of("default_value"));

        // Provide default_value -> INCREMENTAL updates vendor while preserving customer_name & phone
        Map<String, Object> preview3 = service.preview(
            RUN_3,
            Map.of("params", Map.of("default_value", "UNKNOWN")),
            "alice",
            "D01"
        );
        assertThat(preview3).containsEntry("cleansingMode", "INCREMENTAL").containsEntry("affectedRows", 2L);
        Map<String, Object> exec3 = service.execute(
            RUN_3,
            Map.of(
                "params",
                Map.of("default_value", "UNKNOWN"),
                "previewChecksum",
                preview3.get("previewChecksum")
            ),
            "alice",
            "D01"
        );
        assertThat(exec3).containsEntry("cleansingMode", "INCREMENTAL").containsEntry("updatedRows", 2L);

        // Verify dwd_orders_cleansed retains ALL three cleansed columns while ods_orders remains untouched
        Map<Integer, List<String>> dwdRows = queryOrderRows("public.dwd_orders_cleansed");
        assertThat(dwdRows.get(1)).containsExactly("Alice", "A\u00c2B", "UNKNOWN");
        assertThat(dwdRows.get(2)).containsExactly("Bob", " 13800138000 ", "UNKNOWN");

        Map<Integer, List<String>> odsRows = queryOrderRows("public.ods_orders");
        assertThat(odsRows.get(1)).containsExactly("  Alice  ", "A\u00c2\u00a0B\u200b", null);
        assertThat(odsRows.get(2)).containsExactly("Bob", " 13800138000 ", "   ");

        // 4. Incremental preview on Rule 1 now reports 0 remaining affected rows in dwd_orders_cleansed
        Map<String, Object> rePreview1 = service.preview(RUN_1, Map.of(), "alice", "D01");
        assertThat(rePreview1).containsEntry("cleansingMode", "INCREMENTAL").containsEntry("affectedRows", 0L);

        // 5. rebuildFromOds = true restores phone & vendor from ods_orders while re-cleansing customer_name
        Map<String, Object> rebuildPreview = service.preview(
            RUN_1,
            Map.of("rebuildFromOds", true),
            "alice",
            "D01"
        );
        assertThat(rebuildPreview)
            .containsEntry("cleansingMode", "REBUILD")
            .containsEntry("rebuildFromOds", true)
            .containsEntry("affectedRows", 1L);
        Map<String, Object> rebuildExec = service.execute(
            RUN_1,
            Map.of("rebuildFromOds", true, "previewChecksum", rebuildPreview.get("previewChecksum")),
            "alice",
            "D01"
        );
        assertThat(rebuildExec).containsEntry("cleansingMode", "REBUILD").containsEntry("updatedRows", 1L);
        Map<Integer, List<String>> afterRebuild = queryOrderRows("public.dwd_orders_cleansed");
        assertThat(afterRebuild.get(1)).containsExactly("Alice", "A\u00c2\u00a0B\u200b", null);

        // 6. Schema evolution on ods_orders automatically triggers REBUILD even when rebuildFromOds = false
        try (Connection conn = POSTGRES.createConnection(""); Statement stmt = conn.createStatement()) {
            stmt.execute("ALTER TABLE public.ods_orders ADD COLUMN region VARCHAR(50) DEFAULT 'CN'");
        }
        Map<String, Object> evolvedPreview = service.preview(RUN_2, Map.of(), "alice", "D01");
        assertThat(evolvedPreview).containsEntry("cleansingMode", "REBUILD").containsEntry("affectedRows", 1L);
        service.execute(RUN_2, Map.of("previewChecksum", evolvedPreview.get("previewChecksum")), "alice", "D01");
        try (
            Connection conn = POSTGRES.createConnection("");
            PreparedStatement ps = conn.prepareStatement("SELECT region FROM public.dwd_orders_cleansed WHERE id = 1");
            ResultSet rs = ps.executeQuery()
        ) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("CN");
        }
    }

    private static Map<Integer, List<String>> queryOrderRows(String table) throws SQLException {
        Map<Integer, List<String>> rows = new LinkedHashMap<>();
        try (
            Connection conn = POSTGRES.createConnection("");
            PreparedStatement ps = conn.prepareStatement(
                "SELECT id, customer_name, phone, vendor FROM " + table + " ORDER BY id"
            );
            ResultSet rs = ps.executeQuery()
        ) {
            while (rs.next()) {
                rows.put(
                    rs.getInt(1),
                    java.util.Arrays.asList(rs.getString(2), rs.getString(3), rs.getString(4))
                );
            }
        }
        return rows;
    }

    private static GovQualityRun run(
        UUID runId,
        CatalogDataset dataset,
        String ruleType,
        String definitionJson,
        String fieldRefs
    ) {
        GovRule rule = new GovRule();
        rule.setId(UUID.randomUUID());
        rule.setCode("RULE_" + ruleType);
        rule.setName("规则-" + ruleType);
        rule.setType(ruleType);
        rule.setDatasetId(dataset.getId());

        GovRuleVersion version = new GovRuleVersion();
        version.setId(UUID.randomUUID());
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
        run.setId(runId);
        run.setRule(rule);
        run.setRuleVersion(version);
        run.setBinding(binding);
        run.setDatasetId(dataset.getId());
        run.setStatus("FAILED");
        return run;
    }

    private static GovCleansingFunction cleansingFn(String code, String name, String sqlExpr, int order) {
        GovCleansingFunction fn = new GovCleansingFunction();
        fn.setId(UUID.randomUUID());
        fn.setCode(code);
        fn.setName(name);
        fn.setSqlExpression(sqlExpr);
        fn.setDisplayOrder(order);
        fn.setBuiltin(Boolean.TRUE);
        fn.setEnabled(Boolean.TRUE);
        return fn;
    }
}
