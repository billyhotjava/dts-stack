package com.yuzhi.dts.ingestion.service.etl;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.springframework.util.StringUtils;

/**
 * Shared worksheet rules for offline Excel ingestion (S10DC-167).
 *
 * <p>Preview, pre-check and runtime column validation must agree on which worksheet a task reads
 * and which rows carry data. A row that only holds cell styles (for example {@code <c r="A2" s="2"/>})
 * has no values and is never counted, previewed or loaded. The DTS Addax excelreader overlay applies
 * the same rule at run time.
 */
public final class ExcelSheetSupport {

    private ExcelSheetSupport() {}

    /** True when the cell carries a value; style-only and whitespace-only cells do not. */
    public static boolean hasCellValue(Cell cell) {
        if (cell == null) {
            return false;
        }
        CellType type = cell.getCellType();
        if (type == CellType.FORMULA) {
            try {
                type = cell.getCachedFormulaResultType();
            } catch (RuntimeException ex) {
                return true;
            }
            if (type == CellType.STRING) {
                String cached = cell.getStringCellValue();
                return cached != null && !cached.isBlank();
            }
            return type != CellType.BLANK && type != CellType._NONE;
        }
        return switch (type) {
            case STRING -> {
                String value = cell.getStringCellValue();
                yield value != null && !value.isBlank();
            }
            case NUMERIC, BOOLEAN, ERROR -> true;
            default -> false;
        };
    }

    /** True when the row is absent or none of its physical cells carries a value. */
    public static boolean isBlankRow(Row row) {
        if (row == null) {
            return true;
        }
        for (Cell cell : row) {
            if (hasCellValue(cell)) {
                return false;
            }
        }
        return true;
    }

    /** Number of data rows (below the header row) that carry at least one value. */
    public static int countDataRows(Sheet sheet) {
        if (sheet == null || isBlankRow(sheet.getRow(0))) {
            return 0;
        }
        int count = 0;
        for (int rowIndex = 1; rowIndex <= sheet.getLastRowNum(); rowIndex++) {
            if (!isBlankRow(sheet.getRow(rowIndex))) {
                count++;
            }
        }
        return count;
    }

    /** First data row with values, used as the type-inference sample; null when there is none. */
    public static Row firstDataRow(Sheet sheet) {
        if (sheet == null) {
            return null;
        }
        for (int rowIndex = 1; rowIndex <= sheet.getLastRowNum(); rowIndex++) {
            Row row = sheet.getRow(rowIndex);
            if (!isBlankRow(row)) {
                return row;
            }
        }
        return null;
    }

    /**
     * Resolve an explicit worksheet selector (a sheet name, or a zero-based index as text).
     * A blank selector keeps the legacy behaviour of reading the first worksheet; an unknown
     * selector fails instead of silently reading another worksheet.
     */
    public static Sheet resolveSheet(Workbook workbook, String sheetSelector) {
        if (workbook == null || workbook.getNumberOfSheets() <= 0) {
            return null;
        }
        if (!StringUtils.hasText(sheetSelector)) {
            return workbook.getSheetAt(0);
        }
        String selector = sheetSelector.trim();
        Sheet byName = workbook.getSheet(selector);
        if (byName != null) {
            return byName;
        }
        try {
            int index = Integer.parseInt(selector);
            if (index >= 0 && index < workbook.getNumberOfSheets()) {
                return workbook.getSheetAt(index);
            }
        } catch (NumberFormatException ignored) {
            // fall through to the explicit failure below
        }
        throw new IllegalArgumentException("未找到指定工作表: " + sheetSelector);
    }
}
