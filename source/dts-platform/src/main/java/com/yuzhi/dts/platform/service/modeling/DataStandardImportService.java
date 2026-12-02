package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.platform.domain.modeling.DataSecurityLevel;
import com.yuzhi.dts.platform.domain.modeling.DataStandard;
import com.yuzhi.dts.platform.domain.modeling.DataStandardStatus;
import com.yuzhi.dts.platform.repository.modeling.DataStandardRepository;
import com.yuzhi.dts.platform.service.modeling.dto.DataStandardImportResultDto;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

@Service
@Transactional
public class DataStandardImportService {

    private static final List<String> TEMPLATE_HEADERS = List.of(
        "code",
        "name",
        "domain",
        "scope",
        "owner",
        "tags",
        "security_level",
        "status",
        "data_type",
        "nullable",
        "code_set",
        "version",
        "version_notes",
        "description"
    );

    private static final List<String> TEMPLATE_EXAMPLE_ROW = List.of(
        "STD_FIN_001",
        "项目预算金额",
        "财务",
        "全院",
        "财务管理员",
        "金额,预算",
        "内部",
        "ACTIVE",
        "DECIMAL(18,2)",
        "false",
        "",
        "v1",
        "初版",
        "示例：预算金额（元）"
    );

    private static final List<List<String>> TEMPLATE_FIELD_GUIDES = List.of(
        List.of("code", "编码 / 标准编码", "是", "数据标准唯一编码（同编码已存在时执行更新，同文件内重复编码将被跳过并报错）", "STD_FIN_001"),
        List.of("name", "名称 / 标准名称", "是", "数据标准中文名称", "项目预算金额"),
        List.of("domain", "数据域 / 主题域 / 分类", "否", "归属数据域或业务分类", "财务"),
        List.of("scope", "适用范围", "否", "标准适用组织或业务范围", "全院"),
        List.of("owner", "负责人 / 归口人", "否", "标准维护负责人", "财务管理员"),
        List.of("tags", "标签", "否", "多个标签使用逗号、分号或空格分隔", "金额,预算"),
        List.of("security_level", "密级 / 安全等级", "否", "支持：公开/PUBLIC、内部/INTERNAL、秘密/SECRET、机密/CONFIDENTIAL", "内部"),
        List.of("status", "状态", "否", "支持：DRAFT(草稿)、IN_REVIEW(评审中)、ACTIVE(已生效)、DEPRECATED(已弃用)、RETIRED(已退役)、ARCHIVED(已归档)", "ACTIVE"),
        List.of("data_type", "数据类型", "否", "标准字段数据类型及长度/精度，如 VARCHAR(64)、DECIMAL(18,2)、INT、DATE", "DECIMAL(18,2)"),
        List.of("nullable", "是否可空 / 可空", "否", "支持：true/false、Y/N、1/0、是/否", "false"),
        List.of("code_set", "码表 / 代码集", "否", "引用的公共码表编码（如适用）", "CURRENCY_CODE"),
        List.of("version", "版本 / 版本号", "否", "标准版本号，如 v1、v1.0", "v1"),
        List.of("version_notes", "版本说明", "否", "本次版本的变更说明或备注", "初版"),
        List.of("description", "说明 / 描述 / 业务定义", "否", "数据标准的业务定义、口径边界及使用说明", "示例：预算金额（元）")
    );

    private static final String TEMPLATE =
        "code,name,domain,scope,owner,tags,security_level,status,data_type,nullable,code_set,version,version_notes,description\n" +
        "STD_FIN_001,项目预算金额,财务,全院,财务管理员,\"金额,预算\",内部,ACTIVE,DECIMAL(18,2),false,,v1,初版,示例：预算金额（元）\n";

    private final DataStandardRepository repository;
    private final DataStandardService standardService;

    public DataStandardImportService(DataStandardRepository repository, DataStandardService standardService) {
        this.repository = repository;
        this.standardService = standardService;
    }

    public byte[] buildTemplateCsv() {
        return TEMPLATE.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Builds a native {@code .xlsx} template containing a round-trip importable data sheet
     * (canonical headers + example row) and a Chinese field description sheet.
     */
    public byte[] buildTemplateXlsx() {
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle headerStyle = createHeaderStyle(workbook);

            Sheet dataSheet = workbook.createSheet("数据标准");
            Row headerRow = dataSheet.createRow(0);
            for (int c = 0; c < TEMPLATE_HEADERS.size(); c++) {
                Cell cell = headerRow.createCell(c);
                cell.setCellValue(TEMPLATE_HEADERS.get(c));
                cell.setCellStyle(headerStyle);
            }
            Row exampleRow = dataSheet.createRow(1);
            for (int c = 0; c < TEMPLATE_EXAMPLE_ROW.size(); c++) {
                exampleRow.createCell(c).setCellValue(TEMPLATE_EXAMPLE_ROW.get(c));
            }
            dataSheet.createFreezePane(0, 1);
            int[] dataWidths = { 18, 22, 14, 14, 14, 18, 16, 14, 18, 12, 16, 10, 18, 32 };
            for (int c = 0; c < dataWidths.length; c++) {
                dataSheet.setColumnWidth(c, dataWidths[c] * 256);
            }

            Sheet guideSheet = workbook.createSheet("字段说明");
            List<String> guideHeaders = List.of("字段列名", "支持的中文表头", "是否必填", "字段说明", "示例值");
            Row guideHeaderRow = guideSheet.createRow(0);
            for (int c = 0; c < guideHeaders.size(); c++) {
                Cell cell = guideHeaderRow.createCell(c);
                cell.setCellValue(guideHeaders.get(c));
                cell.setCellStyle(headerStyle);
            }
            for (int r = 0; r < TEMPLATE_FIELD_GUIDES.size(); r++) {
                Row row = guideSheet.createRow(r + 1);
                List<String> guide = TEMPLATE_FIELD_GUIDES.get(r);
                for (int c = 0; c < guide.size(); c++) {
                    row.createCell(c).setCellValue(guide.get(c));
                }
            }
            Row noteRow = guideSheet.createRow(TEMPLATE_FIELD_GUIDES.size() + 2);
            noteRow.createCell(0).setCellValue("填写提示");
            noteRow.createCell(1).setCellValue("导入仅读取首个工作表“数据标准”，支持英文表头或中文别名表头，支持 .xlsx / .xls / .csv 格式。");
            guideSheet.createFreezePane(0, 1);
            int[] guideWidths = { 18, 26, 10, 56, 22 };
            for (int c = 0; c < guideWidths.length; c++) {
                guideSheet.setColumnWidth(c, guideWidths[c] * 256);
            }

            workbook.write(out);
            return out.toByteArray();
        } catch (Exception ex) {
            throw new IllegalStateException("数据标准 Excel 模板构建失败", ex);
        }
    }

    /**
     * Backward-compatible entry point delegating to {@link #importFile(MultipartFile)}.
     */
    public DataStandardImportResultDto importCsv(MultipartFile file) {
        return importFile(file);
    }

    /**
     * Imports data standards from native Excel ({@code .xlsx}/{@code .xls}) or UTF-8 {@code .csv}.
     * Supports English headers and Chinese header aliases, tracks duplicate codes within the file,
     * and collects row-level errors with exact 1-based row numbers.
     */
    public DataStandardImportResultDto importFile(MultipartFile file) {
        DataStandardImportResultDto result = new DataStandardImportResultDto();
        if (file == null || file.isEmpty()) {
            result.addError("未上传文件或文件为空");
            return result;
        }

        try {
            byte[] bytes = file.getBytes();
            List<List<String>> rows = StandardTabularReader.readFirstSheet(file.getOriginalFilename(), bytes);
            if (rows.isEmpty() || StandardTabularReader.isBlankRow(rows.get(0))) {
                result.addError("导入文件表头为空");
                return result;
            }

            Map<String, Integer> index = StandardTabularReader.buildHeaderIndex(
                rows.get(0),
                StandardTabularReader.DATA_STANDARD_HEADER_ALIASES
            );
            if (!index.containsKey("code") || !index.containsKey("name")) {
                result.addError("导入文件必须包含表头：code,name（或中文表头：标准编码,标准名称）");
                return result;
            }

            Set<String> seenCodes = new HashSet<>();
            for (int i = 1; i < rows.size(); i++) {
                int rowNumber = i + 1;
                List<String> values = rows.get(i);
                if (StandardTabularReader.isBlankRow(values)) {
                    continue;
                }
                result.setTotalRows(result.getTotalRows() + 1);

                String code = StandardTabularReader.getCell(values, index, "code");
                String name = StandardTabularReader.getCell(values, index, "name");
                if (!StringUtils.hasText(code) || !StringUtils.hasText(name)) {
                    result.addRowError(rowNumber, trimToNull(code), "code 或 name 为空，已跳过");
                    result.setSkipped(result.getSkipped() + 1);
                    continue;
                }

                String trimmedCode = code.trim();
                String normalizedKey = trimmedCode.toLowerCase(Locale.ROOT);
                if (!seenCodes.add(normalizedKey)) {
                    result.setDuplicates(result.getDuplicates() + 1);
                    result.setSkipped(result.getSkipped() + 1);
                    result.addRowError(rowNumber, trimmedCode, "标准编码在文件内重复，已跳过");
                    continue;
                }

                DataStandardUpsertRequest request = new DataStandardUpsertRequest();
                request.setCode(trimmedCode);
                request.setName(name.trim());
                request.setDomain(trimToNull(StandardTabularReader.getCell(values, index, "domain")));
                request.setScope(trimToNull(StandardTabularReader.getCell(values, index, "scope")));
                request.setOwner(trimToNull(StandardTabularReader.getCell(values, index, "owner")));
                request.setTags(parseTags(StandardTabularReader.getCell(values, index, "tags")));
                request.setStatus(parseStatus(StandardTabularReader.getCell(values, index, "status")));
                request.setDataType(trimToNull(StandardTabularReader.getCell(values, index, "data_type")));
                request.setNullable(parseNullable(StandardTabularReader.getCell(values, index, "nullable")));
                request.setCodeSet(trimToNull(StandardTabularReader.getCell(values, index, "code_set")));
                request.setVersion(trimToNull(StandardTabularReader.getCell(values, index, "version")));
                request.setVersionNotes(trimToNull(StandardTabularReader.getCell(values, index, "version_notes")));
                request.setDescription(trimToNull(StandardTabularReader.getCell(values, index, "description")));
                request.setSecurityLevel(parseDataSecurityLevel(StandardTabularReader.getCell(values, index, "security_level")));

                try {
                    Optional<DataStandard> existing = repository.findByCodeIgnoreCase(request.getCode());
                    existing.ifPresentOrElse(
                        standard -> {
                            standardService.update(standard.getId(), request, null);
                            result.setUpdated(result.getUpdated() + 1);
                        },
                        () -> {
                            standardService.create(request, null);
                            result.setCreated(result.getCreated() + 1);
                        }
                    );
                } catch (RuntimeException e) {
                    result.addRowError(rowNumber, request.getCode(), "导入失败：" + safeMessage(e));
                    result.setSkipped(result.getSkipped() + 1);
                }
            }
        } catch (Exception e) {
            result.addError("读取导入文件失败：" + safeMessage(e));
        }
        return result;
    }

    private CellStyle createHeaderStyle(XSSFWorkbook workbook) {
        CellStyle style = workbook.createCellStyle();
        Font font = workbook.createFont();
        font.setBold(true);
        style.setFont(font);
        style.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setBorderBottom(BorderStyle.THIN);
        style.setBorderTop(BorderStyle.THIN);
        style.setBorderLeft(BorderStyle.THIN);
        style.setBorderRight(BorderStyle.THIN);
        return style;
    }

    private List<String> parseTags(String raw) {
        if (!StringUtils.hasText(raw)) {
            return List.of();
        }
        String[] parts = raw.split("[,;，；\\s]+");
        List<String> tags = new ArrayList<>();
        for (String part : parts) {
            String trimmed = part == null ? "" : part.trim();
            if (trimmed.isEmpty()) continue;
            tags.add(trimmed);
        }
        return tags;
    }

    private DataStandardStatus parseStatus(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String trimmed = raw.trim();
        return switch (trimmed) {
            case "草稿" -> DataStandardStatus.DRAFT;
            case "评审中", "审核中" -> DataStandardStatus.IN_REVIEW;
            case "生效", "已生效", "有效", "启用", "已发布" -> DataStandardStatus.ACTIVE;
            case "弃用", "已弃用", "废弃", "已废弃" -> DataStandardStatus.DEPRECATED;
            case "退役", "已退役" -> DataStandardStatus.RETIRED;
            case "归档", "已归档" -> DataStandardStatus.ARCHIVED;
            default -> {
                String token = trimmed.toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
                try {
                    yield DataStandardStatus.valueOf(token);
                } catch (Exception ignored) {
                    yield null;
                }
            }
        };
    }

    private DataSecurityLevel parseDataSecurityLevel(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        SecurityLevelCatalog.DataSecurityLevel parsed = SecurityLevelCatalog.DataSecurityLevel.parse(raw.trim());
        if (parsed == null) {
            return null;
        }
        return switch (parsed) {
            case PUBLIC -> DataSecurityLevel.PUBLIC;
            case INTERNAL -> DataSecurityLevel.INTERNAL;
            case SECRET -> DataSecurityLevel.SECRET;
            case CONFIDENTIAL -> DataSecurityLevel.CONFIDENTIAL;
        };
    }

    private Boolean parseNullable(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String token = raw.trim().toLowerCase(Locale.ROOT);
        if (token.equals("1") || token.equals("true") || token.equals("y") || token.equals("yes") || token.equals("是")) {
            return Boolean.TRUE;
        }
        if (token.equals("0") || token.equals("false") || token.equals("n") || token.equals("no") || token.equals("否")) {
            return Boolean.FALSE;
        }
        return null;
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String safeMessage(Throwable e) {
        if (e == null) return "未知错误";
        String message = e.getMessage();
        return StringUtils.hasText(message) ? message : e.getClass().getSimpleName();
    }
}
