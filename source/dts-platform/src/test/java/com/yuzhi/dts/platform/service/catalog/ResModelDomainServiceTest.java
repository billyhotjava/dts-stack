package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.catalog.CatalogDomain;
import com.yuzhi.dts.platform.repository.catalog.CatalogDomainRepository;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ResModelDomainServiceTest {

    private final CatalogDomainRepository domains = mock(CatalogDomainRepository.class);
    private final CatalogDomainCommandService commands = mock(CatalogDomainCommandService.class);
    private final ResModelDomainService service = new ResModelDomainService(domains, commands);

    @Test
    void firstSaveCreatesWindDomainThroughTheCatalogWriteGuard() {
        UUID id = UUID.randomUUID();
        when(commands.create(any())).thenAnswer(call -> {
            CatalogDomain domain = call.getArgument(0);
            assertThat(domain.getName()).isEqualTo("海上风电");
            assertThat(domain.getCode()).isEqualTo("OFFSHORE_WIND");
            domain.setId(id);
            return domain;
        });
        assertThat(service.resolveDefault()).isEqualTo(id);
        verify(domains).flush();
    }

    @Test
    void existingDefaultIsReusedWithoutDictionaryWrite() {
        CatalogDomain domain = new CatalogDomain();
        domain.setId(UUID.randomUUID());
        when(domains.findFirstByCodeIgnoreCase("OFFSHORE_WIND")).thenReturn(Optional.of(domain));
        assertThat(service.resolveDefault()).isEqualTo(domain.getId());
        verifyNoInteractions(commands);
    }
}
