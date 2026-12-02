package com.yuzhi.dts.platform.service.modeling;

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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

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

        // Self-approval by alice must fail
        assertThatThrownBy(() -> service.approve(standard.getId(), repEntity.getId(), "ok", "D01"))
            .isInstanceOf(IllegalStateException.class)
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

        // Withdrawing a non-pending (WITHDRAWN or ACTIVE) attachment fails
        assertThatThrownBy(() -> service.withdraw(standard.getId(), pendingCreate.getId(), "D01"))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.withdraw(standard.getId(), activeV1.getId(), "D01"))
            .isInstanceOf(IllegalStateException.class);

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
