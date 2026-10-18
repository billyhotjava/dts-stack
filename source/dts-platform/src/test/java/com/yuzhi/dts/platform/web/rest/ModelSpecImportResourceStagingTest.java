package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.ModelPackageFixtures;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyService;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArchiveInspectionContract.DbtCompatibilityView;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArchiveInspectionContract.ImportProjectionCompatibility;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArchiveInspectionContract.InspectionCompatibility;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArchiveInspectionContract.MaterializationCompatibility;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtCompatibilityEvaluator;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPackageStaging;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewContext;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewRequest;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewService;
import com.yuzhi.dts.platform.service.modeling.imports.proof.ModelSpecImportInspectionProofCodec;
import com.yuzhi.dts.platform.service.modeling.imports.proof.ModelSpecImportInspectionProofCodec.IssuedProof;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

/** S106 F4-T01: inspect stages the package; preview resolves the staged copy and still verifies the proof. */
@ExtendWith(MockitoExtension.class)
class ModelSpecImportResourceStagingTest {

    @Mock
    private ModelSpecImportPreviewService service;

    @Mock
    private ModelSpecImportPreviewRequestParser requestParser;

    @Mock
    private ModelSpecImportPreviewAudit audit;

    @Mock
    private ModelSpecImportPreviewAdmissionGate admissionGate;

    @Mock
    private ModelSpecImportPreviewAdmissionGate.Admission admission;

    @Mock
    private ModelSpecImportApplyService applyService;

    @Mock
    private DbtModelArchiveInspectService archiveInspectService;

    @Mock
    private ModelSpecImportInspectionProofCodec inspectionProofCodec;

    @Mock
    private DbtCompatibilityEvaluator compatibilityEvaluator;

    @Mock
    private ModelSpecImportPackageStaging staging;

    @Mock
    private HttpServletRequest httpRequest;

    @Test
    void inspectStagesThePackageUntilTheProofExpires() {
        var modelPackage = ModelPackageFixtures.validPackage();
        var archive = new MockMultipartFile("archive", "dbt.zip", "application/zip", new byte[] { 1, 2 });
        Instant expiresAt = Instant.parse("2026-10-18T08:30:00Z");
        UUID stagedPackageId = UUID.randomUUID();
        when(admissionGate.enter()).thenReturn(admission);
        when(archiveInspectService.inspect(archive)).thenReturn(modelPackage);
        when(compatibilityEvaluator.evaluate(modelPackage)).thenReturn(importable(modelPackage));
        when(inspectionProofCodec.issue(modelPackage)).thenReturn(new IssuedProof("proof", expiresAt));
        when(staging.stage(modelPackage, expiresAt)).thenReturn(stagedPackageId);

        var inspected = resource().inspectArchive(archive).getData();

        assertThat(inspected.stagedPackageId()).isEqualTo(stagedPackageId);
        assertThat(inspected.modelPackage().packageChecksum()).isEqualTo(modelPackage.packageChecksum());
        assertThat(inspected.modelPackage().models()).allSatisfy(model -> {
            if (model.sql() != null) {
                assertThat(model.sql().rawSql()).isNull();
                assertThat(model.sql().compiledSql()).isNull();
                assertThat(model.sql().effectiveSql()).isNull();
            }
            assertThat(model.config()).isEmpty();
        });
        assertThat(inspected.modelPackage().models()).extracting("dbtUniqueId").containsExactlyElementsOf(
            modelPackage.models().stream().map(model -> model.dbtUniqueId()).toList()
        );
    }

    @Test
    void inspectStillSucceedsWithoutAStagedIdWhenStagingFails() {
        var modelPackage = ModelPackageFixtures.validPackage();
        var archive = new MockMultipartFile("archive", "dbt.zip", "application/zip", new byte[] { 1, 2 });
        Instant expiresAt = Instant.parse("2026-10-18T08:30:00Z");
        when(admissionGate.enter()).thenReturn(admission);
        when(archiveInspectService.inspect(archive)).thenReturn(modelPackage);
        when(compatibilityEvaluator.evaluate(modelPackage)).thenReturn(importable(modelPackage));
        when(inspectionProofCodec.issue(modelPackage)).thenReturn(new IssuedProof("proof", expiresAt));
        when(staging.stage(modelPackage, expiresAt)).thenThrow(new IllegalStateException("staging table missing"));

        var inspected = resource().inspectArchive(archive).getData();

        assertThat(inspected.stagedPackageId()).isNull();
        assertThat(inspected.inspectionProof()).isEqualTo("proof");
        // Without a staged copy the browser must echo the full package, so it is returned unchanged.
        assertThat(inspected.modelPackage()).isEqualTo(modelPackage);
    }

    @Test
    void previewResolvesTheStagedPackageAndVerifiesTheProofAgainstIt() {
        UUID stagedPackageId = UUID.randomUUID();
        JsonNode stagedPackage = new ObjectMapper().valueToTree(ModelPackageFixtures.validPackage());
        PreviewRequest parsed = new PreviewRequest(
            null,
            "proof",
            new PreviewContext(UUID.randomUUID(), Map.of(), Map.of()),
            List.of("model.demo.fact"),
            List.of(),
            List.of(),
            stagedPackageId
        );
        when(admissionGate.enter()).thenReturn(admission);
        when(requestParser.parse(httpRequest)).thenReturn(parsed);
        when(staging.load(stagedPackageId)).thenReturn(stagedPackage);

        resource().preview(httpRequest);

        verify(inspectionProofCodec).verify("proof", stagedPackage);
        ArgumentCaptor<PreviewRequest> previewed = ArgumentCaptor.forClass(PreviewRequest.class);
        verify(service).preview(previewed.capture());
        assertThat(previewed.getValue().modelPackage()).isSameAs(stagedPackage);
        assertThat(previewed.getValue().stagedPackageId()).isEqualTo(stagedPackageId);
        assertThat(previewed.getValue().selectedUniqueIds()).containsExactly("model.demo.fact");
    }

    @Test
    void previewRejectsAReferenceThatAlsoCarriesAPackage() {
        PreviewRequest parsed = new PreviewRequest(
            new ObjectMapper().createObjectNode(),
            "proof",
            new PreviewContext(UUID.randomUUID(), Map.of(), Map.of()),
            List.of(),
            List.of(),
            List.of(),
            UUID.randomUUID()
        );
        when(admissionGate.enter()).thenReturn(admission);
        when(requestParser.parse(httpRequest)).thenReturn(parsed);

        Throwable failure = catchThrowable(() -> resource().preview(httpRequest));

        assertThat(failure).isInstanceOfSatisfying(ModelSpecImportPreviewException.class, error ->
            assertThat(error.code()).isEqualTo("MODEL_IMPORT_REQUEST_INVALID")
        );
        verify(staging, never()).load(any());
        verify(service, never()).preview(any());
    }

    private ModelSpecImportResource resource() {
        ModelSpecImportResource resource = new ModelSpecImportResource(
            service,
            requestParser,
            audit,
            admissionGate,
            applyService,
            archiveInspectService,
            inspectionProofCodec,
            compatibilityEvaluator
        );
        resource.setPackageStaging(staging);
        return resource;
    }

    private static DbtCompatibilityView importable(com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage modelPackage) {
        return new DbtCompatibilityView(
            InspectionCompatibility.SUPPORTED,
            ImportProjectionCompatibility.IMPORTABLE,
            MaterializationCompatibility.NOT_CERTIFIED,
            null,
            modelPackage.dbt().manifestVersion(),
            modelPackage.dbt().adapterType(),
            null,
            null,
            List.of()
        );
    }
}
