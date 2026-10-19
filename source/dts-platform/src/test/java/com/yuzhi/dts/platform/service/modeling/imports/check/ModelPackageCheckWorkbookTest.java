package com.yuzhi.dts.platform.service.modeling.imports.check;

import static org.assertj.core.api.Assertions.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class ModelPackageCheckWorkbookTest {
    @Test void createsAReadableWorkbookWithRootCausesAndNoExecutableFormulaCells() throws Exception {
        var report = new ModelPackageOfflineCheck.Report("rules", "demo.zip", "a".repeat(64), 2, 0, 1, 0,
            List.of(new ModelPackageOfflineCheck.Finding("ERROR", "CODE", "=HYPERLINK(\"evil\")", "=1+2")));
        var bytes = new ByteArrayOutputStream();
        ModelPackageCheckWorkbook.write(report, null, bytes);
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes.toByteArray()))) {
            assertThat(workbook.getNumberOfSheets()).isEqualTo(2);
            var details = workbook.getSheet("问题明细");
            assertThat(details.getRow(1).getCell(2).getCellType()).isEqualTo(CellType.STRING);
            assertThat(details.getRow(1).getCell(2).getStringCellValue()).startsWith("=HYPERLINK");
            assertThat(workbook.getSheet("汇总").getLastRowNum()).isEqualTo(5);
        }
    }
}
