package com.yuzhi.dts.platform.web.rest.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.CatalogFeatureProperties;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogMetadataStaging;
import com.yuzhi.dts.platform.repository.catalog.CatalogClassificationMappingRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogColumnSchemaRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMaskingRuleRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMetadataStagingRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.repository.governance.GovIndicatorDefinitionRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.CatalogDbtLineageService;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationEditService;
import com.yuzhi.dts.platform.service.catalog.CatalogDomainVisibilityService;
import com.yuzhi.dts.platform.service.catalog.CatalogLifecycleControlService;
import com.yuzhi.dts.platform.service.catalog.CatalogMetadataService;
import com.yuzhi.dts.platform.service.catalog.MetadataStagingApprovalService;
import com.yuzhi.dts.platform.service.openmetadata.OpenMetadataService;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.OrganizationVisibilityService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

class CatalogDatasetCreateApprovalGateTest {

    private CatalogDatasetRepository datasetRepo;
    private CatalogMetadataStagingRepository stagingRepo;
    private AuditService auditService;
    private CatalogResourceHelper helper;
    private AccessChecker accessChecker;
    private CatalogLifecycleControlService lifecycleControlService;
    private GovernanceProperties governanceProperties;
    private MetadataStagingApprovalService stagingApprovalService;
    private CatalogDatasetResource resource;

    @BeforeEach
    void setUp() {
        datasetRepo = mock(CatalogDatasetRepository.class);
        stagingRepo = mock(CatalogMetadataStagingRepository.class);
        auditService = mock(AuditService.class);
        helper = mock(CatalogResourceHelper.class);
        accessChecker = mock(AccessChecker.class);
        lifecycleControlService = mock(CatalogLifecycleControlService.class);
        governanceProperties = new GovernanceProperties();
        governanceProperties.setRelaxed(false);

        when(datasetRepo.save(any())).thenAnswer(inv -> {
            CatalogDataset ds = inv.getArgument(0);
            if (ds.getId() == null) {
                ds.setId(UUID.randomUUID());
            }
            return ds;
        });
        when(datasetRepo.saveAll(any())).thenAnswer(inv -> {
            List<CatalogDataset> items = inv.getArgument(0);
            for (CatalogDataset ds : items) {
                if (ds.getId() == null) {
                    ds.setId(UUID.randomUUID());
                }
            }
            return items;
        });
        when(stagingRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(accessChecker.canPerform(any(), any())).thenReturn(true);
        when(helper.datasetSnapshot(any())).thenReturn(Map.of("name", "orders"));
        when(helper.displayName(any())).thenReturn("orders");
        when(helper.datasetChangePayload(any(), any(), any())).thenReturn(Map.of());

        stagingApprovalService = new MetadataStagingApprovalService(
            stagingRepo,
            datasetRepo,
            governanceProperties,
            auditService,
            new ObjectMapper()
        );
        resource = new CatalogDatasetResource(
            datasetRepo,
            mock(CatalogDomainVisibilityService.class),
            mock(CatalogMaskingRuleRepository.class),
            mock(CatalogClassificationMappingRepository.class),
            mock(CatalogTableSchemaRepository.class),
            mock(CatalogColumnSchemaRepository.class),
            auditService,
            new CatalogFeatureProperties(),
            mock(OrganizationVisibilityService.class),
            mock(OpenMetadataService.class),
            mock(CatalogMetadataService.class),
            helper,
            mock(GovIndicatorDefinitionRepository.class),
            mock(CatalogDbtLineageService.class),
            accessChecker
        );
        ReflectionTestUtils.setField(resource, "metadataStagingApprovalService", stagingApprovalService);
        ReflectionTestUtils.setField(resource, "lifecycleControlService", lifecycleControlService);
        ReflectionTestUtils.setField(resource, "governanceProperties", governanceProperties);
        ReflectionTestUtils.setField(resource, "classificationEdits", mock(CatalogClassificationEditService.class));

        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "alice",
                "n/a",
                List.of(new SimpleGrantedAuthority(AuthoritiesConstants.INST_DATA_OWNER))
            )
        );
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void strictModeCreateWithoutTokenStagesDatasetAsPendingApprovalUntilApproved() {
        CatalogDataset input = sampleDataset();
        input.setEnabled(true);
        UUID requestedId = UUID.randomUUID();
        input.setId(requestedId);

        var response = resource.createDataset(input);
        CatalogDataset saved = response.getData();

        assertThat(saved.getId()).isNotEqualTo(requestedId);
        assertThat(saved.getEnabled()).isFalse();
        assertThat(saved.getLifecycleStatus()).isEqualTo(MetadataStagingApprovalService.LIFECYCLE_PENDING_APPROVAL);

        ArgumentCaptor<CatalogMetadataStaging> batchCaptor = ArgumentCaptor.forClass(CatalogMetadataStaging.class);
        verify(stagingRepo).save(batchCaptor.capture());
        CatalogMetadataStaging staged = batchCaptor.getValue();
        assertThat(staged.getActionType()).isEqualTo("CREATE");
        assertThat(staged.getDatasetId()).isEqualTo(saved.getId());
        assertThat(staged.getStatus()).isEqualTo(MetadataStagingApprovalService.STATUS_PENDING);

        // Once approved by another reviewer, dataset becomes enabled & ACTIVE
        when(stagingRepo.findForDecisionById(staged.getId())).thenReturn(Optional.of(staged));
        when(datasetRepo.findById(saved.getId())).thenReturn(Optional.of(saved));
        stagingApprovalService.approve(staged.getId(), "同意上线", "bob");
        assertThat(saved.getEnabled()).isTrue();
        assertThat(saved.getLifecycleStatus()).isEqualTo(MetadataStagingApprovalService.LIFECYCLE_PUBLISHED);
    }

    @Test
    void strictModeCreateWithValidCreateTokenConsumesTokenAndActivatesImmediately() {
        CatalogDataset input = sampleDataset();
        UUID anchorId = UUID.randomUUID();
        String expectedChecksum = CatalogDatasetResource.computeCreatePayloadChecksum(input);
        when(lifecycleControlService.consume(any(), eq("alice")))
            .thenReturn(new CatalogLifecycleControlService.TokenConsumption(UUID.randomUUID(), anchorId, "CREATE", Instant.now()));

        var response = resource.createDataset(input, "valid-create-token", anchorId, null);
        CatalogDataset saved = response.getData();

        assertThat(saved.getEnabled()).isTrue();
        assertThat(saved.getLifecycleStatus()).isEqualTo(MetadataStagingApprovalService.LIFECYCLE_PUBLISHED);
        ArgumentCaptor<CatalogLifecycleControlService.ConsumeTokenCommand> cmdCaptor =
            ArgumentCaptor.forClass(CatalogLifecycleControlService.ConsumeTokenCommand.class);
        verify(lifecycleControlService).consume(cmdCaptor.capture(), eq("alice"));
        assertThat(cmdCaptor.getValue().token()).isEqualTo("valid-create-token");
        assertThat(cmdCaptor.getValue().datasetId()).isEqualTo(anchorId);
        assertThat(cmdCaptor.getValue().actionType()).isEqualTo("CREATE");
        assertThat(cmdCaptor.getValue().payloadChecksum()).isEqualTo(expectedChecksum);
        verify(stagingRepo, never()).save(any());
    }

    @Test
    void suppliedChecksumCannotAuthorizeAChangedDataset() {
        CatalogDataset input = sampleDataset();
        String checksum = CatalogDatasetResource.computeCreatePayloadChecksum(input);
        input.setDescription("modified after approval");

        assertThatThrownBy(() -> resource.createDataset(input, "create-token", UUID.randomUUID(), checksum))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
        verify(lifecycleControlService, never()).consume(any(), any());
        verify(datasetRepo, never()).save(any());
    }

    @Test
    void strictModeRequiresApprovalToChangeEnabledFromAnOrdinaryUpdate() {
        CatalogDataset dataset = sampleDataset();
        dataset.setId(UUID.randomUUID());
        dataset.setEnabled(false);
        when(datasetRepo.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        CatalogDataset patch = sampleDataset();
        patch.setEnabled(true);

        assertThatThrownBy(() -> resource.updateDataset(dataset.getId(), CatalogDatasetResource.datasetEtag(dataset), patch))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
        assertThat(dataset.getEnabled()).isFalse();
        verify(datasetRepo, never()).save(any());
    }

    @Test
    void strictModeCreateWithInvalidTokenRejectsWith422AndDoesNotSave() {
        CatalogDataset input = sampleDataset();
        UUID anchorId = UUID.randomUUID();
        when(lifecycleControlService.consume(any(), eq("alice")))
            .thenThrow(new IllegalStateException("Lifecycle execution token is consumed, revoked or expired"));

        assertThatThrownBy(() -> resource.createDataset(input, "expired-token", anchorId, null))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
        verify(datasetRepo, never()).save(any());
    }

    @Test
    void strictModeCreateWithoutTokenAndWithoutStagingServiceFailsClosed() {
        ReflectionTestUtils.setField(resource, "metadataStagingApprovalService", null);
        CatalogDataset input = sampleDataset();

        assertThatThrownBy(() -> resource.createDataset(input))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.PRECONDITION_REQUIRED));
        verify(datasetRepo, never()).save(any());
    }

    @Test
    void strictModeImportWithoutTokenStagesAllItemsAsPendingApproval() {
        CatalogDataset ds1 = sampleDataset();
        CatalogDataset ds2 = sampleDataset();
        ds2.setName("orders_archive");

        var response = resource.importDatasets(List.of(ds1, ds2));
        Map<String, Object> body = response.getData();

        assertThat(body.get("imported")).isEqualTo(2);
        assertThat(body.get("pendingApproval")).isEqualTo(Boolean.TRUE);
        assertThat(ds1.getEnabled()).isFalse();
        assertThat(ds1.getLifecycleStatus()).isEqualTo(MetadataStagingApprovalService.LIFECYCLE_PENDING_APPROVAL);
        assertThat(ds2.getEnabled()).isFalse();
        assertThat(ds2.getLifecycleStatus()).isEqualTo(MetadataStagingApprovalService.LIFECYCLE_PENDING_APPROVAL);
        verify(stagingRepo).save(any());
        verify(accessChecker).canPerform(ds1, AssetAction.IMPORT);
        verify(accessChecker).canPerform(ds2, AssetAction.IMPORT);
    }

    @Test
    void relaxedModeCreateAndImportActivateImmediatelyWithoutTokenOrStaging() {
        governanceProperties.setRelaxed(true);
        CatalogDataset created = resource.createDataset(sampleDataset()).getData();
        assertThat(created.getEnabled()).isTrue();
        assertThat(created.getLifecycleStatus()).isNull();

        CatalogDataset imported = sampleDataset();
        var importResult = resource.importDatasets(List.of(imported)).getData();
        assertThat(importResult.get("imported")).isEqualTo(1);
        assertThat(importResult).doesNotContainKey("pendingApproval");
        assertThat(imported.getEnabled()).isTrue();
        verify(stagingRepo, never()).save(any());
    }

    private CatalogDataset sampleDataset() {
        CatalogDataset ds = new CatalogDataset();
        ds.setName("orders");
        ds.setType("POSTGRESQL");
        ds.setOwnerDept("D01");
        ds.setClassification("INTERNAL");
        ds.setHiveDatabase("public");
        ds.setHiveTable("orders");
        ds.setEnabled(true);
        return ds;
    }
}
