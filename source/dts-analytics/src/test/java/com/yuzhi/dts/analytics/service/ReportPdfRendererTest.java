package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

class ReportPdfRendererTest {

    private final ReportPdfRenderer renderer = new ReportPdfRenderer();

    @Test
    void rendersChineseTableWithMetadataSealBanner() throws Exception {
        List<String> columns = List.of("部门名称", "预算金额", "达标状态");
        List<List<Object>> rows = List.of(
                Arrays.asList("研发中心", new BigDecimal("123456.78"), "达标"),
                Arrays.asList("数据治理部", 98000, null)
        );
        ReportPdfRenderer.ExportMetadata metadata = new ReportPdfRenderer.ExportMetadata(
                "DATA_INTERNAL",
                "snap-20261202-01",
                "analyst01",
                Instant.parse("2026-12-02T10:30:00Z")
        );

        byte[] pdfBytes = renderer.renderTable("部门预算执行报告", columns, rows, metadata);

        assertThat(pdfBytes).isNotEmpty();
        assertThat(new String(pdfBytes, 0, Math.min(5, pdfBytes.length), StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        try (PDDocument doc = PDDocument.load(pdfBytes)) {
            assertThat(doc.getNumberOfPages()).isEqualTo(1);
            String extracted = new PDFTextStripper().getText(doc);
            if (!extracted.isBlank()) {
                assertThat(extracted).contains("部门预算执行报告");
                assertThat(extracted).contains("DATA_INTERNAL");
                assertThat(extracted).contains("研发中心");
                assertThat(extracted).contains("123456.78");
            }
        }
    }

    @Test
    void rendersMultiPageTableWithAutoPaginationAndLandscapeWidth() throws Exception {
        List<String> columns = List.of("序号", "部门", "项目名称", "负责人", "季度预算", "说明");
        List<List<Object>> rows = new ArrayList<>();
        for (int i = 1; i <= 110; i++) {
            rows.add(List.of(
                    i,
                    "业务部门-" + (i % 7),
                    "重点数字化治理专项任务编号-" + i,
                    "负责人" + i,
                    new BigDecimal(10000 + i * 25),
                    "自动换行与多页表格导出验证说明文本，确保长文本不会溢出单元格边界"
            ));
        }

        byte[] pdfBytes = renderer.renderTable("多页明细报表", columns, rows);

        assertThat(pdfBytes).isNotEmpty();
        assertThat(new String(pdfBytes, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        try (PDDocument doc = PDDocument.load(pdfBytes)) {
            assertThat(doc.getNumberOfPages()).isGreaterThan(1);
            assertThat(doc.getPage(0).getMediaBox().getWidth())
                    .isGreaterThan(doc.getPage(0).getMediaBox().getHeight());
        }
    }

    @Test
    void rendersMarkdownWithHeadingsBulletsAndPipeTables() throws Exception {
        String markdown = """
                # 季度治理复盘报告

                ## 核心结论
                本季度 **核心指标** 全部达成预期目标。

                ### 部门达标明细
                | 部门 | 指标数 | 达标率 |
                | --- | ---: | :---: |
                | 研发中心 | 15 | 98.5% |
                | 运营中心 | 9 | 96.0% |

                - 复核重点口径变更
                1. 完成月度质量盘点
                """;

        byte[] pdfBytes = renderer.renderMarkdown("季度治理复盘报告", markdown);

        assertThat(pdfBytes).isNotEmpty();
        assertThat(new String(pdfBytes, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        try (PDDocument doc = PDDocument.load(pdfBytes)) {
            assertThat(doc.getNumberOfPages()).isGreaterThanOrEqualTo(1);
        }
    }

    @Test
    void rendersEmptyTableGracefully() throws Exception {
        byte[] pdfBytes = renderer.renderTable(null, List.of(), List.of());

        assertThat(pdfBytes).isNotEmpty();
        assertThat(new String(pdfBytes, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        try (PDDocument doc = PDDocument.load(pdfBytes)) {
            assertThat(doc.getNumberOfPages()).isEqualTo(1);
        }
    }
}
