package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.DataStandardProperties;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.modeling.DataStandard;
import com.yuzhi.dts.platform.domain.modeling.DataStandardAttachment;
import com.yuzhi.dts.platform.domain.modeling.DataStandardStatus;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandard;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandardBasisDocument;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandardVersion;
import com.yuzhi.dts.platform.repository.modeling.DataStandardAttachmentRepository;
import com.yuzhi.dts.platform.repository.modeling.DataStandardAttachmentSummaryProjection;
import com.yuzhi.dts.platform.repository.modeling.DataStandardRepository;
import com.yuzhi.dts.platform.repository.modeling.DataStandardVersionRepository;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardBasisDocumentRepository;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardRepository;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardVersionRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.audit.AuditForwarderService;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.audit.PlatformHttpAuditCatalog;
import com.yuzhi.dts.platform.service.modeling.dto.BasisDocumentRefDto;
import com.yuzhi.dts.platform.service.modeling.dto.BasisDocumentSelectionRequest;
import com.yuzhi.dts.platform.service.modeling.dto.DataStandardAttachmentDto;
import com.yuzhi.dts.platform.service.modeling.dto.DocumentReferencedElementDto;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

class StandardDocumentBasisLinkTest {

    private DataStandardRepository standardRepo;
    private DataStandardAttachmentRepository attachmentRepo;
    private MetadataStandardRepository metadataStandardRepo;
    private MetadataStandardVersionRepository metadataVersionRepo;
    private MetadataStandardBasisDocumentRepository basisRepo;
    private MetadataStandardBasisDocumentService basisService;
    private DataStandardAttachmentService attachmentService;
    private MetadataStandardService metadataStandardService;
    private DataStandardService dataStandardService;

    private final List<MetadataStandardBasisDocument> storedLinks = new ArrayList<>();
    private final List<DataStandardAttachmentSummaryProjection> storedSummaries = new ArrayList<>();
    private final List<MetadataStandard> storedElements = new ArrayList<>();
    private final List<MetadataStandardVersion> storedElementVersions = new ArrayList<>();

    private DataStandard docGroup;
    private UUID attV1Id;
    private UUID attV2Id;
    private UUID attV3PendingId;
    private UUID otherDocId;
    private UUID elementId;

    @BeforeEach
    void setUp() {
        storedLinks.clear();
        storedSummaries.clear();
        storedElements.clear();
        storedElementVersions.clear();

        standardRepo = mock(DataStandardRepository.class);
        attachmentRepo = mock(DataStandardAttachmentRepository.class);
        metadataStandardRepo = mock(MetadataStandardRepository.class);
        metadataVersionRepo = mock(MetadataStandardVersionRepository.class);
        basisRepo = mock(MetadataStandardBasisDocumentRepository.class);

        docGroup = new DataStandard();
        docGroup.setId(UUID.randomUUID());
        docGroup.setCode("DOC_GOV_01");
        docGroup.setName("数据管理总则");
        docGroup.setDomain("管理制度");
        docGroup.setCurrentVersion("v2");

        attV1Id = UUID.randomUUID();
        attV2Id = UUID.randomUUID();
        attV3PendingId = UUID.randomUUID();
        otherDocId = UUID.randomUUID();
        elementId = UUID.randomUUID();

        storedSummaries.add(
            summary(attV1Id, docGroup, "v1", "数据管理总则-v1.pdf", "ARCHIVED", null, "alice", Instant.parse("2026-11-01T00:00:00Z"))
        );
        storedSummaries.add(
            summary(attV2Id, docGroup, "v2", "数据管理总则-v2.pdf", "ACTIVE", attV1Id, "alice", Instant.parse("2026-12-01T00:00:00Z"))
        );
        storedSummaries.add(
            summary(
                attV3PendingId,
                docGroup,
                "v3",
                "数据管理总则-v3.pdf",
                "PENDING_REPLACE",
                attV2Id,
                "alice",
                Instant.parse("2026-12-05T00:00:00Z")
            )
        );
        storedSummaries.add(
            summary(otherDocId, docGroup, "v1", "数据分类实施细则.docx", "ACTIVE", null, "bob", Instant.parse("2026-11-20T00:00:00Z"))
        );

        when(standardRepo.findById(docGroup.getId())).thenReturn(Optional.of(docGroup));
        when(attachmentRepo.findAllSummaryOrderByLatestActivityDesc()).thenAnswer(inv -> new ArrayList<>(storedSummaries));
        when(attachmentRepo.findSummaryByStandardIdIn(any())).thenAnswer(inv -> {
            Collection<UUID> ids = inv.getArgument(0);
            return storedSummaries.stream().filter(r -> ids.contains(r.getStandardId())).toList();
        });
        when(attachmentRepo.findSummaryByIdIn(any())).thenAnswer(inv -> {
            Collection<UUID> ids = inv.getArgument(0);
            return storedSummaries.stream().filter(r -> ids.contains(r.getId())).toList();
        });

        when(basisRepo.saveAll(any())).thenAnswer(inv -> {
            Iterable<MetadataStandardBasisDocument> items = inv.getArgument(0);
            List<MetadataStandardBasisDocument> saved = new ArrayList<>();
            for (MetadataStandardBasisDocument item : items) {
                if (item.getId() == null) {
                    item.setId(UUID.randomUUID());
                }
                storedLinks.add(item);
                saved.add(item);
            }
            return saved;
        });
        when(basisRepo.findByStandardTypeAndTargetStandardIdOrderByCreatedDateAsc(any(), any())).thenAnswer(inv -> {
            UUID targetId = inv.getArgument(1);
            return storedLinks.stream().filter(l -> targetId.equals(l.getTargetStandardId())).toList();
        });
        when(basisRepo.findByStandardTypeAndTargetStandardIdInOrderByCreatedDateAsc(any(), any())).thenAnswer(inv -> {
            Collection<UUID> targetIds = inv.getArgument(1);
            return storedLinks.stream().filter(l -> targetIds.contains(l.getTargetStandardId())).toList();
        });
        when(basisRepo.findByStandardTypeAndBasisAttachmentIdIn(any(), any())).thenAnswer(inv -> {
            Collection<UUID> attIds = inv.getArgument(1);
            return storedLinks.stream().filter(l -> attIds.contains(l.getBasisAttachmentId())).toList();
        });
        when(basisRepo.findByStandardTypeAndDocumentStandardId(any(), any())).thenAnswer(inv -> {
            UUID docStdId = inv.getArgument(1);
            return storedLinks.stream().filter(l -> docStdId.equals(l.getDocumentStandardId())).toList();
        });
        org.mockito.Mockito.doAnswer(inv -> {
                UUID targetId = inv.getArgument(1);
                storedLinks.removeIf(l -> targetId.equals(l.getTargetStandardId()));
                return null;
            })
            .when(basisRepo)
            .deleteByStandardTypeAndTargetStandardId(any(), any());
        org.mockito.Mockito.doAnswer(inv -> {
                Iterable<MetadataStandardBasisDocument> items = inv.getArgument(0);
                for (MetadataStandardBasisDocument item : items) {
                    storedLinks.remove(item);
                }
                return null;
            })
            .when(basisRepo)
            .deleteAll(any());

        when(metadataStandardRepo.save(any(MetadataStandard.class))).thenAnswer(inv -> {
            MetadataStandard e = inv.getArgument(0);
            if (e.getId() == null) {
                e.setId(elementId);
            }
            storedElements.removeIf(item -> e.getId().equals(item.getId()));
            storedElements.add(e);
            return e;
        });
        when(metadataStandardRepo.findById(any())).thenAnswer(inv -> {
            UUID id = inv.getArgument(0);
            return storedElements.stream().filter(e -> id.equals(e.getId())).findFirst();
        });
        when(metadataStandardRepo.findAllById(any())).thenAnswer(inv -> {
            Collection<UUID> ids = inv.getArgument(0);
            return storedElements.stream().filter(e -> ids.contains(e.getId())).toList();
        });
        when(metadataVersionRepo.save(any(MetadataStandardVersion.class))).thenAnswer(inv -> {
            MetadataStandardVersion v = inv.getArgument(0);
            if (v.getId() == null) {
                v.setId(UUID.randomUUID());
            }
            storedElementVersions.add(v);
            return v;
        });
        when(metadataVersionRepo.findByStandardIdOrderBySnapshotAtDescVersionDesc(any())).thenAnswer(inv -> {
            UUID id = inv.getArgument(0);
            List<MetadataStandardVersion> list = new ArrayList<>(
                storedElementVersions.stream().filter(v -> id.equals(v.getStandardId())).toList()
            );
            Collections.reverse(list);
            return list;
        });

        basisService = new MetadataStandardBasisDocumentService(
            basisRepo,
            attachmentRepo,
            metadataStandardRepo,
            new ObjectMapper()
        );

        DataStandardProperties props = new DataStandardProperties();
        props.setEncryptionKey(Base64.getEncoder().encodeToString(new byte[32]));
        GovernanceProperties gov = new GovernanceProperties();
        gov.setRelaxed(false);

        DataStandardSecurity security = mock(DataStandardSecurity.class);
        attachmentService = new DataStandardAttachmentService(standardRepo, attachmentRepo, props, security);
        attachmentService.setGovernanceProperties(gov);
        attachmentService.setBasisDocumentService(basisService);

        metadataStandardService = new MetadataStandardService(
            metadataStandardRepo,
            mock(ModelingAssetReferenceService.class),
            metadataVersionRepo
        );
        metadataStandardService.setBasisDocumentService(basisService);

        dataStandardService = new DataStandardService(
            standardRepo,
            mock(DataStandardVersionRepository.class),
            new ObjectMapper(),
            mock(AuditService.class),
            security,
            null
        );
        dataStandardService.setBasisDocumentService(basisService);

        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void listAllSupportsFlatLedgerFiltersPendingOverlayAndNormalReaderIsolation() {
        // Maintainer sees ALL non-archived (v2 ACTIVE, v3 PENDING_REPLACE, otherDoc ACTIVE) and accurate counts
        authenticate("bob", AuthoritiesConstants.INST_DATA_OWNER);
        Map<String, Object> allResp = attachmentService.listAll(null, null, null, "ALL", null, 0, 10, null);
        @SuppressWarnings("unchecked")
        List<DataStandardAttachmentDto> allItems = (List<DataStandardAttachmentDto>) allResp.get("content");
        @SuppressWarnings("unchecked")
        Map<String, Object> counts = (Map<String, Object>) allResp.get("counts");

        assertThat(allItems).extracting(DataStandardAttachmentDto::getId).containsExactlyInAnyOrder(attV2Id, attV3PendingId, otherDocId);
        assertThat(counts)
            .containsEntry("all", 3L)
            .containsEntry("active", 2L)
            .containsEntry("pending", 1L)
            .containsEntry("archived", 1L);

        DataStandardAttachmentDto v2Dto = allItems.stream().filter(i -> attV2Id.equals(i.getId())).findFirst().orElseThrow();
        assertThat(v2Dto.getStandardName()).isEqualTo("数据管理总则");
        assertThat(v2Dto.getStandardDomain()).isEqualTo("管理制度");
        assertThat(v2Dto.getFormat()).isEqualTo("PDF");
        assertThat(v2Dto.getPendingAttachmentId()).isEqualTo(attV3PendingId);
        assertThat(v2Dto.getPendingVersion()).isEqualTo("v3");
        assertThat(v2Dto.getVersionCount()).isEqualTo(3);

        // Format filter DOCX returns only otherDocId
        Map<String, Object> docxResp = attachmentService.listAll(null, "管理制度", "DOCX", "ACTIVE", null, 0, 10, null);
        @SuppressWarnings("unchecked")
        List<DataStandardAttachmentDto> docxItems = (List<DataStandardAttachmentDto>) docxResp.get("content");
        assertThat(docxItems).extracting(DataStandardAttachmentDto::getId).containsExactly(otherDocId);

        // Archived tab returns v1
        Map<String, Object> archivedResp = attachmentService.listAll(null, null, null, "ARCHIVED", null, 0, 10, null);
        @SuppressWarnings("unchecked")
        List<DataStandardAttachmentDto> archivedItems = (List<DataStandardAttachmentDto>) archivedResp.get("content");
        assertThat(archivedItems).extracting(DataStandardAttachmentDto::getId).containsExactly(attV1Id);

        // Version chain for v2 returns full v3 -> v2 -> v1 family (excluding unrelated otherDocId)
        List<DataStandardAttachmentDto> chain = attachmentService.listVersionChain(docGroup.getId(), attV2Id, null);
        assertThat(chain).extracting(DataStandardAttachmentDto::getId).containsExactly(attV3PendingId, attV2Id, attV1Id);

        // Normal reader sees only effective items (v2 + otherDoc) and zero pending/archived counts
        authenticate("reader", AuthoritiesConstants.EMPLOYEE);
        Map<String, Object> readerResp = attachmentService.listAll(null, null, null, "PENDING", null, 0, 10, null);
        @SuppressWarnings("unchecked")
        List<DataStandardAttachmentDto> readerItems = (List<DataStandardAttachmentDto>) readerResp.get("content");
        @SuppressWarnings("unchecked")
        Map<String, Object> readerCounts = (Map<String, Object>) readerResp.get("counts");
        assertThat(readerItems).extracting(DataStandardAttachmentDto::getId).containsExactlyInAnyOrder(attV2Id, otherDocId);
        assertThat(readerCounts).containsEntry("pending", 0L).containsEntry("archived", 0L);

        List<DataStandardAttachmentDto> readerChain = attachmentService.listVersionChain(docGroup.getId(), attV2Id, null);
        assertThat(readerChain).extracting(DataStandardAttachmentDto::getId).containsExactly(attV2Id);
    }

    @Test
    void bidirectionalStatePullDetectsStaleBasisVersionAndBlocksReferencedDeletionWith409() {
        authenticate("bob", AuthoritiesConstants.INST_DATA_OWNER);

        // 1. Field standard cites attV1 (simulating citation before doc upgraded from v1 -> v2)
        MetadataStandard element = new MetadataStandard();
        element.setId(elementId);
        element.setFieldNameCn("手机号码");
        element.setFieldNameEn("mobile_no");
        element.setDataType("VARCHAR");
        element.setDomain("用户域");
        element.setDescription("11位手机号");
        element.setStatus(DataStandardStatus.ACTIVE);
        element.setVersion(1);
        storedElements.add(element);

        MetadataStandardBasisDocument staleLink = new MetadataStandardBasisDocument();
        staleLink.setId(UUID.randomUUID());
        staleLink.setStandardType(MetadataStandardBasisDocument.STANDARD_TYPE_ELEMENT);
        staleLink.setTargetStandardId(elementId);
        staleLink.setDocumentStandardId(docGroup.getId());
        staleLink.setBasisAttachmentId(attV1Id);
        staleLink.setBasisVersion("v1");
        storedLinks.add(staleLink);

        // Element side State-Pulls outdated=true (v1 -> v2) without touching MetadataStandard row
        var elementDto = metadataStandardService.get(elementId);
        assertThat(elementDto.getBasisDocuments()).hasSize(1);
        BasisDocumentRefDto basisRef = elementDto.getBasisDocuments().getFirst();
        assertThat(basisRef.getAttachmentId()).isEqualTo(attV1Id);
        assertThat(basisRef.getBasisVersion()).isEqualTo("v1");
        assertThat(basisRef.getCurrentAttachmentId()).isEqualTo(attV2Id);
        assertThat(basisRef.getCurrentVersion()).isEqualTo("v2");
        assertThat(basisRef.isOutdated()).isTrue();
        assertThat(basisRef.isArchived()).isFalse();

        // Document side (v2 row in flat ledger) State-Pulls mobile_no with outdated=true
        Map<String, Object> ledger = attachmentService.listAll(null, null, null, "ACTIVE", docGroup.getId(), 0, 10, null);
        @SuppressWarnings("unchecked")
        List<DataStandardAttachmentDto> activeRows = (List<DataStandardAttachmentDto>) ledger.get("content");
        DataStandardAttachmentDto v2Row = activeRows.stream().filter(r -> attV2Id.equals(r.getId())).findFirst().orElseThrow();
        assertThat(v2Row.getReferencedElements()).hasSize(1);
        DocumentReferencedElementDto refElem = v2Row.getReferencedElements().getFirst();
        assertThat(refElem.getElementId()).isEqualTo(elementId);
        assertThat(refElem.getBasisVersion()).isEqualTo("v1");
        assertThat(refElem.getCurrentVersion()).isEqualTo("v2");
        assertThat(refElem.isOutdated()).isTrue();
        // Unrelated otherDocId in same group does NOT falsely show mobile_no!
        DataStandardAttachmentDto otherRow = activeRows.stream().filter(r -> otherDocId.equals(r.getId())).findFirst().orElseThrow();
        assertThat(otherRow.getReferencedElements()).isEmpty();

        // 2. Hard deletion guard blocks requestDelete on v2 and delete on docGroup with 409 Conflict
        DataStandardAttachment v2Entity = new DataStandardAttachment();
        v2Entity.setId(attV2Id);
        v2Entity.setStandard(docGroup);
        v2Entity.setFileName("数据管理总则-v2.pdf");
        v2Entity.setVersion("v2");
        v2Entity.setApprovalStatus("ACTIVE");
        when(attachmentRepo.findByIdAndStandard(attV2Id, docGroup)).thenReturn(Optional.of(v2Entity));

        assertThatThrownBy(() -> attachmentService.requestDelete(docGroup.getId(), attV2Id, "试删", null))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
            .hasMessageContaining("手机号码(mobile_no)");

        assertThatThrownBy(() -> dataStandardService.delete(docGroup.getId(), null))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
            .hasMessageContaining("手机号码(mobile_no)");

        // 3. Re-binding element to v2 upgrades link cleanly (outdated=false, single link row)
        List<DocumentReferencedElementDto> rebound = attachmentService.bindBasisElements(
            docGroup.getId(),
            attV2Id,
            List.of(elementId),
            null
        );
        assertThat(rebound).hasSize(1);
        assertThat(rebound.getFirst().isOutdated()).isFalse();
        assertThat(rebound.getFirst().getBasisVersion()).isEqualTo("v2");
        assertThat(storedLinks).hasSize(1);

        // 4. Updating field standard with explicit basisDocuments snapshots basisDocuments in version history
        MetadataStandardUpsertRequest updateReq = new MetadataStandardUpsertRequest();
        updateReq.setFieldNameCn("手机号码");
        updateReq.setFieldNameEn("mobile_no");
        updateReq.setDataType("VARCHAR");
        updateReq.setDomain("用户域");
        updateReq.setDescription("11位手机号");
        updateReq.setSourceSystem("CRM");
        BasisDocumentSelectionRequest sel = new BasisDocumentSelectionRequest();
        sel.setAttachmentId(attV2Id);
        updateReq.setBasisDocuments(List.of(sel));

        var updated = metadataStandardService.update(elementId, updateReq);
        assertThat(updated.getBasisDocuments()).hasSize(1);
        assertThat(updated.getBasisDocuments().getFirst().isOutdated()).isFalse();
        var history = metadataStandardService.versions(elementId);
        assertThat(history).hasSize(1);
        assertThat(history.getFirst().getBasisDocuments()).hasSize(1);
        assertThat(history.getFirst().getBasisDocuments().getFirst().getBasisVersion()).isEqualTo("v2");

        // 5. Unbinding all links allows deletion to proceed
        attachmentService.bindBasisElements(docGroup.getId(), attV2Id, List.of(), null);
        when(attachmentRepo.save(any(DataStandardAttachment.class))).thenAnswer(inv -> inv.getArgument(0));
        DataStandardAttachmentDto deleteReq = attachmentService.requestDelete(docGroup.getId(), attV2Id, "解除引用后删除", null);
        assertThat(deleteReq.getApprovalStatus()).isEqualTo("PENDING_DELETE");
        verify(attachmentRepo).save(v2Entity);
    }

    @Test
    void auditCatalogMatchesNewStandardDocumentLedgerAndLinkRoutes() {
        String id1 = UUID.randomUUID().toString();
        String id2 = UUID.randomUUID().toString();

        var e1 = new AuditForwarderService.PendingAuditEvent();
        assertThat(PlatformHttpAuditCatalog.apply("GET", "/api/modeling/standards/attachments", e1)).isTrue();
        assertThat(e1.metadata).containsEntry("actionCode", "PLATFORM_STANDARD_ATTACHMENT_LIST");

        var e2 = new AuditForwarderService.PendingAuditEvent();
        assertThat(PlatformHttpAuditCatalog.apply("GET", "/api/modeling/standards/attachments/pending", e2)).isTrue();
        assertThat(e2.metadata).containsEntry("actionCode", "PLATFORM_STANDARD_ATTACHMENT_PENDING");

        var e3 = new AuditForwarderService.PendingAuditEvent();
        assertThat(
            PlatformHttpAuditCatalog.apply("GET", "/api/modeling/standards/" + id1 + "/attachments/" + id2 + "/versions", e3)
        ).isTrue();
        assertThat(e3.metadata).containsEntry("actionCode", "PLATFORM_STANDARD_ATTACHMENT_VERSIONS");

        var e4 = new AuditForwarderService.PendingAuditEvent();
        assertThat(
            PlatformHttpAuditCatalog.apply(
                "PUT",
                "/api/modeling/standards/" + id1 + "/attachments/" + id2 + "/basis-elements",
                e4
            )
        ).isTrue();
        assertThat(e4.metadata).containsEntry("actionCode", "PLATFORM_STANDARD_ATTACHMENT_BASIS_BIND");
    }

    private static DataStandardAttachmentSummaryProjection summary(
        UUID id,
        DataStandard group,
        String version,
        String fileName,
        String status,
        UUID supersedesId,
        String submittedBy,
        Instant ts
    ) {
        return new DataStandardAttachmentSummaryProjection() {
            @Override
            public UUID getId() {
                return id;
            }

            @Override
            public UUID getStandardId() {
                return group.getId();
            }

            @Override
            public String getStandardCode() {
                return group.getCode();
            }

            @Override
            public String getStandardName() {
                return group.getName();
            }

            @Override
            public String getStandardDomain() {
                return group.getDomain();
            }

            @Override
            public String getVersion() {
                return version;
            }

            @Override
            public String getFileName() {
                return fileName;
            }

            @Override
            public String getContentType() {
                return fileName.endsWith(".docx")
                    ? "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                    : "application/pdf";
            }

            @Override
            public long getFileSize() {
                return 2048L;
            }

            @Override
            public String getSha256() {
                return "abc123";
            }

            @Override
            public String getKeyVersion() {
                return "v1";
            }

            @Override
            public Instant getCreatedDate() {
                return ts;
            }

            @Override
            public String getCreatedBy() {
                return submittedBy;
            }

            @Override
            public String getApprovalStatus() {
                return status;
            }

            @Override
            public UUID getSupersedesAttachmentId() {
                return supersedesId;
            }

            @Override
            public String getChangeReason() {
                return "例行修订";
            }

            @Override
            public String getSubmittedBy() {
                return submittedBy;
            }

            @Override
            public Instant getSubmittedAt() {
                return ts;
            }

            @Override
            public String getApprovedBy() {
                return "ACTIVE".equals(status) || "ARCHIVED".equals(status) ? "bob" : null;
            }

            @Override
            public Instant getApprovedAt() {
                return "ACTIVE".equals(status) || "ARCHIVED".equals(status) ? ts : null;
            }

            @Override
            public String getApprovalComment() {
                return null;
            }
        };
    }

    private static void authenticate(String username, String authority) {
        SecurityContextHolder.getContext()
            .setAuthentication(new UsernamePasswordAuthenticationToken(username, "N/A", List.of(new SimpleGrantedAuthority(authority))));
    }
}
