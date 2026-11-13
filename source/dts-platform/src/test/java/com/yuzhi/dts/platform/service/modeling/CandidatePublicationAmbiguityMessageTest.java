package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationEvidenceRepository;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationEvidenceRepository.PublicationEntryEvidence;
import com.yuzhi.dts.platform.service.catalog.CatalogPublicationPolicyAdapter;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CandidatePublicationAmbiguityMessageTest {
    @Test
    void reportsThePhysicalTableAndBothAssetIdsWithoutEvaluatingPermissions() {
        UUID sourceId = UUID.fromString("a0000000-0000-0000-0000-000000000001");
        UUID boundId = UUID.fromString("10000000-0000-0000-0000-000000000001");
        UUID legacyId = UUID.fromString("10000000-0000-0000-0000-000000000002");
        CandidateView candidate = mock(CandidateView.class);
        when(candidate.id()).thenReturn(UUID.fromString("20000000-0000-0000-0000-000000000001"));
        PublicationEntryEvidence physical = mock(PublicationEntryEvidence.class);
        when(physical.modelSpecId()).thenReturn(UUID.fromString("30000000-0000-0000-0000-000000000001"));
        when(physical.schemaName()).thenReturn("public");
        when(physical.identifier()).thenReturn("dim_completion_status_v2");
        var evidence = mock(CandidatePublicationEvidenceRepository.class);
        when(evidence.requireCurrent(candidate, false)).thenReturn(List.of(physical));
        var targets = mock(ModelExecutionTargetCatalogResolver.class);
        when(targets.resolve(candidate)).thenReturn(new ModelExecutionTargetCatalogResolver.ResolvedCatalogTarget("postgres-primary", sourceId, "postgres"));
        CatalogDataset bound = new CatalogDataset(); bound.setId(boundId); bound.setSourceId(sourceId);
        CatalogDataset legacy = new CatalogDataset(); legacy.setId(legacyId); legacy.setEnabled(false); legacy.setLifecycleStatus("ARCHIVED");
        var catalogs = mock(CatalogDatasetRepository.class);
        when(catalogs.findByHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase("public", "dim_completion_status_v2"))
            .thenReturn(List.of(bound, legacy));
        var access = mock(com.yuzhi.dts.platform.service.security.AccessChecker.class);
        var service = new CandidatePublicationAdmissionService(evidence, new CatalogPublicationPolicyAdapter(catalogs, access), targets);
        assertThatThrownBy(() -> service.requireAllowed(candidate))
            .isInstanceOf(ModelReleaseCandidateException.class)
            .hasMessageContaining("目录资产", "public.dim_completion_status_v2", boundId.toString(), legacyId.toString())
            .satisfies(failure -> {
                var rejected = (ModelReleaseCandidateException) failure;
                assertThat(rejected.code()).isEqualTo("MODEL_RELEASE_CATALOG_LOCATOR_AMBIGUOUS");
                assertThat(rejected.kind()).isEqualTo(ModelReleaseCandidateException.Kind.CONFLICT);
                assertThat(((Map<?, ?>) rejected.details()).get("matchingAssetIds")).isEqualTo(List.of(boundId, legacyId));
            });
        verifyNoInteractions(access);
    }
}
