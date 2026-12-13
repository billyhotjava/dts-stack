package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.CatalogFeatureProperties;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogMetadataStaging;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.catalog.CatalogClassificationMappingRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogColumnSchemaRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMaskingRuleRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMetadataStagingRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.repository.governance.GovIndicatorDefinitionRepository;
import com.yuzhi.dts.platform.repository.infra.InfraCatalogSyncRunRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.infra.AdminInfraClient;
import com.yuzhi.dts.platform.service.infra.InceptorDataSourceRegistry;
import com.yuzhi.dts.platform.service.infra.InceptorIntegrationCoordinator;
import com.yuzhi.dts.platform.service.infra.JdbcCatalogSyncService;
import com.yuzhi.dts.platform.service.infra.JdbcCatalogSyncService.JdbcSyncResult;
import com.yuzhi.dts.platform.service.infra.JdbcIntegrationCoordinator;
import com.yuzhi.dts.platform.service.openmetadata.OpenMetadataService;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.OrganizationVisibilityService;
import com.yuzhi.dts.platform.web.rest.CatalogSyncResource;
import com.yuzhi.dts.platform.web.rest.catalog.CatalogDatasetResource;
import com.yuzhi.dts.platform.web.rest.catalog.CatalogResourceHelper;
import com.yuzhi.dts.platform.web.rest.catalog.MetadataStagingApprovalResource;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

class MetadataSyncStagingApprovalClosureTest {

    private CatalogMetadataStagingRepository stagingRepo;
    private CatalogDatasetRepository datasetRepo;
    private AuditService auditService;
    private MetadataStagingApprovalService approvalService;

    @BeforeEach
    void setUp() {
        stagingRepo = mock(CatalogMetadataStagingRepository.class);
        datasetRepo = mock(CatalogDatasetRepository.class);
        auditService = mock(AuditService.class);
        GovernanceProperties props = new GovernanceProperties();
        props.setRelaxed(false);
        approvalService = new MetadataStagingApprovalService(stagingRepo, datasetRepo, props, auditService, new ObjectMapper());
        when(stagingRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(datasetRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void approveSyncBatchPublishesPendingDatasetsAndAppliesPendingUpdates() {
        UUID newDsId = UUID.randomUUID();
        CatalogDataset newDs = new CatalogDataset();
        newDs.setId(newDsId);
        newDs.setName("ods_new_orders");
        newDs.setEnabled(false);
        newDs.setLifecycleStatus(MetadataStagingApprovalService.LIFECYCLE_PENDING_APPROVAL);

        UUID existingDsId = UUID.randomUUID();
        CatalogDataset existingDs = new CatalogDataset();
        existingDs.setId(existingDsId);
        existingDs.setName("ods_existing_users");
        existingDs.setDescription("old published description");
        existingDs.setClassification("INTERNAL");
        existingDs.setEnabled(true);
        existingDs.setLifecycleStatus("ACTIVE");

        when(datasetRepo.findById(newDsId)).thenReturn(Optional.of(newDs));
        when(datasetRepo.findById(existingDsId)).thenReturn(Optional.of(existingDs));

        CatalogMetadataStaging staged = approvalService.stage(
            "JDBC",
            UUID.randomUUID().toString(),
            null,
            "pg-lake",
            "SYNC",
            Map.of("summary", "发现新表 1，变更表 1"),
            Map.of(
                "datasetIds", List.of(newDsId.toString()),
                "pendingUpdates", List.of(
                    Map.of(
                        "datasetId", existingDsId.toString(),
                        "changes", Map.of("description", "updated description after approval", "classification", "SECRET")
                    )
                )
            ),
            "alice"
        );
        when(stagingRepo.findForDecisionById(staged.getId())).thenReturn(Optional.of(staged));

        // Before approval: new asset stays disabled & pending, existing asset retains original published metadata
        assertThat(newDs.getEnabled()).isFalse();
        assertThat(existingDs.getDescription()).isEqualTo("old published description");

        CatalogMetadataStaging approved = approvalService.approve(staged.getId(), "核对无误，同意发布", "bob");
        assertThat(approved.getStatus()).isEqualTo(MetadataStagingApprovalService.STATUS_APPROVED);
        assertThat(newDs.getEnabled()).isTrue();
        assertThat(newDs.getLifecycleStatus()).isEqualTo(MetadataStagingApprovalService.LIFECYCLE_PUBLISHED);
        assertThat(existingDs.getDescription()).isEqualTo("updated description after approval");
        assertThat(existingDs.getClassification()).isEqualTo("SECRET");
    }

    @Test
    void rejectSyncBatchKeepsPublishedCatalogUnchangedAndHidesNewPendingDatasets() {
        UUID newDsId = UUID.randomUUID();
        CatalogDataset newDs = new CatalogDataset();
        newDs.setId(newDsId);
        newDs.setName("ods_unapproved");
        newDs.setEnabled(false);
        newDs.setLifecycleStatus(MetadataStagingApprovalService.LIFECYCLE_PENDING_APPROVAL);

        UUID existingDsId = UUID.randomUUID();
        CatalogDataset existingDs = new CatalogDataset();
        existingDs.setId(existingDsId);
        existingDs.setName("ods_live");
        existingDs.setDescription("live description");
        existingDs.setEnabled(true);
        existingDs.setLifecycleStatus("ACTIVE");

        when(datasetRepo.findById(newDsId)).thenReturn(Optional.of(newDs));
        when(datasetRepo.findById(existingDsId)).thenReturn(Optional.of(existingDs));

        CatalogMetadataStaging staged = approvalService.stage(
            "JDBC",
            UUID.randomUUID().toString(),
            null,
            "pg-lake",
            "SYNC",
            Map.of("summary", "待审批批次"),
            Map.of(
                "datasetIds", List.of(newDsId.toString()),
                "pendingUpdates", List.of(Map.of("datasetId", existingDsId.toString(), "changes", Map.of("description", "should not apply")))
            ),
            "alice"
        );
        when(stagingRepo.findForDecisionById(staged.getId())).thenReturn(Optional.of(staged));

        CatalogMetadataStaging rejected = approvalService.reject(staged.getId(), "命名不合规", "bob");
        assertThat(rejected.getStatus()).isEqualTo(MetadataStagingApprovalService.STATUS_REJECTED);
        assertThat(newDs.getEnabled()).isFalse();
        assertThat(newDs.getLifecycleStatus()).isEqualTo(MetadataStagingApprovalService.LIFECYCLE_REJECTED);
        assertThat(existingDs.getEnabled()).isTrue();
        assertThat(existingDs.getDescription()).isEqualTo("live description");
    }

    @Test
    @SuppressWarnings("unchecked")
    void catalogDatasetResourceHidesPendingApprovalDatasetsFromNormalUsers() {
        CatalogResourceHelper helper = mock(CatalogResourceHelper.class);
        when(helper.normalizeDatasetSortBy(any())).thenReturn("createdDate");
        when(helper.buildDatasetListSpecification(any(), anyBoolean(), any(), any(), any(), any(), any(), eq(true), any(), any(), any(), any()))
            .thenReturn((root, query, cb) -> null);
        when(datasetRepo.findAll(any(Specification.class), any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));

        UUID pendingId = UUID.randomUUID();
        CatalogDataset pending = new CatalogDataset();
        pending.setId(pendingId);
        pending.setName("ods_pending_table");
        pending.setEnabled(false);
        pending.setLifecycleStatus(MetadataStagingApprovalService.LIFECYCLE_PENDING_APPROVAL);
        when(datasetRepo.findById(pendingId)).thenReturn(Optional.of(pending));

        CatalogDatasetResource resource = new CatalogDatasetResource(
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
            mock(AccessChecker.class)
        );

        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("employee", "n/a", List.of(new SimpleGrantedAuthority(AuthoritiesConstants.EMPLOYEE)))
        );

        // Even if normal user passes enabledOnly=false, resource forces enabledOnly=true
        resource.listDatasets(null, false, null, null, null, null, false, null, null, null, null, null, null, "desc", 0, 10, null, null);
        verify(helper).buildDatasetListSpecification(any(), anyBoolean(), any(), any(), any(), any(), any(), eq(true), any(), any(), any(), any());

        // Direct GET on pending dataset returns 404
        assertThatThrownBy(() -> resource.getDataset(pendingId, null))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void ordinaryTechnicalMetadataReadsPublishedCatalogWithoutQueryingLiveOpenMetadata() throws Exception {
        CatalogMetadataService local = mock(CatalogMetadataService.class);
        OpenMetadataService remote = mock(OpenMetadataService.class);
        CatalogResourceHelper helper = mock(CatalogResourceHelper.class);
        CatalogDataset published = new CatalogDataset();
        published.setId(UUID.randomUUID());
        published.setEnabled(true);
        when(datasetRepo.findById(published.getId())).thenReturn(Optional.of(published));
        var localPage = OpenMetadataService.OpenMetadataTablePage.empty(null, false, OpenMetadataService.SOURCE_CATALOG, "暂无本地元数据");
        when(local.listLocalTables(null, 50, null, null)).thenReturn(localPage);
        var pending = OpenMetadataService.OpenMetadataResult.notFound(
            "external.public.pending", "未发布", OpenMetadataService.SOURCE_CATALOG, null
        );
        when(local.fetchLocalTableDetail("external.public.pending", null)).thenReturn(pending);
        var detail = OpenMetadataService.OpenMetadataResult.localFound(
            "catalog:" + published.getId(), Map.of("columns", List.of(Map.of("name", "approved_field"))), null
        );
        when(local.fetchLocalTableDetail("catalog:" + published.getId(), null)).thenReturn(detail);
        CatalogDatasetResource resource = new CatalogDatasetResource(
            datasetRepo, mock(CatalogDomainVisibilityService.class), mock(CatalogMaskingRuleRepository.class),
            mock(CatalogClassificationMappingRepository.class), mock(CatalogTableSchemaRepository.class),
            mock(CatalogColumnSchemaRepository.class), auditService, new CatalogFeatureProperties(),
            mock(OrganizationVisibilityService.class), remote, local, helper, mock(GovIndicatorDefinitionRepository.class),
            mock(CatalogDbtLineageService.class), mock(AccessChecker.class)
        );
        Field approvalField = CatalogDatasetResource.class.getDeclaredField("metadataStagingApprovalService");
        approvalField.setAccessible(true);
        approvalField.set(resource, approvalService);

        assertThat(resource.listTechMetadataTables(null, 50, null, null).getData()).isSameAs(localPage);
        assertThat(resource.getTechMetadataTableDetail("external.public.pending", null).getData()).isSameAs(pending);
        assertThat(resource.getDatasetOpenMetadata(published.getId(), null).getData()).isSameAs(detail);
        verifyNoInteractions(remote);
    }

    @Test
    void legacySummaryOnlySyncCannotReportSuccessfulPublication() {
        var legacy = approvalService.stage(
            "JDBC", UUID.randomUUID().toString(), null, "pg-lake", "SYNC",
            Map.of("summary", "旧版仅统计批次"), Map.of("tablesDiscovered", 1), "collector"
        );
        when(stagingRepo.findForDecisionById(legacy.getId())).thenReturn(Optional.of(legacy));

        assertThatThrownBy(() -> approvalService.approve(legacy.getId(), null, "reviewer"))
            .isInstanceOfSatisfying(ResponseStatusException.class,
                ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(legacy.getStatus()).isEqualTo("PENDING");
        verifyNoInteractions(datasetRepo);
    }

    @Test
    void manualBatchChecksEveryTargetBeforeSubmitting() {
        var access = mock(AccessChecker.class);
        org.springframework.test.util.ReflectionTestUtils.setField(approvalService, "accessChecker", access);
        var resource = new MetadataStagingApprovalResource(approvalService);
        var allowed = new CatalogDataset();
        var denied = new CatalogDataset();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        when(datasetRepo.findById(first)).thenReturn(Optional.of(allowed));
        when(datasetRepo.findById(second)).thenReturn(Optional.of(denied));
        when(access.canPerform(allowed, com.yuzhi.dts.platform.security.policy.AssetAction.UPDATE)).thenReturn(true);
        assertThatThrownBy(() -> resource.stage(Map.of("actionType", "SYNC", "payload",
            Map.of("datasetIds", List.of(first), "pendingUpdates", List.of(Map.of("datasetId", second))))))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verify(stagingRepo, never()).save(any());
    }

    @Test
    void clientCannotSubmitServerCapturedSnapshot() {
        var resource = new MetadataStagingApprovalResource(approvalService);
        assertThatThrownBy(() -> resource.stage(Map.of(
            "sourceType", "JDBC_SNAPSHOT", "actionType", "SYNC", "payload", Map.of("snapshot", List.of())
        ))).isInstanceOfSatisfying(ResponseStatusException.class,
            ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(stagingRepo, never()).save(any());
    }

    @Test
    void catalogSyncResourceReusesStagedBatchCreatedDuringJdbcSyncWithoutDuplicating() throws Exception {
        UUID sourceId = UUID.randomUUID();
        InfraDataSource source = new InfraDataSource();
        source.setId(sourceId);
        source.setName("PG数仓");
        source.setType("POSTGRESQL");
        source.setJdbcUrl("jdbc:postgresql://localhost:5432/ods");
        source.setStatus("ACTIVE");

        InfraDataSourceRepository sourceRepo = mock(InfraDataSourceRepository.class);
        when(sourceRepo.findById(sourceId)).thenReturn(Optional.of(source));

        InfraCatalogSyncRunRepository runRepo = mock(InfraCatalogSyncRunRepository.class);
        when(runRepo.save(any())).thenAnswer(inv -> {
            var run = inv.getArgument(0, com.yuzhi.dts.platform.domain.infra.InfraCatalogSyncRun.class);
            if (run.getId() == null) run.setId(UUID.randomUUID());
            return run;
        });

        JdbcCatalogSyncService jdbcSync = mock(JdbcCatalogSyncService.class);
        when(jdbcSync.synchronize(eq(source), any(), eq(Boolean.TRUE)))
            .thenReturn(new JdbcSyncResult(sourceId, "SUCCESS", null, 10L, "PostgreSQL", "17", List.of("ods"), 2, 2, 0, 2, 10, 0, 0, 0));

        CatalogMetadataStaging preStaged = new CatalogMetadataStaging();
        preStaged.setId(UUID.randomUUID());
        preStaged.setBatchNo("META-20261202-ABCD1234");
        when(jdbcSync.consumeStagedBatch(any())).thenReturn(preStaged);

        MetadataStagingApprovalService spyApproval = spy(approvalService);
        CatalogSyncResource resource = new CatalogSyncResource(
            mock(InceptorIntegrationCoordinator.class),
            mock(JdbcIntegrationCoordinator.class),
            mock(InceptorDataSourceRegistry.class),
            jdbcSync,
            auditService,
            runRepo,
            sourceRepo,
            datasetRepo,
            new CatalogFeatureProperties(),
            new ObjectMapper(),
            mock(AdminInfraClient.class)
        );
        Field field = CatalogSyncResource.class.getDeclaredField("metadataStagingApprovalService");
        field.setAccessible(true);
        field.set(resource, spyApproval);

        var response = resource.triggerJdbcSync(sourceId, new CatalogSyncResource.SingleSyncRequest("manual"));
        assertThat(response.getData().get("pendingApproval")).isEqualTo(true);
        assertThat(response.getData().get("stagingBatchId")).isEqualTo(preStaged.getId().toString());
        assertThat(response.getData().get("stagingBatchNo")).isEqualTo("META-20261202-ABCD1234");
        verify(spyApproval, never()).stage(any(), any(), any(), any(), any(), any(), any(), any());
    }
}
