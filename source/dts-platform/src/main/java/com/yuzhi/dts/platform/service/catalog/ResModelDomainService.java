package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogDomain;
import com.yuzhi.dts.platform.repository.catalog.CatalogDomainRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Resolves the default data domain within the model creation transaction. */
@Service
public class ResModelDomainService {

    private static final String CODE = "OFFSHORE_WIND";
    private final CatalogDomainRepository domains;
    private final CatalogDomainCommandService commands;

    public ResModelDomainService(CatalogDomainRepository domains, CatalogDomainCommandService commands) {
        this.domains = domains;
        this.commands = commands;
    }

    @Transactional
    public UUID resolveDefault() {
        domains.lockDomainCodeWrites();
        return domains.findFirstByCodeIgnoreCase(CODE).orElseGet(() -> {
            CatalogDomain domain = new CatalogDomain();
            domain.setCode(CODE);
            domain.setName("海上风电");
            CatalogDomain created = commands.create(domain);
            domains.flush();
            return created;
        }).getId();
    }
}
