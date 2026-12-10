package com.yuzhi.dts.platform.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.IntegrationTest;
import com.yuzhi.dts.platform.config.JdbcWriteTransactionGuardProperties.Mode;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.governance.GovCleansingFunction;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.governance.GovCleansingFunctionRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.catalog.ManagedPostgresCopyDestructionAdapter;
import com.yuzhi.dts.platform.service.governance.DataCleansingService;
import com.yuzhi.dts.platform.service.modeling.ModelGovernancePolicyAdministrationService;
import com.yuzhi.dts.platform.service.modeling.ModelGovernancePolicyPort.QualityGate;
import com.yuzhi.dts.platform.service.sql.SqlResultStreamService;
import com.yuzhi.dts.platform.service.sql.SqlSubqueryService;
import com.yuzhi.dts.platform.service.sql.SqlSubqueryServiceImpl;
import com.yuzhi.dts.platform.service.sql.dto.TempViewDto;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Verifies the primary {@code dataSource} bean is wrapped by {@link JdbcWriteTransactionGuardDataSource}
 * in {@link Mode#FAIL} under the full Spring Boot + Liquibase + JPA + Hikari ({@code auto-commit: false})
 * context, and verifies newly fixed silent-rollback paths persist cleanly.
 */
@IntegrationTest
@ActiveProfiles("testdev")
@TestPropertySource(properties = "dts.lifecycle.destruction.postgres-enabled=true")
class JdbcWriteTransactionGuardIntegrationIT {

    @MockitoBean(name = "modelGovernanceJwtDecoder")
    private JwtDecoder modelGovernanceJwtDecoder;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private ModelGovernancePolicyAdministrationService governancePolicyService;

    @Autowired
    private ManagedPostgresCopyDestructionAdapter postgresCopyDestructionAdapter;

    @Autowired
    private DataCleansingService dataCleansingService;

    @Autowired
    private GovCleansingFunctionRepository cleansingFunctionRepository;

    @Autowired
    private InfraDataSourceRepository infraDataSourceRepository;

    @Autowired
    private Environment environment;

    @Test
    void primaryDataSourceIsGuardedAndEnforcesSpringTransactionsWhileLiquibaseBootsCleanly() {
        assertThat(dataSource).isInstanceOf(JdbcWriteTransactionGuardDataSource.class);
        JdbcWriteTransactionGuardDataSource guarded = (JdbcWriteTransactionGuardDataSource) dataSource;
        assertThat(guarded.getMode()).isEqualTo(Mode.FAIL);
        assertThat(JdbcWriteTransactionGuardDataSource.unwrap(dataSource)).isNotSameAs(dataSource);

        // Liquibase bootstrapped schema cleanly using the unwrapped DataSource.
        Integer changeLogCount = jdbcTemplate.queryForObject("SELECT count(*) FROM databasechangelog", Integer.class);
        assertThat(changeLogCount).isNotNull().isGreaterThan(0);

        // Non-transactional write through JdbcTemplate is blocked immediately instead of silently rolling back.
        assertThatThrownBy(() ->
            jdbcTemplate.update(
                "UPDATE modeling_platform_governance_policy SET quality_gate = quality_gate WHERE policy_key = 'NON_EXISTENT'"
            )
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("NO_ACTIVE_TRANSACTION");

        // Transactional write through JpaTransactionManager succeeds.
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        Integer updated = tx.execute(status ->
            jdbcTemplate.update(
                "UPDATE modeling_platform_governance_policy SET quality_gate = quality_gate WHERE policy_key = 'NON_EXISTENT'"
            )
        );
        assertThat(updated).isZero();
    }

    @Test
    void fixedServiceWritersCommitUnderAutoCommitFalseAndGuardFailMode() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        // 1. ModelGovernancePolicyAdministrationService#update previously lacked @Transactional.
        var before = governancePolicyService.current();
        QualityGate toggled = before.qualityGate() == QualityGate.ADVISORY ? QualityGate.BLOCKING : QualityGate.ADVISORY;
        try {
            var updated = governancePolicyService.update(toggled, before.revision(), "guard-it-tester");
            assertThat(updated.qualityGate()).isEqualTo(toggled);
            assertThat(updated.revision()).isEqualTo(before.revision() + 1);
            assertThat(governancePolicyService.current().qualityGate()).isEqualTo(toggled);
        } finally {
            var current = governancePolicyService.current();
            if (current.qualityGate() != before.qualityGate()) {
                governancePolicyService.update(before.qualityGate(), current.revision(), "guard-it-tester");
            }
        }

        // 2. SqlSubqueryServiceImpl previously wrote UNLOGGED tables on raw dataSource.getConnection() without commit.
        SqlResultStreamService stubStream = mock(SqlResultStreamService.class);
        UUID execId = UUID.randomUUID();
        when(stubStream.getMeta(execId)).thenReturn(new com.yuzhi.dts.platform.service.sql.dto.ResultMetaDto(
            execId, "SUCCESS", List.of(new com.yuzhi.dts.platform.service.sql.dto.ColumnMetaDto("col_a", "text", true)),
            2, false, null, null
        ));
        when(stubStream.streamRange(any(UUID.class), anyLong(), anyLong()))
            .thenReturn(List.<Map<String, Object>>of(Map.of("col_a", "v1"), Map.of("col_a", "v2")).stream());
        SqlSubqueryService subqueryService = new SqlSubqueryServiceImpl(dataSource, stubStream);
        TempViewDto created = subqueryService.createTempView(execId);
        try {
            assertThat(created.rowCount()).isEqualTo(2);
            Integer persistedRows = jdbcTemplate.queryForObject("SELECT count(*) FROM " + created.viewName(), Integer.class);
            assertThat(persistedRows).isEqualTo(2);
        } finally {
            subqueryService.dropView(created.viewName());
        }
        assertThat(
            jdbcTemplate.queryForObject("SELECT count(*) FROM pg_tables WHERE tablename = ?", Integer.class, created.viewName())
        ).isZero();

        // 3. ManagedPostgresCopyDestructionAdapter routes to dataset.sourceId and commits explicit transaction; sourceId == null fails closed.
        String copyTable = "tmp_guard_copy_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        tx.executeWithoutResult(status -> jdbcTemplate.execute("CREATE TABLE public." + copyTable + " (id text)"));
        InfraDataSource boundSource = new InfraDataSource();
        boundSource.setName("guard-it-pg-" + UUID.randomUUID());
        boundSource.setType("POSTGRESQL");
        boundSource.setJdbcUrl(environment.getRequiredProperty("spring.datasource.url"));
        boundSource.setUsername(environment.getProperty("spring.datasource.username"));
        String pgPass = environment.getProperty("spring.datasource.password", "");
        boundSource.setSecureKeyVersion("PLAINTEXT");
        boundSource.setSecureProps(("{\"password\":\"" + pgPass + "\"}").getBytes(StandardCharsets.UTF_8));
        boundSource.setStatus("ACTIVE");
        InfraDataSource savedSource = tx.execute(status -> infraDataSourceRepository.saveAndFlush(boundSource));
        try {
            CatalogDataset unboundDataset = new CatalogDataset();
            unboundDataset.setType("postgres");
            unboundDataset.setTags("dts-managed-copy");
            unboundDataset.setHiveDatabase("public");
            unboundDataset.setHiveTable(copyTable);
            var unboundResult = postgresCopyDestructionAdapter.destroy(unboundDataset, "guard-it-unbound");
            assertThat(unboundResult.completed()).isFalse();
            assertThat(unboundResult.failureMessage()).contains("sourceId");
            assertThat(
                jdbcTemplate.queryForObject("SELECT count(*) FROM pg_tables WHERE tablename = ?", Integer.class, copyTable)
            ).isOne();

            CatalogDataset dataset = new CatalogDataset();
            dataset.setType("postgres");
            dataset.setSourceId(savedSource.getId());
            dataset.setTags("dts-managed-copy");
            dataset.setHiveDatabase("public");
            dataset.setHiveTable(copyTable);
            var destruction = postgresCopyDestructionAdapter.destroy(dataset, "guard-it-action");
            assertThat(destruction.completed()).isTrue();
            assertThat(
                jdbcTemplate.queryForObject("SELECT count(*) FROM pg_tables WHERE tablename = ?", Integer.class, copyTable)
            ).isZero();
        } finally {
            tx.executeWithoutResult(status -> {
                jdbcTemplate.execute("DROP TABLE IF EXISTS public." + copyTable);
                if (savedSource != null && savedSource.getId() != null) {
                    infraDataSourceRepository.deleteById(savedSource.getId());
                }
            });
        }

        // 4. DataCleansingService previously ran UPDATE on raw dataSource.getConnection() without commit.
        String odsTable = "ods_guard_cleanse_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        GovCleansingFunction fn = new GovCleansingFunction();
        fn.setCode("GUARD_TRIM_" + UUID.randomUUID().toString().substring(0, 8));
        fn.setName("Guard Trim");
        fn.setSqlExpression("trim({{column}})");
        fn.setEnabled(true);
        fn.setDisplayOrder(1);
        GovCleansingFunction savedFn = tx.execute(status -> {
            jdbcTemplate.execute("CREATE TABLE " + odsTable + " (id text, note text)");
            jdbcTemplate.update("INSERT INTO " + odsTable + " (id, note) VALUES ('1', '  hello  ')");
            return cleansingFunctionRepository.saveAndFlush(fn);
        });
        try {
            var result = dataCleansingService.cleanse(odsTable);
            assertThat(result.totalRowsAffected()).isGreaterThanOrEqualTo(1);
            String cleaned = jdbcTemplate.queryForObject("SELECT note FROM " + odsTable + " WHERE id = '1'", String.class);
            assertThat(cleaned).isEqualTo("hello");
        } finally {
            tx.executeWithoutResult(status -> {
                jdbcTemplate.execute("DROP TABLE IF EXISTS " + odsTable);
                if (savedFn != null && savedFn.getId() != null) {
                    cleansingFunctionRepository.deleteById(savedFn.getId());
                }
            });
        }
    }
}
