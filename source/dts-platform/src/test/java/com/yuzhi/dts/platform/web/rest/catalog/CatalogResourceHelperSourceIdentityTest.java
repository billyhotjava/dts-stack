package com.yuzhi.dts.platform.web.rest.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.CatalogFeatureProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class CatalogResourceHelperSourceIdentityTest {
    private static final UUID SOURCE = UUID.fromString("a0000000-0000-0000-0000-000000000001");

    @Test
    void singleSourceMaintenancePreservesAnExistingPhysicalSource() {
        CatalogDataset dataset = dataset();
        dataset.setSourceId(SOURCE);
        helper(false).applySourcePolicy(dataset);
        assertThat(dataset.getSourceId()).isEqualTo(SOURCE);
    }

    @Test
    void singleSourceCreationBindsTheConfiguredDefaultSource() {
        CatalogDataset dataset = dataset();
        helper(false).applySourcePolicy(dataset);
        assertThat(dataset.getSourceId()).isEqualTo(SOURCE);
    }

    @Test
    void existingSourceIsNotReassignedWhenTheDefaultConnectionChanges() {
        CatalogDataset dataset = dataset();
        UUID original = UUID.fromString("b0000000-0000-0000-0000-000000000001");
        dataset.setSourceId(original);
        helper(false).applySourcePolicy(dataset);
        assertThat(dataset.getSourceId()).isEqualTo(original);
    }

    @Test
    void multiSourceMaintenanceKeepsTheExplicitSource() {
        CatalogDataset dataset = dataset();
        dataset.setSourceId(SOURCE);
        helper(true).applySourcePolicy(dataset);
        assertThat(dataset.getSourceId()).isEqualTo(SOURCE);
    }

    @Test
    void singleSourceModeStillRejectsAnotherSourceType() {
        CatalogDataset dataset = dataset();
        dataset.setType("TRINO");
        assertThatThrownBy(() -> helper(false).applySourcePolicy(dataset))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(failure -> assertThat(((ResponseStatusException) failure).getStatusCode().value()).isEqualTo(403));
    }

    private CatalogResourceHelper helper(boolean multiSource) {
        CatalogFeatureProperties features = new CatalogFeatureProperties();
        features.setDefaultSourceType("POSTGRESQL");
        features.setMultiSourceEnabled(multiSource);
        InfraDataSource source = new InfraDataSource();
        source.setId(SOURCE);
        InfraDataSourceRepository sources = mock(InfraDataSourceRepository.class);
        when(sources.findFirstByTypeIgnoreCaseAndStatusIgnoreCase("POSTGRESQL", "ACTIVE"))
            .thenReturn(Optional.of(source));
        return new CatalogResourceHelper(null, null, null, null, null, sources, features, null);
    }

    private CatalogDataset dataset() {
        CatalogDataset dataset = new CatalogDataset();
        dataset.setType("POSTGRESQL");
        dataset.setHiveDatabase("public");
        dataset.setHiveTable("dim_completion_status_v2");
        return dataset;
    }
}
