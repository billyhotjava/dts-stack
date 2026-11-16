/*
 *
 *  * Licensed to the Apache Software Foundation (ASF) under one
 *  * or more contributor license agreements.  See the NOTICE file
 *  * distributed with this work for additional information
 *  * regarding copyright ownership.  The ASF licenses this file
 *  * to you under the Apache License, Version 2.0 (the
 *  * "License"); you may not use this file except in compliance
 *  * with the License.  You may obtain a copy of the License at
 *  *
 *  *   http://www.apache.org/licenses/LICENSE-2.0
 *  *
 *  * Unless required by applicable law or agreed to in writing,
 *  * software distributed under the License is distributed on an
 *  * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  * KIND, either express or implied.  See the License for the
 *  * specific language governing permissions and limitations
 *  * under the License.
 *
 */

package com.wgzhao.addax.plugin.reader.excelreader;

import static com.wgzhao.addax.core.spi.ErrorCode.IO_ERROR;
import static com.wgzhao.addax.core.spi.ErrorCode.ILLEGAL_VALUE;

import com.wgzhao.addax.core.element.BoolColumn;
import com.wgzhao.addax.core.element.DateColumn;
import com.wgzhao.addax.core.element.DoubleColumn;
import com.wgzhao.addax.core.element.LongColumn;
import com.wgzhao.addax.core.element.Record;
import com.wgzhao.addax.core.element.StringColumn;
import com.wgzhao.addax.core.exception.AddaxException;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Iterator;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;

/**
 * DTS-maintained overlay for Addax 6.0.8 ExcelHelper.
 *
 * <p>Addax 6.0.8 iterates only physically present cells. Sparse XLSX rows therefore shift
 * values left and emit fewer columns than the header. Iterate by column index instead so
 * missing cells become explicit empty values. When {@code header=true}, the header defines
 * a fixed record width and wider rows fail immediately instead of expanding work or silently
 * dropping data. Without a header, positional gaps are preserved through each row's last
 * physical cell, but trailing empty columns cannot be inferred.
 *
 * <p>S10DC-167: the worksheet is selectable ({@code sheetName} wins over {@code sheetIndex}; with
 * neither the first worksheet is read, as before). An explicitly requested worksheet that does not
 * exist fails the job instead of silently reading another one. Rows that carry no cell value
 * (style-only rows such as {@code <c r="A2" s="2"/>}) are skipped, and style-only cells beyond the
 * header no longer count towards the header-width check.
 *
 * <p>S10DC-168: missing, blank and whitespace-only cells are emitted as NULL columns (not empty
 * strings) so non-text targets such as date or numeric columns load SQL NULL instead of rejecting
 * the whole row as dirty data. This matches the txtfilereader {@code nullFormat=""} contract.
 */
public class ExcelHelper implements AutoCloseable
{
    public boolean header;
    public int skipRows;
    FileInputStream file;
    Workbook workbook;
    private FormulaEvaluator evaluator;
    private Iterator<Row> rowIterator;
    private int expectedColumnCount;
    private final String sheetName;
    private final Integer sheetIndex;
    private final boolean includeSourceRowNumber;

    public ExcelHelper(boolean header, int skipRows)
    {
        this(header, skipRows, null, null);
    }

    public ExcelHelper(boolean header, int skipRows, String sheetName, Integer sheetIndex)
    {
        this(header, skipRows, sheetName, sheetIndex, false);
    }

    public ExcelHelper(boolean header, int skipRows, String sheetName, Integer sheetIndex, boolean includeSourceRowNumber)
    {
        this.header = header;
        this.skipRows = skipRows;
        this.sheetName = sheetName == null || sheetName.trim().isEmpty() ? null : sheetName.trim();
        this.sheetIndex = sheetIndex;
        this.includeSourceRowNumber = includeSourceRowNumber;
    }

    public void open(String filePath)
    {
        try {
            this.file = new FileInputStream(filePath);
            workbook = WorkbookFactory.create(file);
            Sheet sheet = resolveSheet(workbook);
            Row widthReferenceRow = sheet.getRow(sheet.getFirstRowNum());
            this.expectedColumnCount =
                    widthReferenceRow == null ? 0 : Math.max(0, widthReferenceRow.getLastCellNum());
            this.evaluator = workbook.getCreationHelper().createFormulaEvaluator();
            this.rowIterator = sheet.iterator();
            if (this.header && this.rowIterator.hasNext()) {
                // skip header
                this.rowIterator.next();
            }
            if (this.skipRows > 0) {
                int i = 0;
                while (this.rowIterator.hasNext() && i < this.skipRows) {
                    this.rowIterator.next();
                    i++;
                }
            }
        }
        catch (FileNotFoundException e) {
            throw AddaxException.asAddaxException(IO_ERROR, e);
        }
        catch (IOException e) {
            throw AddaxException.asAddaxException(
                    IO_ERROR, "IOException occurred when open '" + filePath + "':" + e.getMessage());
        }
    }

    private Sheet resolveSheet(Workbook book)
    {
        if (sheetName != null) {
            Sheet named = book.getSheet(sheetName);
            if (named == null) {
                throw AddaxException.asAddaxException(
                        ILLEGAL_VALUE, "Excel worksheet '" + sheetName + "' does not exist.");
            }
            return named;
        }
        if (sheetIndex != null) {
            if (sheetIndex < 0 || sheetIndex >= book.getNumberOfSheets()) {
                throw AddaxException.asAddaxException(
                        ILLEGAL_VALUE,
                        "Excel worksheet index " + sheetIndex + " is out of range (0.."
                                + (book.getNumberOfSheets() - 1) + ").");
            }
            return book.getSheetAt(sheetIndex);
        }
        return book.getSheetAt(0);
    }

    static boolean hasCellValue(Cell cell)
    {
        if (cell == null) {
            return false;
        }
        CellType type = cell.getCellType();
        if (type == CellType.FORMULA) {
            try {
                type = cell.getCachedFormulaResultType();
            }
            catch (RuntimeException e) {
                return true;
            }
        }
        if (type == CellType.STRING) {
            String value = cell.getStringCellValue();
            return value != null && !value.trim().isEmpty();
        }
        return type == CellType.NUMERIC || type == CellType.BOOLEAN || type == CellType.ERROR;
    }

    /** One past the last column holding a value; 0 for a row without values. */
    private static int valueColumnCount(Row row)
    {
        int count = 0;
        for (Cell cell : row) {
            if (hasCellValue(cell)) {
                count = Math.max(count, cell.getColumnIndex() + 1);
            }
        }
        return count;
    }

    @Override
    public void close()
    {
        try (FileInputStream input = this.file; Workbook book = this.workbook) {
            // Close both resources, including when opening the workbook failed part way.
        }
        catch (IOException failure) {
            throw AddaxException.asAddaxException(IO_ERROR, failure);
        }
        finally {
            this.workbook = null;
            this.file = null;
            this.rowIterator = null;
            this.evaluator = null;
        }
    }

    public Record readLine(Record record)
    {
        Row row = null;
        int valueColumns = 0;
        while (rowIterator.hasNext()) {
            Row candidate = rowIterator.next();
            valueColumns = valueColumnCount(candidate);
            if (valueColumns > 0) {
                row = candidate;
                break;
            }
        }
        if (row == null) {
            return null;
        }

        int rowColumnCount = Math.max(0, row.getLastCellNum());
        boolean hasHeaderSchema = header && expectedColumnCount > 0;
        if (hasHeaderSchema && valueColumns > expectedColumnCount) {
            throw AddaxException.asAddaxException(
                    ILLEGAL_VALUE,
                    "Excel row has "
                            + valueColumns
                            + " columns, exceeding the "
                            + expectedColumnCount
                            + "-column header schema.");
        }
        int columnCount = hasHeaderSchema ? expectedColumnCount : rowColumnCount;
        for (int columnIndex = 0; columnIndex < columnCount; columnIndex++) {
            Cell cell = row.getCell(columnIndex, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
            if (cell == null) {
                record.addColumn(new StringColumn());
            }
            else {
                appendCell(record, cell);
            }
        }
        if (includeSourceRowNumber) {
            record.addColumn(new LongColumn(row.getRowNum() + 1L));
        }
        return record;
    }

    private void appendCell(Record record, Cell cell)
    {
        if (includeSourceRowNumber) {
            appendManagedCell(record, cell);
            return;
        }
        // Check the cell type after evaluating formulae.
        CellType cellType = evaluator.evaluateInCell(cell).getCellType();
        if (cellType == CellType.NUMERIC) {
            if (DateUtil.isCellDateFormatted(cell)) {
                record.addColumn(new DateColumn(cell.getDateCellValue()));
            }
            else {
                double value = cell.getNumericCellValue();
                if ((long) value == value) {
                    record.addColumn(new LongColumn((long) value));
                }
                else {
                    record.addColumn(new DoubleColumn(value));
                }
            }
        }
        else if (cellType == CellType.STRING) {
            String value = cell.getStringCellValue().trim();
            record.addColumn(value.isEmpty() ? new StringColumn() : new StringColumn(value));
        }
        else if (cellType == CellType.BOOLEAN) {
            record.addColumn(new BoolColumn(cell.getBooleanCellValue()));
        }
        else if (cellType == CellType.ERROR) {
            record.addColumn(new StringColumn());
        }
        else {
            // BLANK (style-only) cells and any unknown cell type carry no value.
            record.addColumn(new StringColumn());
        }
    }

    private void appendManagedCell(Record record, Cell cell) {
        if (cell.getCellType() == CellType.FORMULA && cell instanceof org.apache.poi.xssf.usermodel.XSSFCell xssf
            && xssf.getRawValue() == null) throw AddaxException.asAddaxException(ILLEGAL_VALUE,
                "Excel formula has no saved result at row " + (cell.getRowIndex() + 1));
        CellType type = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
        switch (type) {
            case STRING -> {
                String value = cell.getStringCellValue();
                record.addColumn(new StringColumn(value));
            }
            case NUMERIC -> {
                if (DateUtil.isCellDateFormatted(cell)) {
                    // Excel local calendar values carry no timezone. Do not round-trip through java.util.Date.
                    record.addColumn(new StringColumn(cell.getLocalDateTimeCellValue().toString()));
                } else if (cell instanceof org.apache.poi.xssf.usermodel.XSSFCell xssf && xssf.getRawValue() != null) {
                    record.addColumn(new DoubleColumn(xssf.getRawValue()));
                } else {
                    record.addColumn(new DoubleColumn(Double.toString(cell.getNumericCellValue())));
                }
            }
            case BOOLEAN -> record.addColumn(new BoolColumn(cell.getBooleanCellValue()));
            case BLANK -> record.addColumn(new StringColumn());
            case ERROR -> throw AddaxException.asAddaxException(ILLEGAL_VALUE,
                "Excel cached error at row " + (cell.getRowIndex() + 1) + ", column " + (cell.getColumnIndex() + 1));
            default -> throw AddaxException.asAddaxException(ILLEGAL_VALUE,
                "Excel value has no supported saved result at row " + (cell.getRowIndex() + 1));
        }
    }
}
