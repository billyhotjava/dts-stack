package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class CsvParseServiceTest {

    private final CsvParseService service = new CsvParseService();

    @Test
    void parseShouldSupportQuotedCommasQuotesAndMultilineFields() throws Exception {
        String csv = "\uFEFF项目名称,金额,备注\n"
            + "\"一期,二期\",123,\"他说\"\"通过\"\"\"\n"
            + "\"跨行项目\",45.67,\"第一行\n第二行\"\n";

        var result = service.parse(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));

        assertThat(result.totalRows()).isEqualTo(2);
        assertThat(result.columns()).extracting("name").containsExactly("project_name", "amount", "remark");
        // S10DC-173: CSV keeps the original header text as label, like Excel does
        assertThat(result.columns()).extracting("label").containsExactly("项目名称", "金额", "备注");
        assertThat(result.rows().get(0)).containsExactly("一期,二期", "123", "他说\"通过\"");
        assertThat(result.rows().get(1)).containsExactly("跨行项目", "45.67", "第一行\n第二行");
    }

    @Test
    void parseHeadersShouldReturnSafeNamesAndSampleTypes() throws Exception {
        String csv = "Project Name,Cost,Cost\nAlpha,88,99\n";

        var columns = service.parseHeaders(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));

        assertThat(columns).extracting("name").containsExactly("project_name", "cost", "cost_2");
        assertThat(columns).extracting("type").containsExactly("string", "long", "long");
    }

    @Test
    void sparseRecordsCannotBypassTheNormalizedCellBudget() {
        String headers = java.util.stream.IntStream.range(0, 1000)
            .mapToObj(index -> "column_" + index).collect(java.util.stream.Collectors.joining(","));
        String csv = headers + "\n" + "value\n".repeat(2001);
        assertThatThrownBy(() -> service.parse(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8))))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("CSV").hasMessageContaining("单元格");
    }

    @Test
    void supportsQuotedHeadersAfterTheUtf8BomAndAnEmptyQuotedFinalRecord() throws Exception {
        String csv = "\uFEFF\"编号\"\n\"\"";
        var parsed = service.parse(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));
        assertThat(parsed.totalRows()).isEqualTo(1);
        assertThat(parsed.rows().getFirst()).containsExactly("");
        assertThat(parsed.columns().getFirst().label()).isEqualTo("编号");
    }

    @Test
    void rejectsAmbiguousQuotesRatherThanChangingRecordBoundariesOrValues() {
        for (String record : java.util.List.of("1,ab\"cd\"ef", "1,\"closed\"suffix")) {
            String csv = "id,note\n" + record + "\n";
            assertThatThrownBy(() -> service.parse(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("CSV").hasMessageContaining("引号");
        }
    }
}
