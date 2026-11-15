package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.platform.config.DataStandardProperties;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.junit.jupiter.api.Test;

class LegacyWordAttachmentTest {
    @Test
    void defaultAttachmentPolicyIncludesLegacyWord() {
        assertThat(new DataStandardProperties().getAttachment().getAllowedExtensions()).contains("doc");
    }

    @Test
    void recognizesWordCompoundDocument() throws Exception {
        assertThat(AttachmentSignatureValidator.validate("doc", compound("WordDocument")))
            .isEqualTo("application/msword");
    }

    @Test
    void rejectsExcelRenamedAsWord() throws Exception {
        byte[] data = compound("Workbook");
        assertThatThrownBy(() -> AttachmentSignatureValidator.validate("doc", data))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("doc");
    }

    @Test
    void rejectsPdfRenamedAsWord() {
        assertThatThrownBy(() -> AttachmentSignatureValidator.validate("doc", "%PDF-1.7".getBytes()))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private byte[] compound(String stream) throws Exception {
        try (POIFSFileSystem fs = new POIFSFileSystem(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            fs.createDocument(new ByteArrayInputStream(new byte[128]), stream);
            fs.writeFilesystem(output);
            return output.toByteArray();
        }
    }
}
