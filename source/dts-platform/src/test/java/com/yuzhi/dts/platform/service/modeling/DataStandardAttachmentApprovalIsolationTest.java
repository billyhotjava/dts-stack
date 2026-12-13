package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient;
import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient.Workflow;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.config.DataStandardProperties;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.modeling.DataStandard;
import com.yuzhi.dts.platform.domain.modeling.DataStandardAttachment;
import com.yuzhi.dts.platform.repository.modeling.DataStandardAttachmentRepository;
import com.yuzhi.dts.platform.repository.modeling.DataStandardRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.modeling.dto.DataStandardAttachmentDto;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

class DataStandardAttachmentApprovalIsolationTest {

    private DataStandardRepository standardRepo;
    private DataStandardAttachmentRepository attachmentRepo;
    private DataStandardSecurity security;
    private DataStandardProperties props;
    private DataStandardAttachmentService service;
    private DataStandard standard;

    @BeforeEach
    void setUp() {
        standardRepo = mock(DataStandardRepository.class);
        attachmentRepo = mock(DataStandardAttachmentRepository.class);
        security = mock(DataStandardSecurity.class);

        props = new DataStandardProperties();
        props.setEncryptionKey(Base64.getEncoder().encodeToString(new byte[32]));

        GovernanceProperties governance = new GovernanceProperties();
        governance.setRelaxed(false);

        service = new DataStandardAttachmentService(standardRepo, attachmentRepo, props, security);
        service.setGovernanceProperties(governance);

        standard = new DataStandard();
        standard.setId(UUID.randomUUID());
        standard.setCurrentVersion("v1");
        when(standardRepo.findById(standard.getId())).thenReturn(Optional.of(standard));
        when(attachmentRepo.save(any(DataStandardAttachment.class))).thenAnswer(inv -> {
            DataStandardAttachment a = inv.getArgument(0);
            if (a.getId() == null) {
                a.setId(UUID.randomUUID());
            }
            return a;
        });
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void noNodeMakesUploadEffectiveAndArchivesDeletionAsSystem() {
        var workflows = mock(AdminWorkflowConfigClient.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "workflows", workflows);
        when(workflows.automatic(Workflow.STANDARD_ATTACHMENT)).thenReturn(true);
        authenticate("alice", AuthoritiesConstants.DEPT_DATA_OWNER);
        var pdf = new MockMultipartFile("file", "policy.pdf", "application/pdf", "%PDF-1.7 v1".getBytes(StandardCharsets.UTF_8));
        var uploaded = service.upload(standard.getId(), pdf, "v1", "D01");
        assertThat(uploaded.getApprovalStatus()).isEqualTo("ACTIVE");
        assertThat(uploaded.getApprovedBy()).isEqualTo("system");
        var captor = org.mockito.ArgumentCaptor.forClass(DataStandardAttachment.class);
        verify(attachmentRepo).save(captor.capture());
        when(attachmentRepo.findByIdAndStandard(uploaded.getId(), standard)).thenReturn(Optional.of(captor.getValue()));
        var deleted = service.requestDelete(standard.getId(), uploaded.getId(), "废止", "D01");
        assertThat(deleted.getApprovalStatus()).isEqualTo("ARCHIVED");
        assertThat(deleted.getApprovedBy()).isEqualTo("system");
    }

    @Test
    void normalReaderSeesOnlyEffectiveAttachmentsAndCannotDownloadPendingOrRejected() {
        DataStandardAttachment active = encryptedAttachment("active.pdf", "ACTIVE");
        DataStandardAttachment approved = encryptedAttachment("approved.pdf", "APPROVED");
        DataStandardAttachment pendingDelete = encryptedAttachment("pending-del.pdf", "PENDING_DELETE");
        DataStandardAttachment pendingCreate = encryptedAttachment("pending-new.pdf", "PENDING_CREATE");
        DataStandardAttachment pendingReplace = encryptedAttachment("pending-rep.pdf", "PENDING_REPLACE");
        DataStandardAttachment rejected = encryptedAttachment("rejected.pdf", "REJECTED");
        DataStandardAttachment archived = encryptedAttachment("archived.pdf", "ARCHIVED");

        when(attachmentRepo.findByStandardOrderByCreatedDateDesc(standard))
            .thenReturn(List.of(active, approved, pendingDelete, pendingCreate, pendingReplace, rejected, archived));
        for (DataStandardAttachment att : List.of(active, approved, pendingDelete, pendingCreate, pendingReplace, rejected, archived)) {
            when(attachmentRepo.findByIdAndStandard(att.getId(), standard)).thenReturn(Optional.of(att));
        }

        // Normal reader (ROLE_EMPLOYEE)
        authenticate("reader", AuthoritiesConstants.EMPLOYEE);
        List<DataStandardAttachmentDto> normalList = service.list(standard.getId(), null);
        assertThat(normalList)
            .extracting(DataStandardAttachmentDto::getFileName)
            .containsExactlyInAnyOrder("active.pdf", "approved.pdf", "pending-del.pdf");

        // Normal reader requesting includePending=true must still NOT see pending/rejected items
        List<DataStandardAttachmentDto> normalForcedPending = service.list(standard.getId(), null, true);
        assertThat(normalForcedPending)
            .extracting(DataStandardAttachmentDto::getFileName)
            .containsExactlyInAnyOrder("active.pdf", "approved.pdf", "pending-del.pdf");

        // Normal reader CAN download ACTIVE and PENDING_DELETE
        assertThat(service.download(standard.getId(), active.getId(), null).getFileName()).isEqualTo("active.pdf");
        assertThat(service.download(standard.getId(), pendingDelete.getId(), null).getFileName()).isEqualTo("pending-del.pdf");

        // Normal reader MUST be blocked from downloading PENDING_CREATE, PENDING_REPLACE, REJECTED, ARCHIVED
        assertThatThrownBy(() -> service.download(standard.getId(), pendingCreate.getId(), null))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.download(standard.getId(), pendingReplace.getId(), null))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.download(standard.getId(), rejected.getId(), null))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.download(standard.getId(), archived.getId(), null))
            .isInstanceOf(AccessDeniedException.class);

        // Maintainer/approver CAN list pending when includePending=true and download pending attachments for review
        authenticate("approver", AuthoritiesConstants.INST_DATA_OWNER);
        List<DataStandardAttachmentDto> maintainerList = service.list(standard.getId(), null, true);
        assertThat(maintainerList)
            .extracting(DataStandardAttachmentDto::getFileName)
            .contains("pending-new.pdf", "pending-rep.pdf", "rejected.pdf")
            .doesNotContain("archived.pdf");
        assertThat(service.download(standard.getId(), pendingCreate.getId(), null).getFileName()).isEqualTo("pending-new.pdf");
    }

    @Test
    void replaceAndDeleteApprovalPreserveActiveOnRejectAndApplyOnApprove() {
        DataStandardAttachment activeV1 = encryptedAttachment("policy-v1.pdf", "ACTIVE");
        when(attachmentRepo.findByIdAndStandard(activeV1.getId(), standard)).thenReturn(Optional.of(activeV1));
        when(attachmentRepo.findByIdForUpdate(activeV1.getId())).thenReturn(Optional.of(activeV1));

        // 1. Alice submits replacement -> PENDING_REPLACE; activeV1 untouched
        authenticate("alice", AuthoritiesConstants.DEPT_DATA_OWNER);
        MockMultipartFile pdfV2 = new MockMultipartFile("file", "policy-v2.pdf", "application/pdf", "%PDF-1.7 v2".getBytes(StandardCharsets.UTF_8));
        DataStandardAttachmentDto repDto = service.upload(standard.getId(), pdfV2, "v2", "D01", activeV1.getId(), "更新制度条款");
        assertThat(repDto.getApprovalStatus()).isEqualTo("PENDING_REPLACE");
        assertThat(activeV1.getApprovalStatus()).isEqualTo("ACTIVE");

        // Capture saved replacement entity
        var captor = org.mockito.ArgumentCaptor.forClass(DataStandardAttachment.class);
        verify(attachmentRepo, atLeastOnce()).save(captor.capture());
        DataStandardAttachment repEntity = captor.getValue();
        when(attachmentRepo.findByIdAndStandard(repEntity.getId(), standard)).thenReturn(Optional.of(repEntity));

        // Self-approval by alice must fail with 409 Conflict (including whitespace & case-insensitive login)
        assertThatThrownBy(() -> service.approve(standard.getId(), repEntity.getId(), "ok", "D01"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
            .hasMessageContaining("不能审批本人");
        authenticate(" Alice ", AuthoritiesConstants.INST_DATA_OWNER);
        assertThatThrownBy(() -> service.approve(standard.getId(), repEntity.getId(), "ok", "D01"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
            .hasMessageContaining("不能审批本人");

        // Bob rejects replacement -> activeV1 remains ACTIVE, repEntity becomes REJECTED
        authenticate("bob", AuthoritiesConstants.INST_DATA_OWNER);
        DataStandardAttachmentDto rejectedRep = service.reject(standard.getId(), repEntity.getId(), "条款需修订", "D01");
        assertThat(rejectedRep.getApprovalStatus()).isEqualTo("REJECTED");
        assertThat(activeV1.getApprovalStatus()).isEqualTo("ACTIVE");

        // 2. Alice uploads v3 replacement, Bob approves -> activeV1 ARCHIVED, v3 ACTIVE
        authenticate("alice", AuthoritiesConstants.DEPT_DATA_OWNER);
        MockMultipartFile pdfV3 = new MockMultipartFile("file", "policy-v3.pdf", "application/pdf", "%PDF-1.7 v3".getBytes(StandardCharsets.UTF_8));
        service.upload(standard.getId(), pdfV3, "v3", "D01", activeV1.getId(), "修订后重提");
        verify(attachmentRepo, atLeastOnce()).save(captor.capture());
        DataStandardAttachment repV3 = captor.getValue();
        when(attachmentRepo.findByIdAndStandard(repV3.getId(), standard)).thenReturn(Optional.of(repV3));

        authenticate("bob", AuthoritiesConstants.INST_DATA_OWNER);
        DataStandardAttachmentDto approvedV3 = service.approve(standard.getId(), repV3.getId(), "审核通过", "D01");
        assertThat(approvedV3.getApprovalStatus()).isEqualTo("ACTIVE");
        assertThat(activeV1.getApprovalStatus()).isEqualTo("ARCHIVED");

        // 3. Delete request -> reject restores ACTIVE; re-request -> approve soft-deletes to ARCHIVED (never physical delete)
        authenticate("alice", AuthoritiesConstants.DEPT_DATA_OWNER);
        DataStandardAttachmentDto pendingDel = service.requestDelete(standard.getId(), repV3.getId(), "废止旧制度", "D01");
        assertThat(pendingDel.getApprovalStatus()).isEqualTo("PENDING_DELETE");

        authenticate("bob", AuthoritiesConstants.INST_DATA_OWNER);
        DataStandardAttachmentDto rejectedDel = service.reject(standard.getId(), repV3.getId(), "暂不废止", "D01");
        assertThat(rejectedDel.getApprovalStatus()).isEqualTo("ACTIVE");

        authenticate("alice", AuthoritiesConstants.DEPT_DATA_OWNER);
        service.requestDelete(standard.getId(), repV3.getId(), "确认废止", "D01");
        authenticate("bob", AuthoritiesConstants.INST_DATA_OWNER);
        DataStandardAttachmentDto approvedDel = service.approve(standard.getId(), repV3.getId(), "同意软删", "D01");
        assertThat(approvedDel.getApprovalStatus()).isEqualTo("ARCHIVED");
        verify(attachmentRepo, never()).delete(any());
    }

    @Test
    void withdrawPendingCreateAndReplaceMarksWithdrawnAndRejectsUnauthorizedCaller() {
        DataStandardAttachment activeV1 = encryptedAttachment("policy-v1.pdf", "ACTIVE");
        when(attachmentRepo.findByIdAndStandard(activeV1.getId(), standard)).thenReturn(Optional.of(activeV1));
        when(attachmentRepo.findByIdForUpdate(activeV1.getId())).thenReturn(Optional.of(activeV1));

        // 1. Alice submits a new attachment -> PENDING_CREATE
        authenticate("alice", AuthoritiesConstants.DEPT_DATA_OWNER);
        MockMultipartFile newPdf = new MockMultipartFile("file", "draft-new.pdf", "application/pdf", "%PDF-1.7 new".getBytes(StandardCharsets.UTF_8));
        service.upload(standard.getId(), newPdf, "v1", "D01", null, "新增制度附件");
        var captor = org.mockito.ArgumentCaptor.forClass(DataStandardAttachment.class);
        verify(attachmentRepo, atLeastOnce()).save(captor.capture());
        DataStandardAttachment pendingCreate = captor.getValue();
        when(attachmentRepo.findByIdAndStandard(pendingCreate.getId(), standard)).thenReturn(Optional.of(pendingCreate));

        // Non-submitter non-admin Bob is rejected
        authenticate("bob", AuthoritiesConstants.INST_DATA_OWNER);
        assertThatThrownBy(() -> service.withdraw(standard.getId(), pendingCreate.getId(), "D01"))
            .isInstanceOf(AccessDeniedException.class);
        assertThat(pendingCreate.getApprovalStatus()).isEqualTo("PENDING_CREATE");

        // Submitter Alice (case-insensitive login) can withdraw -> WITHDRAWN
        authenticate("Alice", AuthoritiesConstants.DEPT_DATA_OWNER);
        DataStandardAttachmentDto withdrawnCreate = service.withdraw(standard.getId(), pendingCreate.getId(), "D01");
        assertThat(withdrawnCreate.getApprovalStatus()).isEqualTo("WITHDRAWN");
        assertThat(pendingCreate.getApprovalStatus()).isEqualTo("WITHDRAWN");

        // Withdrawing a non-pending (WITHDRAWN or ACTIVE) attachment fails with 409 Conflict
        assertThatThrownBy(() -> service.withdraw(standard.getId(), pendingCreate.getId(), "D01"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.withdraw(standard.getId(), activeV1.getId(), "D01"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        // Normal reader cannot list or download WITHDRAWN; maintainer with includePending=true sees audit record
        when(attachmentRepo.findByStandardOrderByCreatedDateDesc(standard)).thenReturn(List.of(activeV1, pendingCreate));
        authenticate("reader", AuthoritiesConstants.EMPLOYEE);
        assertThat(service.list(standard.getId(), null))
            .extracting(DataStandardAttachmentDto::getFileName)
            .containsExactly("policy-v1.pdf");
        assertThat(service.list(standard.getId(), null, true))
            .extracting(DataStandardAttachmentDto::getFileName)
            .containsExactly("policy-v1.pdf");
        assertThatThrownBy(() -> service.download(standard.getId(), pendingCreate.getId(), null))
            .isInstanceOf(AccessDeniedException.class);

        authenticate("alice", AuthoritiesConstants.DEPT_DATA_OWNER);
        assertThat(service.list(standard.getId(), null, true))
            .extracting(DataStandardAttachmentDto::getApprovalStatus)
            .contains("ACTIVE", "WITHDRAWN");

        // 2. Alice submits PENDING_REPLACE; OP_ADMIN can withdraw on behalf and activeV1 stays ACTIVE
        MockMultipartFile repPdf = new MockMultipartFile("file", "policy-v2.pdf", "application/pdf", "%PDF-1.7 v2".getBytes(StandardCharsets.UTF_8));
        service.upload(standard.getId(), repPdf, "v2", "D01", activeV1.getId(), "替换版本");
        verify(attachmentRepo, atLeastOnce()).save(captor.capture());
        DataStandardAttachment pendingReplace = captor.getValue();
        when(attachmentRepo.findByIdAndStandard(pendingReplace.getId(), standard)).thenReturn(Optional.of(pendingReplace));

        authenticate("opadmin", AuthoritiesConstants.OP_ADMIN);
        DataStandardAttachmentDto withdrawnReplace = service.withdraw(standard.getId(), pendingReplace.getId(), "D01");
        assertThat(withdrawnReplace.getApprovalStatus()).isEqualTo("WITHDRAWN");
        assertThat(activeV1.getApprovalStatus()).isEqualTo("ACTIVE");
    }

    @Test
    void withdrawPendingDeleteRestoresActiveAndClearsPendingFields() {
        DataStandardAttachment activeV1 = encryptedAttachment("policy-v1.pdf", "ACTIVE");
        when(attachmentRepo.findByIdAndStandard(activeV1.getId(), standard)).thenReturn(Optional.of(activeV1));
        when(attachmentRepo.findByIdForUpdate(activeV1.getId())).thenReturn(Optional.of(activeV1));

        authenticate("alice", AuthoritiesConstants.DEPT_DATA_OWNER);
        DataStandardAttachmentDto pendingDel = service.requestDelete(standard.getId(), activeV1.getId(), "误操作拟删除", "D01");
        assertThat(pendingDel.getApprovalStatus()).isEqualTo("PENDING_DELETE");
        assertThat(activeV1.getSubmittedBy()).isEqualTo("alice");
        assertThat(activeV1.getChangeReason()).isEqualTo("误操作拟删除");

        // Non-submitter Bob cannot withdraw Alice's delete request
        authenticate("bob", AuthoritiesConstants.DEPT_DATA_OWNER);
        assertThatThrownBy(() -> service.withdraw(standard.getId(), activeV1.getId(), "D01"))
            .isInstanceOf(AccessDeniedException.class);
        assertThat(activeV1.getApprovalStatus()).isEqualTo("PENDING_DELETE");

        // Submitter Alice withdraws -> restored to ACTIVE and pending submission fields cleared
        authenticate("alice", AuthoritiesConstants.DEPT_DATA_OWNER);
        DataStandardAttachmentDto restored = service.withdraw(standard.getId(), activeV1.getId(), "D01");
        assertThat(restored.getApprovalStatus()).isEqualTo("ACTIVE");
        assertThat(restored.getSubmittedBy()).isNull();
        assertThat(restored.getSubmittedAt()).isNull();
        assertThat(restored.getChangeReason()).isNull();

        // Normal reader can still download restored attachment
        authenticate("reader", AuthoritiesConstants.EMPLOYEE);
        assertThat(service.download(standard.getId(), activeV1.getId(), null).getFileName()).isEqualTo("policy-v1.pdf");
    }

    @Test
    void duplicatePendingReplaceAndDeleteDuringPendingReplaceAreRejected() {
        DataStandardAttachment activeV1 = encryptedAttachment("policy-v1.pdf", "ACTIVE");
        DataStandardAttachment archivedV0 = encryptedAttachment("policy-v0.pdf", "ARCHIVED");
        DataStandardAttachment pendingDel = encryptedAttachment("policy-del.pdf", "PENDING_DELETE");
        when(attachmentRepo.findByIdAndStandard(activeV1.getId(), standard)).thenReturn(Optional.of(activeV1));
        when(attachmentRepo.findByIdAndStandard(archivedV0.getId(), standard)).thenReturn(Optional.of(archivedV0));
        when(attachmentRepo.findByIdAndStandard(pendingDel.getId(), standard)).thenReturn(Optional.of(pendingDel));

        authenticate("alice", AuthoritiesConstants.DEPT_DATA_OWNER);
        MockMultipartFile pdfV2 = new MockMultipartFile("file", "policy-v2.pdf", "application/pdf", "%PDF-1.7 v2".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile pdfV3 = new MockMultipartFile("file", "policy-v3.pdf", "application/pdf", "%PDF-1.7 v3".getBytes(StandardCharsets.UTF_8));

        // Non-active originals (ARCHIVED / PENDING_DELETE) cannot be replaced -> 409 Conflict
        assertThatThrownBy(() -> service.upload(standard.getId(), pdfV2, "v2", "D01", archivedV0.getId(), "替换归档件"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
            .hasMessageContaining("仅现行生效附件允许提交替换申请");
        assertThatThrownBy(() -> service.upload(standard.getId(), pdfV2, "v2", "D01", pendingDel.getId(), "替换待删件"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
            .hasMessageContaining("仅现行生效附件允许提交替换申请");

        // First replacement succeeds
        DataStandardAttachmentDto rep1 = service.upload(standard.getId(), pdfV2, "v2", "D01", activeV1.getId(), "首次替换");
        assertThat(rep1.getApprovalStatus()).isEqualTo("PENDING_REPLACE");

        // Simulate in-flight PENDING_REPLACE present in DB
        when(attachmentRepo.existsBySupersedesAttachmentIdAndApprovalStatus(activeV1.getId(), "PENDING_REPLACE")).thenReturn(true);

        // Second replacement for the same original must be rejected with 409 Conflict
        assertThatThrownBy(() -> service.upload(standard.getId(), pdfV3, "v3", "D01", activeV1.getId(), "重复替换"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
            .hasMessageContaining("该原件已有待审批的替换申请，请勿重复提交");

        // Delete request for original while PENDING_REPLACE is in flight must also be rejected with 409 Conflict
        assertThatThrownBy(() -> service.requestDelete(standard.getId(), activeV1.getId(), "并发删除", "D01"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
            .hasMessageContaining("已有待审批的替换申请");
    }

    @Test
    void concurrentPendingReplaceUniqueIndexViolationTranslatesTo409ConflictWithChineseDetail() {
        DataStandardAttachment activeV1 = encryptedAttachment("policy-v1.pdf", "ACTIVE");
        when(attachmentRepo.findByIdAndStandard(activeV1.getId(), standard)).thenReturn(Optional.of(activeV1));
        when(attachmentRepo.existsBySupersedesAttachmentIdAndApprovalStatus(activeV1.getId(), "PENDING_REPLACE")).thenReturn(false);
        doThrow(new DataIntegrityViolationException("ERROR: duplicate key value violates unique constraint \"uk_std_att_pending_replace\""))
            .when(attachmentRepo)
            .flush();

        authenticate("alice", AuthoritiesConstants.DEPT_DATA_OWNER);
        MockMultipartFile pdfV2 = new MockMultipartFile("file", "policy-v2.pdf", "application/pdf", "%PDF-1.7 v2".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.upload(standard.getId(), pdfV2, "v2", "D01", activeV1.getId(), "并发重复替换"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> {
                ResponseStatusException rse = (ResponseStatusException) ex;
                assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(rse.getReason()).isEqualTo("该原件已有待审批的替换申请，请勿重复提交");
            });

        // Unrelated integrity violations must NOT be mislabeled as pending replace conflict
        doThrow(new DataIntegrityViolationException("ERROR: null value in column \"file_name\""))
            .when(attachmentRepo)
            .flush();
        assertThatThrownBy(() -> service.upload(standard.getId(), pdfV2, "v2", "D01", activeV1.getId(), "其他约束异常"))
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void staleSecondReplaceApprovalIsRejectedWithoutDualActive() {
        DataStandardAttachment activeV1 = encryptedAttachment("policy-v1.pdf", "ACTIVE");
        DataStandardAttachment rep1 = encryptedAttachment("policy-v2a.pdf", "PENDING_REPLACE");
        rep1.setSupersedesAttachmentId(activeV1.getId());
        rep1.setSubmittedBy("alice");
        DataStandardAttachment rep2 = encryptedAttachment("policy-v2b.pdf", "PENDING_REPLACE");
        rep2.setSupersedesAttachmentId(activeV1.getId());
        rep2.setSubmittedBy("carol");

        when(attachmentRepo.findByIdAndStandard(rep1.getId(), standard)).thenReturn(Optional.of(rep1));
        when(attachmentRepo.findByIdAndStandard(rep2.getId(), standard)).thenReturn(Optional.of(rep2));
        when(attachmentRepo.findByIdForUpdate(activeV1.getId())).thenReturn(Optional.of(activeV1));

        // Approver bob approves rep1 -> activeV1 archived, rep1 active
        authenticate("bob", AuthoritiesConstants.INST_DATA_OWNER);
        DataStandardAttachmentDto approved1 = service.approve(standard.getId(), rep1.getId(), "同意第一份替换", "D01");
        assertThat(approved1.getApprovalStatus()).isEqualTo("ACTIVE");
        assertThat(activeV1.getApprovalStatus()).isEqualTo("ARCHIVED");

        // Sequential/concurrent approval of stale rep2 sees activeV1 is already ARCHIVED -> rejected with 409, never dual ACTIVE
        assertThatThrownBy(() -> service.approve(standard.getId(), rep2.getId(), "同意第二份替换", "D01"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
            .hasMessageContaining("原附件已失效或已被其他替换申请归档，不能重复生效");
        assertThat(rep2.getApprovalStatus()).isEqualTo("PENDING_REPLACE");
        assertThat(rep2.getApprovedBy()).isNull();
        assertThat(List.of(activeV1, rep1, rep2).stream().filter(a -> "ACTIVE".equals(a.getApprovalStatus())).count()).isEqualTo(1L);
    }

    @Test
    void withdrawAndRejectFreeOriginalForNewReplace() {
        DataStandardAttachment activeV1 = encryptedAttachment("policy-v1.pdf", "ACTIVE");
        java.util.List<DataStandardAttachment> store = new java.util.ArrayList<>();
        store.add(activeV1);
        when(attachmentRepo.save(any(DataStandardAttachment.class))).thenAnswer(inv -> {
            DataStandardAttachment a = inv.getArgument(0);
            if (a.getId() == null) {
                a.setId(UUID.randomUUID());
            }
            if (!store.contains(a)) {
                store.add(a);
            }
            return a;
        });
        when(attachmentRepo.findByIdAndStandard(any(UUID.class), eq(standard))).thenAnswer(inv -> {
            UUID targetId = inv.getArgument(0);
            return store.stream().filter(a -> targetId.equals(a.getId())).findFirst();
        });
        when(attachmentRepo.findByIdForUpdate(any(UUID.class))).thenAnswer(inv -> {
            UUID targetId = inv.getArgument(0);
            return store.stream().filter(a -> targetId.equals(a.getId())).findFirst();
        });
        when(attachmentRepo.existsBySupersedesAttachmentIdAndApprovalStatus(any(UUID.class), anyString())).thenAnswer(inv -> {
            UUID supersedesId = inv.getArgument(0);
            String targetStatus = inv.getArgument(1);
            return store.stream()
                .anyMatch(a -> supersedesId.equals(a.getSupersedesAttachmentId()) && targetStatus.equals(a.getApprovalStatus()));
        });

        authenticate("alice", AuthoritiesConstants.DEPT_DATA_OWNER);
        MockMultipartFile pdfA = new MockMultipartFile("file", "policy-v2a.pdf", "application/pdf", "%PDF-1.7 a".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile pdfB = new MockMultipartFile("file", "policy-v2b.pdf", "application/pdf", "%PDF-1.7 b".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile pdfC = new MockMultipartFile("file", "policy-v2c.pdf", "application/pdf", "%PDF-1.7 c".getBytes(StandardCharsets.UTF_8));

        // 1. Submit repA -> blocks duplicate repB with 409 Conflict
        DataStandardAttachmentDto repA = service.upload(standard.getId(), pdfA, "v2a", "D01", activeV1.getId(), "替换A");
        assertThatThrownBy(() -> service.upload(standard.getId(), pdfB, "v2b", "D01", activeV1.getId(), "重复替换B"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
            .hasMessageContaining("已有待审批的替换申请");

        // 2. Withdraw repA -> frees original so repB succeeds
        service.withdraw(standard.getId(), repA.getId(), "D01");
        DataStandardAttachmentDto repB = service.upload(standard.getId(), pdfB, "v2b", "D01", activeV1.getId(), "撤回后重提B");
        assertThat(repB.getApprovalStatus()).isEqualTo("PENDING_REPLACE");

        // 3. Reject repB -> frees original so repC succeeds and can be approved cleanly
        authenticate("bob", AuthoritiesConstants.INST_DATA_OWNER);
        service.reject(standard.getId(), repB.getId(), "内容需补充", "D01");

        authenticate("alice", AuthoritiesConstants.DEPT_DATA_OWNER);
        DataStandardAttachmentDto repC = service.upload(standard.getId(), pdfC, "v2c", "D01", activeV1.getId(), "驳回后重提C");
        assertThat(repC.getApprovalStatus()).isEqualTo("PENDING_REPLACE");

        authenticate("bob", AuthoritiesConstants.INST_DATA_OWNER);
        DataStandardAttachmentDto approvedC = service.approve(standard.getId(), repC.getId(), "复核通过", "D01");
        assertThat(approvedC.getApprovalStatus()).isEqualTo("ACTIVE");
        assertThat(activeV1.getApprovalStatus()).isEqualTo("ARCHIVED");
    }

    @Test
    void strictModeBlocksSubmitterSelfRejectAcrossPendingTypesAndRelaxedPermits() {
        DataStandardAttachment pendingCreate = encryptedAttachment("create.pdf", "PENDING_CREATE");
        pendingCreate.setSubmittedBy("alice");
        DataStandardAttachment pendingReplace = encryptedAttachment("replace.pdf", "PENDING_REPLACE");
        pendingReplace.setSubmittedBy("alice");
        DataStandardAttachment pendingDelete = encryptedAttachment("delete.pdf", "PENDING_DELETE");
        pendingDelete.setSubmittedBy("alice");

        when(attachmentRepo.findByIdAndStandard(pendingCreate.getId(), standard)).thenReturn(Optional.of(pendingCreate));
        when(attachmentRepo.findByIdAndStandard(pendingReplace.getId(), standard)).thenReturn(Optional.of(pendingReplace));
        when(attachmentRepo.findByIdAndStandard(pendingDelete.getId(), standard)).thenReturn(Optional.of(pendingDelete));

        // Strict mode: submitter cannot approve or reject their own request (including trimmed & case-insensitive login)
        pendingCreate.setSubmittedBy(" alice ");
        authenticate(" Alice ", AuthoritiesConstants.INST_DATA_OWNER);
        for (DataStandardAttachment att : List.of(pendingCreate, pendingReplace, pendingDelete)) {
            assertThatThrownBy(() -> service.approve(standard.getId(), att.getId(), "自审批", "D01"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                .hasMessageContaining("不能审批本人");
            assertThatThrownBy(() -> service.reject(standard.getId(), att.getId(), "自驳回", "D01"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                .hasMessageContaining("不能驳回本人");
            assertThat(att.getApprovalStatus()).startsWith("PENDING_");
            assertThat(att.getApprovedBy()).isNull();
        }

        // Strict mode: another reviewer CAN reject
        authenticate("bob", AuthoritiesConstants.INST_DATA_OWNER);
        DataStandardAttachmentDto rejectedByBob = service.reject(standard.getId(), pendingCreate.getId(), "退回修改", "D01");
        assertThat(rejectedByBob.getApprovalStatus()).isEqualTo("REJECTED");

        // Relaxed mode: submitter self-reject is permitted
        GovernanceProperties relaxedProps = new GovernanceProperties();
        relaxedProps.setRelaxed(true);
        service.setGovernanceProperties(relaxedProps);

        authenticate("alice", AuthoritiesConstants.DEPT_DATA_OWNER);
        DataStandardAttachmentDto selfRejectedInRelaxed = service.reject(standard.getId(), pendingReplace.getId(), "宽松模式驳回", "D01");
        assertThat(selfRejectedInRelaxed.getApprovalStatus()).isEqualTo("REJECTED");
        DataStandardAttachmentDto selfRejectedDeleteInRelaxed = service.reject(standard.getId(), pendingDelete.getId(), "取消删除", "D01");
        assertThat(selfRejectedDeleteInRelaxed.getApprovalStatus()).isEqualTo("ACTIVE");
    }

    private DataStandardAttachment encryptedAttachment(String fileName, String status) {
        SecretKey key = DataStandardCrypto.buildKey(props.getEncryptionKey());
        byte[] iv = DataStandardCrypto.randomIv();
        byte[] plain = ("%PDF-1.7 " + fileName).getBytes(StandardCharsets.UTF_8);
        byte[] cipher = DataStandardCrypto.encrypt(plain, key, iv);
        DataStandardAttachment att = new DataStandardAttachment();
        att.setId(UUID.randomUUID());
        att.setStandard(standard);
        att.setFileName(fileName);
        att.setContentType("application/pdf");
        att.setFileSize(plain.length);
        att.setIv(iv);
        att.setCipherBlob(cipher);
        att.setApprovalStatus(status);
        att.setVersion("v1");
        return att;
    }

    private void authenticate(String username, String... roles) {
        var auths = java.util.Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(username, "n/a", auths));
    }
}
