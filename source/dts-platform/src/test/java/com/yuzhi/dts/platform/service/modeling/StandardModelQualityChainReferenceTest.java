package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.governance.GovRule;
import com.yuzhi.dts.platform.domain.governance.StdCodeDirectory;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandard;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandardBasisDocument;
import com.yuzhi.dts.platform.repository.governance.GovRuleRepository;
import com.yuzhi.dts.platform.repository.governance.StdCodeDirectoryRepository;
import com.yuzhi.dts.platform.repository.modeling.DataStandardAttachmentRepository;
import com.yuzhi.dts.platform.repository.modeling.DataStandardAttachmentSummaryProjection;
import com.yuzhi.dts.platform.repository.modeling.DataStandardRepository;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardBasisDocumentRepository;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelingGlossaryTermRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelingTemplateRepository;
import com.yuzhi.dts.platform.service.governance.GovernanceReferenceAssetReadPort;
import com.yuzhi.dts.platform.service.modeling.dto.BasisDocumentRefDto;
import com.yuzhi.dts.platform.service.modeling.dto.DocumentReferencedCodeSetDto;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class StandardModelQualityChainReferenceTest {

    @Test
    @SuppressWarnings("unchecked")
    void metadataStandardReferencesIncludesBoundModelSpecsAndLinkedQualityRules() {
        MetadataStandardRepository metadataRepo = mock(MetadataStandardRepository.class);
        ModelingTemplateRepository templateRepo = mock(ModelingTemplateRepository.class);
        ModelingGlossaryTermRepository glossaryRepo = mock(ModelingGlossaryTermRepository.class);
        GovernanceReferenceAssetReadPort govAssets = mock(GovernanceReferenceAssetReadPort.class);
        DataStandardRepository dataStandardRepo = mock(DataStandardRepository.class);
        ModelSpecRepository modelSpecRepo = mock(ModelSpecRepository.class);
        GovRuleRepository govRuleRepo = mock(GovRuleRepository.class);

        when(templateRepo.findAll()).thenReturn(List.of());
        when(govAssets.referenceCodeByCode("GENDER")).thenReturn(
            Optional.of(new GovernanceReferenceAssetReadPort.ReferenceCodeView("GENDER", "GENDER", "性别码表", "基础域"))
        );
        when(govAssets.referenceCodeById("GENDER")).thenReturn(Optional.empty());

        UUID standardId = UUID.randomUUID();
        UUID modelId = UUID.randomUUID();
        UUID ruleId = UUID.randomUUID();

        when(modelSpecRepo.findActiveModelsBindingStandardElement(standardId)).thenReturn(
            List.of(
                new ModelSpecRepository.ModelStandardBindingMatch(
                    modelId,
                    UUID.randomUUID(),
                    "dwd_customer_profile",
                    "DWD",
                    "FACT",
                    "PUBLISHED",
                    "gender_code, cust_gender"
                )
            )
        );

        GovRule rule = new GovRule();
        rule.setId(ruleId);
        rule.setCode("QR_GENDER_CODE");
        rule.setName("客户性别码值合规检查");
        rule.setSourceStandardId(standardId);
        rule.setAutoSyncStandard(true);
        when(govRuleRepo.findBySourceStandardId(standardId)).thenReturn(List.of(rule));

        ModelingAssetReferenceService service = new ModelingAssetReferenceService(
            metadataRepo,
            templateRepo,
            glossaryRepo,
            govAssets,
            dataStandardRepo
        );
        service.setModelSpecRepository(modelSpecRepo);
        service.setGovRuleRepository(govRuleRepo);

        MetadataStandard element = new MetadataStandard();
        element.setId(standardId);
        element.setFieldNameCn("性别代码");
        element.setFieldNameEn("gender_code");
        element.setCodeSet("GENDER");

        Map<String, Object> payload = service.metadataStandardReferences(element);
        assertThat(payload.get("totalReferences")).isEqualTo(3);

        Map<String, Integer> counts = (Map<String, Integer>) payload.get("countsByType");
        assertThat(counts)
            .containsEntry("MODEL_SPEC", 1)
            .containsEntry("QUALITY_RULE", 1)
            .containsEntry("REFERENCE_CODE", 1);

        List<Map<String, Object>> items = (List<Map<String, Object>>) payload.get("items");
        assertThat(items)
            .anySatisfy(item -> {
                assertThat(item.get("type")).isEqualTo("MODEL_SPEC");
                assertThat(item.get("name")).isEqualTo("dwd_customer_profile");
                assertThat(item.get("path")).isEqualTo("/data-modeling/dimensions/workbench?modelSpecId=" + modelId);
                assertThat(String.valueOf(item.get("reason"))).contains("gender_code");
            })
            .anySatisfy(item -> {
                assertThat(item.get("type")).isEqualTo("QUALITY_RULE");
                assertThat(item.get("name")).isEqualTo("客户性别码值合规检查");
                assertThat(item.get("path")).isEqualTo("/governance/rules/catalog/" + ruleId);
                assertThat(String.valueOf(item.get("reason"))).contains("自动同步");
            });
    }

    @Test
    @SuppressWarnings("unchecked")
    void referenceCodeReferencesIncludesBoundModelSpecs() {
        MetadataStandardRepository metadataRepo = mock(MetadataStandardRepository.class);
        ModelingTemplateRepository templateRepo = mock(ModelingTemplateRepository.class);
        ModelingGlossaryTermRepository glossaryRepo = mock(ModelingGlossaryTermRepository.class);
        GovernanceReferenceAssetReadPort govAssets = mock(GovernanceReferenceAssetReadPort.class);
        DataStandardRepository dataStandardRepo = mock(DataStandardRepository.class);
        ModelSpecRepository modelSpecRepo = mock(ModelSpecRepository.class);

        when(metadataRepo.findAll()).thenReturn(List.of());
        when(dataStandardRepo.findAll()).thenReturn(List.of());
        when(templateRepo.findAll()).thenReturn(List.of());

        UUID modelId = UUID.randomUUID();
        when(modelSpecRepo.findActiveModelsBindingReferenceCode(anyCollection())).thenReturn(
            List.of(
                new ModelSpecRepository.ModelStandardBindingMatch(
                    modelId,
                    UUID.randomUUID(),
                    "dim_region",
                    "DWD",
                    "DIMENSION",
                    "DRAFT",
                    "region_code"
                )
            )
        );

        ModelingAssetReferenceService service = new ModelingAssetReferenceService(
            metadataRepo,
            templateRepo,
            glossaryRepo,
            govAssets,
            dataStandardRepo
        );
        service.setModelSpecRepository(modelSpecRepo);

        Map<String, Object> payload = service.referenceCodeReferences("REGION", "STD_REGION", "行政区划码表");
        assertThat(payload.get("totalReferences")).isEqualTo(1);
        List<Map<String, Object>> items = (List<Map<String, Object>>) payload.get("items");
        assertThat(items.get(0))
            .containsEntry("type", "MODEL_SPEC")
            .containsEntry("name", "dim_region")
            .containsEntry("path", "/data-modeling/dimensions/workbench?modelSpecId=" + modelId);
    }

    @Test
    void codeSetBasisDocumentLinkTracksStalenessAndBlocksAttachmentDeletionWith409() {
        MetadataStandardBasisDocumentRepository basisRepo = mock(MetadataStandardBasisDocumentRepository.class);
        DataStandardAttachmentRepository attRepo = mock(DataStandardAttachmentRepository.class);
        MetadataStandardRepository elementRepo = mock(MetadataStandardRepository.class);
        StdCodeDirectoryRepository codeRepo = mock(StdCodeDirectoryRepository.class);

        UUID docStdId = UUID.randomUUID();
        UUID attV1 = UUID.randomUUID();
        UUID attV2 = UUID.randomUUID();

        DataStandardAttachmentSummaryProjection v1 = summary(attV1, docStdId, "STD-DOC-1", "国标编码规范", "v1", "ARCHIVED", null, Instant.parse("2026-12-01T00:00:00Z"));
        DataStandardAttachmentSummaryProjection v2 = summary(attV2, docStdId, "STD-DOC-1", "国标编码规范", "v2", "ACTIVE", attV1, Instant.parse("2026-12-05T00:00:00Z"));

        MetadataStandardBasisDocument link = new MetadataStandardBasisDocument();
        link.setStandardType(MetadataStandardBasisDocument.STANDARD_TYPE_CODE_SET);
        link.setTargetStandardId(MetadataStandardBasisDocument.deterministicCodeSetId("GENDER"));
        link.setTargetStandardKey("GENDER");
        link.setDocumentStandardId(docStdId);
        link.setBasisAttachmentId(attV1);
        link.setBasisVersion("v1");

        StdCodeDirectory dir = new StdCodeDirectory();
        dir.setCodeTypeId("GENDER");
        dir.setCodeTypeCode("GB_GENDER");
        dir.setCodeTypeName("性别代码表");
        dir.setStatus(1);
        dir.setVersion("1.0");

        when(basisRepo.findByStandardTypeAndTargetStandardKeyInOrderByCreatedDateAsc(
            eq(MetadataStandardBasisDocument.STANDARD_TYPE_CODE_SET),
            anyCollection()
        )).thenReturn(List.of(link));
        when(attRepo.findSummaryByStandardIdIn(anyCollection())).thenReturn(List.of(v1, v2));
        when(basisRepo.findByStandardTypeAndBasisAttachmentIdIn(
            eq(MetadataStandardBasisDocument.STANDARD_TYPE_ELEMENT),
            anyCollection()
        )).thenReturn(List.of());
        when(basisRepo.findByStandardTypeAndBasisAttachmentIdIn(
            eq(MetadataStandardBasisDocument.STANDARD_TYPE_CODE_SET),
            anyCollection()
        )).thenReturn(List.of(link));
        when(codeRepo.findAllById(anyCollection())).thenReturn(List.of(dir));

        MetadataStandardBasisDocumentService service = new MetadataStandardBasisDocumentService(
            basisRepo,
            attRepo,
            elementRepo,
            new ObjectMapper()
        );
        service.setCodeDirectoryRepository(codeRepo);

        List<BasisDocumentRefDto> basisDocs = service.resolveBasisDocumentsForCodeSet("GENDER");
        assertThat(basisDocs).hasSize(1);
        assertThat(basisDocs.get(0).isOutdated()).isTrue();
        assertThat(basisDocs.get(0).getBasisVersion()).isEqualTo("v1");
        assertThat(basisDocs.get(0).getCurrentVersion()).isEqualTo("v2");

        Map<UUID, List<DocumentReferencedCodeSetDto>> reverse = service.resolveReferencedCodeSetsForAttachments(
            List.of(v2),
            List.of(v1, v2)
        );
        assertThat(reverse.get(attV2)).hasSize(1);
        assertThat(reverse.get(attV2).get(0).getCodeTypeId()).isEqualTo("GENDER");
        assertThat(reverse.get(attV2).get(0).isOutdated()).isTrue();

        assertThatThrownBy(() -> service.assertAttachmentDeletable(docStdId, attV2))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> {
                ResponseStatusException rse = (ResponseStatusException) ex;
                assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(rse.getReason()).contains("性别代码表(GB_GENDER)");
            });
    }

    private static DataStandardAttachmentSummaryProjection summary(
        UUID id,
        UUID standardId,
        String standardCode,
        String standardName,
        String version,
        String status,
        UUID supersedesId,
        Instant approvedAt
    ) {
        DataStandardAttachmentSummaryProjection proj = mock(DataStandardAttachmentSummaryProjection.class);
        when(proj.getId()).thenReturn(id);
        when(proj.getStandardId()).thenReturn(standardId);
        when(proj.getStandardCode()).thenReturn(standardCode);
        when(proj.getStandardName()).thenReturn(standardName);
        when(proj.getStandardDomain()).thenReturn("数据规范");
        when(proj.getFileName()).thenReturn(standardName + "-" + version + ".pdf");
        when(proj.getVersion()).thenReturn(version);
        when(proj.getApprovalStatus()).thenReturn(status);
        when(proj.getSupersedesAttachmentId()).thenReturn(supersedesId);
        when(proj.getApprovedAt()).thenReturn(approvedAt);
        when(proj.getCreatedDate()).thenReturn(approvedAt);
        return proj;
    }
}
