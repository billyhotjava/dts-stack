package com.yuzhi.dts.platform.service.modeling;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.springframework.util.StringUtils;

/**
 * Stateless tabular reader for data standards, metadata standards, and standard packages.
 * Supports native Excel ({@code .xlsx} via {@link ModelWorkbookIO} security preflight,
 * {@code .xls} via bounded {@link HSSFWorkbook}) as well as UTF-8 {@code .csv} (with optional BOM).
 */
public final class StandardTabularReader {

    public enum FileFormat {
        XLSX,
        XLS,
        CSV
    }

    public static final int MAX_SHEETS = 20;
    public static final int MAX_ROWS = 10_000;
    public static final int MAX_COLS = 2_000;
    public static final int MAX_CELL_LENGTH = 4_096;
    private static final int MAX_ZIP_INSPECT_ENTRIES = 500;

    /** Canonical header aliases for {@link DataStandardImportService}. */
    public static final Map<String, String> DATA_STANDARD_HEADER_ALIASES = buildDataStandardHeaderAliases();

    /** Canonical header aliases for {@link MetadataStandardImportService} and standard package data elements. */
    public static final Map<String, String> METADATA_STANDARD_HEADER_ALIASES = buildMetadataStandardHeaderAliases();

    /** Canonical header aliases for standard package business terms sheet. */
    public static final Map<String, String> GLOSSARY_TERM_HEADER_ALIASES = buildGlossaryTermHeaderAliases();

    /** Canonical header aliases for standard package reference code directories sheet. */
    public static final Map<String, String> CODE_DIRECTORY_HEADER_ALIASES = buildCodeDirectoryHeaderAliases();

    /** Canonical header aliases for standard package reference code items sheet. */
    public static final Map<String, String> CODE_ITEM_HEADER_ALIASES = buildCodeItemHeaderAliases();

    /** Canonical header aliases for standard package reference code mappings sheet. */
    public static final Map<String, String> CODE_MAPPING_HEADER_ALIASES = buildCodeMappingHeaderAliases();

    /** Canonical header aliases for standard package measurement units sheet. */
    public static final Map<String, String> MEASUREMENT_UNIT_HEADER_ALIASES = buildMeasurementUnitHeaderAliases();

    private StandardTabularReader() {}

    /**
     * Detects tabular file format by inspecting magic bytes first, then filename extension.
     */
    public static FileFormat detectFormat(String fileName, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("未上传文件或文件为空");
        }
        String lowerName = fileName == null ? "" : fileName.trim().toLowerCase(Locale.ROOT);
        if (isOle2Magic(bytes)) {
            return FileFormat.XLS;
        }
        if (isZipMagic(bytes)) {
            if (hasOoxmlWorkbookEntries(bytes) || lowerName.endsWith(".xlsx") || lowerName.endsWith(".xlsm")) {
                return FileFormat.XLSX;
            }
        }
        if (lowerName.endsWith(".xlsx") || lowerName.endsWith(".xlsm")) {
            throw new IllegalArgumentException("无效的 .xlsx 文件：缺少 OOXML 工作簿文件头");
        }
        if (lowerName.endsWith(".xls")) {
            throw new IllegalArgumentException("无效的 .xls 文件：缺少 OLE2 工作簿文件头");
        }
        return FileFormat.CSV;
    }

    /**
     * Distinguishes Excel workbooks ({@code .xlsx} / {@code .xls}) from regular ZIP standard packages.
     */
    public static boolean isExcelWorkbook(String fileName, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return false;
        }
        String lowerName = fileName == null ? "" : fileName.trim().toLowerCase(Locale.ROOT);
        if (isOle2Magic(bytes)) {
            return true;
        }
        if (isZipMagic(bytes) && hasOoxmlWorkbookEntries(bytes)) {
            return true;
        }
        return lowerName.endsWith(".xlsx") || lowerName.endsWith(".xls") || lowerName.endsWith(".xlsm");
    }

    /**
     * Reads all sheets of a workbook (or a single sheet for CSV) in workbook order.
     * Each sheet's list preserves 1-based row alignment (index 0 = row 1, blank rows = empty list).
     */
    public static Map<String, List<List<String>>> readWorkbookSheets(String fileName, byte[] bytes) {
        FileFormat format = detectFormat(fileName, bytes);
        return switch (format) {
            case XLSX -> readXlsxSheets(bytes);
            case XLS -> readXlsSheets(bytes);
            case CSV -> {
                String sheetName = StringUtils.hasText(fileName) ? fileName.trim() : "Sheet1";
                Map<String, List<List<String>>> result = new LinkedHashMap<>();
                result.put(sheetName, readCsvRows(bytes));
                yield result;
            }
        };
    }

    /**
     * Reads the first sheet of an Excel workbook or all rows of a CSV file.
     * Index 0 corresponds to row 1 (typically header); blank rows are preserved as empty lists
     * so callers always obtain exact 1-based Excel/CSV row numbers.
     */
    public static List<List<String>> readFirstSheet(String fileName, byte[] bytes) {
        Map<String, List<List<String>>> sheets = readWorkbookSheets(fileName, bytes);
        if (sheets.isEmpty()) {
            return List.of();
        }
        return sheets.values().iterator().next();
    }

    /**
     * Builds a normalized column index mapping canonical column names to 0-based column positions,
     * supporting both English headers and Chinese/alias headers.
     */
    public static Map<String, Integer> buildHeaderIndex(List<String> headers, Map<String, String> aliasMap) {
        Map<String, Integer> index = new LinkedHashMap<>();
        if (headers == null || headers.isEmpty()) {
            return index;
        }
        Map<String, String> aliases = aliasMap == null ? Map.of() : aliasMap;
        // First pass: direct canonical matches take precedence over fallback aliases.
        for (int i = 0; i < headers.size(); i++) {
            String raw = headers.get(i);
            if (!StringUtils.hasText(raw)) {
                continue;
            }
            String normalized = normalizeHeaderToken(raw);
            if (!normalized.isEmpty()) {
                index.putIfAbsent(normalized, i);
            }
        }
        // Second pass: resolve aliases (Chinese labels, camelCase, synonym column names).
        for (int i = 0; i < headers.size(); i++) {
            String raw = headers.get(i);
            if (!StringUtils.hasText(raw)) {
                continue;
            }
            String canonical = resolveHeaderAlias(raw, aliases);
            if (canonical != null) {
                index.putIfAbsent(canonical, i);
            }
        }
        return index;
    }

    /**
     * Rewrites a header row by mapping recognized aliases to their canonical names while leaving
     * unrecognized columns untouched.
     */
    public static List<String> canonicalizeHeaders(List<String> headers, Map<String, String> aliasMap) {
        if (headers == null || headers.isEmpty()) {
            return List.of();
        }
        Map<String, String> aliases = aliasMap == null ? Map.of() : aliasMap;
        Set<String> explicit = new HashSet<>();
        for (String raw : headers) {
            if (StringUtils.hasText(raw)) {
                explicit.add(normalizeHeaderToken(raw));
            }
        }
        List<String> normalized = new ArrayList<>(headers.size());
        for (String raw : headers) {
            if (!StringUtils.hasText(raw)) {
                normalized.add("");
                continue;
            }
            String token = normalizeHeaderToken(raw);
            String canonical = resolveHeaderAlias(raw, aliases);
            if (canonical != null && (!explicit.contains(canonical) || canonical.equals(token))) {
                normalized.add(canonical);
            } else {
                normalized.add(raw.trim());
            }
        }
        return List.copyOf(normalized);
    }

    /**
     * Returns true when a row is null, empty, or contains only blank cells.
     */
    public static boolean isBlankRow(List<String> row) {
        if (row == null || row.isEmpty()) {
            return true;
        }
        for (String cell : row) {
            if (StringUtils.hasText(cell)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns the trimmed cell value at the column mapped to {@code canonicalKey}, or {@code null} if blank/missing.
     */
    public static String getCell(List<String> values, Map<String, Integer> headerIndex, String canonicalKey) {
        if (values == null || headerIndex == null || canonicalKey == null) {
            return null;
        }
        Integer idx = headerIndex.get(canonicalKey);
        if (idx == null || idx < 0 || idx >= values.size()) {
            return null;
        }
        String value = values.get(idx);
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    /**
     * Encodes normalized tabular rows into UTF-8 RFC-4180 CSV bytes, sanitizing embedded line breaks
     * within cell text so line-based CSV parsers preserve exact row boundaries.
     */
    public static byte[] toCsvBytes(List<List<String>> rows) {
        if (rows == null || rows.isEmpty()) {
            return new byte[0];
        }
        StringBuilder out = new StringBuilder();
        for (List<String> row : rows) {
            if (row != null && !row.isEmpty()) {
                for (int i = 0; i < row.size(); i++) {
                    if (i > 0) {
                        out.append(',');
                    }
                    out.append(escapeCsvCell(row.get(i)));
                }
            }
            out.append('\n');
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    static List<String> parseCsvLine(String line) {
        List<String> out = new ArrayList<>();
        if (line == null) {
            return out;
        }
        StringBuilder cell = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (inQuotes && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
                continue;
            }
            if (c == ',' && !inQuotes) {
                out.add(cell.toString().trim());
                cell.setLength(0);
                continue;
            }
            cell.append(c);
        }
        out.add(cell.toString().trim());
        return out;
    }

    static String stripBom(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        if (text.charAt(0) == '\uFEFF') {
            return text.substring(1);
        }
        return text;
    }

    private static Map<String, List<List<String>>> readXlsxSheets(byte[] bytes) {
        try (Workbook workbook = ModelWorkbookIO.read(bytes)) {
            return extractWorkbookSheets(workbook);
        } catch (ModelSpecException ex) {
            throw new IllegalArgumentException(ex.getMessage(), ex);
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("无法读取 .xlsx 工作簿：" + safeMessage(ex), ex);
        }
    }

    private static Map<String, List<List<String>>> readXlsSheets(byte[] bytes) {
        if (bytes.length > ModelWorkbookIO.MAX_UPLOAD_BYTES) {
            throw new IllegalArgumentException("文件须为1字节至5MB的xls工作簿");
        }
        try (Workbook workbook = new HSSFWorkbook(new ByteArrayInputStream(bytes))) {
            validateWorkbookBounds(workbook);
            return extractWorkbookSheets(workbook);
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("无法读取 .xls 工作簿：" + safeMessage(ex), ex);
        }
    }

    private static void validateWorkbookBounds(Workbook workbook) {
        int sheetCount = workbook.getNumberOfSheets();
        if (sheetCount < 1 || sheetCount > MAX_SHEETS) {
            throw new IllegalArgumentException("工作簿须包含1至" + MAX_SHEETS + "个工作表");
        }
        int cellCount = 0;
        for (int s = 0; s < sheetCount; s++) {
            Sheet sheet = workbook.getSheetAt(s);
            if (sheet.getPhysicalNumberOfRows() == 0) {
                continue;
            }
            if (sheet.getLastRowNum() > MAX_ROWS) {
                throw new IllegalArgumentException("单个工作表最多" + MAX_ROWS + "行");
            }
            for (Row row : sheet) {
                if (row.getLastCellNum() > MAX_COLS) {
                    throw new IllegalArgumentException("单行最多" + MAX_COLS + "列");
                }
                for (Cell cell : row) {
                    if (++cellCount > ModelWorkbookIO.MAX_CELLS) {
                        throw new IllegalArgumentException("工作簿最多" + ModelWorkbookIO.MAX_CELLS + "个单元格");
                    }
                    if (cell.getCellType() == CellType.FORMULA) {
                        throw new IllegalArgumentException("Excel 文件不接受公式，请转换为普通值");
                    }
                    if (cell.getCellType() == CellType.STRING && cell.getStringCellValue().length() > MAX_CELL_LENGTH) {
                        throw new IllegalArgumentException("单元格文本最多" + MAX_CELL_LENGTH + "字符");
                    }
                }
            }
        }
    }

    private static Map<String, List<List<String>>> extractWorkbookSheets(Workbook workbook) {
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        Map<String, List<List<String>>> result = new LinkedHashMap<>();
        int sheetCount = workbook.getNumberOfSheets();
        for (int s = 0; s < sheetCount; s++) {
            Sheet sheet = workbook.getSheetAt(s);
            String name = sheet.getSheetName();
            result.put(name, extractSheetRows(sheet, formatter));
        }
        return result;
    }

    private static List<List<String>> extractSheetRows(Sheet sheet, DataFormatter formatter) {
        if (sheet == null || sheet.getPhysicalNumberOfRows() == 0) {
            return List.of();
        }
        int lastRowNum = sheet.getLastRowNum();
        List<List<String>> rows = new ArrayList<>(lastRowNum + 1);
        for (int r = 0; r <= lastRowNum; r++) {
            Row row = sheet.getRow(r);
            if (row == null) {
                rows.add(List.of());
                continue;
            }
            short lastCellNum = row.getLastCellNum();
            if (lastCellNum <= 0) {
                rows.add(List.of());
                continue;
            }
            List<String> cells = new ArrayList<>(lastCellNum);
            boolean anyNonBlank = false;
            for (int c = 0; c < lastCellNum; c++) {
                Cell cell = row.getCell(c, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
                String formatted = cell == null ? "" : formatter.formatCellValue(cell).trim();
                if (!formatted.isEmpty()) {
                    anyNonBlank = true;
                }
                cells.add(formatted);
            }
            rows.add(anyNonBlank ? List.copyOf(cells) : List.of());
        }
        // Trim trailing empty rows so callers do not iterate empty Excel formatting tails.
        int end = rows.size();
        while (end > 0 && rows.get(end - 1).isEmpty()) {
            end--;
        }
        return end == rows.size() ? List.copyOf(rows) : List.copyOf(rows.subList(0, end));
    }

    private static List<List<String>> readCsvRows(byte[] bytes) {
        List<List<String>> rows = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8))) {
            String line;
            boolean firstLine = true;
            while ((line = reader.readLine()) != null) {
                if (firstLine) {
                    line = stripBom(line);
                    firstLine = false;
                }
                if (!StringUtils.hasText(line)) {
                    rows.add(List.of());
                } else {
                    rows.add(List.copyOf(parseCsvLine(line)));
                }
            }
        } catch (IOException ex) {
            throw new IllegalArgumentException("读取 CSV 失败：" + safeMessage(ex), ex);
        }
        return List.copyOf(rows);
    }

    private static boolean isOle2Magic(byte[] bytes) {
        return (
            bytes.length >= 4 &&
            bytes[0] == (byte) 0xD0 &&
            bytes[1] == (byte) 0xCF &&
            bytes[2] == (byte) 0x11 &&
            bytes[3] == (byte) 0xE0
        );
    }

    private static boolean isZipMagic(byte[] bytes) {
        return (
            bytes.length >= 4 &&
            bytes[0] == 0x50 &&
            bytes[1] == 0x4B &&
            (bytes[2] == 0x03 || bytes[2] == 0x05 || bytes[2] == 0x07) &&
            (bytes[3] == 0x04 || bytes[3] == 0x06 || bytes[3] == 0x08)
        );
    }

    private static boolean hasOoxmlWorkbookEntries(byte[] bytes) {
        boolean hasContentTypes = false;
        boolean hasWorkbookXml = false;
        int count = 0;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (++count > MAX_ZIP_INSPECT_ENTRIES) {
                    break;
                }
                String name = entry.getName();
                if ("[Content_Types].xml".equals(name)) {
                    hasContentTypes = true;
                } else if ("xl/workbook.xml".equals(name)) {
                    hasWorkbookXml = true;
                }
                if (hasContentTypes && hasWorkbookXml) {
                    return true;
                }
            }
        } catch (Exception ignored) {
            return false;
        }
        return false;
    }

    private static String resolveHeaderAlias(String rawHeader, Map<String, String> aliases) {
        String token = normalizeHeaderToken(rawHeader);
        if (token.isEmpty()) {
            return null;
        }
        String matched = aliases.get(token);
        if (matched != null) {
            return matched;
        }
        // Strip parenthetical annotations such as "标准编码(code)" or "code（编码）"
        String stripped = stripParenthetical(token);
        if (!stripped.isEmpty()) {
            matched = aliases.get(stripped);
            if (matched != null) {
                return matched;
            }
        }
        // Compact form ignoring underscores/hyphens/spaces (handles camelCase like "dataType")
        String compact = token.replace("_", "").replace("-", "").replace(" ", "");
        return aliases.get(compact);
    }

    private static String normalizeHeaderToken(String raw) {
        if (raw == null) {
            return "";
        }
        String cleaned = stripBom(raw).trim().toLowerCase(Locale.ROOT);
        cleaned = cleaned.replace('\u3000', ' ').replaceAll("\\s+", " ");
        if (cleaned.endsWith("*")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }
        return cleaned;
    }

    private static String stripParenthetical(String token) {
        int idx = token.indexOf('(');
        int cnIdx = token.indexOf('（');
        int cut = -1;
        if (idx >= 0 && cnIdx >= 0) {
            cut = Math.min(idx, cnIdx);
        } else if (idx >= 0) {
            cut = idx;
        } else if (cnIdx >= 0) {
            cut = cnIdx;
        }
        return cut > 0 ? token.substring(0, cut).trim() : token;
    }

    private static String escapeCsvCell(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String sanitized = raw.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ');
        boolean needsQuotes = sanitized.indexOf(',') >= 0 || sanitized.indexOf('"') >= 0;
        if (!needsQuotes) {
            return sanitized;
        }
        return '"' + sanitized.replace("\"", "\"\"") + '"';
    }

    private static String safeMessage(Throwable ex) {
        if (ex == null) {
            return "未知错误";
        }
        String msg = ex.getMessage();
        return StringUtils.hasText(msg) ? msg : ex.getClass().getSimpleName();
    }

    private static void registerAliases(Map<String, String> map, String canonical, String... aliases) {
        map.put(canonical, canonical);
        map.put(canonical.replace("_", ""), canonical);
        for (String alias : aliases) {
            String key = alias.trim().toLowerCase(Locale.ROOT);
            map.put(key, canonical);
            map.put(key.replace("_", "").replace("-", "").replace(" ", ""), canonical);
        }
    }

    private static Map<String, String> buildDataStandardHeaderAliases() {
        Map<String, String> map = new LinkedHashMap<>();
        registerAliases(map, "code", "standard_code", "std_code", "编码", "标准编码", "数据标准编码", "字段编码", "编号", "标准编号");
        registerAliases(map, "name", "standard_name", "std_name", "名称", "标准名称", "数据标准名称", "中文名称", "中文名", "字段名称");
        registerAliases(map, "domain", "data_domain", "subject_domain", "category", "数据域", "主题域", "业务域", "所属域", "分类");
        registerAliases(map, "scope", "apply_scope", "applicable_scope", "适用范围", "范围", "作用域");
        registerAliases(map, "owner", "steward", "data_owner", "负责人", "责任人", "归口人", "维护人", "所有者");
        registerAliases(map, "tags", "tag", "labels", "标签", "关键字");
        registerAliases(map, "security_level", "data_level", "classification", "密级", "安全等级", "数据密级", "安全级别", "保密级别");
        registerAliases(map, "status", "state", "状态", "标准状态", "生命周期状态");
        registerAliases(map, "data_type", "type", "field_type", "数据类型", "字段类型", "类型");
        registerAliases(map, "nullable", "is_nullable", "allow_null", "可空", "是否可空", "允许为空", "是否允许为空");
        registerAliases(map, "code_set", "reference_code", "code_table", "码表", "代码集", "引用码表", "码表编码", "代码集编码");
        registerAliases(map, "version", "current_version", "ver", "版本", "版本号");
        registerAliases(map, "version_notes", "change_notes", "版本说明", "变更说明", "版本备注");
        registerAliases(map, "description", "desc", "definition", "biz_definition", "remark", "notes", "说明", "描述", "业务定义", "业务说明", "备注", "定义");
        return Map.copyOf(map);
    }

    private static Map<String, String> buildMetadataStandardHeaderAliases() {
        Map<String, String> map = new LinkedHashMap<>();
        registerAliases(map, "field_name_cn", "name_cn", "cn_name", "name", "中文名", "中文名称", "字段中文名", "数据元名称", "数据元中文名", "标准名称", "名称");
        registerAliases(map, "field_name_en", "name_en", "en_name", "field_code", "code", "英文名", "英文名称", "字段英文名", "数据元编码", "标准编码", "编码");
        registerAliases(map, "data_type", "type", "数据类型", "字段类型", "类型");
        registerAliases(map, "data_length", "length", "长度", "数据长度", "字段长度");
        registerAliases(map, "data_precision", "precision", "精度", "数据精度");
        registerAliases(map, "data_scale", "scale", "小数位", "小数位数", "标度");
        registerAliases(map, "nullable", "is_nullable", "可空", "是否可空", "允许为空");
        registerAliases(map, "domain", "data_domain", "subject_domain", "主题域", "数据域", "所属域", "业务域");
        registerAliases(map, "description", "desc", "definition", "说明", "描述", "业务定义", "字段说明", "备注");
        registerAliases(map, "source_system", "source", "来源系统", "源系统", "业务系统");
        registerAliases(map, "code_set", "码表", "代码集", "码表编码", "引用码表");
        registerAliases(map, "default_value", "默认值", "缺省值");
        registerAliases(map, "is_pk", "primary_key", "pk", "主键", "是否主键");
        registerAliases(map, "security_level", "密级", "安全等级", "数据密级");
        return Map.copyOf(map);
    }

    private static Map<String, String> buildGlossaryTermHeaderAliases() {
        Map<String, String> map = new LinkedHashMap<>();
        registerAliases(map, "term_code", "code", "术语编码", "词条编码", "编码");
        registerAliases(map, "term_name", "name", "术语名称", "中文名称", "名称");
        registerAliases(map, "aliases", "别名");
        registerAliases(map, "definition", "description", "业务定义", "定义", "说明");
        registerAliases(map, "domain", "数据域", "主题域", "分类");
        registerAliases(map, "owner_dept", "责任部门", "归口部门");
        registerAliases(map, "owner", "负责人", "责任人");
        registerAliases(map, "tags", "标签");
        registerAliases(map, "version", "版本");
        registerAliases(map, "status", "状态");
        registerAliases(map, "version_notes", "版本说明");
        return Map.copyOf(map);
    }

    private static Map<String, String> buildCodeDirectoryHeaderAliases() {
        Map<String, String> map = new LinkedHashMap<>();
        registerAliases(map, "code_type_id", "码表id");
        registerAliases(map, "code_type_code", "code_set", "code_set_code", "code", "码表编码", "代码集编码", "编码");
        registerAliases(map, "code_type_name", "code_set_name", "name", "码表名称", "代码集名称", "名称");
        registerAliases(map, "std_level", "标准层级", "层级");
        registerAliases(map, "biz_catalog", "domain", "业务分类", "数据域", "分类");
        registerAliases(map, "data_type", "数据类型");
        registerAliases(map, "status", "状态");
        registerAliases(map, "owner_dept", "责任部门", "归口部门");
        registerAliases(map, "version", "版本");
        return Map.copyOf(map);
    }

    private static Map<String, String> buildCodeItemHeaderAliases() {
        Map<String, String> map = new LinkedHashMap<>();
        registerAliases(map, "code_type_code", "code_set", "码表编码", "代码集编码");
        registerAliases(map, "code_value", "value", "码值", "代码值", "标准码值");
        registerAliases(map, "code_name", "name", "码值名称", "标准码名", "名称");
        registerAliases(map, "description", "说明", "描述");
        registerAliases(map, "sort_num", "排序", "序号");
        registerAliases(map, "parent_code", "父级编码", "父级");
        registerAliases(map, "is_default", "是否默认", "默认");
        return Map.copyOf(map);
    }

    private static Map<String, String> buildCodeMappingHeaderAliases() {
        Map<String, String> map = new LinkedHashMap<>();
        registerAliases(map, "code_type_code", "code_set", "码表编码", "代码集编码");
        registerAliases(map, "source_system", "来源系统", "源系统");
        registerAliases(map, "source_code", "来源码值", "源码值");
        registerAliases(map, "standard_code", "标准码值");
        return Map.copyOf(map);
    }

    private static Map<String, String> buildMeasurementUnitHeaderAliases() {
        Map<String, String> map = new LinkedHashMap<>();
        registerAliases(map, "code", "单位编码", "编码");
        registerAliases(map, "name", "单位名称", "名称");
        registerAliases(map, "symbol", "符号");
        registerAliases(map, "quantity_kind", "量纲");
        registerAliases(map, "conversion_factor", "换算因子");
        registerAliases(map, "base_unit_code", "基准单位", "基准单位编码");
        registerAliases(map, "precision", "精度");
        registerAliases(map, "status", "状态");
        return Map.copyOf(map);
    }
}
