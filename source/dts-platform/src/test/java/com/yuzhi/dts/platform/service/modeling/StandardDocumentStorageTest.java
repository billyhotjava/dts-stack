package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.config.DataStandardProperties;
import com.yuzhi.dts.platform.domain.modeling.DataStandard;
import com.yuzhi.dts.platform.domain.modeling.DataStandardAttachment;
import com.yuzhi.dts.platform.repository.modeling.DataStandardAttachmentRepository;
import com.yuzhi.dts.platform.repository.modeling.DataStandardRepository;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class StandardDocumentStorageTest {
    @Test
    void encryptedLegacyWordRoundTripPreservesBytesFilenameAndVersion() throws Exception {
        UUID standardId = UUID.randomUUID();
        DataStandard standard = new DataStandard();
        standard.setId(standardId);
        standard.setCurrentVersion("v1");
        DataStandardRepository standards = mock(DataStandardRepository.class);
        DataStandardAttachmentRepository attachments = mock(DataStandardAttachmentRepository.class);
        DataStandardSecurity security = mock(DataStandardSecurity.class);
        when(standards.findById(standardId)).thenReturn(Optional.of(standard));
        when(attachments.save(any(DataStandardAttachment.class))).thenAnswer(invocation -> {
            DataStandardAttachment value = invocation.getArgument(0);
            value.setId(UUID.randomUUID());
            return value;
        });
        DataStandardProperties config = new DataStandardProperties();
        config.setEncryptionKey(Base64.getEncoder().encodeToString(new byte[32]));
        DataStandardAttachmentService service = new DataStandardAttachmentService(standards, attachments, config, security);
        byte[] bytes;
        try (POIFSFileSystem fs = new POIFSFileSystem(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            fs.createDocument(new ByteArrayInputStream(new byte[128]), "WordDocument");
            fs.writeFilesystem(output);
            bytes = output.toByteArray();
        }
        var uploaded = service.upload(standardId, new MockMultipartFile("file", "项目数据标准.doc", "application/msword", bytes), "v2", "DEPT");
        var argument = org.mockito.ArgumentCaptor.forClass(DataStandardAttachment.class);
        verify(attachments).save(argument.capture());
        DataStandardAttachment stored = argument.getValue();
        assertThat(stored.getCipherBlob()).isNotEqualTo(bytes);
        assertThat(stored.getSha256()).isEqualTo(DataStandardCrypto.sha256(bytes));
        stored.setApprovalStatus("ACTIVE");
        when(attachments.findByIdAndStandard(uploaded.getId(), standard)).thenReturn(Optional.of(stored));
        var downloaded = service.download(standardId, uploaded.getId(), "DEPT");
        assertThat(downloaded.getData()).isEqualTo(bytes);
        assertThat(downloaded.getFileName()).isEqualTo("项目数据标准.doc");
        assertThat(downloaded.getContentType()).isEqualTo("application/msword");
        assertThat(uploaded.getVersion()).isEqualTo("v2");
        verify(security).ensureWritable(standard, "DEPT");
        verify(security).ensureReadable(standard, "DEPT");
    }

    @Test
    void rejectsMissingEncryptionConfigurationWithoutSavingAnAttachment() {
        UUID standardId = UUID.randomUUID();
        DataStandard standard = new DataStandard();
        DataStandardRepository standards = mock(DataStandardRepository.class);
        DataStandardAttachmentRepository attachments = mock(DataStandardAttachmentRepository.class);
        when(standards.findById(standardId)).thenReturn(Optional.of(standard));
        var service = new DataStandardAttachmentService(standards, attachments, new DataStandardProperties(), mock(DataStandardSecurity.class));
        assertThatThrownBy(() -> service.upload(standardId, new MockMultipartFile("file", "a.pdf", "application/pdf", "%PDF-1.7".getBytes()), "v1", "DEPT"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("加密密钥");
        verifyNoInteractions(attachments);
    }
}
