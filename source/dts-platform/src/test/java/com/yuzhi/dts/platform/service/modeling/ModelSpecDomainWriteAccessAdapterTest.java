package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.lenient;

import com.yuzhi.dts.platform.service.catalog.CatalogDomainAccessReadPort;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ModelSpecDomainWriteAccessAdapterTest {

    @Mock
    private CatalogDomainAccessReadPort domains;

    @Test
    void modelReferenceRequiresDomainVisibilityInsteadOfDomainMaintenance() {
        UUID id = UUID.randomUUID();
        UUID missing = UUID.randomUUID();
        lenient().when(domains.canRead(id)).thenReturn(true);
        lenient().when(domains.resolve(id)).thenReturn(new CatalogDomainAccessReadPort.DomainSnapshot(
            id, CatalogDomainAccessReadPort.DomainStatus.AVAILABLE, "Current", "CURRENT", null, null));
        lenient().when(domains.resolve(missing)).thenReturn(CatalogDomainAccessReadPort.DomainSnapshot.redacted(
            missing, CatalogDomainAccessReadPort.DomainStatus.MISSING));

        ModelSpecDomainWriteAccessAdapter adapter = new ModelSpecDomainWriteAccessAdapter(domains);

        assertThat(adapter.canMaintain(id)).isTrue();
        assertThat(adapter.canMaintain(missing)).isFalse();
    }

    @Test
    void aVisibleArchivedDomainCannotBeUsedForANewModelOrDimension() {
        UUID id = UUID.randomUUID();
        lenient().when(domains.canRead(id)).thenReturn(true);
        lenient().when(domains.resolve(id)).thenReturn(new CatalogDomainAccessReadPort.DomainSnapshot(
            id, CatalogDomainAccessReadPort.DomainStatus.ARCHIVED, "Legacy", "LEGACY", null, null));

        assertThat(new ModelSpecDomainWriteAccessAdapter(domains).canMaintain(id)).isFalse();
        assertThat(new ModelSpecDomainReadAccessAdapter(domains).canRead(id)).isTrue();
    }

    @Test
    void delegatesReadChecksOnlyForPersistedDomains() {
        UUID id = UUID.randomUUID();
        when(domains.canRead(id)).thenReturn(true);

        ModelSpecDomainReadAccessAdapter adapter = new ModelSpecDomainReadAccessAdapter(domains);

        assertThat(adapter.canRead(id)).isTrue();
        assertThat(adapter.canRead(UUID.randomUUID())).isFalse();
    }

    @Test
    void suppliesOnlyPersistedVisibleDomainIdsForRepositoryFiltering() {
        UUID id = UUID.randomUUID();
        when(domains.visibleDomainIds()).thenReturn(Set.of(id));

        ModelSpecDomainReadAccessAdapter adapter = new ModelSpecDomainReadAccessAdapter(domains);

        assertThat(adapter.visibleDomainIds()).containsExactly(id);
    }
}
