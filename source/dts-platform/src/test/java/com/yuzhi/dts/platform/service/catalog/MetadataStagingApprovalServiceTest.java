package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogMetadataStaging;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMetadataStagingRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class MetadataStagingApprovalServiceTest {

    private CatalogMetadataStagingRepository stagingRepo;
    private CatalogDatasetRepository datasetRepo;
    private AuditService auditService;
    private GovernanceProperties props;
    private MetadataStagingApprovalService service;

    @BeforeEach
    void setUp() {
        stagingRepo = mock(CatalogMetadataStagingRepository.class);
        datasetRepo = mock(CatalogDatasetRepository.class);
        auditService = mock(AuditService.class);
        props = new GovernanceProperties();
        props.setRelaxed(false);
        service = new MetadataStagingApprovalService(stagingRepo, datasetRepo, props, auditService, new ObjectMapper());
        when(stagingRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void blocksSelfApprovalAndAppliesPublishOnPeerApproval() {
        UUID datasetId = UUID.randomUUID();
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(datasetId);
        dataset.setName("ods_orders");
        dataset.setEnabled(false);

        CatalogMetadataStaging staged = service.stage(
            "CATALOG", datasetId.toString(), datasetId, "ods_orders", "PUBLISH",
            Map.of("action", "PUBLISH"), Map.of("enabled", true), "alice"
        );
        assertThat(staged.getStatus()).isEqualTo("PENDING");
        when(stagingRepo.findForDecisionById(staged.getId())).thenReturn(Optional.of(staged));
        when(datasetRepo.findById(datasetId)).thenReturn(Optional.of(dataset));
        when(datasetRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThatThrownBy(() -> service.approve(staged.getId(), "ok", "alice"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("自审");

        CatalogMetadataStaging approved = service.approve(staged.getId(), "looks good", "bob");
        assertThat(approved.getStatus()).isEqualTo("APPROVED");
        assertThat(approved.getApprovedBy()).isEqualTo("bob");
        assertThat(dataset.getEnabled()).isTrue();
    }
}
