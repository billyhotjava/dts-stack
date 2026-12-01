package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;

class ReportWordRendererTest {

    private final ReportWordRenderer renderer = new ReportWordRenderer();

    @Test
    void rendersMarkdownHeadingsBulletsAndTablesWithChineseContent() throws Exception {
        String markdown = """
                # 季度分析报告

                ## 核心指标
                本季度整体运行平稳，**核心指标**达标。

                ### 明细汇总
                | 部门 | 指标数 | 达标率 |
                | --- | ---: | :---: |
                | 研发中心 | 12 | 98.5% |
                | 运营部 | 8 | 95.0% |

                - 复核重点指标口径
                * 跟踪异常波动项
                1. 完成月度复盘
                """;

        byte[] bytes = renderer.renderMarkdown("季度分析报告", markdown);

        assertThat(bytes).startsWith(new byte[] { 'P', 'K' });
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            List<String> paragraphs = doc.getParagraphs().stream()
                    .map(XWPFParagraph::getText)
                    .filter(text -> !text.isBlank())
                    .toList();
            assertThat(paragraphs).contains("季度分析报告", "核心指标", "明细汇总");
            assertThat(paragraphs).anyMatch(text -> text.contains("核心指标") && text.contains("达标"));
            assertThat(paragraphs).anyMatch(text -> text.contains("复核重点指标口径"));
            assertThat(paragraphs).anyMatch(text -> text.contains("跟踪异常波动项"));
            assertThat(paragraphs).anyMatch(text -> text.contains("1. 完成月度复盘"));

            assertThat(doc.getTables()).hasSize(1);
            XWPFTable table = doc.getTables().get(0);
            assertThat(table.getNumberOfRows()).isEqualTo(3);
            assertThat(table.getRow(0).getCell(0).getText()).isEqualTo("部门");
            assertThat(table.getRow(0).getCell(2).getText()).isEqualTo("达标率");
            assertThat(table.getRow(1).getCell(0).getText()).isEqualTo("研发中心");
            assertThat(table.getRow(1).getCell(1).getText()).isEqualTo("12");
            assertThat(table.getRow(2).getCell(0).getText()).isEqualTo("运营部");
        }
    }

    @Test
    void rendersEmptyAndNullMarkdownGracefully() throws Exception {
        byte[] bytes = renderer.renderMarkdown(null, null);

        assertThat(bytes).startsWith(new byte[] { 'P', 'K' });
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            assertThat(doc.getParagraphs()).isNotEmpty();
        }
    }

    @Test
    void rendersTableForAdHocAnalysisExport() throws Exception {
        List<String> columns = List.of("部门", "金额", "备注");
        List<List<Object>> rows = List.of(
                Arrays.asList("研发", new BigDecimal("12345.67"), "正常"),
                Arrays.asList("市场", 88, null)
        );

        byte[] bytes = renderer.renderTable("部门费用明细", columns, rows);

        assertThat(bytes).startsWith(new byte[] { 'P', 'K' });
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            assertThat(doc.getParagraphs().get(0).getText()).isEqualTo("部门费用明细");
            assertThat(doc.getTables()).hasSize(1);
            XWPFTable table = doc.getTables().get(0);
            assertThat(table.getNumberOfRows()).isEqualTo(3);
            assertThat(table.getRow(0).getCell(0).getText()).isEqualTo("部门");
            assertThat(table.getRow(0).getCell(1).getText()).isEqualTo("金额");
            assertThat(table.getRow(1).getCell(0).getText()).isEqualTo("研发");
            assertThat(table.getRow(1).getCell(1).getText()).isEqualTo("12345.67");
            assertThat(table.getRow(2).getCell(2).getText()).isEmpty();
        }
    }
}
