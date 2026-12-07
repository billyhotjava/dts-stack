package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.infra.InfraSecretService;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.*;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

@EnabledIfEnvironmentVariable(named="DTS_F3_PG_URL",matches=".+")
class ModelRunPlanEstimatorPostgresIT {
    private final String schema="f3_batch_columns_"+UUID.randomUUID().toString().replace("-","");
    private final UUID dataSource=UUID.randomUUID();
    private ModelRunPlanEstimator estimator;
    private DbtTargetConnectionFactory targets;

    private Connection open() throws Exception {
        assertThat(System.getenv("DTS_F3_PG_URL")).contains("/f3_");
        return DriverManager.getConnection(System.getenv("DTS_F3_PG_URL"),System.getenv("DTS_F3_PG_USER"),System.getenv("DTS_F3_PG_PASSWORD"));
    }

    @BeforeEach void seed() throws Exception {
        try(var connection=open();var statement=connection.createStatement()) {
            statement.execute("create schema "+schema);
            statement.execute("create table "+schema+".legacy (_dts_batch_id text, amount numeric)");
            statement.execute("create table "+schema+".ready (_dts_task_id text, _dts_batch_id text, amount numeric)");
            statement.execute("insert into " + schema + ".ready values ('11', 'batch-11', 42.50)");

            var catalogSource = new InfraDataSource();
            catalogSource.setId(dataSource);
            catalogSource.setType("POSTGRESQL");
            catalogSource.setJdbcUrl(System.getenv("DTS_F3_PG_URL"));
            catalogSource.setUsername(System.getenv("DTS_F3_PG_USER"));
            catalogSource.setSecureKeyVersion("test-key-version");

            var config = mock(DbtConfigService.class);
            var catalog = mock(InfraDataSourceRepository.class);
            var secrets = mock(InfraSecretService.class);
            when(config.loadRuntimeConfig()).thenReturn(new DbtConfigService.DbtWorkspaceConfig(
                true, "/project", "/profiles", "dts", "dev", dataSource, connection.getCatalog(), "public", Map.of()
            ));
            when(catalog.findById(dataSource)).thenReturn(Optional.of(catalogSource));
            when(secrets.readSecrets(catalogSource)).thenReturn(Map.of("password", System.getenv("DTS_F3_PG_PASSWORD")));

            targets = new DbtTargetConnectionFactory(config, catalog, secrets);
            estimator = new ModelRunPlanEstimator(targets, new ObjectMapper());
        }
    }

    @AfterEach void cleanup() throws Exception {
        try(var connection=open();var statement=connection.createStatement()) {statement.execute("drop schema "+schema+" cascade");}
    }

    @Test void rejectsLegacyApiTableWhenSelectingABatchWithAnActionableError() {
        assertThatThrownBy(() -> estimator.requireInputTarget(fact("legacy")))
            .isInstanceOf(ModelSpecException.class)
            .satisfies(failure -> assertThat(((ModelSpecException)failure).code()).isEqualTo("MODEL_RUN_INPUT_BATCH_COLUMNS_REQUIRED"));
    }

    @Test void estimateRejectsMissingBatchColumnsBeforeRunningExplain() {
        assertThatThrownBy(() -> estimator.estimate(List.of(),List.of(fact("legacy")),budget()))
            .isInstanceOf(ModelSpecException.class)
            .satisfies(failure -> assertThat(((ModelSpecException)failure).code()).isEqualTo("MODEL_RUN_INPUT_BATCH_COLUMNS_REQUIRED"));
    }

    @Test void acceptsReadyTableWithoutChangingItsStructureOrRows() throws Exception {
        estimator.requireInputTarget(fact("ready"));
        var aggregate = new ModelRunPlanSqlCompiler.Query(
            UUID.randomUUID(), "select sum(amount) from " + schema + ".ready", true, false
        );
        assertThat(estimator.estimate(List.of(aggregate), List.of(fact("ready")), budget()).estimates())
            .extracting(Estimate::kind).containsExactly("INPUT", "MODEL");
        try (var connection = open(); var statement = connection.createStatement();
             var rows = statement.executeQuery("select _dts_task_id, _dts_batch_id, amount from " + schema + ".ready")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getString(1)).isEqualTo("11");
            assertThat(rows.getString(2)).isEqualTo("batch-11");
            assertThat(rows.getBigDecimal(3)).isEqualByComparingTo("42.50");
            assertThat(rows.next()).isFalse();
        }
    }

    @Test void reportsBothMissingOdsColumnsFromThePinnedPhysicalSnapshot(@TempDir Path deployment) throws Exception {
        String table = "ready";
        var bridge = deployment.resolve(OdsPhysicalReferenceBridge.bridgePath(table));
        Files.createDirectories(bridge.getParent());
        Files.writeString(bridge, OdsPhysicalReferenceBridge.renderSql(schema, table));
        var projects = mock(DbtScopedProjectService.class);
        String hash = "a".repeat(64);
        when(projects.verifyCandidateProject(hash)).thenReturn(deployment);
        var plans = mock(ModelRunPlanRepository.class);
        UUID plan = UUID.randomUUID(), binding = UUID.randomUUID();
        String sql = "select o.amount, o.cycle_start, o.cycle_end from {{ ref('ready') }} o";
        String yaml = """
            version: 2
            models:
              - name: fund
                columns:
                  - {name: amount, data_type: numeric}
                  - {name: cycle_start, data_type: text}
                  - {name: cycle_end, data_type: text}
            """;
        var entry = new DbtScopedProjectService.CandidateArtifactEntry(UUID.randomUUID(), 1, hash, 1, hash,
            "model.finance.fund", List.of(
                new DbtScopedProjectService.CandidateArtifact("models/fund.sql", ModelRunPlanSqlCompiler.sha256(sql), sql, "MODEL", "table"),
                new DbtScopedProjectService.CandidateArtifact("models/fund.yml", ModelRunPlanSqlCompiler.sha256(yaml), yaml, "MODEL", "table")));
        when(plans.scope("default", plan, binding)).thenReturn(new ModelRunPlanRepository.Scope(
            plan, binding, 1, "dev", "postgres-primary", hash, hash, hash, List.of(entry), List.of()));
        var access = mock(ModelSpecPlanWriteAccessPort.class);
        when(access.canMaintain("default", plan, "operator")).thenReturn(true);
        var duties = mock(ReleaseDutyResolver.class);
        when(duties.currentDuties()).thenReturn(Set.of(ModelLifecycleContract.DeliveryActorRole.RELEASE_OPERATOR));
        var json = new ObjectMapper().findAndRegisterModules();
        var service = new ModelRunPlanService(plans, access, duties, mock(ModelSpecSourceValidationPort.class),
            mock(ModelRunInputFactsClient.class), estimator, new ModelMaterializationProperties(), json);
        ReflectionTestUtils.setField(service, "scopedProjects", projects);
        ReflectionTestUtils.setField(service, "deployments", mock(PlanExecutionDeploymentRepository.class));
        ReflectionTestUtils.setField(service, "upstreamData", mock(ModelUpstreamDataPlanner.class));
        var templates = mock(OdsTemplateService.class);
        var template = mock(OdsTemplateContract.OdsTemplateView.class);
        when(template.schemaName()).thenReturn(schema);
        when(template.columns()).thenReturn(List.of("amount", "cycle_start", "cycle_end", "unused").stream()
            .map(name -> OdsTemplateContract.OdsTemplateColumn.of(name, name, "text", true, false, false, null, null))
            .toList());
        when(templates.findByTableNames("default", Set.of(table))).thenReturn(Map.of(table, template));
        ReflectionTestUtils.setField(service, "odsPrecheck", new OdsPhysicalTablePrecheckService(new OdsTargetSchemaInspector(targets), templates));

        var source = service.options("default", "operator", plan, binding).sources().getFirst();
        var snapshot = service.selectTableSnapshot("default", "operator", plan, binding, source.sourceBindingId());
        var selection = new SourceBatch(source.sourceBindingId(), source.resolvedVersion(), 0, snapshot.batchId(), 0,
            null, InputScope.TABLE_SNAPSHOT, snapshot.objectId(), snapshot.columnDigest());
        var request = new Request(1, Mode.INITIALIZE, List.of(selection), null, budget(), null, true);
        var failure = catchThrowableOfType(
            () -> service.create("default", "operator", plan, binding, "missing-columns", request), ModelSpecException.class);
        assertThat(failure.code()).isEqualTo("MODEL_RUN_INPUT_COLUMNS_MISSING");
        assertThat(json.writeValueAsString(failure.details())).isEqualTo(
            "{\"missingColumns\":[{\"tableName\":\"" + schema + ".ready\",\"columns\":[\"cycle_start\",\"cycle_end\"]}]}");
        assertThat(((SQLException) failure.getCause().getCause()).getSQLState()).isEqualTo("42703");
        verify(plans, never()).save(any(), any(), any());
    }

    private InputFact fact(String table) {
        return new InputFact(UUID.randomUUID(),"v1",11L,21L,"batch-11","ready".equals(table) ? 1L : 0L,schema,table,dataSource.toString(),null,Instant.EPOCH);
    }
    private Budget budget() {return new Budget(100,100,BigDecimal.valueOf(1_000_000),10,1);}
}
