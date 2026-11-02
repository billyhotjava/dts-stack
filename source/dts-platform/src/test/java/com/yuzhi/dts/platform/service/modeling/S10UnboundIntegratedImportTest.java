package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.repository.modeling.DimensionDefinitionRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository.StoredModelSpec;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPlanContract.ApplyPlan;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPayloadCodec;
import com.yuzhi.dts.platform.service.modeling.imports.classifier.ModelConversionClassifier;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.converter.*;
import com.yuzhi.dts.platform.service.modeling.imports.dimension.DimensionDefinitionImportResolver;
import com.yuzhi.dts.platform.service.modeling.imports.preview.*;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.*;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.*;
import com.yuzhi.dts.platform.service.modeling.warehouse.*;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

class S10UnboundIntegratedImportTest {
    private static final String TENANT = "unbound-import-tenant";
    private static final UUID PLAN = UUID.fromString("10000000-0000-0000-0000-000000000184");
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final ModelSpecSnapshotCodec codec = new ModelSpecSnapshotCodec(mapper);

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void previewsAndCreatesAll67DraftsWithoutAnyDomainOrMart(boolean stripDomainMetadata) throws Exception {
        ModelPackage modelPackage = inspect(stripDomainMetadata);
        assertThat(modelPackage.models()).hasSize(67);
        if (stripDomainMetadata) assertThat(modelPackage.models()).allSatisfy(model -> assertThat(model.semantics().domainCode()).isNull());
        else assertThat(modelPackage.models()).allSatisfy(model -> assertThat(model.semantics().domainCode()).isNotBlank());
        var repository = mock(ModelSpecImportPreviewRepository.class);
        var actor = mock(WarehousePlanActorProvider.class);
        when(actor.currentActor()).thenReturn(new WarehousePlanActor("operator", "department"));
        when(repository.findPlan(TENANT, PLAN)).thenReturn(Optional.of(new PlanSnapshot(PLAN, TENANT,
            "unbound_plan", "Unbound import", "Draft import", "PJM", "operator", "department",
            WarehousePlanContract.OnboardingMode.BUSINESS_FIRST, WarehousePlanContract.LifecycleStatus.DESIGNING, 1, 1, 1)));
        var projector = new ModelPackageCanonicalProjector(mapper, codec, new ModelImplementationChecksumCodec(mapper));
        var service = org.springframework.beans.BeanUtils.instantiateClass(ModelSpecImportPreviewService.class.getDeclaredConstructor(
            ModelSpecImportPreviewRepository.class, CatalogDomainResolutionPort.class, SourceReferenceResolver.class,
            WarehousePlanActorProvider.class, WarehousePlanAuthorizationGuard.class, ObjectMapper.class,
            ModelPackageCanonicalProjector.class, DimensionDefinitionImportResolver.class, ModelSpecImportApplyPayloadCodec.class,
            String.class, Clock.class), repository, mock(CatalogDomainResolutionPort.class),
            mock(SourceReferenceResolver.class), actor, mock(WarehousePlanAuthorizationGuard.class), mapper,
            projector, mock(DimensionDefinitionImportResolver.class), new ModelSpecImportApplyPayloadCodec(mapper),
            TENANT, Clock.systemUTC());
        var overrides = modelPackage.models().stream().map(model -> {
            ObjectNode node = mapper.createObjectNode().put("modelUniqueId", model.dbtUniqueId());
            var bindings = node.putArray("standardBindings");
            model.columns().forEach(column -> bindings.addObject().put("fieldName", column.name()).put("securityLevel", "INTERNAL"));
            return mapper.convertValue(node, SemanticOverride.class);
        }).toList();
        var preview = service.preview(new PreviewRequest(mapper.valueToTree(modelPackage), null,
            new PreviewContext(PLAN, Map.of(), Map.of()), List.of(), overrides, List.of()));
        assertThat(preview.summary().blocked()).as("Unmapped optional domain metadata must not block preview").isZero();
        assertThat(preview.items()).hasSize(67).allSatisfy(item -> {
            assertThat(item.action()).as(item.dbtUniqueId() + " " + item.issues()).isEqualTo(Action.CREATE);
            assertThat(item.proposedModelSpec().path("domainId").isNull()).isTrue();
        });
        ArgumentCaptor<PersistedRun> capture = ArgumentCaptor.forClass(PersistedRun.class);
        verify(repository).save(capture.capture(), any());
        ApplyPlan plan = mapper.readValue(capture.getValue().applyPlanJson(), ApplyPlan.class);
        var byId = new HashMap<UUID, ModelSpecView>();
        var modelRepository = mock(ModelSpecRepository.class);
        var reader = new ModelSpecReader(modelRepository, codec);
        var rights = rights(modelRepository);
        when(modelRepository.insertV2(eq(TENANT), eq("operator"), any(), any(), anyString(), anyString()))
            .thenAnswer(invocation -> { ModelSpecView view = invocation.getArgument(3); byId.put(view.id(), view); return 1; });
        when(modelRepository.findRevision(eq(TENANT), any(), anyInt())).thenAnswer(invocation -> {
            var view = byId.get(invocation.getArgument(1));
            if (view == null) return Optional.empty();
            var stored = mock(StoredModelSpec.class);
            when(stored.contractVersion()).thenReturn(ModelSpecContract.CONTRACT_VERSION);
            when(stored.id()).thenReturn(view.id());
            when(stored.planId()).thenReturn(view.planId());
            when(stored.status()).thenReturn(view.status());
            when(stored.revision()).thenReturn(view.revision());
            when(stored.currentSnapshot()).thenReturn(codec.write(view));
            when(stored.revisionChecksum()).thenReturn(view.checksum());
            return Optional.of(stored);
        });
        var application = application(modelRepository, reader, rights);
        for (var candidate : plan.candidates()) {
            var item = preview.items().stream().filter(x -> x.dbtUniqueId().equals(candidate.dbtUniqueId())).findFirst().orElseThrow();
            var command = mapper.treeToValue(item.proposedModelSpec(), CreateModelSpecCommand.class);
            var saved = application.createImported(TENANT, "operator", candidate.targetModelSpecId(), command).modelSpec();
            assertThat(saved.domainId()).isNull();
            assertThat(saved.checksum()).as(candidate.dbtUniqueId()).isEqualTo(candidate.proposedModelSpecChecksum());
            assertThat(candidate.proposedImplementationChecksum()).as(candidate.dbtUniqueId()).hasSize(64);
            assertThat(ModelSpecContract.validateView(saved)).anySatisfy(issue -> {
                assertThat(issue.code()).isEqualTo("MODEL_SPEC_DOMAIN_REQUIRED");
                assertThat(issue.severity()).isEqualTo(IssueSeverity.ERROR);
            });
        }
        assertThat(byId).hasSize(67);
    }

    @Test
    void eligibleIntegratedModelsNeverProduceBlockingProjectionDiagnostics() throws Exception {
        var modelPackage = inspect(false);
        var report = new DbtArchiveInspectionReportProjector().project(modelPackage, new DbtCompatibilityEvaluator().evaluate(modelPackage));
        assertThat(report.summary().blocked()).isZero();
        assertThat(report.diagnostics().stream().filter(diagnostic -> diagnostic.blocksImport()).map(diagnostic -> diagnostic.code()).distinct().toList()).isEmpty();
    }

    @Test
    void createsASourceDraftWithNoDomainThroughTheRealApplicationBoundary() throws Exception {
        var repository = mock(ModelSpecRepository.class);
        var rights = rights(repository);
        when(repository.insertV2(eq(TENANT), eq("operator"), any(), any(), anyString(), anyString())).thenReturn(1);
        var command = sourceCommand();
        var result = application(repository, mock(ModelSpecReader.class), rights)
            .createImported(TENANT, "operator", UUID.randomUUID(), command);
        assertThat(result.modelSpec().domainId()).isNull();
        assertThat(result.modelSpec().status()).isEqualTo(ModelStatus.DRAFT);
    }

    @Test
    void anUnboundDraftNeverBypassesPlanWriteAuthorization() throws Exception {
        var repository = mock(ModelSpecRepository.class);
        var rights = rights(repository);
        when(rights.canMaintain(TENANT, PLAN, "operator")).thenReturn(false);
        var application = application(repository, mock(ModelSpecReader.class), rights);
        var command = sourceCommand();
        assertThatThrownBy(() -> application.createImported(TENANT, "operator", UUID.randomUUID(), command))
            .isInstanceOf(ModelSpecException.class).extracting(error -> ((ModelSpecException) error).code())
            .isEqualTo("MODEL_SPEC_PLAN_FORBIDDEN");
        verify(repository, never()).insertV2(any(), any(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void readsAnUnboundRevisionOnlyInsideAVisiblePlan(boolean visible) throws Exception {
        var repository = mock(ModelSpecRepository.class);
        var reader = mock(ModelSpecReader.class);
        var rights = mock(ModelSpecPlanWriteAccessPort.class);
        when(rights.canReadPlan(PLAN)).thenReturn(visible);
        var id = UUID.randomUUID();
        var ref = new ModelRevisionRef(id, 1);
        var view = codec.toCreatedView(id, sourceCommand(), Instant.now());
        when(reader.revision(TENANT, ref)).thenReturn(view);
        var application = application(repository, reader, rights);
        if (visible) assertThat(application.revision(TENANT, ref)).isEqualTo(view);
        else assertThatThrownBy(() -> application.revision(TENANT, ref)).isInstanceOf(ModelSpecException.class);
    }

    @Test
    void createsAnUnboundSourceDraftThroughTheInteractiveBoundary() throws Exception {
        var repository = mock(ModelSpecRepository.class);
        var rights = rights(repository);
        when(repository.insertV2(eq(TENANT), eq("operator"), any(), any(), anyString(), anyString())).thenReturn(1);
        var saved = application(repository, mock(ModelSpecReader.class), rights).create(TENANT, "operator", sourceCommand()).modelSpec();
        assertThat(saved.domainId()).isNull();
        assertThat(saved.status()).isEqualTo(ModelStatus.DRAFT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SOURCE", "DIMENSION"})
    void anUnboundDraftRemainsEditableInsideItsAuthorizedPlan(String type) throws Exception {
        var model = inspect(false).models().stream().filter(x -> type.equals(x.semantics().modelType())).findFirst().orElseThrow();
        var command = new ModelPackageCanonicalProjector(mapper, codec, new ModelImplementationChecksumCodec(mapper))
            .project(new ModelPackageCanonicalProjector.ProjectRequest(PLAN, null, "pm_analytics_v3", model, true,
                List.of(), List.of(), null, List.of(), null, null, null)).modelSpecCommand();
        var id = UUID.randomUUID();
        var current = codec.toCreatedView(id, command, Instant.now());
        var stored = mock(StoredModelSpec.class);
        var repository = mock(ModelSpecRepository.class);
        var rights = rights(repository);
        when(repository.findCurrent(TENANT, id)).thenReturn(Optional.of(stored));
        when(repository.compareAndSetV2(eq(TENANT), eq("operator"), eq(1), eq(current.checksum()), any(), anyString())).thenReturn(1);
        var reader = mock(ModelSpecReader.class);
        when(reader.read(stored)).thenReturn(current);
        ObjectNode payload = mapper.valueToTree(command);
        var remove = new ArrayList<String>();
        payload.fieldNames().forEachRemaining(field -> { if (!ModelSpecContract.UPDATE_FIELDS.contains(field)) remove.add(field); });
        payload.remove(remove);
        payload.put("name", command.name() + "_edited");
        var update = mapper.treeToValue(payload, UpdateModelSpecCommand.class);
        var saved = application(repository, reader, rights).updateDefinition(TENANT, "operator", id,
            new ModelSpecApplicationService.ExpectedVersion(id, 1, current.checksum()), update);
        assertThat(saved.name()).endsWith("_edited");
        assertThat(saved.domainId()).isNull();
        assertThat(saved.status()).isEqualTo(ModelStatus.DRAFT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"VISIBLE", "HIDDEN", "REPLACE_STORED"})
    void completesAnUnboundDimensionOnReimportWithoutBypassingDefinitionVisibility(String scenario) throws Exception {
        var model = inspect(false).models().stream().filter(x -> "DIMENSION".equals(x.semantics().modelType())).findFirst().orElseThrow();
        var command = new ModelPackageCanonicalProjector(mapper, codec, new ModelImplementationChecksumCodec(mapper))
            .project(new ModelPackageCanonicalProjector.ProjectRequest(PLAN, null, "pm_analytics_v3", model, true,
                List.of(), List.of(), null, List.of(), null, null, null)).modelSpecCommand();
        UUID id = UUID.randomUUID(), domainId = UUID.randomUUID(), definitionId = UUID.randomUUID();
        var reference = new DimensionDefinitionRef(definitionId, 1);
        if (scenario.equals("REPLACE_STORED")) {
            ObjectNode initial = mapper.valueToTree(command);
            initial.set("dimensionDefinitionRef", mapper.valueToTree(new DimensionDefinitionRef(UUID.randomUUID(), 1)));
            command = mapper.treeToValue(initial, CreateModelSpecCommand.class);
        }
        var current = codec.toCreatedView(id, command, Instant.now());
        var stored = mock(StoredModelSpec.class);
        var repository = mock(ModelSpecRepository.class);
        var rights = rights(repository);
        when(repository.findCurrent(TENANT, id)).thenReturn(Optional.of(stored));
        when(repository.lockDomainBinding(TENANT, PLAN, domainId))
            .thenReturn(Optional.of(new ModelSpecRepository.DomainBindingState(domainId, "CONFIRMED")));
        when(repository.compareAndSetV2(eq(TENANT), eq("operator"), eq(1), eq(current.checksum()), any(), anyString())).thenReturn(1);
        var reader = mock(ModelSpecReader.class);
        when(reader.read(stored)).thenReturn(current);
        var domains = mock(CatalogDomainResolutionPort.class);
        when(domains.resolve(domainId)).thenReturn(new CatalogDomainResolutionPort.DomainResolution(domainId,
            CatalogDomainResolutionPort.ResolutionStatus.AVAILABLE, "Project", "PJM", "operator", null));
        var domainWrites = mock(ModelSpecDomainWriteAccessPort.class);
        when(domainWrites.canMaintain(domainId)).thenReturn(true);
        var domainReads = mock(ModelSpecDomainReadAccessPort.class);
        when(domainReads.canRead(domainId)).thenReturn(!scenario.equals("HIDDEN"));
        var definitions = mock(DimensionDefinitionRepository.class);
        var definition = mock(DimensionDefinitionRepository.StoredDimensionDefinition.class);
        when(definition.id()).thenReturn(definitionId);
        when(definition.domainId()).thenReturn(domainId);
        when(definition.revision()).thenReturn(1);
        when(definition.status()).thenReturn(DimensionDefinitionContract.Status.CURRENT);
        when(definition.attributes()).thenReturn(List.of());
        when(definitions.findRevision(TENANT, definitionId, 1)).thenReturn(Optional.of(definition));
        when(definitions.findCurrentForShare(TENANT, definitionId)).thenReturn(Optional.of(definition));
        var application = new ModelSpecApplicationService(repository, definitions, codec, domains, domainWrites,
            domainReads, rights, mock(ModelSpecSourceValidationPort.class), reader, mock(AuditService.class),
            new WarehouseLayerApplicationService(null, null, null), Clock.systemUTC(), UUID::randomUUID);
        ObjectNode payload = mapper.valueToTree(command);
        payload.put("domainId", domainId.toString());
        payload.set("dimensionDefinitionRef", mapper.valueToTree(reference));
        var expectedCommand = mapper.treeToValue(payload, CreateModelSpecCommand.class);
        var remove = new ArrayList<String>();
        payload.fieldNames().forEachRemaining(field -> { if (!ModelSpecContract.UPDATE_FIELDS.contains(field)) remove.add(field); });
        payload.remove(remove);
        var update = mapper.treeToValue(payload, UpdateModelSpecCommand.class);
        var expected = new ModelSpecApplicationService.ExpectedVersion(id, 1, current.checksum());
        if (scenario.equals("VISIBLE")) {
            var saved = application.updateImported(TENANT, "operator", id, expected, update, reference);
            assertThat(saved.domainId()).isEqualTo(domainId);
            assertThat(saved.dimensionDefinitionRef()).isEqualTo(reference);
            assertThat(saved.checksum()).isEqualTo(codec.contentChecksum(expectedCommand));
            assertThat(saved.revision()).isEqualTo(2);
        } else {
            assertThatThrownBy(() -> application.updateImported(TENANT, "operator", id, expected, update, reference))
                .isInstanceOf(ModelSpecException.class).extracting(error -> ((ModelSpecException) error).code())
                .isEqualTo(scenario.equals("HIDDEN") ? "DIMENSION_DEFINITION_NOT_CURRENT" : "MODEL_SPEC_DIMENSION_DEFINITION_IMMUTABLE");
            verify(repository, never()).compareAndSetV2(any(), any(), anyInt(), any(), any(), any());
        }
    }

    private ModelSpecApplicationService application(ModelSpecRepository repository, ModelSpecReader reader,
        ModelSpecPlanWriteAccessPort rights) {
        return new ModelSpecApplicationService(repository, mock(DimensionDefinitionRepository.class), codec,
            mock(CatalogDomainResolutionPort.class), mock(ModelSpecDomainWriteAccessPort.class),
            mock(ModelSpecDomainReadAccessPort.class), rights, mock(ModelSpecSourceValidationPort.class), reader,
            mock(AuditService.class), new WarehouseLayerApplicationService(null, null, null), Clock.systemUTC(), UUID::randomUUID);
    }

    private ModelSpecPlanWriteAccessPort rights(ModelSpecRepository repository) {
        var rights = mock(ModelSpecPlanWriteAccessPort.class);
        when(rights.canReadPlan(TENANT, PLAN)).thenReturn(true);
        when(rights.canReadPlan(PLAN)).thenReturn(true);
        when(rights.canMaintain(TENANT, PLAN, "operator")).thenReturn(true);
        when(repository.lockPlan(TENANT, PLAN)).thenReturn(Optional.of(new ModelSpecRepository.PlanState(PLAN, "DRAFT")));
        return rights;
    }

    private CreateModelSpecCommand sourceCommand() throws Exception {
        var model = inspect(false).models().stream().filter(x -> "SOURCE".equals(x.semantics().modelType())).findFirst().orElseThrow();
        return new ModelPackageCanonicalProjector(mapper, codec, new ModelImplementationChecksumCodec(mapper))
            .project(new ModelPackageCanonicalProjector.ProjectRequest(PLAN, null, "pm_analytics_v3", model, true,
                List.of(), List.of(), null, List.of(), null, null, null)).modelSpecCommand();
    }

    private ModelPackage inspect(boolean stripDomains) throws Exception {
        Path relative = Path.of("worklog/v2.2.3/s10/_tools/datagovernance/legacy-inputs/pjm/models/pjm-dbt-model-20261015-integrated.zip");
        Path file = Files.isRegularFile(relative) ? relative : Path.of("../..").resolve(relative);
        byte[] bytes = Files.readAllBytes(file);
        assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))
            .isEqualTo("5ae55d02b55d558bd6c916c815d2f4742e60bdb4770eb742ee30696b9fb92bf2");
        if (stripDomains) {
            var output = new ByteArrayOutputStream();
            try (var input = new ZipInputStream(new java.io.ByteArrayInputStream(bytes)); var zip = new ZipOutputStream(output)) {
                ZipEntry entry;
                while ((entry = input.getNextEntry()) != null) {
                    byte[] content = input.readAllBytes();
                    if (entry.getName().endsWith("manifest.json")) {
                        var manifest = mapper.readTree(content);
                        removeDomainMetadata(manifest);
                        content = mapper.writeValueAsBytes(manifest);
                    } else if (entry.getName().endsWith(".yml") || entry.getName().endsWith(".yaml")) {
                        content = new String(content, java.nio.charset.StandardCharsets.UTF_8)
                            .replaceAll("(?m)^\\s*domainCode:[^\\n]*\\n", "")
                            .replaceAll("(?m)^\\s*\"domainCode\": [^\\n]*\\n", "")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    }
                    zip.putNextEntry(new ZipEntry(entry.getName())); zip.write(content); zip.closeEntry();
                }
            }
            bytes = output.toByteArray();
        }
        return new DbtModelArchiveInspectService(mapper, new SafeZipExtractor()).inspect(
            new MockMultipartFile("archive", file.getFileName().toString(), "application/zip", bytes));
    }

    private void removeDomainMetadata(com.fasterxml.jackson.databind.JsonNode node) {
        if (node.isObject()) ((ObjectNode) node).remove("domainCode");
        node.forEach(this::removeDomainMetadata);
    }
}
