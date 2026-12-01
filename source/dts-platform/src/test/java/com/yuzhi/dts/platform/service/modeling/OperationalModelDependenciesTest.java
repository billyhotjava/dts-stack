package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.DbtProperties;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Pin;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Relation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class OperationalModelDependenciesTest {
    private static final UUID GROUP = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID PLAN = UUID.fromString("20000000-0000-0000-0000-000000000002");
    private static final UUID MODEL = UUID.fromString("30000000-0000-0000-0000-000000000003");
    private static final Pin PIN = new Pin(MODEL, 2, "a".repeat(64), 3, "b".repeat(64), "model.dts_test.parent");
    private final ModelMaterializationSourceSnapshotRepository snapshots = mock(ModelMaterializationSourceSnapshotRepository.class);
    private final ModelingSourceScopeGuard access = mock(ModelingSourceScopeGuard.class);
    private final OperationalModelDependencies service = new OperationalModelDependencies(snapshots, access, new ModelMaterializationProperties());

    @TempDir
    Path directory;

    @Test
    void exactHistoricalResultIsAuthorizedAndReadInOneBatch() {
        when(snapshots.findOperationalDependencyRelations(GROUP, List.of(MODEL))).thenReturn(List.of(relation(PIN)));
        List<CandidateArtifact> result = service.resolve(GROUP, "tenant-a", PLAN, List.of(PIN, PIN));

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().materialization()).isEqualTo("ephemeral");
        assertThat(result.getFirst().content()).contains("select * from \"warehouse\".\"dwd\".\"parent\"")
            .contains(PIN.modelChecksum(), PIN.implementationChecksum());
        var order = inOrder(access, snapshots);
        order.verify(access).requireModels("tenant-a", PLAN, List.of(MODEL));
        order.verify(snapshots).findOperationalDependencyRelations(GROUP, List.of(MODEL));
        order.verifyNoMoreInteractions();
    }

    @Test
    void noExternalModelsNeedsNoLookupOrAuthorization() {
        assertThat(service.resolve(GROUP, "tenant-a", PLAN, List.of())).isEmpty();
        verifyNoInteractions(access, snapshots);
    }

    @Test
    void conflictingVersionsCannotBeSilentlyMerged() {
        Pin other = new Pin(MODEL, 4, "a".repeat(64), 3, "b".repeat(64), PIN.dbtUniqueId());
        assertThatThrownBy(() -> service.resolve(GROUP, "tenant-a", PLAN, List.of(PIN, other)))
            .isInstanceOf(PlanExecutionException.class).hasMessageContaining("冲突");
        verifyNoInteractions(access, snapshots);
    }

    @Test
    void permissionRevocationIsPropagatedBeforeReadingPhysicalMetadata() {
        var denied = new ModelSpecException("MODEL_SPEC_NOT_FOUND", "不可见", ModelSpecException.Kind.NOT_FOUND);
        doThrow(denied).when(access).requireModels("tenant-a", PLAN, List.of(MODEL));
        assertThatThrownBy(() -> service.resolve(GROUP, "tenant-a", PLAN, List.of(PIN))).isSameAs(denied);
        verifyNoInteractions(snapshots);
    }

    @Test
    void missingPhysicalResultIsNotAnEmptySuccessfulDependencySet() {
        when(snapshots.findOperationalDependencyRelations(GROUP, List.of(MODEL))).thenReturn(List.of());
        assertThatThrownBy(() -> service.resolve(GROUP, "tenant-a", PLAN, List.of(PIN)))
            .isInstanceOf(PlanExecutionException.class).hasMessageContaining("物理计算结果");
    }

    @Test
    void bindingUpstreamWithoutADataResultIsNamedForTheOperator() {
        var binding = UUID.randomUUID();
        when(snapshots.findBindingDependencyRelations("tenant-a", binding, List.of(MODEL))).thenReturn(List.of());

        assertThatThrownBy(() -> service.forBinding("tenant-a", PLAN, binding, List.of(PIN)))
            .isInstanceOfSatisfying(PlanExecutionException.class, failure -> {
                assertThat(failure.code()).isEqualTo("MODEL_OPERATIONAL_UPSTREAM_UNAVAILABLE");
                assertThat(failure.kind()).isEqualTo(PlanExecutionException.Kind.CONFLICT);
                assertThat(failure.getMessage()).contains("parent").contains("包含它的任务");
            });
    }

    @Test
    void bindingUpstreamWithOnlyAStructureBuildIsNamedForTheOperator() {
        var binding = UUID.randomUUID();
        when(snapshots.findBindingDependencyRelations("tenant-a", binding, List.of(MODEL))).thenReturn(List.of(
            new Relation(PIN, "postgres-primary", "postgres", "warehouse", "dwd", "parent", false, GROUP, java.time.Instant.now())));

        assertThatThrownBy(() -> service.forBinding("tenant-a", PLAN, binding, List.of(PIN)))
            .isInstanceOfSatisfying(PlanExecutionException.class, failure -> {
                assertThat(failure.code()).isEqualTo("MODEL_OPERATIONAL_UPSTREAM_UNAVAILABLE");
                assertThat(failure.getMessage()).contains("上游模型 parent ").contains("只建了表").contains("加入本任务");
            });
    }

    @Test
    void bindingUpstreamViewAsksToRedeployTheTask() {
        var binding = UUID.randomUUID();
        when(snapshots.findBindingDependencyRelations("tenant-a", binding, List.of(MODEL))).thenReturn(List.of(
            new Relation(PIN, "postgres-primary", "postgres", "warehouse", "dwd", "parent", false, GROUP, java.time.Instant.now(),
                null, "VIEW")));

        assertThatThrownBy(() -> service.forBinding("tenant-a", PLAN, binding, List.of(PIN)))
            .isInstanceOfSatisfying(PlanExecutionException.class, failure -> {
                assertThat(failure.code()).isEqualTo("MODEL_OPERATIONAL_UPSTREAM_UNAVAILABLE");
                assertThat(failure.getMessage()).contains("上游模型 parent 是视图").contains("重新同步默认加工任务")
                    .doesNotContain("数据运行");
            });
    }

    @Test
    void bindingUpstreamWithAnotherVersionNamesTheModel() {
        var binding = UUID.randomUUID();
        var newer = new Pin(MODEL, 3, "c".repeat(64), 4, "d".repeat(64), PIN.dbtUniqueId());
        when(snapshots.findBindingDependencyRelations("tenant-a", binding, List.of(MODEL))).thenReturn(List.of(
            new Relation(newer, "postgres-primary", "postgres", "warehouse", "dwd", "parent", true, GROUP, java.time.Instant.now())));

        assertThatThrownBy(() -> service.forBinding("tenant-a", PLAN, binding, List.of(PIN)))
            .isInstanceOf(PlanExecutionException.class).hasMessageContaining("上游模型 parent ").hasMessageContaining("固定的版本不一致");
    }

    @ParameterizedTest
    @MethodSource("changedPins")
    void latestPhysicalResultMustMatchAllSixPins(Pin changed) {
        when(snapshots.findOperationalDependencyRelations(GROUP, List.of(MODEL))).thenReturn(List.of(relation(changed)));
        assertThatThrownBy(() -> service.resolve(GROUP, "tenant-a", PLAN, List.of(PIN)))
            .isInstanceOf(PlanExecutionException.class).hasMessageContaining("不一致");
    }

    static Stream<Pin> changedPins() {
        return Stream.of(
            new Pin(UUID.randomUUID(), 2, PIN.modelChecksum(), 3, PIN.implementationChecksum(), PIN.dbtUniqueId()),
            new Pin(MODEL, 4, PIN.modelChecksum(), 3, PIN.implementationChecksum(), PIN.dbtUniqueId()),
            new Pin(MODEL, 2, "c".repeat(64), 3, PIN.implementationChecksum(), PIN.dbtUniqueId()),
            new Pin(MODEL, 2, PIN.modelChecksum(), 5, PIN.implementationChecksum(), PIN.dbtUniqueId()),
            new Pin(MODEL, 2, PIN.modelChecksum(), 3, "c".repeat(64), PIN.dbtUniqueId()),
            new Pin(MODEL, 2, PIN.modelChecksum(), 3, PIN.implementationChecksum(), "model.other.parent")
        );
    }

    @ParameterizedTest
    @MethodSource("unavailableRelations")
    void targetAdapterAvailabilityAndIdentifiersAreChecked(Relation changed) {
        when(snapshots.findOperationalDependencyRelations(GROUP, List.of(MODEL))).thenReturn(List.of(changed));
        assertThatThrownBy(() -> service.resolve(GROUP, "tenant-a", PLAN, List.of(PIN)))
            .isInstanceOf(PlanExecutionException.class);
    }

    static Stream<Relation> unavailableRelations() {
        return Stream.of(
            new Relation(PIN, "another-target", "postgres", "warehouse", "dwd", "parent", true),
            new Relation(PIN, "postgres-primary", "snowflake", "warehouse", "dwd", "parent", true),
            new Relation(PIN, "postgres-primary", "postgres", "warehouse", "dwd", "parent", false),
            new Relation(PIN, "postgres-primary", "postgres", "warehouse", "dwd", "parent\";delete", true),
            new Relation(PIN, "postgres-primary", "postgres", "warehouse", null, "parent", true)
        );
    }

    @Test
    void dependencyLookupHasABoundedModelCount() {
        List<Pin> many = new ArrayList<>();
        for (int n = 0; n < 101; n++) many.add(new Pin(new UUID(0, n), 2, PIN.modelChecksum(), 3, PIN.implementationChecksum(), PIN.dbtUniqueId()));
        assertThatThrownBy(() -> service.resolve(GROUP, "tenant-a", PLAN, many))
            .isInstanceOf(PlanExecutionException.class).hasMessageContaining("100");
        verifyNoInteractions(access, snapshots);
    }

    @Test
    void upstreamIsAnEphemeralFileAndNeverAnExecutionSelector() throws Exception {
        when(snapshots.findOperationalDependencyRelations(GROUP, List.of(MODEL))).thenReturn(List.of(relation(PIN)));
        List<CandidateArtifact> dependencies = service.resolve(GROUP, "tenant-a", PLAN, List.of(PIN));
        String sql = "select * from {{ ref('parent') }}\n";
        var child = new CandidateArtifactEntry(UUID.randomUUID(), 1, "c".repeat(64), 1, "d".repeat(64), "model.dts_test.child",
            List.of(new CandidateArtifact("models/child.sql", digest(sql), sql, "MODEL", "table")));
        var entries = OperationalModelDependencies.attach(List.of(child), dependencies);
        assertThat(entries).hasSize(1);
        assertThat(entries.getFirst().modelSpecId()).isEqualTo(child.modelSpecId());
        assertThat(child.artifacts()).hasSize(1);

        Files.writeString(directory.resolve("dbt_project.yml"), "name: dts_test\nversion: 1.0.0\nconfig-version: 2\nprofile: dts_test\nmodel-paths: [models]\n");
        Files.createDirectories(directory.resolve("models"));
        com.yuzhi.dts.platform.service.etl.PlatformDbtMacrosFixture.install(directory);
        Files.writeString(directory.resolve("models/parent.sql"), "select stale_editor_head()\n");
        var config = mock(DbtConfigService.class);
        when(config.resolveProjectDir()).thenReturn(directory.toString());
        var projects = new DbtScopedProjectService(config, new DbtProperties());
        var deployment = projects.prepareDeployment(List.of(child));
        Files.writeString(directory.resolve("models/parent.sql"), "select another_editor_head()\n");
        var project = projects.prepareCandidate(entries, ModelReleaseCandidateContract.CandidateOrigin.BATCH_WORKBENCH, deployment.bundleChecksum());
        assertThat(project.selector()).isEqualTo("child");
        assertThat(Path.of(project.projectDir()).resolve("models/parent.sql")).doesNotExist();
        assertThat(Files.readString(Path.of(project.projectDir()).resolve(dependencies.getFirst().path())))
            .contains("materialized='ephemeral'").contains("\"warehouse\".\"dwd\".\"parent\"");
    }

    @Test
    void dependencyCannotReplaceASelectedOutput() {
        var selected = new CandidateArtifactEntry(MODEL, 2, PIN.modelChecksum(), 3, PIN.implementationChecksum(), PIN.dbtUniqueId(), List.of());
        var file = new CandidateArtifact("models/.dts-pinned-dependencies/parent.sql", "a".repeat(64), "select 1", "EPHEMERAL", "ephemeral");
        assertThatThrownBy(() -> OperationalModelDependencies.attach(List.of(selected), List.of(file)))
            .isInstanceOf(PlanExecutionException.class).hasMessageContaining("冲突");
    }

    @Test
    void preparedRunCannotSwitchToAnotherPhysicalRelationOnRecovery() throws Exception {
        when(snapshots.findOperationalDependencyRelations(GROUP, List.of(MODEL))).thenReturn(List.of(relation(PIN)));
        var dependencies = service.resolve(GROUP, "tenant-a", PLAN, List.of(PIN));
        var projects = projects();
        var project = projects.prepareCandidate(OperationalModelDependencies.attach(List.of(child()), dependencies));
        projects.requirePinnedDependencyArtifacts(project.bundleChecksum(), dependencies);
        when(snapshots.findOperationalDependencyRelations(GROUP, List.of(MODEL))).thenReturn(List.of(
            new Relation(PIN, "postgres-primary", "postgres", "warehouse", "dwd", "renamed_parent", true)));
        var changed = service.resolve(GROUP, "tenant-a", PLAN, List.of(PIN));
        assertThatThrownBy(() -> projects.requirePinnedDependencyArtifacts(project.bundleChecksum(), changed))
            .isInstanceOf(DbtScopedProjectService.ScopedProjectException.class).hasMessageContaining("发生变化");
    }

    @Test
    void missingPreparedDependencyPreservesTheIoFailure() throws Exception {
        var projects = projects();
        var project = projects.prepareCandidate(List.of(child()));
        var file = new CandidateArtifact("models/.dts-pinned-dependencies/parent.sql", "a".repeat(64), "select 1");
        assertThatThrownBy(() -> projects.requirePinnedDependencyArtifacts(project.bundleChecksum(), List.of(file)))
            .isInstanceOf(DbtScopedProjectService.ScopedProjectException.class).hasCauseInstanceOf(IOException.class);
    }

    @Test
    void pausedDeploymentCanKeepAValidatedPlaceholderButRuntimeRequiresThePinnedUpstream() throws Exception {
        var projects = projects();
        var root = child();
        String placeholder = "{{ config(materialized='ephemeral', tags=['dts-managed-dependency']) }}\n"
            + "-- Managed dependency proxy for model.dts_test.parent. Do not rename or delete.\n"
            + "select 1 as _dts_dependency_placeholder where 1 = 0\n";
        var proxy = new CandidateArtifact("models/.dts_dependencies/dts_ref_parent.sql", digest(placeholder), placeholder, "EPHEMERAL", "ephemeral");
        var rootWithProxy = new CandidateArtifactEntry(root.modelSpecId(), root.modelRevision(), root.modelChecksum(),
            root.implementationRevision(), root.implementationChecksum(), root.dbtUniqueId(), List.of(root.artifacts().getFirst(), proxy));
        var deployment = projects.prepareDeployment(List.of(rootWithProxy));
        assertThat(deployment.selector()).isEqualTo("child");
        assertThatThrownBy(() -> projects.prepareCandidate(List.of(rootWithProxy),
            ModelReleaseCandidateContract.CandidateOrigin.BATCH_WORKBENCH, deployment.bundleChecksum()))
            .isInstanceOf(DbtScopedProjectService.ScopedProjectException.class).hasMessageContaining("no pinned runtime model");
        when(snapshots.findOperationalDependencyRelations(GROUP, List.of(MODEL))).thenReturn(List.of(relation(PIN)));
        var dependencies = service.resolve(GROUP, "tenant-a", PLAN, List.of(PIN));
        var runtime = projects.prepareCandidate(OperationalModelDependencies.attach(List.of(rootWithProxy), dependencies),
            ModelReleaseCandidateContract.CandidateOrigin.BATCH_WORKBENCH, deployment.bundleChecksum());
        assertThat(runtime.selector()).isEqualTo("child");
        assertThat(Files.readString(Path.of(runtime.projectDir()).resolve(proxy.path())))
            .contains("ref('parent')").doesNotContain("_dts_dependency_placeholder");
    }

    private DbtScopedProjectService projects() throws IOException {
        Files.writeString(directory.resolve("dbt_project.yml"), "name: dts_test\nversion: 1.0.0\nconfig-version: 2\nprofile: dts_test\nmodel-paths: [models]\n");
        Files.createDirectories(directory.resolve("models"));
        com.yuzhi.dts.platform.service.etl.PlatformDbtMacrosFixture.install(directory);
        var config = mock(DbtConfigService.class);
        when(config.resolveProjectDir()).thenReturn(directory.toString());
        return new DbtScopedProjectService(config, new DbtProperties());
    }

    private CandidateArtifactEntry child() throws Exception {
        String sql = "select 1 as id\n";
        return new CandidateArtifactEntry(UUID.randomUUID(), 1, "c".repeat(64), 1, "d".repeat(64), "model.dts_test.child",
            List.of(new CandidateArtifact("models/child.sql", digest(sql), sql, "MODEL", "table")));
    }

    private static Relation relation(Pin pin) {
        return new Relation(pin, "postgres-primary", "postgres", "warehouse", "dwd", "parent", true);
    }

    private static String digest(String content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
}
