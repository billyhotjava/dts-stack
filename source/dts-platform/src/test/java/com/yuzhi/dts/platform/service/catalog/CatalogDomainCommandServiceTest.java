package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.catalog.CatalogDomain;
import com.yuzhi.dts.platform.domain.catalog.CatalogDomainAccessPolicy;
import com.yuzhi.dts.platform.domain.catalog.CatalogDomainLifecycleStatus;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDomainRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.server.ResponseStatusException;

class CatalogDomainCommandServiceTest {

    private final CatalogDomainRepository domainRepository = mock(CatalogDomainRepository.class);
    private final CatalogDatasetRepository datasetRepository = mock(CatalogDatasetRepository.class);
    private final AuditService auditService = mock(AuditService.class);
    private final CatalogDomainVisibilityService visibilityService = mock(CatalogDomainVisibilityService.class);
    private final ArchitectureDictionaryWriteGuard writeGuard = mock(ArchitectureDictionaryWriteGuard.class);
    private final CatalogDomainCommandService service = new CatalogDomainCommandService(
        domainRepository,
        datasetRepository,
        auditService,
        visibilityService,
        writeGuard
    );

    @BeforeEach
    void setUp() {
        when(domainRepository.save(any(CatalogDomain.class))).thenAnswer(invocation -> {
            CatalogDomain domain = invocation.getArgument(0);
            if (domain.getId() == null) {
                domain.setId(UUID.randomUUID());
            }
            return domain;
        });
    }

    @Test
    void createOwnsDefaultsPersistenceAndStrictAudit() {
        CatalogDomain request = new CatalogDomain();
        request.setName("研发项目");
        request.setCode("  rd_project  ");

        CatalogDomain saved = service.create(request);

        assertThat(saved.getLifecycleStatus()).isEqualTo(CatalogDomainLifecycleStatus.ACTIVE);
        assertThat(saved.getAccessPolicy()).isEqualTo(CatalogDomainAccessPolicy.PUBLIC);
        assertThat(saved.getCode()).isEqualTo("rd_project");
        verify(writeGuard).requireWriteAccess();
        verify(domainRepository).save(request);
        verify(auditService).auditActionStrict(
            eq("CATALOG_DOMAIN_CREATE"),
            eq(AuditStage.SUCCESS),
            eq(saved.getId().toString()),
            eq(null)
        );
    }

    @Test
    void updateDeleteAndMoveUseOneGuardAndStrictDomainActions() {
        UUID id = UUID.randomUUID();
        CatalogDomain existing = domain(id, CatalogDomainAccessPolicy.PUBLIC);
        CatalogDomain patch = domain(null, CatalogDomainAccessPolicy.PUBLIC);
        when(domainRepository.findById(id)).thenReturn(Optional.of(existing));

        service.update(id, patch, false);
        service.move(id, null);
        when(domainRepository.findByIdForDeletion(id)).thenReturn(Optional.of(existing));
        service.delete(id);

        verify(writeGuard, times(3)).requireWriteAccess();
        verify(auditService).auditActionStrict("CATALOG_DOMAIN_UPDATE", AuditStage.SUCCESS, id.toString(), null);
        verify(auditService).auditActionStrict("CATALOG_DOMAIN_MOVE", AuditStage.SUCCESS, id.toString(), null);
        verify(auditService).auditActionStrict("CATALOG_DOMAIN_DELETE", AuditStage.SUCCESS, id.toString(), null);
    }

    @Test
    void fillsMissingCodeOnTheOriginalDomain() {
        UUID id = UUID.randomUUID();
        CatalogDomain existing = domain(id, CatalogDomainAccessPolicy.PUBLIC);
        existing.setCode(null);
        CatalogDomain patch = domain(null, CatalogDomainAccessPolicy.PUBLIC);
        patch.setCode("  EQP  ");
        when(domainRepository.findById(id)).thenReturn(Optional.of(existing));

        CatalogDomain saved = service.update(id, patch, true);

        assertThat(saved.getId()).isEqualTo(id);
        assertThat(saved.getCode()).isEqualTo("EQP");
        verify(domainRepository).save(existing);
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void onlyClearsTheExistingParentIfVisibleDuringCodeFill(boolean parentVisible) {
        UUID id = UUID.randomUUID();
        CatalogDomain parent = domain(UUID.randomUUID(), CatalogDomainAccessPolicy.RESTRICTED);
        CatalogDomain existing = domain(id, CatalogDomainAccessPolicy.PUBLIC);
        existing.setCode(null);
        existing.setParent(parent);
        when(domainRepository.findById(id)).thenReturn(Optional.of(existing));
        when(visibilityService.findVisibleById(parent.getId())).thenReturn(parentVisible ? Optional.of(parent) : Optional.empty());

        CatalogDomain saved = service.update(id, domain(null, CatalogDomainAccessPolicy.PUBLIC), true);

        assertThat(saved.getParent()).isSameAs(parentVisible ? null : parent);
    }

    @Test
    void rejectsAnExistingCodeWithoutWritingTheDomain() {
        UUID id = UUID.randomUUID();
        CatalogDomain existing = domain(id, CatalogDomainAccessPolicy.PUBLIC);
        existing.setCode(null);
        CatalogDomain patch = domain(null, CatalogDomainAccessPolicy.PUBLIC);
        patch.setCode("  eqp  ");
        when(domainRepository.findById(id)).thenReturn(Optional.of(existing));
        when(domainRepository.findIdsByNormalizedCode("eqp")).thenReturn(List.of(UUID.randomUUID()));

        assertThatThrownBy(() -> service.update(id, patch, true))
            .isInstanceOfSatisfying(ErrorResponseException.class, exception -> {
                assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(exception.getBody().getProperties()).containsEntry("code", "CATALOG_DOMAIN_CODE_CONFLICT");
            });
        assertThat(existing.getCode()).isNull();
        verify(domainRepository, never()).save(any());
    }

    @Test
    void rejectsAStaleFillWithoutOverwritingTheFirstCode() {
        UUID id = UUID.randomUUID();
        CatalogDomain existing = domain(id, CatalogDomainAccessPolicy.PUBLIC);
        CatalogDomain patch = domain(null, CatalogDomainAccessPolicy.PUBLIC);
        patch.setCode("different_code");
        when(domainRepository.findById(id)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.update(id, patch, true))
            .isInstanceOfSatisfying(ErrorResponseException.class, exception -> {
                assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(exception.getBody().getProperties()).containsEntry("code", "CATALOG_DOMAIN_CODE_ALREADY_SET");
            });
        assertThat(existing.getCode()).isEqualTo("rd_project");
        verify(domainRepository, never()).save(any());
    }

    @Test
    void deleteRejectsDomainWithChildrenWithoutDeleteOrSuccessAudit() {
        UUID id = UUID.randomUUID();
        CatalogDomain existing = domain(id, CatalogDomainAccessPolicy.PUBLIC);
        when(domainRepository.findByIdForDeletion(id)).thenReturn(Optional.of(existing));
        when(domainRepository.existsByParentId(id)).thenReturn(true);

        assertThatThrownBy(() -> service.delete(id))
            .isInstanceOfSatisfying(ResponseStatusException.class, exception -> {
                assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(exception.getReason()).isEqualTo("Catalog domain has child domains and cannot be deleted");
            });

        verify(writeGuard).requireWriteAccess();
        verify(domainRepository, never()).deleteById(id);
        verify(auditService, never()).auditActionStrict("CATALOG_DOMAIN_DELETE", AuditStage.SUCCESS, id.toString(), null);
    }

    @Test
    void guardDenialStopsPersistenceBeforeAnyMutation() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "denied"))
            .when(writeGuard)
            .requireWriteAccess();

        assertThatThrownBy(() -> service.create(domain(null, CatalogDomainAccessPolicy.PUBLIC)))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("403 FORBIDDEN");

        verify(domainRepository, never()).save(any());
        verify(auditService, never()).auditActionStrict(any(), any(), any(), any());
    }

    @Test
    void restrictedDomainStillRequiresExistingObjectPermissionEvidence() {
        CatalogDomain restricted = domain(null, CatalogDomainAccessPolicy.RESTRICTED);
        when(visibilityService.canMaintain(any(CatalogDomain.class))).thenReturn(false);

        assertThatThrownBy(() -> service.create(restricted))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("403 FORBIDDEN");

        verify(auditService, never()).auditActionStrict(any(), any(), any(), any());
    }

    private static CatalogDomain domain(UUID id, CatalogDomainAccessPolicy accessPolicy) {
        CatalogDomain domain = new CatalogDomain();
        domain.setId(id);
        domain.setName("研发项目");
        domain.setCode("rd_project");
        domain.setLifecycleStatus(CatalogDomainLifecycleStatus.ACTIVE);
        domain.setAccessPolicy(accessPolicy);
        return domain;
    }
}
