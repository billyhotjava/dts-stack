package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.platform.domain.catalog.*;
import com.yuzhi.dts.platform.repository.catalog.*;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

class CatalogGovernanceOwnershipWriteTest {
    private final OpenMetadataAssetCacheRepository assets=mock(OpenMetadataAssetCacheRepository.class);
    private final CatalogDatasetRepository datasets=mock(CatalogDatasetRepository.class);
    private final CatalogAssetExtensionRepository extensions=mock(CatalogAssetExtensionRepository.class);
    private final CatalogAssetMappingRepository mappings=mock(CatalogAssetMappingRepository.class);
    private CatalogAssetPortalService service;
    private final UUID id=UUID.randomUUID();
    @BeforeEach void setup() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("tester","unused",List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        service=new CatalogAssetPortalService(assets,mock(OpenMetadataColumnCacheRepository.class),mock(OpenMetadataLineageCacheRepository.class),extensions,mappings,datasets,
            mock(CatalogDomainRepository.class),mock(CatalogTableSchemaRepository.class),mock(CatalogColumnSchemaRepository.class),mock(AccessChecker.class),
            mock(CatalogClassificationService.class),mock(CatalogAssetTagService.class),mock(CatalogAssetRegistrationService.class));
        var gateway=mock(AdminDirectoryGateway.class);
        var first=new AdminDirectoryGateway.OrgNode();first.setId(1152L);first.setName("信息化");
        var second=new AdminDirectoryGateway.OrgNode();second.setId(1153L);second.setName("财务部");
        when(gateway.fetchOrgTree()).thenReturn(List.of(first,second));
        when(gateway.resolveUserByPrincipalKey("gaoxin")).thenReturn(Optional.of(new AdminDirectoryGateway.UserSummary("gaoxin-id","gaoxin","高馨","1152","信息化")));
        ReflectionTestUtils.setField(service,"ownerDirectory",new CatalogOwnerDirectory(gateway));
    }
    @AfterEach void cleanup() { SecurityContextHolder.clearContext(); }
    @Test void legacySaveRejectsAMismatchedPairBeforePersistingAnyGovernanceFields() {
        when(assets.findById(id)).thenReturn(Optional.empty());
        var dataset=new CatalogDataset();dataset.setId(id);dataset.setOwner("gaoxin");dataset.setOwnerDept("1152");
        when(datasets.findById(id)).thenReturn(Optional.of(dataset));
        assertThatThrownBy(() -> service.updateGovernance(id,update("gaoxin","1153"),null))
            .isInstanceOfSatisfying(ResponseStatusException.class,e -> assertThat(e.getStatusCode().value()).isEqualTo(422));
        verify(datasets,never()).save(any());
        assertThat(dataset.getOwnerDept()).isEqualTo("1152");
    }
    @Test void metadataExtensionSaveUsesTheSameValidation() {
        var asset=new OpenMetadataAssetCache();asset.setId(id);asset.setFqn("test.public.asset");asset.setOwnerName("gaoxin");
        when(assets.findById(id)).thenReturn(Optional.of(asset));
        when(extensions.findFirstByOmAsset(asset)).thenReturn(Optional.empty());
        when(mappings.findFirstByFqnIgnoreCase(asset.getFqn())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.updateGovernance(id,update("gaoxin","1153"),null))
            .isInstanceOfSatisfying(ResponseStatusException.class,e -> assertThat(e.getStatusCode().value()).isEqualTo(422));
        verify(extensions,never()).save(any());
    }
    @Test void newServiceOwnerAssignmentsAreRejectedOnLegacyAssets() {
        when(assets.findById(id)).thenReturn(Optional.empty());
        var dataset=new CatalogDataset();dataset.setId(id);dataset.setOwner("gaoxin");dataset.setOwnerDept("1152");
        when(datasets.findById(id)).thenReturn(Optional.of(dataset));
        assertThatThrownBy(() -> service.updateGovernance(id,update("service:dts-platform-quality","1152"),null))
            .isInstanceOfSatisfying(ResponseStatusException.class,e -> assertThat(e.getStatusCode().value()).isEqualTo(422));
        verify(datasets,never()).save(any());
    }
    private static CatalogAssetPortalService.GovernanceUpdate update(String owner,String dept) {
        return new CatalogAssetPortalService.GovernanceUpdate(null,null,null,dept,owner,null,null,null);
    }
}
