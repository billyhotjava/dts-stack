package com.yuzhi.dts.ingestion.service.etl;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.FormulaError;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.springframework.stereotype.Service;

/** Original uploaded values, before target type adaptation or model expressions. */
@Service
public class FileSourceRowService {
    public record Request(
        @NotBlank @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_-]{0,127}") String fileId,
        @NotBlank @Pattern(regexp = "[a-fA-F0-9]{64}") String fileChecksum,
        @Min(1) @Max(FileParsingLimits.MAX_ROWS + 1) int rowNumber,
        @Size(max = 31) String sheetName,
        @Min(0) Integer sheetIndex
    ) {}

    public record SourceCell(
        int columnIndex, String address, String type, String value,
        String formula, String cachedType, String numberFormat
    ) {}

    // This DTO contains uploaded data only. It must never carry connection settings or storage paths.
    public record SourceRow(
        String fileId, String fileChecksum, String fileType, String sheetName, Integer sheetIndex,
        int rowNumber, String rowNumberKind, List<SourceCell> headerCells, List<SourceCell> cells
    ) {}

    private final FileUploadService uploads;
    private final CsvParseService csv;

    public FileSourceRowService(FileUploadService uploads, CsvParseService csv) {
        this.uploads = uploads;
        this.csv = csv;
    }

    public SourceRow lookup(Request request) {
        return uploads.inspectManagedUpload(request.fileId(), request.fileChecksum(), (upload, plain) -> {
            String name = Path.of(upload.hostPath()).getFileName().toString().toLowerCase(Locale.ROOT);
            if (name.endsWith(".res.enc")) {
                if (request.sheetIndex() != null || request.sheetName() != null) throw new IllegalArgumentException("RES 文件没有工作表");
                var profile = ResFileParser.parse(plain, upload.fileId(), 0).profile();
                if (request.rowNumber() < profile.firstDataLine()) throw new IllegalArgumentException("请输入 RES 数据行号");
                var headers = profile.channels().stream().map(channel -> channel.variable().code()).toList();
                var row = ResFileParser.physicalLine(plain, request.rowNumber());
                return new SourceRow(upload.fileId(), upload.fileHash(), "res", null, null, request.rowNumber(),
                    "RES_PHYSICAL_LINE", csvCells(headers, headers.size()), csvCells(row, row.size()));
            }
            if (name.endsWith(".csv.enc")) return readCsv(upload, plain, request);
            if (name.endsWith(".xlsx.enc") || name.endsWith(".xls.enc")) return readExcel(upload, plain, request);
            throw new IllegalArgumentException("上传文件格式不支持原值查询");
        });
    }

    private SourceRow readExcel(FileUploadService.ManagedUpload upload, byte[] plain, Request request) {
        try (var operation = FileParsingLimits.operation(); Workbook workbook = FileParsingLimits.workbook(plain)) {
            Sheet sheet = selectSheet(workbook, request);
            FileParsingLimits.sheet(sheet);
            Row row = sheet.getRow(request.rowNumber() - 1);
            if (row == null) throw new NoSuchElementException("FILE_SOURCE_ROW_NOT_FOUND");
            Row header = sheet.getRow(0);
            int width = Math.max(header == null ? 0 : header.getLastCellNum(), Math.max(0, row.getLastCellNum()));
            return new SourceRow(upload.fileId(), upload.fileHash(), "excel", sheet.getSheetName(),
                workbook.getSheetIndex(sheet), request.rowNumber(), "WORKSHEET_ROW",
                excelCells(header, width), excelCells(row, width));
        } catch (IOException failure) {
            throw new IllegalArgumentException("解析 Excel 原始行失败", failure);
        }
    }

    private Sheet selectSheet(Workbook workbook, Request request) {
        Sheet sheet;
        if (request.sheetName() != null && !request.sheetName().isBlank()) {
            sheet = workbook.getSheet(request.sheetName().trim());
            if (sheet == null) throw new IllegalArgumentException("未找到指定工作表");
            if (request.sheetIndex() != null && workbook.getSheetIndex(sheet) != request.sheetIndex()) {
                throw new IllegalArgumentException("工作表名称与序号不一致");
            }
        } else {
            int index = request.sheetIndex() == null ? 0 : request.sheetIndex();
            if (index < 0 || index >= workbook.getNumberOfSheets()) throw new IllegalArgumentException("工作表序号无效");
            sheet = workbook.getSheetAt(index);
        }
        return sheet;
    }

    private List<SourceCell> excelCells(Row row, int width) {
        var cells = new ArrayList<SourceCell>(width);
        for (int index = 0; index < width; index++) {
            Cell cell = row == null ? null : row.getCell(index, Row.MissingCellPolicy.RETURN_NULL_AND_BLANK);
            if (cell == null) {
                cells.add(new SourceCell(index, null, "MISSING", null, null, null, null));
            } else {
                boolean formula = cell.getCellType() == CellType.FORMULA;
                CellType valueType = formula ? cell.getCachedFormulaResultType() : cell.getCellType();
                cells.add(new SourceCell(index, cell.getAddress().formatAsString(), cell.getCellType().name(),
                    excelValue(cell, valueType), formula ? cell.getCellFormula() : null,
                    formula ? valueType.name() : null, cell.getCellStyle().getDataFormatString()));
            }
        }
        return List.copyOf(cells);
    }

    private String excelValue(Cell cell, CellType type) {
        return switch (type) {
            case STRING -> cell.getStringCellValue();
            case NUMERIC -> cell instanceof XSSFCell xssf ? xssf.getRawValue() : Double.toString(cell.getNumericCellValue());
            case BOOLEAN -> Boolean.toString(cell.getBooleanCellValue());
            case ERROR -> FormulaError.forInt(cell.getErrorCellValue()).getString();
            default -> null;
        };
    }

    private SourceRow readCsv(FileUploadService.ManagedUpload upload, byte[] plain, Request request) {
        if (request.sheetName() != null || request.sheetIndex() != null) {
            throw new IllegalArgumentException("CSV 文件没有工作表");
        }
        try {
            var record = csv.readSourceRecord(new ByteArrayInputStream(plain), request.rowNumber());
            int width = Math.max(record.headers().size(), record.values().size());
            return new SourceRow(upload.fileId(), upload.fileHash(), "csv", null, null,
                request.rowNumber(), "CSV_RECORD", csvCells(record.headers(), width), csvCells(record.values(), width));
        } catch (IOException failure) {
            throw new IllegalArgumentException("解析 CSV 原始记录失败", failure);
        }
    }

    private List<SourceCell> csvCells(List<String> values, int width) {
        var cells = new ArrayList<SourceCell>(width);
        for (int index = 0; index < width; index++) {
            boolean present = index < values.size();
            cells.add(new SourceCell(index, null, present ? "STRING" : "MISSING",
                present ? values.get(index) : null, null, null, null));
        }
        return List.copyOf(cells);
    }
}
