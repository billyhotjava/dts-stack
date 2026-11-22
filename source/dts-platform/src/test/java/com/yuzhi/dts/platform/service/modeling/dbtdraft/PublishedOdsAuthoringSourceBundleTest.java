package com.yuzhi.dts.platform.service.modeling.dbtdraft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.yuzhi.dts.platform.repository.modeling.DbtImplementationDraftRepository;
import com.yuzhi.dts.platform.repository.modeling.DbtImplementationDraftRepository.DraftRow;
import com.yuzhi.dts.platform.repository.modeling.DbtImplementationDraftRepository.NewDraft;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.ImplementationView;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.TimelineView;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ImplementationMode;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.ModelingDbtArtifactImportService;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.AuthoringOrigin;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.AuthoringSeed;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.CreateDraftRequest;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.DraftException;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.DraftState;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftContract.SourceBundleKind;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import com.yuzhi.dts.platform.service.modeling.imports.converter.AdvancedDbtDraftStaticValidator;
import com.yuzhi.dts.platform.service.modeling.representation.ModelRepresentationEvidencePort;
import com.yuzhi.dts.platform.service.modeling.representation.ModelRepresentationEvidencePort.ArtifactEvidence;
import com.yuzhi.dts.platform.service.modeling.representation.ModelRepresentationEvidencePort.ImplementationSnapshot;
import com.yuzhi.dts.platform.service.modeling.representation.ModelRepresentationEvidencePort.RepresentationEvidence;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PublishedOdsAuthoringSourceBundleTest {
    private static final String TENANT = "draft-source-test", ACTOR = "model-maintainer";
    private static final UUID MODEL = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID PLAN = UUID.fromString("20000000-0000-0000-0000-000000000001");
    private static final UUID IMPLEMENTATION = UUID.fromString("30000000-0000-0000-0000-000000000001");
    private static final String SOURCE_CHECKSUM = "a".repeat(64), IMPLEMENTATION_CHECKSUM = "b".repeat(64), DRAFT_CHECKSUM = "c".repeat(64);
    private static final String PATH = "models/ods/ods_fixture.sql", PROJECT = "source_fixture";
    private static final String SQL = "{{ config(materialized='dts_schema_only', dts_ods_landing=True, dts_reuse_existing=True, " +
        "dts_columns=[{'name':'id','data_type':'bigint','nullable':False,'identity':True}," +
        "{'name':'loaded_at','data_type':'timestamp','nullable':True,'default':'CURRENT_TIMESTAMP'}],dts_primary_keys=['id']) }}\n" +
        "select cast(null as bigint) as id, cast(null as timestamp) as loaded_at where false\n";
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final DbtImplementationDraftRepository repository = mock(DbtImplementationDraftRepository.class);
    private final ModelSpecApplicationService models = mock(ModelSpecApplicationService.class);
    private final ModelLifecycleService lifecycle = mock(ModelLifecycleService.class);
    private final ModelSpecPlanWriteAccessPort access = mock(ModelSpecPlanWriteAccessPort.class);
    private final ModelRepresentationEvidencePort evidence = mock(ModelRepresentationEvidencePort.class);
    private final ModelSpecView draftModel = mock(ModelSpecView.class);
    private DbtImplementationDraftService service;
    private ImplementationSnapshot source;

    @BeforeEach
    void setUp() {
        when(draftModel.planId()).thenReturn(PLAN);
        when(draftModel.revision()).thenReturn(2);
        when(draftModel.checksum()).thenReturn(DRAFT_CHECKSUM);
        when(models.get(TENANT, MODEL)).thenReturn(draftModel);
        when(access.canMaintain(TENANT, PLAN, ACTOR)).thenReturn(true);
        ImplementationView implementation = mock(ImplementationView.class);
        when(implementation.id()).thenReturn(IMPLEMENTATION);
        when(implementation.modelSpecId()).thenReturn(MODEL);
        when(implementation.planId()).thenReturn(PLAN);
        when(implementation.revision()).thenReturn(1);
        when(implementation.modelChecksum()).thenReturn(SOURCE_CHECKSUM);
        when(implementation.implementationRevision()).thenReturn(1);
        when(implementation.implementationChecksum()).thenReturn(IMPLEMENTATION_CHECKSUM);
        when(implementation.ownership()).thenReturn(ImplementationMode.DBT_MANAGED);
        when(implementation.projectKey()).thenReturn(PROJECT);
        when(implementation.dbtUniqueId()).thenReturn("model." + PROJECT + ".ods_fixture");
        TimelineView timeline = mock(TimelineView.class);
        when(timeline.implementation()).thenReturn(implementation);
        when(lifecycle.timeline(TENANT, MODEL)).thenReturn(timeline);
        source = new ImplementationSnapshot(IMPLEMENTATION, MODEL, PLAN, 1, SOURCE_CHECKSUM, 1, IMPLEMENTATION_CHECKSUM,
            ImplementationMode.DBT_MANAGED, PROJECT, "model." + PROJECT + ".ods_fixture", "GENERATED",
            mapper.createArrayNode(), mapper.createArrayNode(), mapper.createObjectNode(), "table");
        service = new DbtImplementationDraftService(repository, models, lifecycle, access, new AdvancedDbtDraftStaticValidator(),
            mock(ModelingDbtArtifactImportService.class), evidence, mock(DbtImplementationDraftAuditRecorder.class), mapper,
            Clock.fixed(Instant.parse("2026-11-12T00:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void createsRevisionTwoFromTheExactlyPinnedRevisionOneSourceWithoutRewritingSql() throws Exception {
        sourceArtifacts(false, false);
        when(repository.create(any())).thenAnswer(invocation -> {
            NewDraft created = invocation.getArgument(0);
            ObjectNode stored = mapper.valueToTree(created);
            stored.put("state", "DRAFT");
            stored.set("updatedAt", stored.get("createdAt"));
            return mapper.treeToValue(stored, DraftRow.class);
        });

        var created = service.createAuthoring(TENANT, ACTOR, MODEL, request(), seed());

        assertThat(created.baseModelRevision()).isEqualTo(2);
        assertThat(created.state()).isEqualTo(DraftState.DRAFT);
        assertThat(created.sourceBundle().sourceKind()).isEqualTo(SourceBundleKind.CANONICAL_ARTIFACT_RECONSTRUCTION);
        assertThat(created.sourceBundle().files()).anySatisfy(file -> {
            assertThat(file.path()).isEqualTo(PATH);
            assertThat(file.content()).isEqualTo(SQL);
            assertThat(file.checksum()).isEqualTo(ModelPackageChecksum.sha256Text(SQL));
        });
        verify(evidence).findExact(TENANT, MODEL, 1, SOURCE_CHECKSUM, 1, true);
    }

    @Test
    void restoresAnImportedStagingModelWithoutFlatteningItsSourceEvidence() {
        String factPath = "models/dwd/fact_orders.sql";
        String stagePath = "models/stg/stg_orders.sql";
        String factSql = "{{ config(materialized='table') }}\nselect id from {{ ref('stg_orders') }}\n";
        String stageSql = "{{ config(materialized='view', tags=['stg']) }}\nselect id from {{ ref('ods_orders') }}\n";
        String factId = "model." + PROJECT + ".fact_orders";
        var implementation = lifecycle.timeline(TENANT, MODEL).implementation();
        when(implementation.dbtUniqueId()).thenReturn(factId);
        var fact = new ImplementationSnapshot(IMPLEMENTATION, MODEL, PLAN, 1, SOURCE_CHECKSUM, 1, IMPLEMENTATION_CHECKSUM,
            ImplementationMode.DBT_MANAGED, PROJECT, factId, "GENERATED", mapper.createArrayNode(), mapper.createArrayNode(),
            mapper.createObjectNode(), "table");
        var artifacts = List.of(
            pinnedArtifact("SQL", factPath, factSql),
            pinnedArtifact("CONFIG", factPath + "#config", "{\"materialized\":\"table\"}"),
            pinnedArtifact("SCHEMA", factPath + "#schema", "{\"columns\":[{\"name\":\"id\",\"dataType\":\"bigint\"}],\"tests\":[]}"),
            pinnedArtifact("DEPENDENCY", factPath + "#dependency", "[\"model." + PROJECT + ".stg_orders\"]"),
            pinnedArtifact("SQL", stagePath, stageSql),
            pinnedArtifact("CONFIG", stagePath + "#config", "{\"materialized\":\"view\"}"),
            pinnedArtifact("SCHEMA", stagePath + "#schema", "{\"columns\":[],\"tests\":[]}"),
            pinnedArtifact("DEPENDENCY", stagePath + "#dependency", "[\"model." + PROJECT + ".ods_orders\"]")
        );
        when(evidence.findExact(TENANT, MODEL, 1, SOURCE_CHECKSUM, 1, true))
            .thenReturn(Optional.of(new RepresentationEvidence(fact, artifacts, null, null, null, List.of())));
        when(repository.create(any())).thenAnswer(invocation -> {
            NewDraft created = invocation.getArgument(0);
            ObjectNode stored = mapper.valueToTree(created);
            stored.put("state", "DRAFT");
            stored.set("updatedAt", stored.get("createdAt"));
            return mapper.treeToValue(stored, DraftRow.class);
        });

        var created = service.createAuthoring(TENANT, ACTOR, MODEL, request(), seed());

        assertThat(created.baseModelRevision()).isEqualTo(2);
        assertThat(created.state()).isEqualTo(DraftState.DRAFT);
        assertThat(created.sourceBundle().files()).anySatisfy(file -> {
            assertThat(file.path()).isEqualTo(stagePath);
            assertThat(file.content()).isEqualTo(stageSql);
            assertThat(file.checksum()).isEqualTo(ModelPackageChecksum.sha256Text(stageSql));
        });
    }

    private static ArtifactEvidence pinnedArtifact(String type, String path, String content) {
        return new ArtifactEvidence(type, path, ModelPackageChecksum.sha256Text(content),
            "IMPORTED", content, MODEL, 1, SOURCE_CHECKSUM, 1, IMPLEMENTATION_CHECKSUM);
    }

    @Test
    void refusesAlteredSqlInsteadOfCreatingAnEmptyDraft() {
        sourceArtifacts(true, false);
        assertUnavailable();
    }

    @Test
    void refusesUnknownMacroDependenciesInsteadOfDroppingThem() {
        sourceArtifacts(false, true);
        assertUnavailable();
    }

    private void assertUnavailable() {
        assertThatThrownBy(() -> service.createAuthoring(TENANT, ACTOR, MODEL, request(), seed()))
            .isInstanceOfSatisfying(DraftException.class, failure ->
                assertThat(failure.code()).isEqualTo("DBT_DRAFT_SOURCE_BUNDLE_UNAVAILABLE"));
        verify(repository, never()).create(any());
    }

    private void sourceArtifacts(boolean altered, boolean unknownMacro) {
        List<ArtifactEvidence> artifacts = new ArrayList<>();
        artifacts.add(new ArtifactEvidence("SQL", PATH, altered ? "0".repeat(64) : ModelPackageChecksum.sha256Text(SQL),
            "COMPILED", SQL, MODEL, 1, SOURCE_CHECKSUM, 1, IMPLEMENTATION_CHECKSUM));
        artifacts.add(artifact("CONFIG", "{\"materialized\":\"dts_schema_only\",\"enabled\":true}"));
        artifacts.add(artifact("SCHEMA", "{\"columns\":[{\"name\":\"id\",\"dataType\":\"bigint\",\"role\":\"KEY\",\"tests\":[\"not_null\"]}," +
            "{\"name\":\"loaded_at\",\"dataType\":\"timestamp\",\"role\":\"ATTRIBUTE\",\"tests\":[]}],\"tests\":[]}"));
        artifacts.add(artifact("DEPENDENCY", "[\"macro." + PROJECT + ".materialization_dts_schema_only_postgres\"" +
            (unknownMacro ? ",\"macro." + PROJECT + ".unavailable_transform\"" : "") + "]"));
        when(evidence.findExact(TENANT, MODEL, 1, SOURCE_CHECKSUM, 1, true))
            .thenReturn(Optional.of(new RepresentationEvidence(source, artifacts, null, null, null, List.of())));
    }

    private static ArtifactEvidence artifact(String type, String content) {
        return new ArtifactEvidence(type, PATH + "#" + type.toLowerCase(java.util.Locale.ROOT), ModelPackageChecksum.sha256Text(content),
            "COMPILED", content, MODEL, 1, SOURCE_CHECKSUM, 1, IMPLEMENTATION_CHECKSUM);
    }

    private CreateDraftRequest request() {
        return new CreateDraftRequest(PLAN, 2, DRAFT_CHECKSUM, 1, IMPLEMENTATION_CHECKSUM, null, "fork-published-ods");
    }

    private AuthoringSeed seed() {
        ObjectNode snapshot = mapper.createObjectNode();
        snapshot.put("schemaVersion", 1);
        snapshot.set("modelSpec", mapper.createObjectNode().put("name", "ods_fixture"));
        return new AuthoringSeed(snapshot, mapper.createObjectNode(), AuthoringOrigin.UNKNOWN, "d".repeat(64));
    }
}
