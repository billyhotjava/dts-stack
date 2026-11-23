package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class AttachmentSignatureValidatorTest {

    @Test
    void validateAcceptsDocxSignature() {
        byte[] docxBytes = new byte[] {0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x06, 0x00};
        String mime = AttachmentSignatureValidator.validate("docx", docxBytes);
        assertThat(mime)
            .isEqualTo("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
    }

    @Test
    void validateAcceptsPdfSignature() {
        byte[] pdfBytes = "%PDF-1.7\n".getBytes(StandardCharsets.US_ASCII);
        String mime = AttachmentSignatureValidator.validate("pdf", pdfBytes);
        assertThat(mime).isEqualTo("application/pdf");
    }

    @Test
    void validateAcceptsPdfWithUtf8Bom() {
        byte[] bomPdf = new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, '%', 'P', 'D', 'F', '-', '1', '.', '7'};
        assertThat(AttachmentSignatureValidator.validate("pdf", bomPdf)).isEqualTo("application/pdf");
    }

    @Test
    void validateRejectsExecutableMasqueradingAsDocx() {
        byte[] exeBytes = new byte[] {0x4D, 0x5A, 0x31, 0x32, 0x00, 0x00};
        assertThatThrownBy(() -> AttachmentSignatureValidator.validate("docx", exeBytes))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("禁止上传");
    }

    @Test
    void validateAcceptsUtf8TextFiles() {
        byte[] textBytes = "中文内容\nSecond Line".getBytes(StandardCharsets.UTF_8);
        String mime = AttachmentSignatureValidator.validate("txt", textBytes);
        assertThat(mime).isEqualTo("text/plain; charset=utf-8");
    }

    @Test
    void validateAcceptsLongUtf8ChineseTextCrossingSampleBoundary() {
        String repeated = "数据标准规范说明".repeat(600);
        byte[] textBytes = repeated.getBytes(StandardCharsets.UTF_8);
        assertThat(textBytes.length).isGreaterThan(8192);
        assertThat(AttachmentSignatureValidator.validate("md", textBytes)).isEqualTo("text/markdown; charset=utf-8");
    }

    @Test
    void validateAcceptsGb18030ChineseTextFiles() {
        byte[] gbkBytes = "数据治理标准规范文档".getBytes(Charset.forName("GB18030"));
        assertThat(AttachmentSignatureValidator.validate("txt", gbkBytes)).isEqualTo("text/plain; charset=utf-8");
    }

    @Test
    void validateRejectsBinaryMasqueradingAsText() {
        byte[] binaryBytes = new byte[] {0x00, 0x01, 0x02, 0x03, 0x04};
        assertThatThrownBy(() -> AttachmentSignatureValidator.validate("txt", binaryBytes))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不匹配");
    }
}
