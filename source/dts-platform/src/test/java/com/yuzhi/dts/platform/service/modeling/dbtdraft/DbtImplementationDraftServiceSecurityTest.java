package com.yuzhi.dts.platform.service.modeling.dbtdraft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.DbtImplementationDraftRepository;
import com.yuzhi.dts.platform.repository.modeling.DbtImplementationDraftRepository.DraftRow;
import com.yuzhi.dts.platform.repository.modeling.DbtImplementationDraftRepository.FileRow;
import com.yuzhi.dts.platform.repository.modeling.DbtImplementationDraftRepository.NewDraft;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.GeneratedInput;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.ArtifactWrite;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.ImplementationView;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.InputMode;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.SaveImplementationCommand;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.TimelineView;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleCompilerPort;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleService;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyReadPort;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.Resolution;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver.DependencyFacts;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver.Reconciliation;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver.Snapshot;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.FieldRole;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Grain;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ImplementationMode;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Layer;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelField;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelStatus;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelType;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.UpdateModelSpecCommand;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.ModelingDbtArtifactImportService;
import com.yuzhi.dts.platform.service.modeling.ModelingDbtCompiler.CompileException;
import com.yuzhi.dts.platform.service.modeling.ModelingDbtArtifactImportService.ArtifactType;
import com.yuzhi.dts.platform.service.modeling.ModelingDbtArtifactImportService.ImportCommand;
import com.yuzhi.dts.platform.service.modeling.ModelingDbtArtifactImportService.ImportResult;
import com.yuzhi.dts.platform.service.modeling.ModelingDbtArtifactImportService.NodeKind;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.CommitDraftRequest;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.CommitView;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.AuthoringOrigin;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.AuthoringSeed;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.CreateDraftRequest;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.DraftException;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.DraftState;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.ErrorKind;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.FileInput;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.SaveFilesRequest;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.SourceBundleView;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.SourceBundleKind;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.ValidateDraftRequest;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtProjectBundleManifest.BundleFile;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtProjectBundleManifest.BundleSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import com.yuzhi.dts.platform.service.modeling.imports.converter.AdvancedDbtDraftStaticValidator;
import com.yuzhi.dts.platform.service.modeling.imports.converter.AdvancedDbtDraftStaticValidator.ValidatedNode;
import com.yuzhi.dts.platform.service.modeling.imports.converter.AdvancedDbtDraftStaticValidator.ValidatedProject;
import com.yuzhi.dts.platform.service.modeling.representation.ModelRepresentationEvidencePort;
import com.yuzhi.dts.platform.service.modeling.representation.ModelRepresentationEvidencePort.ArtifactEvidence;
import com.yuzhi.dts.platform.service.modeling.representation.ModelRepresentationEvidencePort.ImplementationSnapshot;
import com.yuzhi.dts.platform.service.modeling.representation.ModelRepresentationEvidencePort.RepresentationEvidence;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

class DbtImplementationDraftServiceSecurityTest {

    private static final String TENANT = "tenant-83";
    private static final String ACTOR = "maintainer-83";
    private static final UUID PLAN_ID = UUID.fromString("10000000-0000-0000-0000-000000000083");
    private static final UUID MODEL_ID = UUID.fromString("20000000-0000-0000-0000-000000000083");
    private static final UUID DRAFT_ID = UUID.fromString("30000000-0000-0000-0000-000000000083");
    private static final UUID IMPLEMENTATION_ID = UUID.fromString("40000000-0000-0000-0000-000000000083");
    private static final String MODEL_CHECKSUM = "a".repeat(64);
    private static final String VALIDATED_CHECKSUM = "b".repeat(64);
    private static final String PROJECT_CHECKSUM = "c".repeat(64);
    private static final String IMPLEMENTATION_CHECKSUM = "d".repeat(64);
    private static final Instant NOW = Instant.parse("2026-08-02T00:00:00Z");

    private final DbtImplementationDraftRepository repository = org.mockito.Mockito.mock(
        DbtImplementationDraftRepository.class
    );
    private final ModelSpecApplicationService modelSpecs = org.mockito.Mockito.mock(ModelSpecApplicationService.class);
    private final ModelLifecycleService lifecycle = org.mockito.Mockito.mock(ModelLifecycleService.class);
    private final ModelSpecPlanWriteAccessPort writeAccess = org.mockito.Mockito.mock(ModelSpecPlanWriteAccessPort.class);
    private final AdvancedDbtDraftStaticValidator validator = org.mockito.Mockito.mock(AdvancedDbtDraftStaticValidator.class);
    private final ModelingDbtArtifactImportService artifactImports = org.mockito.Mockito.mock(
        ModelingDbtArtifactImportService.class
    );
    private final ModelRepresentationEvidencePort representationEvidence = org.mockito.Mockito.mock(
        ModelRepresentationEvidencePort.class
    );
    private final DbtImplementationDraftAuditRecorder audit = org.mockito.Mockito.mock(
        DbtImplementationDraftAuditRecorder.class
    );
    private final ObjectMapper objectMapper = new ObjectMapper();
    private DbtImplementationDraftService service;

    @BeforeEach
    void setUp() {
        service = new DbtImplementationDraftService(
            repository,
            modelSpecs,
            lifecycle,
            writeAccess,
            validator,
            artifactImports,
            representationEvidence,
            audit,
            objectMapper,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void crossActorIsForbiddenWhileCrossTenantRemainsNotFoundAndBothAreStrictlyAudited() {
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.empty());
        when(repository.existsForTenant(TENANT, MODEL_ID, DRAFT_ID)).thenReturn(true);

        assertFailure(
            ErrorKind.FORBIDDEN,
            () -> service.saveFiles(TENANT, ACTOR, MODEL_ID, DRAFT_ID, saveRequest("select 1"))
        );
        verify(audit).recordFailure(eq("MODELING_DBT_DRAFT_SAVE"), eq(DRAFT_ID.toString()), any());

        when(repository.findForActor("other-tenant", MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.empty());
        when(repository.existsForTenant("other-tenant", MODEL_ID, DRAFT_ID)).thenReturn(false);
        assertFailure(
            ErrorKind.NOT_FOUND,
            () -> service.saveFiles("other-tenant", ACTOR, MODEL_ID, DRAFT_ID, saveRequest("select 1"))
        );
        verify(repository).existsForTenant("other-tenant", MODEL_ID, DRAFT_ID);
    }

    @Test
    void auditsGoneConflictPreconditionAndUnprocessableFailuresWithCorrelation() {
        DraftRow expired = row(DraftState.DRAFT, "etag", NOW, null, null, null, null, null, null);
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(expired));
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        assertFailure(ErrorKind.GONE, () -> service.saveFiles(TENANT, ACTOR, MODEL_ID, DRAFT_ID, saveRequest("select 1")));

        DraftRow committed = row(
            DraftState.COMMITTED,
            "etag",
            NOW.plusSeconds(60),
            VALIDATED_CHECKSUM,
            PROJECT_CHECKSUM,
            "e".repeat(64),
            "{}",
            "commit-key",
            IMPLEMENTATION_ID
        );
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(committed));
        assertFailure(
            ErrorKind.CONFLICT,
            () -> service.saveFiles(TENANT, ACTOR, MODEL_ID, DRAFT_ID, saveRequest("select 1"))
        );

        DraftRow draft = row(DraftState.DRAFT, "etag", NOW.plusSeconds(60), null, null, null, null, null, null);
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(draft));
        when(repository.replaceFiles(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(Optional.empty());
        assertFailure(
            ErrorKind.PRECONDITION_FAILED,
            () -> service.saveFiles(TENANT, ACTOR, MODEL_ID, DRAFT_ID, saveRequest("select 1"))
        );

        when(repository.listFiles(DRAFT_ID)).thenReturn(List.of());
        assertFailure(
            ErrorKind.UNPROCESSABLE,
            () -> service.validate(TENANT, ACTOR, MODEL_ID, DRAFT_ID, new ValidateDraftRequest("etag"))
        );
        verify(audit, org.mockito.Mockito.atLeast(4)).recordFailure(any(), eq(DRAFT_ID.toString()), argThat(this::safeAudit));
    }

    @Test
    void rejectsDesignerOwnedModelsBeforeCreatingADraft() {
        ModelSpecView model = org.mockito.Mockito.mock(ModelSpecView.class);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        when(model.planId()).thenReturn(PLAN_ID);
        when(model.implementationMode()).thenReturn(ImplementationMode.DESIGNER_GENERATED);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);

        assertFailure(
            ErrorKind.UNPROCESSABLE,
            () ->
                service.create(
                    TENANT,
                    ACTOR,
                    MODEL_ID,
                    new DbtImplementationDraftContract.CreateDraftRequest(
                        PLAN_ID,
                        3,
                        MODEL_CHECKSUM,
                        null,
                        null,
                        "create-83"
                    )
                )
        );
        verify(repository, never()).create(any());
    }

    @Test
    void unifiedAuthoringCreatesASourceNeutralDraftWithServerDerivedMetadata() {
        ModelSpecView model = org.mockito.Mockito.mock(ModelSpecView.class);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        when(model.planId()).thenReturn(PLAN_ID);
        when(model.revision()).thenReturn(3);
        when(model.checksum()).thenReturn(MODEL_CHECKSUM);
        when(model.status()).thenReturn(ModelStatus.DRAFT);
        when(model.implementationMode()).thenReturn(ImplementationMode.DESIGNER_GENERATED);
        when(model.materialization()).thenReturn("table");
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(null, List.of(), List.of()));
        when(validator.validate(any())).thenReturn(
            new ValidatedProject(
                VALIDATED_CHECKSUM,
                PROJECT_CHECKSUM,
                "dts_model_200000000000",
                List.of(
                    new ValidatedNode(
                        "model.dts_model_200000000000.dim_orders",
                        "dim_orders",
                        "models/dim_orders.sql",
                        "table",
                        "MODEL",
                        "select 1 as _dts_placeholder where 1 = 0\n",
                        "1".repeat(64),
                        "{}",
                        "2".repeat(64),
                        List.of(),
                        List.of()
                    )
                ),
                List.of()
            )
        );
        when(repository.create(any())).thenAnswer(invocation -> draft(invocation.getArgument(0)));
        var modelSnapshot = objectMapper.createObjectNode().put("name", "orders");
        var projection = objectMapper.createObjectNode().put("coverage", "FULL");

        var created = service.createAuthoring(
            TENANT,
            ACTOR,
            MODEL_ID,
            new CreateDraftRequest(PLAN_ID, 3, MODEL_CHECKSUM, null, null, "dim_orders", "create-authoring-83"),
            new AuthoringSeed(modelSnapshot, projection, AuthoringOrigin.SYSTEM_GENERATED, "9".repeat(64))
        );

        assertThat(created.modelSpecSnapshot()).isEqualTo(modelSnapshot);
        assertThat(created.projectionSummary()).isEqualTo(projection);
        assertThat(created.authoringOrigin()).isEqualTo(AuthoringOrigin.SYSTEM_GENERATED);
        ArgumentCaptor<NewDraft> inserted = ArgumentCaptor.forClass(NewDraft.class);
        verify(repository).create(inserted.capture());
        assertThat(inserted.getValue().requestHash()).isEqualTo("9".repeat(64));
        assertThat(inserted.getValue().authoringOrigin()).isEqualTo("SYSTEM_GENERATED");
    }

    @Test
    void unifiedAuthoringCompilesThePinnedDesignerImplementationIntoOneEditableBundle() {
        ModelLifecycleCompilerPort visualCompiler = org.mockito.Mockito.mock(ModelLifecycleCompilerPort.class);
        ReflectionTestUtils.setField(service, "visualCompiler", visualCompiler);
        ModelSpecView model = org.mockito.Mockito.mock(ModelSpecView.class);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        when(model.planId()).thenReturn(PLAN_ID);
        when(model.revision()).thenReturn(3);
        when(model.checksum()).thenReturn(MODEL_CHECKSUM);
        when(model.status()).thenReturn(ModelStatus.DRAFT);
        when(model.implementationMode()).thenReturn(ImplementationMode.DESIGNER_GENERATED);
        when(model.materialization()).thenReturn("table");
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        ImplementationView implementation = org.mockito.Mockito.mock(ImplementationView.class);
        when(implementation.id()).thenReturn(IMPLEMENTATION_ID);
        when(implementation.modelSpecId()).thenReturn(MODEL_ID);
        when(implementation.planId()).thenReturn(PLAN_ID);
        when(implementation.revision()).thenReturn(3);
        when(implementation.modelChecksum()).thenReturn(MODEL_CHECKSUM);
        when(implementation.ownership()).thenReturn(ImplementationMode.DESIGNER_GENERATED);
        when(implementation.projectKey()).thenReturn("sprint83");
        when(implementation.dbtUniqueId()).thenReturn("model.sprint83.orders");
        when(implementation.implementationRevision()).thenReturn(2);
        when(implementation.implementationChecksum()).thenReturn(IMPLEMENTATION_CHECKSUM);
        when(implementation.materialization()).thenReturn("table");
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(implementation, List.of(), List.of()));
        when(visualCompiler.compile(TENANT, model, implementation)).thenReturn(
            List.of(
                new ArtifactWrite(
                    "SQL",
                    "models/dwd/orders/v3/i2/orders.sql",
                    "1".repeat(64),
                    "select 1 as order_id\n",
                    "MODEL",
                    "table",
                    null
                ),
                new ArtifactWrite(
                    "SCHEMA",
                    "models/dwd/orders/v3/i2/orders.yml",
                    "2".repeat(64),
                    "version: 2\nmodels: []\n",
                    "MODEL",
                    "table",
                    null
                )
            )
        );
        when(validator.validate(any(Map.class))).thenReturn(
            new ValidatedProject(VALIDATED_CHECKSUM, PROJECT_CHECKSUM, "sprint83", List.of(), List.of())
        );
        when(repository.create(any())).thenAnswer(invocation -> draft(invocation.getArgument(0)));

        var created = service.createAuthoring(
            TENANT,
            ACTOR,
            MODEL_ID,
            new CreateDraftRequest(
                PLAN_ID,
                3,
                MODEL_CHECKSUM,
                2,
                IMPLEMENTATION_CHECKSUM,
                null,
                "create-designer-authoring-83"
            ),
            new AuthoringSeed(
                objectMapper.createObjectNode().put("name", "orders"),
                objectMapper.createObjectNode().put("coverage", "FULL"),
                AuthoringOrigin.SYSTEM_GENERATED,
                "8".repeat(64)
            )
        );

        assertThat(created.sourceBundle().sourceKind()).isEqualTo(SourceBundleKind.CANONICAL_ARTIFACT_RECONSTRUCTION);
        assertThat(created.sourceBundle().files())
            .extracting(DbtImplementationDraftContract.BundleFileView::path)
            .containsExactly(
                "dbt_project.yml",
                "models/dwd/orders/v3/i2/orders.sql",
                "models/dwd/orders/v3/i2/orders.yml"
            );
        verify(visualCompiler).compile(TENANT, model, implementation);
    }

    @Test
    void unifiedAuthoringPreservesTheCanonicalCompilerFailureCode() {
        ModelLifecycleCompilerPort visualCompiler = org.mockito.Mockito.mock(ModelLifecycleCompilerPort.class);
        ReflectionTestUtils.setField(service, "visualCompiler", visualCompiler);
        ModelSpecView model = org.mockito.Mockito.mock(ModelSpecView.class);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        when(model.planId()).thenReturn(PLAN_ID);
        when(model.revision()).thenReturn(3);
        when(model.checksum()).thenReturn(MODEL_CHECKSUM);
        when(model.status()).thenReturn(ModelStatus.DRAFT);
        when(model.implementationMode()).thenReturn(ImplementationMode.DESIGNER_GENERATED);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        ImplementationView implementation = org.mockito.Mockito.mock(ImplementationView.class);
        when(implementation.modelSpecId()).thenReturn(MODEL_ID);
        when(implementation.planId()).thenReturn(PLAN_ID);
        when(implementation.revision()).thenReturn(3);
        when(implementation.modelChecksum()).thenReturn(MODEL_CHECKSUM);
        when(implementation.ownership()).thenReturn(ImplementationMode.DESIGNER_GENERATED);
        when(implementation.projectKey()).thenReturn("sprint83");
        when(implementation.dbtUniqueId()).thenReturn("model.sprint83.orders");
        when(implementation.implementationRevision()).thenReturn(2);
        when(implementation.implementationChecksum()).thenReturn(IMPLEMENTATION_CHECKSUM);
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(implementation, List.of(), List.of()));
        when(visualCompiler.compile(TENANT, model, implementation)).thenThrow(
            new CompileException("IMPLEMENTATION_PARTITION_UNSUPPORTED")
        );

        DraftException failure = catchThrowableOfType(
            () ->
                service.createAuthoring(
                    TENANT,
                    ACTOR,
                    MODEL_ID,
                    new CreateDraftRequest(
                        PLAN_ID,
                        3,
                        MODEL_CHECKSUM,
                        2,
                        IMPLEMENTATION_CHECKSUM,
                        null,
                        "create-invalid-designer-authoring-83"
                    ),
                    new AuthoringSeed(
                        objectMapper.createObjectNode().put("name", "orders"),
                        objectMapper.createObjectNode().put("coverage", "FULL"),
                        AuthoringOrigin.SYSTEM_GENERATED,
                        "7".repeat(64)
                    )
                ),
            DraftException.class
        );

        assertThat(failure.code()).isEqualTo("IMPLEMENTATION_PARTITION_UNSUPPORTED");
        assertThat(failure.code()).isNotEqualTo("DBT_DRAFT_SOURCE_BUNDLE_UNAVAILABLE");
    }

    @Test
    void visualSaveRecompilesManagedFilesAndPreservesCurrentUnmanagedFiles() throws Exception {
        when(lifecycle.prepareAuthoringInputs(eq(TENANT), eq(ACTOR), eq(MODEL_ID), any(), any()))
            .thenAnswer(call -> call.getArgument(4));
        ModelLifecycleCompilerPort visualCompiler = org.mockito.Mockito.mock(ModelLifecycleCompilerPort.class);
        ReflectionTestUtils.setField(service, "visualCompiler", visualCompiler);
        String projectFile = "name: sprint83\nversion: '1.0'\nconfig-version: 2\nmodel-paths:\n  - models\nmodels:\n  sprint83:\n    +materialized: table\n";
        String managedPath = "models/dwd/orders/v3/i2/orders.sql";
        String unmanagedPath = "models/dwd/orders/v3/i2/custom_business_rule.sql";
        List<FileInput> submitted = List.of(
            new FileInput("dbt_project.yml", projectFile),
            new FileInput(managedPath, "select old_value as order_id\n"),
            new FileInput(unmanagedPath, "{% macro custom_business_rule() %}1{% endmacro %}\n")
        );
        SourceBundleView source = sourceBundle("sprint83", submitted);
        var projection = objectMapper.createObjectNode();
        projection.putArray("managedPaths").add(managedPath);
        String snapshot = objectMapper.writeValueAsString(versionedVisualSnapshot());
        DraftRow current = authoringRowWithSource(snapshot, objectMapper.writeValueAsString(source), "{}");
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(current));
        when(repository.listFiles(DRAFT_ID)).thenReturn(
            submitted.stream().map(file -> file(file.path(), file.content())).toList()
        );
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        when(model.implementationMode()).thenReturn(ImplementationMode.DESIGNER_GENERATED);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        ImplementationView implementation = designerImplementation();
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(implementation, List.of(), List.of()));
        when(visualCompiler.compile(eq(TENANT), any(ModelSpecView.class), any(ImplementationView.class))).thenReturn(
            List.of(
                new ArtifactWrite(
                    "SQL",
                    managedPath,
                    "1".repeat(64),
                    "select new_value as order_id\n",
                    "MODEL",
                    "table",
                    null
                ),
                new ArtifactWrite(
                    "SCHEMA",
                    "models/dwd/orders/v3/i2/orders.yml",
                    "2".repeat(64),
                    "version: 2\nmodels: []\n",
                    "MODEL",
                    "table",
                    null
                )
            )
        );
        when(repository.replaceAuthoringContent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(Optional.of(current));

        service.saveAuthoring(
            TENANT,
            ACTOR,
            MODEL_ID,
            DRAFT_ID,
            "authoring-etag",
            versionedVisualSnapshot(),
            projection,
            submitted,
            true
        );

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<FileInput>> savedFiles = ArgumentCaptor.forClass(List.class);
        verify(repository).replaceAuthoringContent(
            eq(TENANT),
            eq(MODEL_ID),
            eq(DRAFT_ID),
            eq(ACTOR),
            eq("authoring-etag"),
            any(),
            any(),
            any(),
            savedFiles.capture(),
            any()
        );
        assertThat(savedFiles.getValue())
            .filteredOn(file -> managedPath.equals(file.path()))
            .singleElement()
            .extracting(FileInput::content)
            .isEqualTo("select new_value as order_id\n");
        assertThat(savedFiles.getValue())
            .filteredOn(file -> unmanagedPath.equals(file.path()))
            .singleElement()
            .extracting(FileInput::content)
            .isEqualTo("{% macro custom_business_rule() %}1{% endmacro %}\n");
    }

    @Test
    void visualSaveUpgradesUnchangedFrozenCompilerFilesWhenGeneratedContentHasEvolved() throws Exception {
        when(lifecycle.prepareAuthoringInputs(eq(TENANT), eq(ACTOR), eq(MODEL_ID), any(), any()))
            .thenAnswer(call -> call.getArgument(4));
        ModelLifecycleCompilerPort visualCompiler = org.mockito.Mockito.mock(ModelLifecycleCompilerPort.class);
        ReflectionTestUtils.setField(service, "visualCompiler", visualCompiler);
        String projectFile = "name: sprint83\nversion: '1.0'\nconfig-version: 2\nmodel-paths:\n  - models\nmodels:\n  sprint83:\n    +materialized: table\n";
        String modelPath = "models/dwd/orders/v3/i2/orders.sql";
        String schemaPath = "models/dwd/orders/v3/i2/orders.yml";
        String unmanagedPath = "models/dwd/orders/v3/i2/business_notes.md";
        List<FileInput> submitted = List.of(
            new FileInput("dbt_project.yml", projectFile),
            new FileInput(modelPath, "select old_value as order_id\n"),
            new FileInput(schemaPath, "version: 2\nmodels: []\n"),
            new FileInput(unmanagedPath, "Keep this hand-authored note.\n")
        );
        SourceBundleView source = sourceBundle("sprint83", submitted);
        var projection = objectMapper.createObjectNode();
        projection.put("coverage", "NONE");
        projection.putArray("managedPaths");
        String snapshot = objectMapper.writeValueAsString(versionedVisualSnapshot());
        DraftRow current = authoringRowWithSource(snapshot, objectMapper.writeValueAsString(source), projection.toString());
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(current));
        when(repository.listFiles(DRAFT_ID)).thenReturn(
            submitted.stream().map(file -> file(file.path(), file.content())).toList()
        );
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        when(model.implementationMode()).thenReturn(ImplementationMode.DESIGNER_GENERATED);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        ImplementationView implementation = designerImplementation();
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(implementation, List.of(), List.of()));
        List<ArtifactWrite> newCompilerFiles = List.of(
            new ArtifactWrite("SQL", modelPath, "3".repeat(64), "select new_value as order_id\n", "MODEL", "table", null),
            new ArtifactWrite("SCHEMA", schemaPath, "4".repeat(64), "version: 2\nmodels:\n  - name: orders\n", "MODEL", "table", null)
        );
        when(visualCompiler.compile(eq(TENANT), any(ModelSpecView.class), any(ImplementationView.class)))
            .thenReturn(newCompilerFiles);
        when(repository.replaceAuthoringContent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(Optional.of(current));

        service.saveAuthoring(
            TENANT,
            ACTOR,
            MODEL_ID,
            DRAFT_ID,
            "authoring-etag",
            versionedVisualSnapshot(),
            projection,
            submitted,
            true
        );

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<FileInput>> savedFiles = ArgumentCaptor.forClass(List.class);
        verify(repository).replaceAuthoringContent(
            eq(TENANT),
            eq(MODEL_ID),
            eq(DRAFT_ID),
            eq(ACTOR),
            eq("authoring-etag"),
            any(),
            any(),
            any(),
            savedFiles.capture(),
            any()
        );
        assertThat(savedFiles.getValue())
            .filteredOn(file -> modelPath.equals(file.path()))
            .singleElement()
            .extracting(FileInput::content)
            .isEqualTo("select new_value as order_id\n");
        assertThat(savedFiles.getValue())
            .filteredOn(file -> schemaPath.equals(file.path()))
            .singleElement()
            .extracting(FileInput::content)
            .isEqualTo("version: 2\nmodels:\n  - name: orders\n");
        assertThat(savedFiles.getValue())
            .filteredOn(file -> unmanagedPath.equals(file.path()))
            .singleElement()
            .extracting(FileInput::content)
            .isEqualTo("Keep this hand-authored note.\n");
    }

    @Test
    void visualSaveUpgradesAProvenLegacySchemaAtTheCurrentVersionPath() throws Exception {
        when(lifecycle.prepareAuthoringInputs(eq(TENANT), eq(ACTOR), eq(MODEL_ID), any(), any()))
            .thenAnswer(call -> call.getArgument(4));
        ModelLifecycleCompilerPort visualCompiler = org.mockito.Mockito.mock(ModelLifecycleCompilerPort.class);
        ReflectionTestUtils.setField(service, "visualCompiler", visualCompiler);
        String projectFile = "name: sprint83\nmodel-paths: [models]\n";
        String previousSchemaPath = "models/dwd/orders/v2/i1/orders.yml";
        String currentSchemaPath = "models/dwd/orders/v3/i2/orders.yml";
        String frozenSchema = """
            version: 2
            models:
              - name: orders
                columns:
                  - name: order_id
                    description: "模型字段"
                    data_type: text
                    meta:
                      dts_logical_data_type: "string"
            """;
        String workingSchema = """
            version: 2
            models:
              - name: orders
                columns:
                  - name: order_id
                    description: "模型字段"
                    data_type: text
                    meta:
                      dts_logical_data_type: "text"
            """;
        String expectedSchema = """
            version: 2
            models:
              - name: orders
                columns:
                  - name: order_id
                    data_type: text
                    meta:
                      dts_logical_data_type: "text"
            """;
        String notesPath = "models/dwd/orders/v3/i2/business_notes.md";
        List<FileInput> frozenFiles = List.of(
            new FileInput("dbt_project.yml", projectFile),
            new FileInput(previousSchemaPath, frozenSchema)
        );
        List<FileInput> submitted = List.of(
            new FileInput("dbt_project.yml", projectFile),
            new FileInput(previousSchemaPath, frozenSchema),
            new FileInput(currentSchemaPath, workingSchema),
            new FileInput(notesPath, "Keep this hand-authored note.\n")
        );
        SourceBundleView canonical = sourceBundle("sprint83", frozenFiles);
        SourceBundleView source = new SourceBundleView(
            canonical.projectKey(), canonical.projectChecksum(), canonical.bundleChecksum(),
            SourceBundleKind.FROZEN_SOURCE_BUNDLE, true, canonical.files()
        );
        var projection = objectMapper.createObjectNode();
        projection.putArray("managedPaths");
        DraftRow current = authoringRowWithSource(
            objectMapper.writeValueAsString(versionedVisualSnapshot()),
            objectMapper.writeValueAsString(source),
            projection.toString()
        );
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(current));
        when(repository.listFiles(DRAFT_ID)).thenReturn(submitted.stream().map(file -> file(file.path(), file.content())).toList());
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        when(model.implementationMode()).thenReturn(ImplementationMode.DESIGNER_GENERATED);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        ImplementationView implementation = dbtManagedGeneratedImplementation();
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(implementation, List.of(), List.of()));
        when(visualCompiler.compile(eq(TENANT), any(ModelSpecView.class), any(ImplementationView.class)))
            .thenReturn(List.of(new ArtifactWrite("SCHEMA", currentSchemaPath, "5".repeat(64), expectedSchema, "MODEL", "table", null)));
        when(repository.replaceAuthoringContent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(Optional.of(current));

        service.saveAuthoring(TENANT, ACTOR, MODEL_ID, DRAFT_ID, "authoring-etag", versionedVisualSnapshot(), projection, submitted, true);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<FileInput>> savedFiles = ArgumentCaptor.forClass(List.class);
        verify(repository).replaceAuthoringContent(any(), any(), any(), any(), any(), any(), any(), any(), savedFiles.capture(), any());
        assertThat(savedFiles.getValue()).filteredOn(file -> currentSchemaPath.equals(file.path())).singleElement()
            .extracting(FileInput::content).isEqualTo(expectedSchema);
        assertThat(savedFiles.getValue()).filteredOn(file -> notesPath.equals(file.path())).singleElement()
            .extracting(FileInput::content).isEqualTo("Keep this hand-authored note.\n");
    }

    @Test
    void visualSaveRejectsAChangedCurrentLegacySchemaDespiteFrozenEvidence() throws Exception {
        when(lifecycle.prepareAuthoringInputs(eq(TENANT), eq(ACTOR), eq(MODEL_ID), any(), any()))
            .thenAnswer(call -> call.getArgument(4));
        ModelLifecycleCompilerPort visualCompiler = org.mockito.Mockito.mock(ModelLifecycleCompilerPort.class);
        ReflectionTestUtils.setField(service, "visualCompiler", visualCompiler);
        String previousSchemaPath = "models/dwd/orders/v2/i1/orders.yml";
        String currentSchemaPath = "models/dwd/orders/v3/i2/orders.yml";
        String frozenSchema = "      - name: order_id\n        description: \"模型字段\"\n        data_type: text\n";
        String changedSchema = frozenSchema + "        # user extension\n";
        String typeChangedSchema = "      - name: order_id\n        description: \"模型字段\"\n        data_type: bigint\n";
        List<FileInput> frozenFiles = List.of(new FileInput("dbt_project.yml", "name: sprint83\n"), new FileInput(previousSchemaPath, frozenSchema));
        List<FileInput> submitted = List.of(
            new FileInput("dbt_project.yml", "name: sprint83\n"),
            new FileInput(previousSchemaPath, frozenSchema),
            new FileInput(currentSchemaPath, changedSchema)
        );
        List<FileInput> typeChanged = List.of(
            new FileInput("dbt_project.yml", "name: sprint83\n"),
            new FileInput(previousSchemaPath, frozenSchema),
            new FileInput(currentSchemaPath, typeChangedSchema)
        );
        SourceBundleView canonical = sourceBundle("sprint83", frozenFiles);
        SourceBundleView frozen = new SourceBundleView(
            canonical.projectKey(), canonical.projectChecksum(), canonical.bundleChecksum(),
            SourceBundleKind.FROZEN_SOURCE_BUNDLE, true, canonical.files()
        );
        DraftRow current = authoringRowWithSource(
            objectMapper.writeValueAsString(versionedVisualSnapshot()),
            objectMapper.writeValueAsString(frozen),
            "{\"managedPaths\":[]}"
        );
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(current));
        when(repository.listFiles(DRAFT_ID)).thenReturn(submitted.stream().map(file -> file(file.path(), file.content())).toList());
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        when(model.implementationMode()).thenReturn(ImplementationMode.DESIGNER_GENERATED);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        ImplementationView implementation = dbtManagedGeneratedImplementation();
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(implementation, List.of(), List.of()));
        when(visualCompiler.compile(eq(TENANT), any(ModelSpecView.class), any(ImplementationView.class)))
            .thenReturn(List.of(new ArtifactWrite("SCHEMA", currentSchemaPath, "6".repeat(64), "      - name: order_id\n        data_type: text\n", "MODEL", "table", null)));

        DraftException failure = assertFailure(
            ErrorKind.CONFLICT,
            () -> service.saveAuthoring(TENANT, ACTOR, MODEL_ID, DRAFT_ID, "authoring-etag", versionedVisualSnapshot(), objectMapper.createObjectNode().putArray("managedPaths"), submitted, true)
        );

        assertThat(failure.code()).isEqualTo("MODEL_AUTHORING_UNMANAGED_FILE_CHANGED");
        when(repository.listFiles(DRAFT_ID)).thenReturn(typeChanged.stream().map(file -> file(file.path(), file.content())).toList());
        DraftException typeFailure = assertFailure(
            ErrorKind.CONFLICT,
            () -> service.saveAuthoring(TENANT, ACTOR, MODEL_ID, DRAFT_ID, "authoring-etag", versionedVisualSnapshot(), objectMapper.createObjectNode().putArray("managedPaths"), typeChanged, true)
        );
        assertThat(typeFailure.code()).isEqualTo("MODEL_AUTHORING_UNMANAGED_FILE_CHANGED");

        List<FileInput> matchingLegacy = List.of(
            new FileInput("dbt_project.yml", "name: sprint83\n"),
            new FileInput(previousSchemaPath, frozenSchema),
            new FileInput(currentSchemaPath, frozenSchema)
        );
        when(repository.listFiles(DRAFT_ID)).thenReturn(matchingLegacy.stream().map(file -> file(file.path(), file.content())).toList());
        ImplementationView physicalImplementation = dbtManagedPhysicalImplementation();
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(physicalImplementation, List.of(), List.of()));
        DraftException nonGeneratedFailure = assertFailure(
            ErrorKind.CONFLICT,
            () -> service.saveAuthoring(TENANT, ACTOR, MODEL_ID, DRAFT_ID, "authoring-etag", versionedVisualSnapshot(), objectMapper.createObjectNode().putArray("managedPaths"), matchingLegacy, true)
        );
        assertThat(nonGeneratedFailure.code()).isEqualTo("MODEL_AUTHORING_UNMANAGED_FILE_CHANGED");

        ImplementationView mismatched = dbtManagedGeneratedImplementation();
        when(mismatched.implementationRevision()).thenReturn(3);
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(mismatched, List.of(), List.of()));
        DraftException pinFailure = assertFailure(
            ErrorKind.CONFLICT,
            () -> service.saveAuthoring(TENANT, ACTOR, MODEL_ID, DRAFT_ID, "authoring-etag", versionedVisualSnapshot(), objectMapper.createObjectNode().putArray("managedPaths"), matchingLegacy, true)
        );
        assertThat(pinFailure.code()).isEqualTo("DBT_DRAFT_BASE_IMPLEMENTATION_CONFLICT");
        verify(repository, never()).replaceAuthoringContent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void validationRetiresOnlyUnchangedHistoricalCompilerSiblings() throws Exception {
        ModelLifecycleCompilerPort visualCompiler = org.mockito.Mockito.mock(ModelLifecycleCompilerPort.class);
        ReflectionTestUtils.setField(service, "visualCompiler", visualCompiler);
        String projectFile = "name: sprint83\nversion: '1.0'\nconfig-version: 2\nmodel-paths: [models]\n";
        String stalePath = "models/dwd/orders/v2/i1/stg_orders.sql";
        String currentStgPath = "models/dwd/orders/v3/i2/stg_orders.sql";
        String currentModelPath = "models/dwd/orders/v3/i2/orders.sql";
        String customPath = "models/dwd/orders/v2/i1/custom_business_rule.sql";
        List<FileInput> working = List.of(
            new FileInput("dbt_project.yml", projectFile),
            new FileInput(stalePath, "select old_value as record_id\n"),
            new FileInput(currentStgPath, "select current_value as record_id\n"),
            new FileInput(currentModelPath, "select record_id from {{ ref('stg_orders') }}\n"),
            new FileInput(customPath, "select 'keep me' as note\n")
        );
        SourceBundleView canonical = sourceBundle("sprint83", working);
        SourceBundleView frozen = new SourceBundleView(
            canonical.projectKey(),
            canonical.projectChecksum(),
            canonical.bundleChecksum(),
            SourceBundleKind.FROZEN_SOURCE_BUNDLE,
            true,
            canonical.files()
        );
        DraftRow current = authoringRowWithSource(
            objectMapper.writeValueAsString(versionedVisualSnapshot()),
            objectMapper.writeValueAsString(frozen),
            "{}"
        );
        DraftRow repaired = copyDraft(current, DraftState.DRAFT, "repair-etag");
        List<FileRow> beforeRepair = working.stream().map(file -> file(file.path(), file.content())).toList();
        List<FileRow> afterRepair = beforeRepair.stream().filter(file -> !stalePath.equals(file.path())).toList();
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(current));
        when(repository.listFiles(DRAFT_ID)).thenReturn(beforeRepair, afterRepair);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        ImplementationView implementation = baseImplementation();
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(implementation, List.of(), List.of()));
        when(visualCompiler.compile(eq(TENANT), any(ModelSpecView.class), any(ImplementationView.class)))
            .thenReturn(List.of(
                new ArtifactWrite("SQL", currentStgPath, "1".repeat(64), "select current_value as record_id\n", "MODEL", "ephemeral", null),
                new ArtifactWrite("SQL", currentModelPath, "2".repeat(64), "select record_id from {{ ref('stg_orders') }}\n", "MODEL", "table", null)
            ));
        when(repository.replaceFiles(any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(Optional.of(repaired));
        ValidatedProject validatedProject = project();
        when(validator.validate(any(Map.class))).thenReturn(validatedProject);
        when(repository.markValidated(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(Optional.of(copyDraft(repaired, DraftState.VALIDATED, "validated-etag")));

        service.validate(
            TENANT,
            ACTOR,
            MODEL_ID,
            DRAFT_ID,
            new ValidateDraftRequest("authoring-etag")
        );

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<FileInput>> repairedFiles = ArgumentCaptor.forClass(List.class);
        verify(repository).replaceFiles(
            eq(TENANT),
            eq(MODEL_ID),
            eq(DRAFT_ID),
            eq(ACTOR),
            eq("authoring-etag"),
            any(),
            repairedFiles.capture(),
            eq(NOW)
        );
        assertThat(repairedFiles.getValue()).extracting(FileInput::path)
            .doesNotContain(stalePath)
            .contains(currentStgPath, currentModelPath, customPath);
        verify(repository).markValidated(
            eq(TENANT),
            eq(MODEL_ID),
            eq(DRAFT_ID),
            eq(ACTOR),
            eq("repair-etag"),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            eq(NOW)
        );
    }

    @Test
    void visualSaveRejectsAnyMutationOfAnUnmanagedBundleFileBeforeCompilation() throws Exception {
        String managedPath = "models/dwd/orders/v3/i2/orders.sql";
        String unmanagedPath = "macros/custom_business_rule.sql";
        List<FileInput> persisted = List.of(
            new FileInput("dbt_project.yml", "name: sprint83\nmodel-paths: [models]\n"),
            new FileInput(managedPath, "select old_value as order_id\n"),
            new FileInput(unmanagedPath, "{% macro custom_business_rule() %}1{% endmacro %}\n")
        );
        SourceBundleView source = sourceBundle("sprint83", persisted);
        var projection = objectMapper.createObjectNode();
        projection.putArray("managedPaths").add(managedPath);
        DraftRow current = authoringRowWithSource(
            objectMapper.writeValueAsString(versionedVisualSnapshot()),
            objectMapper.writeValueAsString(source),
            objectMapper.writeValueAsString(projection)
        );
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(current));
        when(repository.listFiles(DRAFT_ID)).thenReturn(
            persisted.stream().map(file -> file(file.path(), file.content())).toList()
        );
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        List<FileInput> changed = persisted.stream()
            .map(file -> unmanagedPath.equals(file.path())
                ? new FileInput(file.path(), "{% macro custom_business_rule() %}2{% endmacro %}\n")
                : file)
            .toList();

        DraftException failure = assertFailure(
            ErrorKind.CONFLICT,
            () -> service.saveAuthoring(
                TENANT,
                ACTOR,
                MODEL_ID,
                DRAFT_ID,
                "authoring-etag",
                versionedVisualSnapshot(),
                projection,
                changed,
                true
            )
        );

        assertThat(failure.code()).isEqualTo("MODEL_AUTHORING_UNMANAGED_FILE_CHANGED");
        verify(repository, never()).replaceAuthoringContent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void reopeningAuthoringReturnsTheLatestSavedWorkingFiles() throws Exception {
        List<FileInput> frozen = List.of(
            new FileInput("dbt_project.yml", "name: sprint83\nmodel-paths: [models]\n"),
            new FileInput("models/orders.sql", "select old_value as order_id\n")
        );
        SourceBundleView source = sourceBundle("sprint83", frozen);
        DraftRow current = authoringRowWithSource(
            objectMapper.writeValueAsString(modelUpdateSnapshot()),
            objectMapper.writeValueAsString(source),
            "{}"
        );
        when(repository.findOpenForActor(TENANT, MODEL_ID, ACTOR, NOW)).thenReturn(Optional.of(current));
        when(writeAccess.canEdit(TENANT, MODEL_ID, ACTOR)).thenReturn(true);
        when(repository.listFiles(DRAFT_ID)).thenReturn(
            List.of(
                file("dbt_project.yml", "name: sprint83\nmodel-paths: [models]\n"),
                file("models/orders.sql", "select new_value as order_id\n")
            )
        );

        var reopened = service.findOpenAuthoring(TENANT, ACTOR, MODEL_ID).orElseThrow();

        assertThat(reopened.sourceBundle().files())
            .filteredOn(file -> "models/orders.sql".equals(file.path()))
            .singleElement()
            .extracting(DbtImplementationDraftContract.BundleFileView::content)
            .isEqualTo("select new_value as order_id\n");
    }

    @Test
    void legacyDbtDraftWithoutAnAuthoringSnapshotDoesNotHijackTheUnifiedSession() {
        DraftRow legacy = row(DraftState.DRAFT, "legacy-etag", NOW.plusSeconds(3600), null, null, null, null, null, null);
        when(repository.findOpenForActor(TENANT, MODEL_ID, ACTOR, NOW)).thenReturn(Optional.of(legacy));
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);

        assertThat(service.findOpenAuthoring(TENANT, ACTOR, MODEL_ID)).isEmpty();
    }

    @Test
    void restoresEveryEditableFileFromTheExactlyPinnedFrozenBundleDuringDraftCreation() {
        List<FileRow> files = List.of(
            file("dbt_project.yml", "name: sprint83\nmodel-paths: [models]\n"),
            file("models/orders.sql", "select 1\n"),
            file("models/schema.yml", "version: 2\nmodels: []\n")
        );
        BundleSnapshot bundle = bundle(files, project());
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        TimelineView timeline = org.mockito.Mockito.mock(TimelineView.class);
        ImplementationView implementation = baseImplementation();
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(timeline);
        when(timeline.implementation()).thenReturn(implementation);
        when(
            representationEvidence.findExact(
                TENANT,
                MODEL_ID,
                3,
                MODEL_CHECKSUM,
                2,
                true
            )
        ).thenReturn(Optional.of(representation(bundle)));
        when(repository.create(any())).thenAnswer(invocation -> draft(invocation.getArgument(0)));

        var created = service.create(
            TENANT,
            ACTOR,
            MODEL_ID,
            new CreateDraftRequest(PLAN_ID, 3, MODEL_CHECKSUM, 2, IMPLEMENTATION_CHECKSUM, "create-83")
        );

        assertThat(created.sourceBundle()).isNotNull();
        assertThat(created.sourceBundle().bundleChecksum()).isEqualTo(bundle.bundleChecksum());
        assertThat(created.sourceBundle().files())
            .extracting(DbtImplementationDraftContract.BundleFileView::path)
            .containsExactly("dbt_project.yml", "models/orders.sql", "models/schema.yml");
        assertThat(created.sourceBundle().files())
            .allSatisfy(file -> {
                assertThat(file.checksum()).matches("^[0-9a-f]{64}$");
                assertThat(file.byteSize()).isEqualTo(file.content().getBytes(StandardCharsets.UTF_8).length);
            });
        verify(audit).recordSuccess(
            eq("MODELING_DBT_DRAFT_CREATE"),
            eq(created.draftId().toString()),
            argThat(payload -> safeAudit(payload) && bundle.bundleChecksum().equals(payload.get("bundleChecksum")))
        );
    }

    @Test
    void carriesThePriorImplementationBundleForwardAfterTheLogicalModelAdvances() {
        String advancedModelChecksum = "f".repeat(64);
        List<FileRow> files = List.of(
            file("dbt_project.yml", "name: sprint83\nmodel-paths: [models]\n"),
            file("models/orders.sql", "select 1\n"),
            file("models/schema.yml", "version: 2\nmodels: []\n")
        );
        BundleSnapshot bundle = bundle(files, project());
        ModelSpecView model = model(4, advancedModelChecksum);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        TimelineView timeline = org.mockito.Mockito.mock(TimelineView.class);
        ImplementationView implementation = baseImplementation();
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(timeline);
        when(timeline.implementation()).thenReturn(implementation);
        when(representationEvidence.findExact(TENANT, MODEL_ID, 3, MODEL_CHECKSUM, 2, true))
            .thenReturn(Optional.of(representation(bundle)));
        when(repository.create(any())).thenAnswer(invocation -> draft(invocation.getArgument(0)));

        var created = service.create(
            TENANT,
            ACTOR,
            MODEL_ID,
            new CreateDraftRequest(PLAN_ID, 4, advancedModelChecksum, 2, IMPLEMENTATION_CHECKSUM, "advance-83")
        );

        assertThat(created.baseModelRevision()).isEqualTo(4);
        assertThat(created.baseModelChecksum()).isEqualTo(advancedModelChecksum);
        assertThat(created.baseImplementationRevision()).isEqualTo(2);
        assertThat(created.sourceBundle().sourceKind()).isEqualTo(SourceBundleKind.FROZEN_SOURCE_BUNDLE);
        assertThat(created.sourceBundle().files())
            .extracting(DbtImplementationDraftContract.BundleFileView::path)
            .containsExactly("dbt_project.yml", "models/orders.sql", "models/schema.yml");
        verify(representationEvidence).findExact(TENANT, MODEL_ID, 3, MODEL_CHECKSUM, 2, true);
    }

    @Test
    void rebasesThePriorImplementationPinWhenCreatingAnAuthoringDraftForAnAdvancedModelRevision() {
        String advancedModelChecksum = "f".repeat(64);
        List<FileRow> files = List.of(
            file("dbt_project.yml", "name: sprint83\nmodel-paths: [models]\n"),
            file("models/orders.sql", "select 1\n"),
            file("models/schema.yml", "version: 2\nmodels: []\n")
        );
        BundleSnapshot bundle = bundle(files, project());
        ModelSpecView model = model(4, advancedModelChecksum);
        when(model.id()).thenReturn(MODEL_ID);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        TimelineView timeline = org.mockito.Mockito.mock(TimelineView.class);
        ImplementationView implementation = baseImplementation();
        when(implementation.status()).thenReturn("ACTIVE");
        when(implementation.inputMode()).thenReturn(InputMode.GENERATED);
        when(implementation.inputs()).thenReturn(List.of(new GeneratedInput("DBT", Map.of())));
        when(implementation.fieldMappings()).thenReturn(List.of());
        when(implementation.settings()).thenReturn(Map.of());
        when(implementation.materialization()).thenReturn("table");
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(timeline);
        when(timeline.implementation()).thenReturn(implementation);
        when(representationEvidence.findExact(TENANT, MODEL_ID, 3, MODEL_CHECKSUM, 2, true))
            .thenReturn(Optional.of(representation(bundle)));
        when(repository.create(any())).thenAnswer(invocation -> draft(invocation.getArgument(0)));
        ModelImplementationDependencyReadPort dependencyFacts = org.mockito.Mockito.mock(
            ModelImplementationDependencyReadPort.class
        );
        when(dependencyFacts.readFacts(TENANT, model)).thenReturn(new DependencyFacts(List.of(), List.of()));
        DbtImplementationDraftService dependencyAwareService = new DbtImplementationDraftService(
            repository,
            modelSpecs,
            lifecycle,
            writeAccess,
            validator,
            artifactImports,
            representationEvidence,
            audit,
            objectMapper,
            new ModelImplementationDependencyService(dependencyFacts),
            org.mockito.Mockito.mock(ModelLifecycleCompilerPort.class),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );

        var created = dependencyAwareService.createAuthoring(
            TENANT,
            ACTOR,
            MODEL_ID,
            new CreateDraftRequest(PLAN_ID, 4, advancedModelChecksum, 2, IMPLEMENTATION_CHECKSUM, "advance-authoring-92"),
            new AuthoringSeed(
                objectMapper.createObjectNode(),
                objectMapper.createObjectNode(),
                AuthoringOrigin.UNKNOWN,
                "e".repeat(64)
            )
        );

        assertThat(created.baseModelRevision()).isEqualTo(4);
        assertThat(created.baseImplementationRevision()).isEqualTo(2);
        assertThat(created.sourceBundle().dependencySnapshot().modelRevision()).isEqualTo(4);
        assertThat(created.sourceBundle().dependencySnapshot().modelChecksum()).isEqualTo(advancedModelChecksum);
        verify(representationEvidence).findExact(TENANT, MODEL_ID, 3, MODEL_CHECKSUM, 2, true);
    }

    @Test
    void reconstructsANonLosslessCanonicalProjectFromExactlyPinnedImportedArtifacts() {
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        TimelineView timeline = org.mockito.Mockito.mock(TimelineView.class);
        ImplementationView implementation = baseImplementation();
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(timeline);
        when(timeline.implementation()).thenReturn(implementation);
        when(
            representationEvidence.findExact(TENANT, MODEL_ID, 3, MODEL_CHECKSUM, 2, true)
        ).thenReturn(Optional.of(importedRepresentation()));
        var staticValidator = new AdvancedDbtDraftStaticValidator();
        when(validator.validate(any())).thenAnswer(invocation -> staticValidator.validate(invocation.getArgument(0)));
        when(repository.create(any())).thenAnswer(invocation -> draft(invocation.getArgument(0)));

        var created = service.create(
            TENANT,
            ACTOR,
            MODEL_ID,
            new CreateDraftRequest(PLAN_ID, 3, MODEL_CHECKSUM, 2, IMPLEMENTATION_CHECKSUM, "create-imported-83")
        );

        assertThat(created.sourceBundle()).isNotNull();
        assertThat(created.sourceBundle().sourceKind()).isEqualTo(SourceBundleKind.CANONICAL_ARTIFACT_RECONSTRUCTION);
        assertThat(created.sourceBundle().lossless()).isFalse();
        assertThat(created.sourceBundle().files())
            .extracting(DbtImplementationDraftContract.BundleFileView::path)
            .containsExactly("dbt_project.yml", "models/orders.sql", "models/schema.yml");
        assertThat(created.sourceBundle().files())
            .filteredOn(file -> "models/orders.sql".equals(file.path()))
            .singleElement()
            .extracting(DbtImplementationDraftContract.BundleFileView::content)
            .isEqualTo("select 1\n");
    }

    @Test
    void createsAnExplicitNonLosslessCanonicalProjectForTheFirstDbtImplementation() {
        String targetPhysicalName = "biz_dwd_budget_account_v2";
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        when(model.name()).thenReturn("预算科目");
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        TimelineView timeline = org.mockito.Mockito.mock(TimelineView.class);
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(timeline);
        when(timeline.implementation()).thenReturn(null);
        when(validator.validate(any())).thenReturn(initialProject(targetPhysicalName));
        when(repository.create(any())).thenAnswer(invocation -> draft(invocation.getArgument(0)));

        var created = service.create(
            TENANT,
            ACTOR,
            MODEL_ID,
            new CreateDraftRequest(
                PLAN_ID,
                3,
                MODEL_CHECKSUM,
                null,
                null,
                targetPhysicalName,
                "create-first-83"
            )
        );

        assertThat(created.sourceBundle()).isNotNull();
        assertThat(created.sourceBundle().sourceKind()).isEqualTo(SourceBundleKind.CANONICAL_INITIALIZATION);
        assertThat(created.sourceBundle().lossless()).isFalse();
        assertThat(created.sourceBundle().files())
            .extracting(DbtImplementationDraftContract.BundleFileView::path)
            .contains("dbt_project.yml", "models/" + targetPhysicalName + ".sql");
    }

    @Test
    void rejectsTheFirstDbtDraftWithoutAnExplicitTargetPhysicalName() {
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        TimelineView timeline = org.mockito.Mockito.mock(TimelineView.class);
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(timeline);
        when(timeline.implementation()).thenReturn(null);

        DraftException failure = assertFailure(
            ErrorKind.BAD_REQUEST,
            () ->
                service.create(
                    TENANT,
                    ACTOR,
                    MODEL_ID,
                    new CreateDraftRequest(PLAN_ID, 3, MODEL_CHECKSUM, null, null, "create-first-without-target-83")
                )
        );

        assertThat(failure.code()).isEqualTo("DBT_DRAFT_TARGET_PHYSICAL_NAME_REQUIRED");
        verify(repository, never()).create(any());
    }

    @Test
    void replaysThePersistedCreateResponseBeforeReadingMutableModelOrImplementationState() throws Exception {
        String sql = "select 1\n";
        String projectFile = "name: sprint83\nmodel-paths: [models]\n";
        var sourceBundle = new DbtImplementationDraftContract.SourceBundleView(
            "sprint83",
            PROJECT_CHECKSUM,
            "e".repeat(64),
            SourceBundleKind.FROZEN_SOURCE_BUNDLE,
            true,
            List.of(
                new DbtImplementationDraftContract.BundleFileView(
                    "dbt_project.yml",
                    projectFile,
                    ModelPackageChecksum.sha256Text(projectFile),
                    projectFile.getBytes(StandardCharsets.UTF_8).length
                ),
                new DbtImplementationDraftContract.BundleFileView(
                    "models/orders.sql",
                    sql,
                    ModelPackageChecksum.sha256Text(sql),
                    sql.getBytes(StandardCharsets.UTF_8).length
                )
            )
        );
        String requestHash = createRequestHash(2, IMPLEMENTATION_CHECKSUM);
        DraftRow existing = replayRow(requestHash, objectMapper.writeValueAsString(sourceBundle));
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        when(repository.findByIdempotency(TENANT, PLAN_ID, MODEL_ID, ACTOR, "create-replay-83"))
            .thenReturn(Optional.of(existing));

        var replayed = service.create(
            TENANT,
            ACTOR,
            MODEL_ID,
            new CreateDraftRequest(PLAN_ID, 3, MODEL_CHECKSUM, 2, IMPLEMENTATION_CHECKSUM, "create-replay-83")
        );

        assertThat(replayed.draftId()).isEqualTo(existing.id());
        assertThat(replayed.sourceBundle()).isEqualTo(sourceBundle);
        verify(modelSpecs, never()).get(any(), any());
        verify(lifecycle, never()).timeline(any(), any());
        verify(repository, never()).create(any());
    }

    @Test
    void rejectsSensitiveFilesBeforeRepositoryPersistenceAndStrictlyAuditsWithoutTheirPathOrBody() {
        DraftRow draft = row(DraftState.DRAFT, "etag", NOW.plusSeconds(60), null, null, null, null, null, null);
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(draft));
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);

        DraftException failure = assertFailure(
            ErrorKind.BAD_REQUEST,
            () ->
                service.saveFiles(
                    TENANT,
                    ACTOR,
                    MODEL_ID,
                    DRAFT_ID,
                    new SaveFilesRequest("etag", List.of(new FileInput(".env.production", "secret-token-body")))
                )
        );

        assertThat(failure.code()).isEqualTo("DBT_DRAFT_SENSITIVE_FILE_FORBIDDEN");
        verify(repository, never()).replaceFiles(any(), any(), any(), any(), any(), any(), any(), any());
        verify(audit).recordFailure(
            eq("MODELING_DBT_DRAFT_SAVE"),
            eq(DRAFT_ID.toString()),
            argThat(payload -> {
                String serialized = String.valueOf(payload);
                return safeAudit(payload) &&
                !serialized.contains(".env") &&
                !serialized.contains("secret-token-body");
            })
        );
    }

    @Test
    void replaysOnlyTheCommitWhoseIdempotencyIsBoundToValidatedAndBundleChecksums() {
        String bundleChecksum = "e".repeat(64);
        String receiptKey = commitKey("commit-83", VALIDATED_CHECKSUM, bundleChecksum);
        DraftRow committed = row(
            DraftState.COMMITTED,
            "committed-etag",
            NOW.minusSeconds(1),
            VALIDATED_CHECKSUM,
            PROJECT_CHECKSUM,
            bundleChecksum,
            "{}",
            receiptKey,
            IMPLEMENTATION_ID
        );
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(committed));
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);

        var replay = service.commit(
            TENANT,
            ACTOR,
            MODEL_ID,
            DRAFT_ID,
            new CommitDraftRequest("stale-etag-is-ignored-for-replay", VALIDATED_CHECKSUM, "commit-83")
        );

        assertThat(replay.implementationId()).isEqualTo(IMPLEMENTATION_ID);
        verify(lifecycle, never()).saveImportedDbtImplementation(any(), any(), any(), any(), any(), any(), any(), any(), any());
        verify(audit).recordSuccess(eq("MODELING_DBT_DRAFT_COMMIT"), eq(DRAFT_ID.toString()), argThat(this::safeAudit));
    }

    @Test
    void rejectsBaseModelDriftBeforeClaimingTheCommitAndAuditsTheConflict() {
        List<FileRow> files = files();
        ValidatedProject project = project();
        BundleSnapshot bundle = bundle(files, project);
        DraftRow validated = row(
            DraftState.VALIDATED,
            "etag",
            NOW.plusSeconds(60),
            VALIDATED_CHECKSUM,
            bundle.projectChecksum(),
            bundle.bundleChecksum(),
            bundle.manifest(),
            null,
            null
        );
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(validated));
        when(repository.listFiles(DRAFT_ID)).thenReturn(files);
        when(validator.validate(any())).thenReturn(project);
        ModelSpecView drifted = model(4, "f".repeat(64));
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(drifted);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);

        assertFailure(
            ErrorKind.CONFLICT,
            () ->
                service.commit(
                    TENANT,
                    ACTOR,
                    MODEL_ID,
                    DRAFT_ID,
                    new CommitDraftRequest("etag", VALIDATED_CHECKSUM, "commit-83")
                )
        );
        verify(repository, never()).claimCommit(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false, false, false", "true, false, false", "true, true, false", "true, false, true", "true, true, true"})
    void commitsTheFrozenBundleAsAnImmutableConfigArtifactAndBindsItIntoImplementationIdempotency(
        boolean unified, boolean recoveredInitial, boolean schemaOnly
    ) throws Exception {
        String targetSql = (schemaOnly ? "{{ config(materialized='dts_schema_only', dts_columns=[{'name':'record_id','data_type':'bigint','nullable':False}], dts_primary_keys=['record_id']) }}\n" : "")
            + "select * from {{ ref('stg_orders') }}\n";
        String stagingSql = "{{ config(materialized='ephemeral') }}\nselect 1 as order_id\n";
        List<FileRow> files = List.of(
            file("dbt_project.yml", "name: sprint83\nmodel-paths: [models]\n"),
            file("models/orders.sql", targetSql),
            file("models/stg_orders.sql", stagingSql)
        );
        ValidatedProject project = projectWithGeneratedStaging(targetSql);
        if (schemaOnly) {
            project = new ValidatedProject(project.validatedChecksum(), project.packageChecksum(), project.projectKey(),
                project.nodes().stream().map(node -> new ValidatedNode(node.dbtUniqueId(), node.name(), node.resourcePath(),
                    node.name().equals("orders") ? "dts_schema_only" : node.materialization(), node.nodeKind(), node.sql(),
                    node.sqlChecksum(), node.schema(), node.schemaChecksum(), node.dependencies(), node.reasonCodes())).toList(),
                project.diagnostics());
        }
        BundleSnapshot bundle = bundle(files, project);
        String dependencyChecksum = "9".repeat(64);
        String validatedDependencyChecksum = unified ? "8".repeat(64) : dependencyChecksum;
        Snapshot dependencySnapshot = new Snapshot(
            MODEL_ID,
            3,
            MODEL_CHECKSUM,
            1,
            IMPLEMENTATION_CHECKSUM,
            List.of(),
            List.of(),
            dependencyChecksum
        );
        SourceBundleView sourceBundle = new SourceBundleView(
            "sprint83",
            bundle.projectChecksum(),
            bundle.bundleChecksum(),
            recoveredInitial ? SourceBundleKind.CANONICAL_INITIALIZATION : SourceBundleKind.FROZEN_SOURCE_BUNDLE,
            true,
            files
                .stream()
                .filter(file -> !recoveredInitial || !file.path().equals("models/stg_orders.sql"))
                .map(file ->
                    new DbtImplementationDraftContract.BundleFileView(
                        file.path(),
                        file.content(),
                        file.checksum(),
                        file.byteSize()
                    )
                )
                .toList(),
            dependencyChecksum,
            dependencySnapshot,
            Map.of()
        );
        String sourceBundleSnapshot = objectMapper.writeValueAsString(sourceBundle);
        String derivedKey = commitKey(
            "commit-83",
            VALIDATED_CHECKSUM,
            bundle.bundleChecksum(),
            validatedDependencyChecksum
        );
        DraftRow validated = withSourceBundle(
            row(
                DraftState.VALIDATED,
                "etag",
                NOW.plusSeconds(60),
                VALIDATED_CHECKSUM,
                bundle.projectChecksum(),
                bundle.bundleChecksum(),
                bundle.manifest(),
                null,
                null
            ),
            sourceBundleSnapshot
        );
        DraftRow claimed = withSourceBundle(
            row(
                DraftState.COMMITTING,
                "claimed-etag",
                NOW.plusSeconds(60),
                VALIDATED_CHECKSUM,
                bundle.projectChecksum(),
                bundle.bundleChecksum(),
                bundle.manifest(),
                derivedKey,
                null
            ),
            sourceBundleSnapshot
        );
        DraftRow committed = row(
            DraftState.COMMITTED,
            "committed-etag",
            NOW.plusSeconds(60),
            VALIDATED_CHECKSUM,
            bundle.projectChecksum(),
            bundle.bundleChecksum(),
            bundle.manifest(),
            derivedKey,
            IMPLEMENTATION_ID
        );
        if (unified) {
            validated = org.mockito.Mockito.spy(validated);
            var visualSnapshot = versionedVisualSnapshot();
            if (schemaOnly) {
                var generator = ((com.fasterxml.jackson.databind.node.ObjectNode) visualSnapshot.get("visualImplementation"))
                    .putArray("inputs").addObject();
                generator.put("generatorType", "SCHEMA_ONLY").putObject("config");
            }
            when(validated.modelSpecSnapshot()).thenReturn(objectMapper.writeValueAsString(visualSnapshot));
            when(validated.validationSummary()).thenReturn(objectMapper.writeValueAsString(Map.of(
                "dependencyValidation", Map.of("dependencyChecksum", validatedDependencyChecksum)
            )));
        }
        if (recoveredInitial) {
            when(validated.baseImplementationRevision()).thenReturn(1);
            when(validated.baseImplementationChecksum()).thenReturn(IMPLEMENTATION_CHECKSUM);
        }
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(validated));
        when(repository.listFiles(DRAFT_ID)).thenReturn(files);
        when(validator.validate(any())).thenReturn(project);
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        when(model.id()).thenReturn(MODEL_ID);
        String synchronizedChecksum = "e".repeat(64);
        ModelSpecView synchronizedModel = model(4, synchronizedChecksum);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        when(modelSpecs.synchronizeDbtManagedFields(eq(TENANT), eq(ACTOR), eq(MODEL_ID), any(), any()))
            .thenReturn(synchronizedModel);
        when(modelSpecs.synchronizeAuthoringDraft(eq(TENANT), eq(ACTOR), eq(MODEL_ID), any(), any()))
            .thenReturn(synchronizedModel);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        TimelineView timeline = org.mockito.Mockito.mock(TimelineView.class);
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(timeline);
        when(timeline.implementation()).thenReturn(null);
        if (recoveredInitial) {
            ImplementationView legacy = designerImplementation();
            when(legacy.implementationRevision()).thenReturn(1);
            when(legacy.projectKey()).thenReturn("dts");
            when(legacy.dbtUniqueId()).thenReturn("model.dts.legacy_owner");
            when(timeline.implementation()).thenReturn(legacy);
        }
        when(repository.claimCommit(any(), any(), any(), any(), any(), any(), eq(derivedKey), any(), any()))
            .thenReturn(Optional.of(claimed));
        ImplementationView implementation = org.mockito.Mockito.mock(ImplementationView.class);
        when(implementation.id()).thenReturn(IMPLEMENTATION_ID);
        when(implementation.implementationRevision()).thenReturn(1);
        when(implementation.implementationChecksum()).thenReturn(IMPLEMENTATION_CHECKSUM);
        when(lifecycle.saveImportedDbtImplementation(any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(implementation);
        ImportResult importResult = org.mockito.Mockito.mock(ImportResult.class);
        when(importResult.artifactCount()).thenReturn(4);
        when(artifactImports.importArtifacts(any())).thenReturn(importResult);
        when(repository.completeCommit(any(), any(), any(), any(), any(), any(), any(), anyInt(), any(), anyInt(), any()))
            .thenReturn(committed);
        ModelImplementationDependencyService dependencyService = org.mockito.Mockito.mock(
            ModelImplementationDependencyService.class
        );
        Snapshot authoredDependencies = new Snapshot(MODEL_ID, 3, MODEL_CHECKSUM, 1, IMPLEMENTATION_CHECKSUM,
            List.of(), List.of(), validatedDependencyChecksum);
        when(dependencyService.resolveForDraft(any(), any(), any(), any(), any()))
            .thenAnswer(call -> new Resolution(call.getArgument(1) == model ? dependencySnapshot : authoredDependencies, Map.of()));
        when(dependencyService.reconcile(any(), any())).thenReturn(new Reconciliation(List.of(), List.of(), List.of()));
        DbtImplementationDraftService dependencyAwareService = new DbtImplementationDraftService(
            repository,
            modelSpecs,
            lifecycle,
            writeAccess,
            validator,
            artifactImports,
            representationEvidence,
            audit,
            objectMapper,
            dependencyService,
            org.mockito.Mockito.mock(ModelLifecycleCompilerPort.class),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );

        CommitView receipt = dependencyAwareService.commit(
            TENANT,
            ACTOR,
            MODEL_ID,
            DRAFT_ID,
            new CommitDraftRequest("etag", VALIDATED_CHECKSUM, validatedDependencyChecksum, "commit-83")
        );

        assertThat(receipt.modelRevision()).isEqualTo(4);
        assertThat(receipt.modelChecksum()).isEqualTo(synchronizedChecksum);
        assertThat(receipt.dependencyChecksum()).isEqualTo(validatedDependencyChecksum);

        ArgumentCaptor<SaveImplementationCommand> implementationCommand = ArgumentCaptor.forClass(
            SaveImplementationCommand.class
        );
        ArgumentCaptor<com.yuzhi.dts.platform.service.modeling.ModelLifecycleService.ExpectedImplementationVersion> implementationPin =
            ArgumentCaptor.forClass(com.yuzhi.dts.platform.service.modeling.ModelLifecycleService.ExpectedImplementationVersion.class);
        verify(lifecycle).saveImportedDbtImplementation(
            eq(TENANT),
            eq(ACTOR),
            eq(MODEL_ID),
            any(),
            any(),
            implementationPin.capture(),
            eq("sprint83"),
            eq("model.sprint83.orders"),
            implementationCommand.capture()
        );
        assertThat(implementationPin.getValue().revision()).isEqualTo(recoveredInitial ? 1 : 0);
        assertThat(implementationPin.getValue().checksum()).isEqualTo(recoveredInitial ? IMPLEMENTATION_CHECKSUM : null);
        assertThat(implementationCommand.getValue().idempotencyKey()).isEqualTo(derivedKey);
        assertThat(implementationCommand.getValue().settings())
            .containsEntry("targetPhysicalName", "orders")
            .containsEntry("loadStrategy", "FULL")
            .containsEntry("partitionFields", List.of());
        GeneratedInput generated = (GeneratedInput) implementationCommand.getValue().inputs().getFirst();
        assertThat(generated.config().get("buildMode")).isEqualTo(schemaOnly ? "SCHEMA_ONLY" : null);
        assertThat(generated.config())
            .containsEntry("bundleChecksum", bundle.bundleChecksum())
            .containsEntry("projectChecksum", bundle.projectChecksum());
        assertThat(generated.config().get("dependencySnapshot"))
            .isInstanceOf(Map.class)
            .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
            .containsEntry("modelSpecId", MODEL_ID.toString())
            .containsEntry("dependencyChecksum", validatedDependencyChecksum);

        ArgumentCaptor<ImportCommand> importCommand = ArgumentCaptor.forClass(ImportCommand.class);
        verify(artifactImports).importArtifacts(importCommand.capture());
        assertThat(importCommand.getValue().idempotencyKey()).isEqualTo(derivedKey);
        if (unified) {
            Snapshot changedDependencies = new Snapshot(MODEL_ID, 3, MODEL_CHECKSUM, 1, IMPLEMENTATION_CHECKSUM,
                List.of(), List.of(), "7".repeat(64));
            when(dependencyService.resolveForDraft(any(), any(), any(), any(), any()))
                .thenAnswer(call -> new Resolution(call.getArgument(1) == model ? dependencySnapshot : changedDependencies, Map.of()));
            DraftException changed = catchThrowableOfType(
                () -> dependencyAwareService.commit(TENANT, ACTOR, MODEL_ID, DRAFT_ID,
                    new CommitDraftRequest("etag", VALIDATED_CHECKSUM, validatedDependencyChecksum, "commit-83")),
                DraftException.class
            );
            assertThat(changed.code()).isEqualTo("DBT_DRAFT_DEPENDENCY_PIN_STALE");
            verify(repository).claimCommit(any(), any(), any(), any(), any(), any(), any(), any(), any());
        }
        assertThat(importCommand.getValue().artifacts())
            .filteredOn(artifact -> artifact.artifactType() == ArtifactType.CONFIG)
            .singleElement()
            .satisfies(artifact -> {
                assertThat(artifact.content()).isEqualTo(bundle.manifest());
                assertThat(artifact.checksum()).isEqualTo(bundle.bundleChecksum());
            });
        assertThat(importCommand.getValue().artifacts())
            .filteredOn(artifact -> artifact.nodeKind() == NodeKind.EPHEMERAL)
            .singleElement()
            .satisfies(artifact -> {
                assertThat(artifact.artifactType()).isEqualTo(ArtifactType.SQL);
                assertThat(artifact.path()).isEqualTo("models/stg_orders.sql");
                assertThat(artifact.content()).isEqualTo(stagingSql);
            });
    }

    @Test
    void commitsRepairableCodeAuthoringDraftReferencingMigratedOdsTemplate() throws Exception {
        String projectYml = "name: sprint83\nversion: 1.0\n";
        String odsStubSql = "{{ config(materialized='ephemeral', tags=['dts-managed-dependency']) }}\nselect 1 as _dts_dependency_placeholder where 1 = 0\n";
        String stagingSql = "{{ config(materialized='ephemeral') }}\nselect id from {{ ref('ods_fin_research_fund') }}\n";
        String targetSql = "select id from {{ ref('stg_orders') }}\n";
        String targetSchema = "{\"columns\":[{\"name\":\"id\",\"dataType\":\"bigint\",\"role\":\"KEY\",\"tests\":[\"not_null\"]}]}";
        List<FileRow> files = List.of(
            new FileRow(
                "dbt_project.yml",
                projectYml,
                ModelPackageChecksum.sha256Text(projectYml),
                projectYml.length()
            ),
            new FileRow(
                "models/.dts_dependencies/ods_fin_research_fund.sql",
                odsStubSql,
                ModelPackageChecksum.sha256Text(odsStubSql),
                odsStubSql.length()
            ),
            files().get(1),
            new FileRow(
                "models/stg_orders.sql",
                stagingSql,
                ModelPackageChecksum.sha256Text(stagingSql),
                stagingSql.length()
            )
        );
        ValidatedNode targetWithOds = new ValidatedNode(
            "model.sprint83.orders",
            "orders",
            "models/orders.sql",
            "table",
            "MODEL",
            targetSql,
            ModelPackageChecksum.sha256Text(targetSql),
            targetSchema,
            ModelPackageChecksum.sha256Text(targetSchema),
            List.of("model.sprint83.ods_fin_research_fund"),
            List.of()
        );
        ValidatedProject project = new ValidatedProject(
            VALIDATED_CHECKSUM,
            "b".repeat(64),
            "sprint83",
            List.of(targetWithOds),
            List.of()
        );
        BundleSnapshot bundle = bundle(files, project);
        String validatedDependencyChecksum = "9".repeat(64);
        SourceBundleView sourceBundleWithoutBaseline = new SourceBundleView(
            "sprint83",
            bundle.projectChecksum(),
            bundle.bundleChecksum(),
            SourceBundleKind.CANONICAL_ARTIFACT_RECONSTRUCTION,
            false,
            files.stream().map(f -> new DbtImplementationDraftContract.BundleFileView(f.path(), f.content(), f.checksum(), f.byteSize())).toList(),
            null,
            null,
            Map.of()
        );
        String sourceBundleJson = objectMapper.writeValueAsString(sourceBundleWithoutBaseline);
        String derivedKey = commitKey("commit-ods", VALIDATED_CHECKSUM, bundle.bundleChecksum(), validatedDependencyChecksum);
        var codeSnapshot = versionedVisualSnapshot();
        codeSnapshot.remove("visualImplementation");
        codeSnapshot.put("codeAuthoritative", true);

        DraftRow validated = org.mockito.Mockito.spy(withSourceBundle(
            row(DraftState.VALIDATED, "etag", NOW.plusSeconds(60), VALIDATED_CHECKSUM,
                bundle.projectChecksum(), bundle.bundleChecksum(), bundle.manifest(), null, null),
            sourceBundleJson
        ));
        when(validated.modelSpecSnapshot()).thenReturn(objectMapper.writeValueAsString(codeSnapshot));
        when(validated.validationSummary()).thenReturn(objectMapper.writeValueAsString(Map.of(
            "dependencyValidation", Map.of("dependencyChecksum", validatedDependencyChecksum)
        )));
        when(validated.baseImplementationRevision()).thenReturn(1);
        when(validated.baseImplementationChecksum()).thenReturn(IMPLEMENTATION_CHECKSUM);

        DraftRow claimed = withSourceBundle(
            row(DraftState.COMMITTING, "claimed-etag", NOW.plusSeconds(60), VALIDATED_CHECKSUM,
                bundle.projectChecksum(), bundle.bundleChecksum(), bundle.manifest(), derivedKey, null),
            sourceBundleJson
        );
        DraftRow committed = row(DraftState.COMMITTED, "committed-etag", NOW.plusSeconds(60), VALIDATED_CHECKSUM,
            bundle.projectChecksum(), bundle.bundleChecksum(), bundle.manifest(), derivedKey, IMPLEMENTATION_ID);

        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(validated));
        when(repository.listFiles(DRAFT_ID)).thenReturn(files);
        when(validator.validate(any())).thenReturn(project);
        ModelSpecView modelRev2 = model(3, MODEL_CHECKSUM);
        when(modelRev2.id()).thenReturn(MODEL_ID);
        ModelSpecView syncedModel = model(4, "e".repeat(64));
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(modelRev2);
        when(modelSpecs.synchronizeAuthoringDraft(eq(TENANT), eq(ACTOR), eq(MODEL_ID), any(), any())).thenReturn(syncedModel);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);

        ImplementationView staleR1Impl = org.mockito.Mockito.mock(ImplementationView.class);
        when(staleR1Impl.id()).thenReturn(IMPLEMENTATION_ID);
        when(staleR1Impl.modelSpecId()).thenReturn(MODEL_ID);
        when(staleR1Impl.revision()).thenReturn(1);
        when(staleR1Impl.implementationRevision()).thenReturn(1);
        when(staleR1Impl.implementationChecksum()).thenReturn(IMPLEMENTATION_CHECKSUM);
        when(staleR1Impl.ownership()).thenReturn(ImplementationMode.DBT_MANAGED);
        when(staleR1Impl.projectKey()).thenReturn("sprint83");
        when(staleR1Impl.dbtUniqueId()).thenReturn("model.sprint83.orders");
        TimelineView timeline = org.mockito.Mockito.mock(TimelineView.class);
        when(timeline.implementation()).thenReturn(staleR1Impl);
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(timeline);

        when(repository.claimCommit(any(), any(), any(), any(), any(), any(), eq(derivedKey), any(), any()))
            .thenReturn(Optional.of(claimed));
        ImplementationView savedImpl = org.mockito.Mockito.mock(ImplementationView.class);
        when(savedImpl.id()).thenReturn(IMPLEMENTATION_ID);
        when(savedImpl.implementationRevision()).thenReturn(2);
        when(savedImpl.implementationChecksum()).thenReturn(IMPLEMENTATION_CHECKSUM);
        when(lifecycle.saveImportedDbtImplementation(any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(savedImpl);
        ImportResult importResult = org.mockito.Mockito.mock(ImportResult.class);
        when(importResult.artifactCount()).thenReturn(3);
        when(artifactImports.importArtifacts(any())).thenReturn(importResult);
        when(repository.completeCommit(any(), any(), any(), any(), any(), any(), any(), anyInt(), any(), anyInt(), any()))
            .thenReturn(committed);

        ModelImplementationDependencyService dependencyService = org.mockito.Mockito.mock(ModelImplementationDependencyService.class);
        Snapshot authoredDependencies = new Snapshot(MODEL_ID, 3, MODEL_CHECKSUM, 1, "0".repeat(64),
            List.of(), List.of(), validatedDependencyChecksum);
        when(dependencyService.resolveForDraft(eq(TENANT), any(), org.mockito.ArgumentMatchers.isNull(), eq("sprint83"), eq("orders")))
            .thenReturn(new Resolution(authoredDependencies, Map.of()));
        when(dependencyService.reconcile(eq(authoredDependencies), eq(List.of())))
            .thenReturn(new Reconciliation(List.of(), List.of(), List.of()));

        var odsTemplates = org.mockito.Mockito.mock(com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository.class);
        var odsView = org.mockito.Mockito.mock(com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateView.class);
        when(odsView.tableName()).thenReturn("ods_fin_research_fund");
        when(odsTemplates.findByTableNames(eq(TENANT), any())).thenReturn(List.of(odsView));

        DbtImplementationDraftService dependencyAwareService = new DbtImplementationDraftService(
            repository, modelSpecs, lifecycle, writeAccess, validator, artifactImports, representationEvidence,
            audit, objectMapper, dependencyService, org.mockito.Mockito.mock(ModelLifecycleCompilerPort.class),
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        dependencyAwareService.setOdsTemplates(odsTemplates);

        CommitView receipt = dependencyAwareService.commit(
            TENANT, ACTOR, MODEL_ID, DRAFT_ID,
            new CommitDraftRequest("etag", VALIDATED_CHECKSUM, validatedDependencyChecksum, "commit-ods")
        );

        assertThat(receipt.modelRevision()).isEqualTo(4);
        verify(dependencyService, org.mockito.Mockito.never()).resolveForDraft(eq(TENANT), eq(modelRev2), eq(staleR1Impl), any(), any());
        verify(dependencyService).reconcile(authoredDependencies, List.of());
    }

    @Test
    void commitsUnifiedAuthoringSnapshotAndProjectedFieldsThroughOneModelRevisionBoundary() throws Exception {
        List<FileRow> files = files();
        ValidatedProject project = project();
        BundleSnapshot bundle = bundle(files, project);
        String derivedKey = commitKey("authoring-commit-83", VALIDATED_CHECKSUM, bundle.bundleChecksum());
        var authoringSnapshot = versionedVisualSnapshot();
        authoringSnapshot
            .withObject("/visualImplementation/settings")
            .put("targetPhysicalName", "biz_dwd_orders");
        DraftRow validated = authoringRow(
            DraftState.VALIDATED,
            "authoring-etag",
            NOW.plusSeconds(60),
            VALIDATED_CHECKSUM,
            bundle.projectChecksum(),
            bundle.bundleChecksum(),
            bundle.manifest(),
            null,
            null,
            objectMapper.writeValueAsString(authoringSnapshot)
        );
        DraftRow claimed = authoringRow(
            DraftState.COMMITTING,
            "authoring-claimed-etag",
            NOW.plusSeconds(60),
            VALIDATED_CHECKSUM,
            bundle.projectChecksum(),
            bundle.bundleChecksum(),
            bundle.manifest(),
            derivedKey,
            null,
            validated.modelSpecSnapshot()
        );
        DraftRow committed = authoringRow(
            DraftState.COMMITTED,
            "authoring-committed-etag",
            NOW.plusSeconds(60),
            VALIDATED_CHECKSUM,
            bundle.projectChecksum(),
            bundle.bundleChecksum(),
            bundle.manifest(),
            derivedKey,
            IMPLEMENTATION_ID,
            validated.modelSpecSnapshot()
        );
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(validated));
        when(repository.listFiles(DRAFT_ID)).thenReturn(files);
        when(validator.validate(any())).thenReturn(project);
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        ModelSpecView synchronizedModel = model(4, "e".repeat(64));
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        when(modelSpecs.synchronizeAuthoringDraft(eq(TENANT), eq(ACTOR), eq(MODEL_ID), any(), any()))
            .thenReturn(synchronizedModel);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        TimelineView timeline = org.mockito.Mockito.mock(TimelineView.class);
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(timeline);
        when(timeline.implementation()).thenReturn(null);
        when(repository.claimCommit(any(), any(), any(), any(), any(), any(), eq(derivedKey), any(), any()))
            .thenReturn(Optional.of(claimed));
        ImplementationView implementation = org.mockito.Mockito.mock(ImplementationView.class);
        when(implementation.id()).thenReturn(IMPLEMENTATION_ID);
        when(implementation.implementationRevision()).thenReturn(1);
        when(implementation.implementationChecksum()).thenReturn(IMPLEMENTATION_CHECKSUM);
        when(lifecycle.saveImportedDbtImplementation(any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(implementation);
        ImportResult importResult = org.mockito.Mockito.mock(ImportResult.class);
        when(importResult.artifactCount()).thenReturn(3);
        when(artifactImports.importArtifacts(any())).thenReturn(importResult);
        when(repository.completeCommit(any(), any(), any(), any(), any(), any(), any(), anyInt(), any(), anyInt(), any()))
            .thenReturn(committed);

        CommitView receipt = service.commit(
            TENANT,
            ACTOR,
            MODEL_ID,
            DRAFT_ID,
            new CommitDraftRequest("authoring-etag", VALIDATED_CHECKSUM, "authoring-commit-83")
        );

        assertThat(receipt.modelRevision()).isEqualTo(4);
        ArgumentCaptor<UpdateModelSpecCommand> synchronizedCommand = ArgumentCaptor.forClass(UpdateModelSpecCommand.class);
        verify(modelSpecs).synchronizeAuthoringDraft(eq(TENANT), eq(ACTOR), eq(MODEL_ID), any(), synchronizedCommand.capture());
        assertThat(synchronizedCommand.getValue().fields())
            .extracting(ModelField::name)
            .containsExactly("order_id");
        ArgumentCaptor<SaveImplementationCommand> implementationCommand = ArgumentCaptor.forClass(
            SaveImplementationCommand.class
        );
        verify(lifecycle).saveImportedDbtImplementation(
            eq(TENANT),
            eq(ACTOR),
            eq(MODEL_ID),
            any(),
            any(),
            any(),
            eq("sprint83"),
            eq("model.sprint83.orders"),
            implementationCommand.capture()
        );
        GeneratedInput generated = (GeneratedInput) implementationCommand.getValue().inputs().getFirst();
        assertThat(generated.config()).containsKey("visualImplementation");
        assertThat(implementationCommand.getValue().settings())
            .containsEntry("targetPhysicalName", "biz_dwd_orders");
        verify(modelSpecs, never()).synchronizeDbtManagedFields(any(), any(), any(), any(), any());
    }

    @Test
    void commitsSameProjectUpstreamPlaceholderWithoutClaimingOwnershipOfUpstreamDbtNode() throws Exception {
        String projectKey = "patent_reverse_model";
        String targetUniqueId = "model.patent_reverse_model.biz_ads_patent_board";
        String upstreamReconstructedId = "model.patent_reverse_model.biz_dwd_patent_register";
        String upstreamNaturalManagedId = "model.patent_reverse_model.biz_dwd_patent_apply";
        String proxyNodeId = "model.patent_reverse_model.dts_ref_300000000000";
        String targetSql =
            "{{ config(materialized='table') }}\n" +
            "select r.patent_id as order_id\n" +
            "  from {{ ref('biz_dwd_patent_register') }} r\n" +
            "  left join {{ ref('biz_dwd_patent_apply') }} a on a.patent_id = r.patent_id\n" +
            "  left join {{ ref('dts_ref_300000000000') }} o on 1 = 1\n";
        String reconstructedPlaceholderSql =
            "{{ config(materialized='ephemeral', tags=['dts-source-evidence-placeholder']) }}\n" +
            "-- Static dependency placeholder reconstructed from exact imported lineage evidence.\n" +
            "select 1 as _dts_dependency_placeholder where 1 = 0\n";
        String naturalManagedPlaceholderSql =
            "{{ config(materialized='ephemeral', tags=['dts-managed-dependency']) }}\n" +
            "-- Managed dependency proxy for " + upstreamNaturalManagedId + ". Do not rename or delete.\n" +
            "select 1 as _dts_dependency_placeholder where 1 = 0\n";
        String syntheticProxySql =
            "{{ config(materialized='ephemeral', tags=['dts-managed-dependency']) }}\n" +
            "-- Managed dependency proxy for model.org_domain.dim_org. Do not rename or delete.\n" +
            "select 1 as _dts_dependency_placeholder where 1 = 0\n";
        String schemaYaml =
            "version: 2\n" +
            "models:\n" +
            "  - name: biz_ads_patent_board\n" +
            "    config:\n" +
            "      contract:\n" +
            "        enforced: true\n" +
            "    columns:\n" +
            "      - name: order_id\n" +
            "        data_type: bigint\n";
        Map<String, String> rawProjectFiles = Map.of(
            "dbt_project.yml",
            "name: " + projectKey + "\nversion: '1.0'\nconfig-version: 2\nmodel-paths: [models]\n",
            "models/ads/biz_ads_patent_board.sql",
            targetSql,
            "models/dts_dependencies/biz_dwd_patent_register.sql",
            reconstructedPlaceholderSql,
            "models/.dts_dependencies/biz_dwd_patent_apply.sql",
            naturalManagedPlaceholderSql,
            "models/.dts_dependencies/dts_ref_300000000000.sql",
            syntheticProxySql,
            "models/schema.yml",
            schemaYaml
        );
        ValidatedProject validatedProject = new AdvancedDbtDraftStaticValidator().validate(rawProjectFiles);
        List<FileRow> draftFiles = rawProjectFiles
            .entrySet()
            .stream()
            .sorted(Map.Entry.comparingByKey())
            .map(entry -> file(entry.getKey(), entry.getValue()))
            .toList();
        BundleSnapshot bundle = bundle(draftFiles, validatedProject);
        String derivedKey = commitKey("commit-patent-board", validatedProject.validatedChecksum(), bundle.bundleChecksum());
        DraftRow baseRow = row(
            DraftState.VALIDATED,
            "patent-etag",
            NOW.plusSeconds(60),
            validatedProject.validatedChecksum(),
            bundle.projectChecksum(),
            bundle.bundleChecksum(),
            bundle.manifest(),
            null,
            null
        );
        DraftRow validated = new DraftRow(
            baseRow.id(),
            baseRow.tenantId(),
            baseRow.planId(),
            baseRow.modelSpecId(),
            baseRow.actorId(),
            3,
            MODEL_CHECKSUM,
            1,
            IMPLEMENTATION_CHECKSUM,
            baseRow.idempotencyKey(),
            baseRow.requestHash(),
            null,
            DraftState.VALIDATED,
            "patent-etag",
            NOW.plusSeconds(60),
            validatedProject.validatedChecksum(),
            bundle.projectChecksum(),
            bundle.bundleChecksum(),
            bundle.manifest(),
            null,
            null,
            null,
            null,
            null,
            0,
            null,
            NOW,
            NOW
        );
        DraftRow claimed = copyDraft(validated, DraftState.COMMITTING, "patent-claimed-etag");
        DraftRow committed = new DraftRow(
            validated.id(),
            validated.tenantId(),
            validated.planId(),
            validated.modelSpecId(),
            validated.actorId(),
            3,
            MODEL_CHECKSUM,
            1,
            IMPLEMENTATION_CHECKSUM,
            validated.idempotencyKey(),
            validated.requestHash(),
            null,
            DraftState.COMMITTED,
            "patent-committed-etag",
            NOW.plusSeconds(60),
            validatedProject.validatedChecksum(),
            bundle.projectChecksum(),
            bundle.bundleChecksum(),
            bundle.manifest(),
            null,
            derivedKey,
            IMPLEMENTATION_ID,
            2,
            "9".repeat(64),
            4,
            NOW,
            NOW,
            NOW
        );
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(validated));
        when(repository.listFiles(DRAFT_ID)).thenReturn(draftFiles);
        when(validator.validate(any())).thenReturn(validatedProject);
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        when(model.id()).thenReturn(MODEL_ID);
        ModelSpecView synchronizedModel = model(4, "e".repeat(64));
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        when(modelSpecs.synchronizeDbtManagedFields(eq(TENANT), eq(ACTOR), eq(MODEL_ID), any(), any()))
            .thenReturn(synchronizedModel);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        ImplementationView existingImplementation = baseImplementation();
        when(existingImplementation.projectKey()).thenReturn(projectKey);
        when(existingImplementation.dbtUniqueId()).thenReturn(targetUniqueId);
        when(existingImplementation.implementationRevision()).thenReturn(1);
        when(existingImplementation.implementationChecksum()).thenReturn(IMPLEMENTATION_CHECKSUM);
        TimelineView timeline = org.mockito.Mockito.mock(TimelineView.class);
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(timeline);
        when(timeline.implementation()).thenReturn(existingImplementation);
        when(repository.claimCommit(any(), any(), any(), any(), any(), any(), eq(derivedKey), any(), any()))
            .thenReturn(Optional.of(claimed));
        ImplementationView savedImplementation = org.mockito.Mockito.mock(ImplementationView.class);
        when(savedImplementation.id()).thenReturn(IMPLEMENTATION_ID);
        when(savedImplementation.implementationRevision()).thenReturn(2);
        when(savedImplementation.implementationChecksum()).thenReturn("9".repeat(64));
        when(lifecycle.saveImportedDbtImplementation(any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(savedImplementation);
        when(artifactImports.importArtifacts(any())).thenAnswer(invocation -> {
            ImportCommand command = invocation.getArgument(0);
            boolean claimsUpstreamNode = command
                .artifacts()
                .stream()
                .anyMatch(artifact ->
                    upstreamReconstructedId.equals(artifact.dbtUniqueId()) ||
                    upstreamNaturalManagedId.equals(artifact.dbtUniqueId())
                );
            if (claimsUpstreamNode) {
                throw new com.yuzhi.dts.platform.service.modeling.ModelSpecException(
                    "MODEL_IMPLEMENTATION_DBT_CONFLICT",
                    "The dbt node is already owned by another ModelSpec",
                    com.yuzhi.dts.platform.service.modeling.ModelSpecException.Kind.CONFLICT
                );
            }
            return new ImportResult(
                command.modelSpecId(),
                command.planId(),
                command.modelRevision(),
                command.modelChecksum(),
                command.implementationId(),
                command.implementationRevision(),
                command.implementationChecksum(),
                command.artifacts().size()
            );
        });
        when(repository.completeCommit(any(), any(), any(), any(), any(), any(), any(), anyInt(), any(), anyInt(), any()))
            .thenReturn(committed);

        CommitView receipt = service.commit(
            TENANT,
            ACTOR,
            MODEL_ID,
            DRAFT_ID,
            new CommitDraftRequest("patent-etag", validatedProject.validatedChecksum(), "commit-patent-board")
        );

        assertThat(receipt.implementationRevision()).isEqualTo(2);
        ArgumentCaptor<ImportCommand> importCommand = ArgumentCaptor.forClass(ImportCommand.class);
        verify(artifactImports).importArtifacts(importCommand.capture());
        assertThat(importCommand.getValue().artifacts())
            .extracting(ModelingDbtArtifactImportService.ImportedArtifact::dbtUniqueId)
            .containsOnly(targetUniqueId, proxyNodeId)
            .doesNotContain(upstreamReconstructedId, upstreamNaturalManagedId);
        assertThat(importCommand.getValue().artifacts())
            .extracting(ModelingDbtArtifactImportService.ImportedArtifact::path)
            .containsExactlyInAnyOrder(
                "models/ads/biz_ads_patent_board.sql",
                "models/ads/biz_ads_patent_board.sql#schema",
                ".dts/dbt-project-bundle.json",
                "models/.dts_dependencies/dts_ref_300000000000.sql"
            );
        DbtProjectBundleManifest.RestoredBundle restored = DbtProjectBundleManifest.restore(
            objectMapper,
            bundle.manifest(),
            bundle.bundleChecksum(),
            bundle.projectChecksum()
        );
        assertThat(restored.files())
            .extracting(BundleFile::path)
            .contains(
                "models/dts_dependencies/biz_dwd_patent_register.sql",
                "models/.dts_dependencies/biz_dwd_patent_apply.sql"
            );
    }

    @Test
    void convertsUnexpectedFailuresToSafeCorrelated500AndNeverAuditsFileContent() {
        DraftRow draft = row(DraftState.DRAFT, "etag", NOW.plusSeconds(60), null, null, null, null, null, null);
        when(repository.findForActor(TENANT, MODEL_ID, DRAFT_ID, ACTOR)).thenReturn(Optional.of(draft));
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        when(repository.replaceFiles(any(), any(), any(), any(), any(), any(), any(), any()))
            .thenThrow(new IllegalStateException("database exploded with select secret_value"));

        DraftException failure = assertFailure(
            ErrorKind.SYSTEM_ERROR,
            () -> service.saveFiles(TENANT, ACTOR, MODEL_ID, DRAFT_ID, saveRequest("select secret_value"))
        );

        assertThat(failure.getMessage()).doesNotContain("database", "secret_value");
        verify(audit).recordFailure(
            eq("MODELING_DBT_DRAFT_SAVE"),
            eq(DRAFT_ID.toString()),
            argThat(payload -> safeAudit(payload) && !payload.toString().contains("secret_value"))
        );
    }

    private DraftException assertFailure(ErrorKind expected, ThrowingCall call) {
        DraftException failure = catchThrowableOfType(call::run, DraftException.class);
        assertThat(failure).isNotNull();
        assertThat(failure.kind()).isEqualTo(expected);
        assertThat(failure.details()).containsKey("correlationId");
        return failure;
    }

    private boolean safeAudit(Map<String, Object> payload) {
        return payload != null && payload.containsKey("correlationId") && !payload.toString().contains("select ");
    }

    private static SaveFilesRequest saveRequest(String content) {
        return new SaveFilesRequest("etag", List.of(new FileInput("models/orders.sql", content)));
    }

    @Test
    void firstVisualImplementationResolvesDependenciesWithoutPersistingAnImplementation() {
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        when(model.id()).thenReturn(MODEL_ID);
        var decoded = new com.yuzhi.dts.platform.service.modeling.authoring.ModelAuthoringSnapshotDecoder(objectMapper)
            .decode(versionedVisualSnapshot());
        assertThat(decoded.valid()).isTrue();
        ImplementationView candidate = ReflectionTestUtils.invokeMethod(
            service, "visualImplementation", MODEL_ID, model, null, decoded.visualImplementation()
        );
        var resolver = new com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver();

        Snapshot resolved = resolver.resolve(model, candidate, "sprint83", new DependencyFacts(List.of(), List.of()));

        assertThat(resolved.modelSpecId()).isEqualTo(MODEL_ID);
        assertThat(resolved.implementationRevision()).isEqualTo(1);
        assertThat(model.status()).isEqualTo(ModelStatus.DRAFT);
        org.mockito.Mockito.verifyNoInteractions(repository, lifecycle);
    }

    @Test
    void visualCompilationDoesNotReactivateAnExistingStaleImplementation() {
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        when(model.id()).thenReturn(MODEL_ID);
        ImplementationView current = designerImplementation();
        when(current.status()).thenReturn("STALE");
        var decoded = new com.yuzhi.dts.platform.service.modeling.authoring.ModelAuthoringSnapshotDecoder(objectMapper)
            .decode(versionedVisualSnapshot());
        ImplementationView candidate = ReflectionTestUtils.invokeMethod(
            service, "visualImplementation", MODEL_ID, model, current, decoded.visualImplementation()
        );
        var resolver = new com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver();

        org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> resolver.resolve(model, candidate, "sprint83", new DependencyFacts(List.of(), List.of()))
        ).isInstanceOf(com.yuzhi.dts.platform.service.modeling.ModelSpecException.class)
            .hasMessage("The owning implementation pin is unavailable");
    }

    @Test
    void replacesOnlyUneditedCanonicalInitializationSqlWhenCompiledSqlIsAvailable() throws Exception {
        String initialPath = "models/orders.sql";
        String compiledPath = "models/dwd/orders/v3/i1/orders.sql";
        String placeholder = "select 1 as _dts_placeholder where 1 = 0\n";
        SourceBundleView canonical = sourceBundle("sprint83", List.of(
            new FileInput("dbt_project.yml", "name: sprint83\nmodel-paths: [models]\n"),
            new FileInput(initialPath, placeholder)));
        for (SourceBundleKind kind : SourceBundleKind.values()) {
            DraftRow draft = org.mockito.Mockito.mock(DraftRow.class);
            when(draft.sourceBundleSnapshot()).thenReturn(objectMapper.writeValueAsString(new SourceBundleView(
                canonical.projectKey(), canonical.projectChecksum(), canonical.bundleChecksum(), kind, false, canonical.files()
            )));
            java.util.Set<String> owned = new java.util.LinkedHashSet<>();
            Map<String, FileInput> working = Map.of(initialPath, new FileInput(initialPath, placeholder));
            Map<String, String> replacements = Map.of(compiledPath, "select order_id from orders\n");
            ReflectionTestUtils.invokeMethod(service, "addMatchingInitializationFiles", owned, working, draft, replacements);
            if (kind == SourceBundleKind.CANONICAL_INITIALIZATION) {
                assertThat(owned).containsExactly(initialPath);
            } else {
                assertThat(owned).isEmpty();
            }
            owned.clear();
            ReflectionTestUtils.invokeMethod(service, "addMatchingInitializationFiles", owned,
                Map.of(initialPath, new FileInput(initialPath, "select hand_written_rule from orders\n")), draft, replacements);
            assertThat(owned).isEmpty();
            ReflectionTestUtils.invokeMethod(service, "addMatchingInitializationFiles", owned, working, draft, Map.of());
            assertThat(owned).isEmpty();
        }
    }

    @Test
    void validatesNewSourcesFromSavedAuthoringWhileRejectingUndeclaredSql() throws Exception {
        UUID bindingId = UUID.fromString("50000000-0000-0000-0000-000000000083");
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        when(model.id()).thenReturn(MODEL_ID);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(null, List.of(), List.of()));
        ModelImplementationDependencyReadPort facts = org.mockito.Mockito.mock(ModelImplementationDependencyReadPort.class);
        when(facts.readFacts(eq(TENANT), any())).thenReturn(new DependencyFacts(List.of(), List.of(
            new com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver.PhysicalSourceFact(
                bindingId, "source-v1", true, "CONNECTION_TABLE", "public.orders"
            )
        )));
        ModelImplementationDependencyService dependencyService = new ModelImplementationDependencyService(facts);
        ReflectionTestUtils.setField(service, "dependencies", dependencyService);
        Snapshot base = dependencyService.resolveForDraft(TENANT, model, null, "sprint83", "orders").snapshot();
        assertThat(base.physicalSources()).isEmpty();
        var snapshot = objectMapper.valueToTree(modelUpdateSnapshot());
        ((com.fasterxml.jackson.databind.node.ObjectNode) snapshot).putArray("sourceRefs").addObject()
            .put("kind", "TABLE").put("role", "PRIMARY").put("layer", "ODS").put("ref", "public.orders")
            .put("sourceBindingId", bindingId.toString()).put("resolvedVersion", "source-v1").put("sortOrder", 0);
        DraftRow draft = org.mockito.Mockito.mock(DraftRow.class);
        when(draft.planId()).thenReturn(PLAN_ID);
        when(draft.baseModelRevision()).thenReturn(3);
        when(draft.baseImplementationRevision()).thenReturn(null);
        when(draft.baseModelChecksum()).thenReturn(MODEL_CHECKSUM);
        when(draft.modelSpecSnapshot()).thenReturn(objectMapper.writeValueAsString(snapshot));
        when(draft.sourceBundleSnapshot()).thenReturn(objectMapper.writeValueAsString(new SourceBundleView(
            "sprint83", PROJECT_CHECKSUM, PROJECT_CHECKSUM, SourceBundleKind.CANONICAL_INITIALIZATION,
            false, sourceBundle("sprint83", List.of(new FileInput("dbt_project.yml", "name: sprint83\nmodel-paths: [models]\n"))).files(),
            base.dependencyChecksum(), base, Map.of()
        )));
        ValidatedProject project = new AdvancedDbtDraftStaticValidator().validate(Map.of(
            "dbt_project.yml", "name: sprint83\nversion: 1.0\nmodel-paths: [models]\n",
            "models/orders.sql", "{{ config(materialized='table') }}\nselect * from {{ source('public', 'orders') }}\n"
        ));
        DbtImplementationDraftContract.DependencyValidationView result = ReflectionTestUtils.invokeMethod(
            service, "validateDependencies", TENANT, ACTOR, MODEL_ID, draft, project
        );
        assertThat(result.matched()).hasSize(1);
        assertThat(result.undeclared()).isEmpty();
        assertThat(result.dependencyChecksum()).isNotEqualTo(base.dependencyChecksum());

        ValidatedProject undeclared = new AdvancedDbtDraftStaticValidator().validate(Map.of(
            "dbt_project.yml", "name: sprint83\nversion: 1.0\nmodel-paths: [models]\n",
            "models/orders.sql", "{{ config(materialized='table') }}\nselect * from {{ source('public', 'other_table') }}\n"
        ));
        DraftException failure = catchThrowableOfType(
            () -> ReflectionTestUtils.invokeMethod(service, "validateDependencies", TENANT, ACTOR, MODEL_ID, draft, undeclared),
            DraftException.class
        );
        assertThat(failure.code()).isEqualTo("DBT_DRAFT_DEPENDENCY_UNDECLARED");
        when(draft.baseModelChecksum()).thenReturn("0".repeat(64));
        DraftException stale = catchThrowableOfType(
            () -> ReflectionTestUtils.invokeMethod(service, "validateDependencies", TENANT, ACTOR, MODEL_ID, draft, project),
            DraftException.class
        );
        assertThat(stale.code()).isEqualTo("DBT_DRAFT_BASE_MODEL_CONFLICT");
    }

    @Test
    void acceptsStructureMaterializationOnlyForExplicitSchemaAuthoringOfATable() {
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        var target = org.mockito.Mockito.mock(ValidatedNode.class);
        when(target.materialization()).thenReturn("dts_schema_only");
        ReflectionTestUtils.invokeMethod(service, "requireMaterialization", model, target, true);
        DraftException ordinary = catchThrowableOfType(
            () -> ReflectionTestUtils.invokeMethod(service, "requireMaterialization", model, target, false), DraftException.class);
        assertThat(ordinary.code()).isEqualTo("DBT_DRAFT_MATERIALIZATION_UNSUPPORTED");
        when(model.materialization()).thenReturn("view");
        DraftException view = catchThrowableOfType(
            () -> ReflectionTestUtils.invokeMethod(service, "requireMaterialization", model, target, true), DraftException.class);
        assertThat(view.code()).isEqualTo("DBT_DRAFT_MATERIALIZATION_UNSUPPORTED");
    }

    @Test
    void schemaOnlyAuthoringKeepsLogicalReferencesWithoutRequiringSqlReads() throws Exception {
        ModelSpecView model = model(3, MODEL_CHECKSUM);
        when(model.id()).thenReturn(MODEL_ID);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(model);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(null, List.of(), List.of()));
        ModelImplementationDependencyReadPort facts = org.mockito.Mockito.mock(ModelImplementationDependencyReadPort.class);
        when(facts.readFacts(eq(TENANT), any())).thenReturn(new DependencyFacts(List.of(), List.of()));
        var dependencyService = new ModelImplementationDependencyService(facts);
        ReflectionTestUtils.setField(service, "dependencies", dependencyService);
        Snapshot base = dependencyService.resolveForDraft(TENANT, model, null, "sprint83", "orders").snapshot();
        var snapshot = versionedVisualSnapshot();
        ((com.fasterxml.jackson.databind.node.ObjectNode) snapshot.get("modelSpec")).put("modelType", "FACT").putArray("dependsOn").addObject()
            .put("modelSpecId", "30000000-0000-0000-0000-000000000099").put("revision", 2);
        var generated = ((com.fasterxml.jackson.databind.node.ObjectNode) snapshot.get("visualImplementation"))
            .putArray("inputs").addObject();
        generated.put("generatorType", "SCHEMA_ONLY").putObject("config");
        DraftRow draft = org.mockito.Mockito.mock(DraftRow.class);
        when(draft.planId()).thenReturn(PLAN_ID);
        when(draft.baseModelRevision()).thenReturn(3);
        when(draft.baseImplementationRevision()).thenReturn(null);
        when(draft.baseModelChecksum()).thenReturn(MODEL_CHECKSUM);
        when(draft.modelSpecSnapshot()).thenReturn(objectMapper.writeValueAsString(snapshot));
        when(draft.sourceBundleSnapshot()).thenReturn(objectMapper.writeValueAsString(new SourceBundleView(
            "sprint83", PROJECT_CHECKSUM, PROJECT_CHECKSUM, SourceBundleKind.CANONICAL_INITIALIZATION,
            false, sourceBundle("sprint83", List.of(new FileInput("dbt_project.yml", "name: sprint83\nmodel-paths: [models]\n"))).files(),
            base.dependencyChecksum(), base, Map.of()
        )));
        String schemaConfig = "{{ config(materialized='dts_schema_only', dts_columns=[{'name':'record_id','data_type':'bigint','nullable':False}], dts_primary_keys=['record_id']) }}\n";
        ValidatedProject project = new AdvancedDbtDraftStaticValidator().validate(Map.of(
            "dbt_project.yml", "name: sprint83\nversion: 1.0\nmodel-paths: [models]\n",
            "models/orders.sql", schemaConfig + "select 1 where 1 = 0\n"
        ));
        DbtImplementationDraftContract.DependencyValidationView result = ReflectionTestUtils.invokeMethod(
            service, "validateDependencies", TENANT, ACTOR, MODEL_ID, draft, project
        );
        ValidatedProject changedToData = new AdvancedDbtDraftStaticValidator().validate(Map.of(
            "dbt_project.yml", "name: sprint83\nversion: 1.0\nmodel-paths: [models]\n",
            "models/orders.sql", "{{ config(materialized='table') }}\nselect 1\n"
        ));
        DraftException changedMode = catchThrowableOfType(
            () -> ReflectionTestUtils.invokeMethod(service, "validateDependencies", TENANT, ACTOR, MODEL_ID, draft, changedToData),
            DraftException.class
        );
        assertThat(changedMode.code()).isEqualTo("MODEL_SCHEMA_ONLY_SQL_MISMATCH");
        assertThat(result.matched()).isEmpty();
        assertThat(result.missing()).isEmpty();
        assertThat(result.undeclared()).isEmpty();
        ValidatedProject unexpectedRead = new AdvancedDbtDraftStaticValidator().validate(Map.of(
            "dbt_project.yml", "name: sprint83\nversion: 1.0\nmodel-paths: [models]\n",
            "models/orders.sql", schemaConfig + "select * from {{ source('public', 'orders') }}\n"
        ));
        DraftException failure = catchThrowableOfType(
            () -> ReflectionTestUtils.invokeMethod(service, "validateDependencies", TENANT, ACTOR, MODEL_ID, draft, unexpectedRead),
            DraftException.class
        );
        assertThat(failure.code()).isEqualTo("DBT_DRAFT_DEPENDENCY_UNDECLARED");
    }

    @Test
    void alignsOnlyAnExactlyPersistedDefinitionAndKeepsTheSqlSnapshot() throws Exception {
        ModelSpecView previous = model(3, MODEL_CHECKSUM);
        when(previous.id()).thenReturn(MODEL_ID);
        var codec = new com.yuzhi.dts.platform.service.modeling.ModelSpecSnapshotCodec(objectMapper);
        ModelSpecView latest = codec.toUpdatedView(previous, modelUpdateSnapshot(), 4, NOW);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(latest);
        when(modelSpecs.revision(eq(TENANT), any())).thenReturn(previous);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        ImplementationView currentImplementation = designerImplementation();
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(currentImplementation, List.of(), List.of()));
        SourceBundleView source = sourceBundle("sprint83", List.of(
            new FileInput("dbt_project.yml", "name: sprint83\nmodel-paths: [models]\n"),
            new FileInput("models/orders.sql", "select manual_business_rule from orders\n")
        ));
        DraftRow original = authoringRowWithSource(objectMapper.writeValueAsString(versionedVisualSnapshot()),
            objectMapper.writeValueAsString(source), "{}");
        DraftRow aligned = org.mockito.Mockito.spy(original);
        when(aligned.baseModelRevision()).thenReturn(4);
        when(aligned.baseModelChecksum()).thenReturn(latest.checksum());
        when(aligned.etag()).thenReturn("aligned-etag");
        when(repository.alignAuthoringBase(any(), any(), any(), any(), any(), anyInt(), any(), anyInt(), any(),
            any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(Optional.of(aligned));

        DraftRow result = ReflectionTestUtils.invokeMethod(service, "alignAuthoringBase", TENANT, ACTOR, MODEL_ID, original, NOW);

        assertThat(result.baseModelRevision()).isEqualTo(4);
        verify(repository).alignAuthoringBase(eq(TENANT), eq(MODEL_ID), eq(DRAFT_ID), eq(ACTOR), eq("authoring-etag"),
            eq(3), eq(MODEL_CHECKSUM), eq(4), eq(latest.checksum()), eq(2), eq(IMPLEMENTATION_CHECKSUM),
            eq(2), eq(IMPLEMENTATION_CHECKSUM), eq(original.sourceBundleSnapshot()), any(), eq(NOW));
        assertThat(result.modelSpecSnapshot()).isEqualTo(original.modelSpecSnapshot());
        verify(repository, never()).replaceFiles(any(), any(), any(), any(), any(), any(), any(), any());

        org.mockito.Mockito.clearInvocations(repository);
        ModelSpecView conflictingModel = model(4, "f".repeat(64));
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(conflictingModel);
        DraftException conflict = catchThrowableOfType(
            () -> ReflectionTestUtils.invokeMethod(service, "alignAuthoringBase", TENANT, ACTOR, MODEL_ID, original, NOW),
            DraftException.class
        );
        assertThat(conflict.code()).isEqualTo("DBT_DRAFT_BASE_MODEL_CONFLICT");
        org.mockito.Mockito.verifyNoInteractions(repository);

        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(latest);
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(null, List.of(), List.of()));
        DraftException implementationConflict = catchThrowableOfType(
            () -> ReflectionTestUtils.invokeMethod(service, "alignAuthoringBase", TENANT, ACTOR, MODEL_ID, original, NOW),
            DraftException.class
        );
        assertThat(implementationConflict.code()).isEqualTo("DBT_DRAFT_BASE_IMPLEMENTATION_CONFLICT");
        org.mockito.Mockito.verifyNoInteractions(repository);
    }

    @Test
    void savesTheCurrentDefinitionOverAnOlderAuthoringBaseWithoutChangingFiles() throws Exception {
        ModelSpecView previous = model(3, MODEL_CHECKSUM);
        when(previous.id()).thenReturn(MODEL_ID);
        var submitted = versionedVisualSnapshot();
        ((com.fasterxml.jackson.databind.node.ObjectNode) submitted.path("modelSpec").path("fields").get(0))
            .put("dataType", "DATE");
        var decoded = new com.yuzhi.dts.platform.service.modeling.authoring.ModelAuthoringSnapshotDecoder(objectMapper)
            .decode(submitted);
        assertThat(decoded.valid()).isTrue();
        ModelSpecView latest = new com.yuzhi.dts.platform.service.modeling.ModelSpecSnapshotCodec(objectMapper)
            .toUpdatedView(previous, decoded.modelSpec(), 4, NOW);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(latest);
        when(modelSpecs.revision(eq(TENANT), any())).thenReturn(previous);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        ImplementationView currentImplementation = designerImplementation();
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(currentImplementation, List.of(), List.of()));
        SourceBundleView source = sourceBundle("sprint83", List.of(
            new FileInput("dbt_project.yml", "name: sprint83\nmodel-paths: [models]\n"),
            new FileInput("models/orders.sql", "select manual_business_rule from orders\n")
        ));
        DraftRow original = authoringRowWithSource(objectMapper.writeValueAsString(versionedVisualSnapshot()),
            objectMapper.writeValueAsString(source), "{}");
        DraftRow aligned = org.mockito.Mockito.spy(original);
        when(aligned.baseModelRevision()).thenReturn(4);
        when(aligned.baseModelChecksum()).thenReturn(latest.checksum());
        when(repository.alignAuthoringBase(any(), any(), any(), any(), any(), anyInt(), any(), anyInt(), any(),
            any(), any(), any(), any(), any(), any(), any())).thenReturn(Optional.of(aligned));

        DraftException stale = catchThrowableOfType(
            () -> ReflectionTestUtils.invokeMethod(service, "alignAuthoringBase", TENANT, ACTOR, MODEL_ID, original, NOW),
            DraftException.class);
        assertThat(stale.code()).isEqualTo("DBT_DRAFT_BASE_MODEL_CONFLICT");
        org.mockito.Mockito.verifyNoInteractions(repository);

        DraftRow result = ReflectionTestUtils.invokeMethod(service, "alignAuthoringBase", TENANT, ACTOR, MODEL_ID,
            original, NOW, submitted);
        assertThat(result.baseModelRevision()).isEqualTo(4);
        verify(repository).alignAuthoringBase(eq(TENANT), eq(MODEL_ID), eq(DRAFT_ID), eq(ACTOR), eq("authoring-etag"),
            eq(3), eq(MODEL_CHECKSUM), eq(4), eq(latest.checksum()), eq(2), eq(IMPLEMENTATION_CHECKSUM),
            eq(2), eq(IMPLEMENTATION_CHECKSUM), eq(original.sourceBundleSnapshot()), any(), eq(NOW));
        verify(repository, never()).replaceFiles(any(), any(), any(), any(), any(), any(), any(), any());

        org.mockito.Mockito.clearInvocations(repository);
        var currentSnapshot = submitted.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) submitted.path("modelSpec")).put("name", "different unsaved definition");
        DraftException conflict = catchThrowableOfType(
            () -> ReflectionTestUtils.invokeMethod(service, "alignAuthoringBase", TENANT, ACTOR, MODEL_ID, original, NOW, submitted),
            DraftException.class);
        assertThat(conflict.code()).isEqualTo("DBT_DRAFT_BASE_MODEL_CONFLICT");
        org.mockito.Mockito.verifyNoInteractions(repository);

        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(null, List.of(), List.of()));
        DraftException implementationConflict = catchThrowableOfType(
            () -> ReflectionTestUtils.invokeMethod(service, "alignAuthoringBase", TENANT, ACTOR, MODEL_ID, original, NOW, currentSnapshot),
            DraftException.class);
        assertThat(implementationConflict.code()).isEqualTo("DBT_DRAFT_BASE_IMPLEMENTATION_CONFLICT");
        org.mockito.Mockito.verifyNoInteractions(repository);
    }

    @Test
    void recognizesUneditedGeneratedSqlAtThePreviousRevisionAfterBaseAlignment() throws Exception {
        String oldPath = "models/dwd/orders/v3/i2/orders.sql";
        String customPath = "models/dwd/orders/v3/i2/custom.sql";
        SourceBundleView source = sourceBundle("sprint83", List.of(
            new FileInput("dbt_project.yml", "name: sprint83\nmodel-paths: [models]\n"),
            new FileInput("models/orders.sql", "select 1\n")));
        DraftRow draft = authoringRowWithSource(objectMapper.writeValueAsString(versionedVisualSnapshot()),
            objectMapper.writeValueAsString(source), "{}");
        when(repository.listFiles(DRAFT_ID)).thenReturn(List.of(file(oldPath, "select record_id from orders\n"),
            file(customPath, "select handwritten from orders\n")));
        ModelSpecView current = model(4, "e".repeat(64));
        when(current.id()).thenReturn(MODEL_ID);
        ModelLifecycleCompilerPort compiler = org.mockito.Mockito.mock(ModelLifecycleCompilerPort.class);
        ReflectionTestUtils.setField(service, "visualCompiler", compiler);
        when(compiler.compile(eq(TENANT), any(), any())).thenAnswer(call -> {
            ModelSpecView owner = call.getArgument(1);
            return List.of(new ArtifactWrite("SQL", "models/dwd/orders/v" + owner.revision() + "/i2/orders.sql",
                "1".repeat(64), "select record_id from orders\n", "MODEL", "table", null));
        });
        java.util.Set<String> owned = ReflectionTestUtils.invokeMethod(service, "compilerOwnedPaths",
            TENANT, MODEL_ID, draft, current, designerImplementation());
        assertThat(owned).contains(oldPath).doesNotContain(customPath);
        when(repository.listFiles(DRAFT_ID)).thenReturn(List.of(file(oldPath, "select user_changed_expression from orders\n")));
        java.util.Set<String> modified = ReflectionTestUtils.invokeMethod(service, "compilerOwnedPaths",
            TENANT, MODEL_ID, draft, current, designerImplementation());
        assertThat(modified).doesNotContain(oldPath);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = { false, true })
    void alignsEquivalentFirstImplementationWithOrWithoutADefinitionSave(boolean modelAdvanced) throws Exception {
        var snapshot = versionedVisualSnapshot();
        var decoded = new com.yuzhi.dts.platform.service.modeling.authoring.ModelAuthoringSnapshotDecoder(objectMapper).decode(snapshot);
        ModelSpecView previous = model(3, MODEL_CHECKSUM);
        when(previous.id()).thenReturn(MODEL_ID);
        var codec = new com.yuzhi.dts.platform.service.modeling.ModelSpecSnapshotCodec(objectMapper);
        ModelSpecView current = codec.toUpdatedView(previous, decoded.modelSpec(), modelAdvanced ? 4 : 3, NOW);
        when(modelSpecs.get(TENANT, MODEL_ID)).thenReturn(current);
        when(modelSpecs.revision(eq(TENANT), any())).thenReturn(previous);
        when(writeAccess.canMaintain(TENANT, PLAN_ID, ACTOR)).thenReturn(true);
        SourceBundleView source = sourceBundle("sprint83", List.of(
            new FileInput("dbt_project.yml", "name: sprint83\nmodel-paths: [models]\n"),
            new FileInput("models/orders.sql", "select 1\n")));
        source = new SourceBundleView(source.projectKey(), source.projectChecksum(), source.bundleChecksum(),
            SourceBundleKind.CANONICAL_INITIALIZATION, true, source.files());
        DraftRow original = org.mockito.Mockito.spy(authoringRowWithSource(objectMapper.writeValueAsString(snapshot),
            objectMapper.writeValueAsString(source), "{}"));
        when(original.baseImplementationRevision()).thenReturn(null);
        when(original.baseImplementationChecksum()).thenReturn(null);
        if (!modelAdvanced) when(original.baseModelChecksum()).thenReturn(current.checksum());
        var command = decoded.visualImplementation().command();
        ImplementationView implementation = new ImplementationView(IMPLEMENTATION_ID, MODEL_ID, PLAN_ID,
            current.revision(), current.checksum(), ImplementationMode.DESIGNER_GENERATED, "dts", "model.dts.legacy_owner",
            "ACTIVE", 1, IMPLEMENTATION_CHECKSUM, command.inputMode(), command.inputs(), command.fieldMappings(),
            command.settings(), command.materialization());
        when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(implementation, List.of(), List.of()));
        DraftRow aligned = org.mockito.Mockito.spy(authoringRowWithSource(objectMapper.writeValueAsString(snapshot),
            objectMapper.writeValueAsString(source), "{}"));
        when(aligned.baseModelRevision()).thenReturn(current.revision());
        when(aligned.baseModelChecksum()).thenReturn(current.checksum());
        when(aligned.baseImplementationRevision()).thenReturn(1);
        when(aligned.baseImplementationChecksum()).thenReturn(IMPLEMENTATION_CHECKSUM);
        when(repository.alignAuthoringBase(any(), any(), any(), any(), any(), anyInt(), any(), anyInt(), any(),
            any(), any(), any(), any(), any(), any(), any())).thenReturn(Optional.of(aligned));

        DraftRow result = ReflectionTestUtils.invokeMethod(service, "alignAuthoringBase", TENANT, ACTOR, MODEL_ID, original, NOW);

        assertThat(result.baseImplementationRevision()).isEqualTo(1);
        assertThat(result.modelSpecSnapshot()).isEqualTo(original.modelSpecSnapshot());
        assertThat(result.sourceBundleSnapshot()).isEqualTo(original.sourceBundleSnapshot());
        String expectedEtag = original.etag();
        String expectedModelChecksum = original.baseModelChecksum();
        String expectedSource = original.sourceBundleSnapshot();
        verify(repository).alignAuthoringBase(eq(TENANT), eq(MODEL_ID), eq(DRAFT_ID), eq(ACTOR), eq(expectedEtag),
            eq(3), eq(expectedModelChecksum), eq(current.revision()), eq(current.checksum()),
            org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.isNull(), eq(1), eq(IMPLEMENTATION_CHECKSUM),
            eq(expectedSource), any(), eq(NOW));
        verify(repository, never()).replaceFiles(any(), any(), any(), any(), any(), any(), any(), any());

        // A different configuration, later revision or imported ownership is a real concurrent edit.
        for (String difference : List.of("settings", "inputs", "mappings", "revision", "ownership", "status")) {
            ImplementationView changed = org.mockito.Mockito.spy(implementation);
            switch (difference) {
                case "settings" -> when(changed.settings()).thenReturn(Map.of("targetPhysicalName", "other_table"));
                case "inputs" -> when(changed.inputs()).thenReturn(List.of(new GeneratedInput("OTHER", Map.of())));
                case "mappings" -> when(changed.fieldMappings()).thenReturn(List.of(
                    new com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.FieldMapping("other", "record_id")));
                case "revision" -> when(changed.implementationRevision()).thenReturn(2);
                case "ownership" -> when(changed.ownership()).thenReturn(ImplementationMode.DBT_MANAGED);
                case "status" -> when(changed.status()).thenReturn("STALE");
            }
            when(lifecycle.timeline(TENANT, MODEL_ID)).thenReturn(new TimelineView(changed, List.of(), List.of()));
            org.mockito.Mockito.clearInvocations(repository);
            DraftException conflict = catchThrowableOfType(
                () -> ReflectionTestUtils.invokeMethod(service, "alignAuthoringBase", TENANT, ACTOR, MODEL_ID, original, NOW),
                DraftException.class);
            assertThat(conflict.code()).as(difference).isEqualTo("DBT_DRAFT_BASE_IMPLEMENTATION_CONFLICT");
            org.mockito.Mockito.verifyNoInteractions(repository);
        }
    }

    @Test
    void selectsTheFrozenInitializationTargetAcrossTheDesignerOwnershipTransition() throws Exception {
        SourceBundleView source = sourceBundle("sprint83", List.of(
            new FileInput("dbt_project.yml", "name: sprint83\nmodel-paths: [models]\n"),
            new FileInput("models/orders.sql", "select 1\n")));
        SourceBundleView initial = new SourceBundleView(source.projectKey(), source.projectChecksum(), source.bundleChecksum(),
            SourceBundleKind.CANONICAL_INITIALIZATION, true, source.files());
        DraftRow draft = authoringRowWithSource(objectMapper.writeValueAsString(versionedVisualSnapshot()),
            objectMapper.writeValueAsString(initial), "{}");
        ImplementationView legacy = designerImplementation();
        when(legacy.projectKey()).thenReturn("dts");
        when(legacy.dbtUniqueId()).thenReturn("model.dts.legacy_owner");
        ValidatedProject validated = new AdvancedDbtDraftStaticValidator().validate(Map.of(
            "dbt_project.yml", "name: sprint83\nversion: '1.0'\nconfig-version: 2\n",
            "models/orders.sql", "select * from {{ ref('stg_orders') }}\n",
            "models/stg_orders.sql", "select 1 as record_id\n"
        ));

        ValidatedNode target = ReflectionTestUtils.invokeMethod(service, "draftTarget", validated, draft, legacy);
        assertThat(target.dbtUniqueId()).isEqualTo("model.sprint83.orders");

        DraftException projectConflict = catchThrowableOfType(
            () -> ReflectionTestUtils.invokeMethod(service, "draftTarget", initialProject("orders"), draft, legacy), DraftException.class);
        assertThat(projectConflict.code()).isEqualTo("DBT_DRAFT_PROJECT_IDENTITY_UNSUPPORTED");
        ValidatedProject renamed = new AdvancedDbtDraftStaticValidator().validate(Map.of(
            "dbt_project.yml", "name: sprint83\nversion: '1.0'\nconfig-version: 2\n",
            "models/renamed.sql", "select 1 as record_id\n"
        ));
        DraftException nodeConflict = catchThrowableOfType(
            () -> ReflectionTestUtils.invokeMethod(service, "draftTarget", renamed, draft, legacy), DraftException.class);
        assertThat(nodeConflict.code()).isEqualTo("DBT_DRAFT_NODE_IDENTITY_UNSUPPORTED");

        when(legacy.ownership()).thenReturn(ImplementationMode.DBT_MANAGED);
        DraftException importedConflict = catchThrowableOfType(
            () -> ReflectionTestUtils.invokeMethod(service, "draftTarget", validated, draft, legacy), DraftException.class);
        assertThat(importedConflict.code()).isEqualTo("DBT_DRAFT_PROJECT_IDENTITY_UNSUPPORTED");
    }

    private ModelSpecView model(int revision, String checksum) {
        ModelSpecView model = org.mockito.Mockito.mock(ModelSpecView.class);
        when(model.planId()).thenReturn(PLAN_ID);
        when(model.revision()).thenReturn(revision);
        when(model.checksum()).thenReturn(checksum);
        when(model.implementationMode()).thenReturn(ImplementationMode.DBT_MANAGED);
        when(model.status()).thenReturn(ModelStatus.DRAFT);
        when(model.materialization()).thenReturn("table");
        return model;
    }

    private List<FileRow> files() {
        return List.of(
            file("dbt_project.yml", "name: sprint83\nmodel-paths: [models]\n"),
            file("models/orders.sql", "select 1\n")
        );
    }

    private static FileRow file(String path, String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        return new FileRow(path, content, ModelPackageChecksum.sha256(bytes), bytes.length);
    }

    private BundleSnapshot bundle(List<FileRow> files, ValidatedProject project) {
        return DbtProjectBundleManifest.freeze(
            objectMapper,
            files.stream().map(file -> new BundleFile(file.path(), file.content(), file.checksum(), file.byteSize())).toList(),
            project
        );
    }

    private ImplementationView baseImplementation() {
        ImplementationView implementation = org.mockito.Mockito.mock(ImplementationView.class);
        when(implementation.id()).thenReturn(IMPLEMENTATION_ID);
        when(implementation.modelSpecId()).thenReturn(MODEL_ID);
        when(implementation.planId()).thenReturn(PLAN_ID);
        when(implementation.revision()).thenReturn(3);
        when(implementation.modelChecksum()).thenReturn(MODEL_CHECKSUM);
        when(implementation.ownership()).thenReturn(ImplementationMode.DBT_MANAGED);
        when(implementation.projectKey()).thenReturn("sprint83");
        when(implementation.dbtUniqueId()).thenReturn("model.sprint83.orders");
        when(implementation.implementationRevision()).thenReturn(2);
        when(implementation.implementationChecksum()).thenReturn(IMPLEMENTATION_CHECKSUM);
        return implementation;
    }

    private RepresentationEvidence representation(BundleSnapshot bundle) {
        var inputs = objectMapper.valueToTree(
            List.of(
                Map.of(
                    "generatorType",
                    "DBT",
                    "config",
                    Map.of(
                        "projectKey",
                        "sprint83",
                        "dbtUniqueId",
                        "model.sprint83.orders",
                        "projectChecksum",
                        bundle.projectChecksum(),
                        "bundleChecksum",
                        bundle.bundleChecksum()
                    )
                )
            )
        );
        ImplementationSnapshot implementation = new ImplementationSnapshot(
            IMPLEMENTATION_ID,
            MODEL_ID,
            PLAN_ID,
            3,
            MODEL_CHECKSUM,
            2,
            IMPLEMENTATION_CHECKSUM,
            ImplementationMode.DBT_MANAGED,
            "sprint83",
            "model.sprint83.orders",
            "GENERATED",
            inputs,
            objectMapper.createArrayNode(),
            objectMapper.createObjectNode(),
            "table"
        );
        ArtifactEvidence manifest = new ArtifactEvidence(
            "CONFIG",
            ".dts/dbt-project-bundle.json",
            bundle.bundleChecksum(),
            "IMPORTED",
            bundle.manifest(),
            MODEL_ID,
            3,
            MODEL_CHECKSUM,
            2,
            IMPLEMENTATION_CHECKSUM
        );
        return new RepresentationEvidence(implementation, List.of(manifest), null, null, null, List.of());
    }

    private RepresentationEvidence importedRepresentation() {
        ImplementationSnapshot implementation = new ImplementationSnapshot(
            IMPLEMENTATION_ID,
            MODEL_ID,
            PLAN_ID,
            3,
            MODEL_CHECKSUM,
            2,
            IMPLEMENTATION_CHECKSUM,
            ImplementationMode.DBT_MANAGED,
            "sprint83",
            "model.sprint83.orders",
            "IMPORTED",
            objectMapper.createArrayNode(),
            objectMapper.createArrayNode(),
            objectMapper.createObjectNode(),
            "table"
        );
        return new RepresentationEvidence(
            implementation,
            List.of(
                artifact("SQL", "models/orders.sql", "select 1\n"),
                artifact("SCHEMA", "models/orders.sql#schema", "{\"columns\":[],\"tests\":[]}"),
                artifact("CONFIG", "models/orders.sql#config", "{\"materialized\":\"table\"}"),
                artifact("DEPENDENCY", "models/orders.sql#dependency", "[]")
            ),
            null,
            null,
            null,
            List.of()
        );
    }

    private SourceBundleView sourceBundle(String projectKey, List<FileInput> files) {
        return new SourceBundleView(
            projectKey,
            PROJECT_CHECKSUM,
            "e".repeat(64),
            SourceBundleKind.CANONICAL_ARTIFACT_RECONSTRUCTION,
            false,
            files
                .stream()
                .sorted(java.util.Comparator.comparing(FileInput::path))
                .map(file -> {
                    byte[] bytes = file.content().getBytes(StandardCharsets.UTF_8);
                    return new DbtImplementationDraftContract.BundleFileView(
                        file.path(),
                        file.content(),
                        ModelPackageChecksum.sha256(bytes),
                        bytes.length
                    );
                })
                .toList()
        );
    }

    private com.fasterxml.jackson.databind.node.ObjectNode versionedVisualSnapshot() {
        var root = objectMapper.createObjectNode();
        root.put("schemaVersion", 1);
        root.set("modelSpec", objectMapper.valueToTree(modelUpdateSnapshot()));
        var visual = root.putObject("visualImplementation");
        visual.put("projectKey", "sprint83");
        visual.put("dbtUniqueId", "model.sprint83.orders");
        visual.put("inputMode", "GENERATED");
        var generated = visual.putArray("inputs").addObject();
        generated.put("generatorType", "DATE_DIMENSION_GENERATOR");
        generated.putObject("config").put("startYear", 2025).put("endYear", 2026);
        visual.putArray("fieldMappings");
        visual.putObject("settings");
        visual.put("ownership", "DESIGNER_GENERATED");
        visual.put("materialization", "table");
        visual.put("idempotencyKey", "visual-save-83");
        return root;
    }

    private ImplementationView designerImplementation() {
        ImplementationView implementation = org.mockito.Mockito.mock(ImplementationView.class);
        when(implementation.id()).thenReturn(IMPLEMENTATION_ID);
        when(implementation.modelSpecId()).thenReturn(MODEL_ID);
        when(implementation.planId()).thenReturn(PLAN_ID);
        when(implementation.revision()).thenReturn(3);
        when(implementation.modelChecksum()).thenReturn(MODEL_CHECKSUM);
        when(implementation.ownership()).thenReturn(ImplementationMode.DESIGNER_GENERATED);
        when(implementation.projectKey()).thenReturn("sprint83");
        when(implementation.dbtUniqueId()).thenReturn("model.sprint83.orders");
        when(implementation.status()).thenReturn("ACTIVE");
        when(implementation.implementationRevision()).thenReturn(2);
        when(implementation.implementationChecksum()).thenReturn(IMPLEMENTATION_CHECKSUM);
        when(implementation.inputMode()).thenReturn(InputMode.GENERATED);
        when(implementation.materialization()).thenReturn("table");
        return implementation;
    }

    private ImplementationView dbtManagedGeneratedImplementation() {
        ImplementationView implementation = designerImplementation();
        when(implementation.ownership()).thenReturn(ImplementationMode.DBT_MANAGED);
        return implementation;
    }

    private ImplementationView dbtManagedPhysicalImplementation() {
        ImplementationView implementation = dbtManagedGeneratedImplementation();
        when(implementation.inputMode()).thenReturn(InputMode.PHYSICAL_ASSET);
        return implementation;
    }

    private static ArtifactEvidence artifact(String type, String path, String content) {
        return new ArtifactEvidence(
            type,
            path,
            ModelPackageChecksum.sha256Text(content),
            "IMPORTED",
            content,
            MODEL_ID,
            3,
            MODEL_CHECKSUM,
            2,
            IMPLEMENTATION_CHECKSUM
        );
    }

    private static DraftRow draft(NewDraft draft) {
        return new DraftRow(
            draft.id(),
            draft.tenantId(),
            draft.planId(),
            draft.modelSpecId(),
            draft.actorId(),
            draft.baseModelRevision(),
            draft.baseModelChecksum(),
            draft.baseImplementationRevision(),
            draft.baseImplementationChecksum(),
            draft.idempotencyKey(),
            draft.requestHash(),
            draft.sourceBundleSnapshot(),
            draft.modelSpecSnapshot(),
            draft.projectionSummary(),
            draft.authoringOrigin(),
            DraftState.DRAFT,
            draft.etag(),
            draft.expiresAt(),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            0,
            null,
            draft.createdAt(),
            draft.createdAt()
        );
    }

    private ValidatedProject project() {
        String schema =
            "{\"columns\":[{\"name\":\"order_id\",\"description\":\"Order identifier\",\"dataType\":\"bigint\",\"role\":\"KEY\",\"tests\":[\"not_null\"]}],\"tests\":[]}";
        ValidatedNode node = new ValidatedNode(
            "model.sprint83.orders",
            "orders",
            "models/orders.sql",
            "table",
            "MODEL",
            "select 1\n",
            ModelPackageChecksum.sha256Text("select 1\n"),
            schema,
            ModelPackageChecksum.sha256Text(schema),
            List.of(),
            List.of()
        );
        return new ValidatedProject(VALIDATED_CHECKSUM, PROJECT_CHECKSUM, "sprint83", List.of(node), List.of());
    }

    private ValidatedProject projectWithGeneratedStaging(String targetSql) {
        ValidatedNode base = project().nodes().getFirst();
        ValidatedNode target = new ValidatedNode(
            base.dbtUniqueId(),
            base.name(),
            base.resourcePath(),
            base.materialization(),
            base.nodeKind(),
            targetSql,
            ModelPackageChecksum.sha256Text(targetSql),
            base.schema(),
            base.schemaChecksum(),
            List.of("source.sprint83.public.orders"),
            base.reasonCodes()
        );
        return new ValidatedProject(
            VALIDATED_CHECKSUM,
            PROJECT_CHECKSUM,
            "sprint83",
            List.of(target),
            List.of()
        );
    }

    private ValidatedProject initialProject(String name) {
        String sql = "-- DTS canonical initialization; replace this placeholder before commit.\n" +
        "select 1 as _dts_placeholder where 1 = 0\n";
        String schema = "{\"columns\":[],\"tests\":[]}";
        ValidatedNode node = new ValidatedNode(
            "model.dts_model_200000000000." + name,
            name,
            "models/" + name + ".sql",
            "table",
            "MODEL",
            sql,
            ModelPackageChecksum.sha256Text(sql),
            schema,
            ModelPackageChecksum.sha256Text(schema),
            List.of(),
            List.of()
        );
        return new ValidatedProject(
            VALIDATED_CHECKSUM,
            PROJECT_CHECKSUM,
            "dts_model_200000000000",
            List.of(node),
            List.of()
        );
    }

    private static String commitKey(String idempotencyKey, String validatedChecksum, String bundleChecksum) {
        return ModelPackageChecksum.sha256Text(
            String.join("\u0000", "dbt-draft-commit-v1", idempotencyKey, validatedChecksum, bundleChecksum)
        );
    }

    private static String commitKey(
        String idempotencyKey,
        String validatedChecksum,
        String bundleChecksum,
        String dependencyChecksum
    ) {
        return ModelPackageChecksum.sha256Text(
            String.join(
                "\u0000",
                "dbt-draft-commit-v2",
                idempotencyKey,
                validatedChecksum,
                bundleChecksum,
                dependencyChecksum
            )
        );
    }

    private static String createRequestHash(Integer implementationRevision, String implementationChecksum) {
        return ModelPackageChecksum.sha256Text(
            String.join(
                "\u0000",
                TENANT,
                ACTOR,
                PLAN_ID.toString(),
                MODEL_ID.toString(),
                "3",
                MODEL_CHECKSUM,
                Objects.toString(implementationRevision, ""),
                Objects.toString(implementationChecksum, "")
            )
        );
    }

    private static DraftRow replayRow(String requestHash, String sourceBundleSnapshot) {
        return new DraftRow(
            DRAFT_ID,
            TENANT,
            PLAN_ID,
            MODEL_ID,
            ACTOR,
            3,
            MODEL_CHECKSUM,
            2,
            IMPLEMENTATION_CHECKSUM,
            "create-replay-83",
            requestHash,
            sourceBundleSnapshot,
            DraftState.DRAFT,
            "etag-replay",
            NOW.plusSeconds(3600),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            0,
            null,
            NOW,
            NOW
        );
    }

    private static DraftRow row(
        DraftState state,
        String etag,
        Instant expiresAt,
        String validatedChecksum,
        String projectChecksum,
        String bundleChecksum,
        String bundleManifest,
        String commitKey,
        UUID implementationId
    ) {
        return new DraftRow(
            DRAFT_ID,
            TENANT,
            PLAN_ID,
            MODEL_ID,
            ACTOR,
            3,
            MODEL_CHECKSUM,
            null,
            null,
            "create-83",
            "f".repeat(64),
            null,
            state,
            etag,
            expiresAt,
            validatedChecksum,
            projectChecksum,
            bundleChecksum,
            bundleManifest,
            null,
            commitKey,
            implementationId,
            implementationId == null ? null : 1,
            implementationId == null ? null : IMPLEMENTATION_CHECKSUM,
            implementationId == null ? 0 : 3,
            implementationId == null ? null : NOW,
            NOW,
            NOW
        );
    }

    private static DraftRow withSourceBundle(DraftRow row, String sourceBundleSnapshot) {
        return new DraftRow(
            row.id(),
            row.tenantId(),
            row.planId(),
            row.modelSpecId(),
            row.actorId(),
            row.baseModelRevision(),
            row.baseModelChecksum(),
            row.baseImplementationRevision(),
            row.baseImplementationChecksum(),
            row.idempotencyKey(),
            row.requestHash(),
            sourceBundleSnapshot,
            row.modelSpecSnapshot(),
            row.projectionSummary(),
            row.authoringOrigin(),
            row.state(),
            row.etag(),
            row.expiresAt(),
            row.validatedChecksum(),
            row.projectChecksum(),
            row.bundleChecksum(),
            row.bundleManifest(),
            row.validationSummary(),
            row.commitIdempotencyKey(),
            row.implementationId(),
            row.implementationRevision(),
            row.implementationChecksum(),
            row.artifactCount(),
            row.committedAt(),
            row.createdAt(),
            row.updatedAt()
        );
    }

    private static DraftRow copyDraft(DraftRow row, DraftState state, String etag) {
        return new DraftRow(
            row.id(),
            row.tenantId(),
            row.planId(),
            row.modelSpecId(),
            row.actorId(),
            row.baseModelRevision(),
            row.baseModelChecksum(),
            row.baseImplementationRevision(),
            row.baseImplementationChecksum(),
            row.idempotencyKey(),
            row.requestHash(),
            row.sourceBundleSnapshot(),
            row.modelSpecSnapshot(),
            row.projectionSummary(),
            row.authoringOrigin(),
            state,
            etag,
            row.expiresAt(),
            row.validatedChecksum(),
            row.projectChecksum(),
            row.bundleChecksum(),
            row.bundleManifest(),
            row.validationSummary(),
            row.commitIdempotencyKey(),
            row.implementationId(),
            row.implementationRevision(),
            row.implementationChecksum(),
            row.artifactCount(),
            row.committedAt(),
            row.createdAt(),
            row.updatedAt()
        );
    }

    private static DraftRow authoringRow(
        DraftState state,
        String etag,
        Instant expiresAt,
        String validatedChecksum,
        String projectChecksum,
        String bundleChecksum,
        String bundleManifest,
        String commitKey,
        UUID implementationId,
        String modelSpecSnapshot
    ) {
        return new DraftRow(
            DRAFT_ID,
            TENANT,
            PLAN_ID,
            MODEL_ID,
            ACTOR,
            3,
            MODEL_CHECKSUM,
            null,
            null,
            "create-authoring-83",
            "f".repeat(64),
            null,
            modelSpecSnapshot,
            "{}",
            AuthoringOrigin.SYSTEM_GENERATED.name(),
            state,
            etag,
            expiresAt,
            validatedChecksum,
            projectChecksum,
            bundleChecksum,
            bundleManifest,
            null,
            commitKey,
            implementationId,
            implementationId == null ? null : 1,
            implementationId == null ? null : IMPLEMENTATION_CHECKSUM,
            implementationId == null ? 0 : 3,
            implementationId == null ? null : NOW,
            NOW,
            NOW
        );
    }

    private static DraftRow authoringRowWithSource(
        String modelSpecSnapshot,
        String sourceBundleSnapshot,
        String projectionSummary
    ) {
        return new DraftRow(
            DRAFT_ID,
            TENANT,
            PLAN_ID,
            MODEL_ID,
            ACTOR,
            3,
            MODEL_CHECKSUM,
            2,
            IMPLEMENTATION_CHECKSUM,
            "create-authoring-83",
            "f".repeat(64),
            sourceBundleSnapshot,
            modelSpecSnapshot,
            projectionSummary,
            AuthoringOrigin.SYSTEM_GENERATED.name(),
            DraftState.DRAFT,
            "authoring-etag",
            NOW.plusSeconds(3600),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            0,
            null,
            NOW,
            NOW
        );
    }

    private static UpdateModelSpecCommand modelUpdateSnapshot() {
        return new UpdateModelSpecCommand(
            PLAN_ID,
            UUID.fromString("50000000-0000-0000-0000-000000000083"),
            ModelType.DIMENSION,
            Layer.DWD,
            "orders",
            "Unified authoring model",
            ImplementationMode.DESIGNER_GENERATED,
            "table",
            null,
            null,
            new Grain("one row per order", List.of("record_id")),
            null,
            null,
            List.of(new ModelField("record_id", "bigint", false, "source.record_id", FieldRole.KEY, null)),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            null
        );
    }

    @FunctionalInterface
    private interface ThrowingCall {
        void run();
    }
}
