package com.yuzhi.dts.platform.service.modeling.dto;

import java.util.ArrayList;
import java.util.List;

public class DataStandardImportResultDto {

    public record RowError(int rowNumber, String code, String message) {}

    private int totalRows;
    private int created;
    private int updated;
    private int skipped;
    private int duplicates;
    private final List<String> errors = new ArrayList<>();
    private final List<RowError> rowErrors = new ArrayList<>();

    public int getTotalRows() {
        return totalRows;
    }

    public void setTotalRows(int totalRows) {
        this.totalRows = totalRows;
    }

    public int getCreated() {
        return created;
    }

    public void setCreated(int created) {
        this.created = created;
    }

    public int getUpdated() {
        return updated;
    }

    public void setUpdated(int updated) {
        this.updated = updated;
    }

    public int getSkipped() {
        return skipped;
    }

    public void setSkipped(int skipped) {
        this.skipped = skipped;
    }

    public int getDuplicates() {
        return duplicates;
    }

    public void setDuplicates(int duplicates) {
        this.duplicates = duplicates;
    }

    public List<String> getErrors() {
        return errors;
    }

    public List<RowError> getRowErrors() {
        return rowErrors;
    }

    public void addError(String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        errors.add(message);
    }

    public void addRowError(int rowNumber, String code, String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        String normalizedCode = code == null ? "" : code.trim();
        rowErrors.add(new RowError(rowNumber, normalizedCode, message));
        String prefix = normalizedCode.isEmpty() ? "第 " + rowNumber + " 行：" : "第 " + rowNumber + " 行：" + normalizedCode + " ";
        errors.add(prefix + message);
    }
}

