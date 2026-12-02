package com.yuzhi.dts.platform.web.rest.catalog;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;

import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.repository.catalog.CatalogColumnSchemaRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetGrantRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetSecurityMappingRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class CatalogDatasetGrantRelaxedTest {
    @Mock private CatalogDatasetRepository datasetRepo;
    @Mock private CatalogDatasetSecurityMappingRepository mappingRepo;
    @Mock private CatalogTableSchemaRepository tableRepo;
    @Mock private CatalogColumnSchemaRepository columnRepo;
    @Mock private CatalogDatasetGrantRepository grantRepo;
    @Mock private AuditService audit;
    @Mock private AccessChecker accessChecker;
    @Mock private CatalogResourceHelper helper;
    @Spy private GovernanceProperties properties = new GovernanceProperties();
    @InjectMocks private CatalogSecurityResource resource;

    @Test
    void defaultGovernanceModeIsStrict() {
        org.assertj.core.api.Assertions.assertThat(new GovernanceProperties().isRelaxed()).isFalse();
    }

    @Test
    void relaxedModeCannotCreateCatalogShareGrants() {
        properties.setRelaxed(true);
        assertThatThrownBy(() -> resource.createDatasetGrant(UUID.randomUUID(), null))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("暂未开放");
        verifyNoInteractions(datasetRepo, grantRepo);
    }
}
