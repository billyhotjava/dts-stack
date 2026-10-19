package com.yuzhi.dts.platform.service.modeling.imports.check;

import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelImportToolIdentity;
import java.io.IOException;
import java.io.OutputStream;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/** Writes text cells only; package-controlled strings never become spreadsheet formulas. */
final class ModelPackageCheckWorkbook {
    private ModelPackageCheckWorkbook() {}

    static void write(ModelPackageOfflineCheck.Report report, ModelPackageOfflineCheck.PackResult packed, OutputStream out) throws IOException {
        try (var workbook = new XSSFWorkbook()) {
            Sheet summary = workbook.createSheet("汇总");
            row(summary, 0, "规则", report.rules(), "工具版本", ModelImportToolIdentity.version(), "提交", ModelImportToolIdentity.commit());
            row(summary, 1, "业务模型", report.models(), "技术对象", report.technicalNodes(), "错误", report.errors(), "警告", report.warnings());
            if (packed != null) row(summary, 2, "交付 ZIP", packed.outputPath(), "SHA256", packed.archiveSha256());
            row(summary, 4, "级别", "错误码", "原因", "修复建议", "涉及模型", "涉及文件", "数量");
            int index = 5;
            for (var cause : report.rootCauses()) row(summary, index++, cause.severity(), cause.code(), cause.message(),
                cause.recoveryAction(), String.join("\n", cause.models()), String.join("\n", cause.files()), cause.occurrences());
            Sheet details = workbook.createSheet("问题明细");
            row(details, 0, "级别", "错误码", "模型", "文件", "行号", "问题", "修复建议");
            index = 1;
            for (var finding : report.findings()) row(details, index++, finding.severity(), finding.code(), finding.model(),
                finding.file(), finding.line(), finding.message(), finding.recoveryAction());
            summary.createFreezePane(0, 5);
            details.createFreezePane(0, 1);
            workbook.write(out);
        }
    }

    private static void row(Sheet sheet, int index, Object... values) {
        Row row = sheet.createRow(index);
        for (int column = 0; column < values.length; column++) {
            String text = values[column] == null ? "" : String.valueOf(values[column]);
            row.createCell(column).setCellValue(text.length() > 32_767 ? text.substring(0, 32_764) + "…" : text);
        }
    }
}
