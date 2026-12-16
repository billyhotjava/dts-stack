package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.Test;

class ResFileParserTest {
    static byte[] sample(String... times) throws Exception {
        var lines = Files.readAllLines(Path.of("src/main/resources/wind/res-01.tsv")).subList(1, 190);
        var codes = new ArrayList<String>();
        var units = new ArrayList<String>();
        for (var line : lines) {
            var cells = line.split("\t");
            codes.add(cells[0]);
            units.add(cells[1]);
        }
        Collections.swap(codes, 0, 1);
        Collections.swap(units, 0, 1);
        var result = new StringBuilder("\uFEFF\r\n").append(String.join("\t", codes)).append("\r\n")
            .append(String.join("\t", units)).append("\r\n");
        for (String time : times) result.append(" 1.42E+01\t").append(time).append("\t0".repeat(187)).append("\r\n");
        return result.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void acceptsReorderedColumnsAndFlagsTimeGapsBeyondPreview() throws Exception {
        var parsed = ResFileParser.parse(sample("50.0", "50.1", "50.3"), "case.res", 1);
        assertThat(parsed.preview()).hasSize(1);
        assertThat(parsed.columns().get(1).name()).isEqualTo("time_s");
        var p = parsed.profile();
        assertThat(p.rowCount()).isEqualTo(3);
        assertThat(p.firstMismatchLine()).isEqualTo(6);
        assertThat(p.stepMismatchCount()).isOne();
        assertThat(p.channels().get(0).mean()).isEqualTo(14.2);
        assertThat(p.channels().get(2).zeros()).isEqualTo(3);
        assertThat(p.notProvided()).hasSize(12);
        assertThat(p.notProvided()).allMatch(v -> "RESERVED".equals(v.status()));
        assertThat(p.channels()).filteredOn(c -> "PENDING".equals(c.variable().status())).hasSize(123);
        assertThat(p.channels()).filteredOn(c -> "DEFINED".equals(c.variable().status())).hasSize(66);
    }

    @Test
    void readSourceRowReadsTargetLineWithoutFullFileScanAndPreservesRawCells() throws Exception {
        byte[] bytes = sample("50.0", "50.1");
        var row = ResFileParser.readSourceRow(bytes, "case.res", 4);
        assertThat(row.headers()).hasSize(189);
        assertThat(row.headers().get(0)).isEqualTo("Wind1VelX");
        assertThat(row.headers().get(1)).isEqualTo("Time");
        assertThat(row.values().get(0)).isEqualTo(" 1.42E+01");
        assertThat(row.values().get(1)).isEqualTo("50.0");

        assertThatThrownBy(() -> ResFileParser.readSourceRow(bytes, "case.res", 3))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("数据行号");
        assertThatThrownBy(() -> ResFileParser.readSourceRow(bytes, "case.res", 99))
            .isInstanceOf(java.util.NoSuchElementException.class)
            .hasMessage("FILE_SOURCE_ROW_NOT_FOUND");
    }

    @Test
    void rejectsInvalidHeaderUnitWidthAndDataWithPhysicalLocation() throws Exception {
        String text = new String(sample("50", "50.1"), StandardCharsets.UTF_8);
        invalid(text.replace("Wind1VelX", "Time"), "第 2 行", "重复");
        invalid(text.replaceFirst("m/s", "km/h"), "第 3 行", "Wind1VelX", "(m/s)");
        invalid(text.replace("\t50.1\t", "\t"), "第 5 行", "189");
        invalid(text.replace("\t50.1\t", "\t50\t"), "第 5 行", "重复");
        invalid(text.replace("\t50.1\t", "\t49\t"), "第 5 行", "倒序");
        for (String value : List.of("", "NaN", "Infinity", "1e500", "0x1.0p1")) {
            invalid(text.replace("\t50.1\t", "\t" + value + "\t"), "第 5 行", "Time");
        }
        invalid(text.replace(" 1.42E+01\t50.1", "\n 1.42E+01\t50.1"), "第 5 行", "空行");
        assertThat(ResFileParser.parse((text + "\n \n").getBytes(StandardCharsets.UTF_8), "case.res", 1)
            .profile().rowCount()).isEqualTo(2);
    }

    @Test
    void keepsSmallTermsWhenLargeLoadsCancel() throws Exception {
        String text = new String(sample("1","2","3"), StandardCharsets.UTF_8)
            .replace(" 1.42E+01\t1", "1e16\t1").replace(" 1.42E+01\t2", "1\t2").replace(" 1.42E+01\t3", "-1e16\t3");
        assertThat(ResFileParser.parse(text.getBytes(StandardCharsets.UTF_8), "case.res", 1)
            .profile().channels().get(0).mean()).isEqualTo(1.0 / 3);
    }

    @Test
    void identifiesFirstRowExceedingTheCellBudget() throws Exception {
        var times = java.util.stream.IntStream.rangeClosed(0,10582).mapToObj(Integer::toString).toArray(String[]::new);
        invalid(new String(sample(times), StandardCharsets.UTF_8), "第 10586 行", "10582");
    }

    private void invalid(String text, String... details) {
        var check = assertThatThrownBy(() -> ResFileParser.parse(text.getBytes(StandardCharsets.UTF_8), "case.res", 1))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("case.res");
        for (String detail : details) check.hasMessageContaining(detail);
    }

    @Test
    void matchesAllAvailableSeedFilesAgainstIndependentWorkbook() throws Exception {
        Path root = Path.of("../../worklog/cepri");
        Path data = root.resolve("req/seed_data");
        assumeTrue(Files.isDirectory(data), "Private RES sample set is not installed");
        int zeros = 0, total = 0;
        try (var book = WorkbookFactory.create(root.resolve("phase1/RES变量字典与验收基线.xlsx").toFile(), null, true)) {
            var files = book.getSheet("文件清单");
            var expected = book.getSheet("逐列核对");
            for (int i = 0; i < 25; i++) {
                var file = files.getRow(i + 4);
                String name = file.getCell(1).getStringCellValue();
                byte[] plain = Files.readAllBytes(data.resolve(name));
                assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(plain)))
                    .isEqualTo(file.getCell(10).getStringCellValue());
                var parsed = ResFileParser.parse(plain, name, 20);
                var p = parsed.profile();
                assertThat(p.firstDataLine()).isEqualTo(4);
                assertThat(p.channels()).hasSize(189);
                assertThat(p.rowCount()).isEqualTo(6001);
                assertThat(parsed.preview()).hasSize(20);
                assertThat(p.startTime()).isEqualByComparingTo("50");
                assertThat(p.endTime()).isEqualByComparingTo("650");
                assertThat(p.firstStep()).isEqualByComparingTo("0.1");
                assertThat(p.stepMismatchCount()).isZero();
                total += p.rowCount();
                for (var c : p.channels()) {
                    var row = expected.getRow(3 + i * 189 + c.sourceColumn());
                    assertThat(c.variable().code()).isEqualTo(row.getCell(1).getStringCellValue());
                    assertThat(c.variable().unit()).isEqualTo(row.getCell(2).getStringCellValue());
                    var actual = new double[]{c.first(), c.last(), c.min(), c.max(), c.mean()};
                    for (int j = 0; j < actual.length; j++) {
                        double value = row.getCell(3 + j).getNumericCellValue();
                        double tolerance = Math.max(1e-9, Math.abs(value) * 1e-10);
                        assertThat(actual[j]).as("%s %s #%d", name, c.variable().code(), j)
                            .isCloseTo(value, within(tolerance));
                    }
                    assertThat(c.zeros()).as("%s %s zeros", name, c.variable().code())
                        .isEqualTo((int) Math.round(row.getCell(8).getNumericCellValue()));
                    assertThat(c.count()).as("%s %s count", name, c.variable().code())
                        .isEqualTo((int) Math.round(row.getCell(9).getNumericCellValue()));
                    if (c.zeros() == c.count()) zeros++;
                }
            }
        }
        assertThat(total).isEqualTo(150025);
        assertThat(zeros).isEqualTo(77);
    }
}
