package com.yuzhi.dts.platform.service.modeling;

import static com.yuzhi.dts.platform.service.modeling.ModelWorkbookIO.invalid;

import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Versioned model-metadata mapping on POI, separate from business-row ingestion. */
public final class ModelMetadataWorkbook {
    public static final String VERSION = "1";
    public static final List<String> MODEL_HEADERS =
            List.of(
                    "schema_version",
                    "model_key",
                    "name",
                    "model_type",
                    "warehouse_layer",
                    "physical_name",
                    "domain_id",
                    "business_process_id",
                    "data_mart_id",
                    "subject_domain_id",
                    "dimension_definition_id",
                    "dimension_revision",
                    "description",
                    "model_revision",
                    "model_checksum",
                    "grain_statement",
                    "fact_shape",
                    "time_semantics_type",
                    "time_fields",
                    "consumption_scenario");
    public static final List<String> FIELD_HEADERS =
            List.of(
                    "model_key",
                    "name",
                    "display_name",
                    "data_type",
                    "role",
                    "nullable",
                    "security_level",
                    "standard_id",
                    "standard_version",
                    "reference_code",
                    "reference_code_version",
                    "dimension_attribute_code",
                    "redundant",
                    "redundancy_source",
                    "source_field_ref",
                    "measurement_unit_id",
                    "measurement_unit_version");

    public record ModelRow(
            String modelKey,
            String name,
            ModelType modelType,
            String warehouseLayerCode,
            String physicalName,
            String domainId,
            String businessProcessId,
            String dataMartId,
            String subjectDomainId,
            String dimensionDefinitionId,
            Integer dimensionRevision,
            String description,
            String grainStatement,
            String factShape,
            String timeSemanticsType,
            List<String> timeFields,
            String consumptionScenario,
            List<ModelField> fields,
            List<StandardBinding> standardBindings,
            List<ModelRevisionRef> dependsOn,
            List<ModelRevisionRef> dimensionRefs,
            List<MetricRef> metricRefs) {}

    public record Preview(
            int schemaVersion,
            String sourceChecksum,
            List<String> sheetNames,
            String selectedSheet,
            List<ModelRow> models,
            List<ModelField> recognizedFields,
            List<String> notes) {}

    private ModelMetadataWorkbook() {}

    public static Preview preview(
            byte[] bytes, String mode, int sheetIndex, int headerRow, String classification) {
        try (var workbook = ModelWorkbookIO.read(bytes)) {
            List<String> sheets = new ArrayList<>();
            for (var sheet : workbook) sheets.add(sheet.getSheetName());
            if ("FIELDS".equals(mode)) {
                if (sheetIndex < 0
                        || sheetIndex >= sheets.size()
                        || headerRow < 1
                        || headerRow > 50) throw invalid("请选择有效工作表与表头行（1-50）");
                var selected = workbook.getSheetAt(sheetIndex);
                return new Preview(
                        1,
                        ModelWorkbookIO.sha256(bytes),
                        List.copyOf(sheets),
                        selected.getSheetName(),
                        List.of(),
                        recognize(selected, headerRow - 1, classification),
                        List.of(
                                "仅返回字段结构，不导入业务行；类型来自表头后最多200行样本，请确认名称、类型和可空性。",
                                "中文表头使用临时字段名，请在应用前完善英文名称。"));
            }
            if (!"MODELS".equals(mode)) throw invalid("导入模式无效");
            List<Map<String, String>> models = rows(workbook.getSheet("models"), MODEL_HEADERS, 50);
            List<Map<String, String>> fields =
                    rows(workbook.getSheet("fields"), FIELD_HEADERS, 10_000);
            List<Map<String, String>> refs =
                    workbook.getSheet("references") == null
                            ? List.of()
                            : rows(
                                    workbook.getSheet("references"),
                                    List.of("model_key", "kind", "id", "revision"),
                                    5000);
            Set<String> keys = new HashSet<>();
            List<ModelRow> result = new ArrayList<>();
            for (var row : models) {
                if (!VERSION.equals(row.get("schema_version"))) throw invalid("模型模板版本不支持，请下载当前模板");
                String key = required(row, "model_key"), name = required(row, "name");
                if (!key.matches("[A-Za-z0-9_-]{1,64}") || !keys.add(key))
                    throw invalid("model_key必须唯一，且只含字母数字、下划线或连字符");
                ModelType type;
                try {
                    type = ModelType.valueOf(required(row, "model_type").toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException failure) {
                    throw invalid("模型类型须为SOURCE、DIMENSION、FACT、SUMMARY或APPLICATION");
                }
                List<ModelField> mapped = new ArrayList<>();
                List<StandardBinding> bindings = new ArrayList<>();
                Set<String> names = new HashSet<>();
                for (var f : fields)
                    if (key.equals(f.get("model_key"))) {
                        String fieldName = required(f, "name"), dataType = required(f, "data_type");
                        if (!fieldName.matches("[a-z_][a-z0-9_]{0,62}") || !names.add(fieldName))
                            throw invalid("字段英文名称须唯一，使用小写字母、数字和下划线");
                        ModelFieldPhysicalTypeContract.requireSupported(dataType);
                        FieldRole role;
                        try {
                            role =
                                    FieldRole.valueOf(
                                            value(f, "role", "ATTRIBUTE").toUpperCase(Locale.ROOT));
                        } catch (IllegalArgumentException failure) {
                            throw invalid("字段作用无效");
                        }
                        String level = value(f, "security_level", classification);
                        mapped.add(
                                new ModelField(
                                        fieldName,
                                        value(f, "display_name", fieldName),
                                        dataType,
                                        bool(f, "nullable", true),
                                        blank(f.get("source_field_ref")),
                                        role,
                                        level,
                                        blank(f.get("dimension_attribute_code")),
                                        bool(f, "redundant", false),
                                        blank(f.get("redundancy_source"))));
                        UUID standard = uuid(f.get("standard_id")),
                                unit = uuid(f.get("measurement_unit_id"));
                        String code = blank(f.get("reference_code"));
                        Integer standardVersion = integer(f.get("standard_version")),
                                codeVersion = integer(f.get("reference_code_version")),
                                unitVersion = integer(f.get("measurement_unit_version"));
                        if ((standard == null) != (standardVersion == null)
                                || (code == null) != (codeVersion == null)
                                || (unit == null) != (unitVersion == null))
                            throw invalid("标准、码表和计量单位的身份与版本必须同时填写");
                        if (standard != null || code != null || unit != null)
                            bindings.add(
                                    new StandardBinding(
                                            fieldName,
                                            standard,
                                            standardVersion,
                                            code,
                                            codeVersion,
                                            unit,
                                            unitVersion,
                                            level));
                    }
                if (mapped.isEmpty() || mapped.size() > 1000) throw invalid("每个模型必须有1至1000个字段");
                List<ModelRevisionRef> dependencies = new ArrayList<>(),
                        dimensions = new ArrayList<>();
                List<MetricRef> metrics = new ArrayList<>();
                for (var ref : refs)
                    if (key.equals(ref.get("model_key"))) {
                        int revision = requiredInteger(ref.get("revision"));
                        switch (required(ref, "kind")) {
                            case "MODEL" ->
                                    dependencies.add(
                                            new ModelRevisionRef(
                                                    uuid(required(ref, "id")), revision));
                            case "DIMENSION" ->
                                    dimensions.add(
                                            new ModelRevisionRef(
                                                    uuid(required(ref, "id")), revision));
                            case "METRIC" ->
                                    metrics.add(new MetricRef(required(ref, "id"), revision));
                            default -> throw invalid("引用类型无效");
                        }
                    }
                for (String id :
                        List.of(
                                "domain_id",
                                "business_process_id",
                                "data_mart_id",
                                "subject_domain_id",
                                "dimension_definition_id")) uuid(row.get(id));
                result.add(
                        new ModelRow(
                                key,
                                name,
                                type,
                                required(row, "warehouse_layer"),
                                value(row, "physical_name", ""),
                                value(row, "domain_id", ""),
                                value(row, "business_process_id", ""),
                                value(row, "data_mart_id", ""),
                                value(row, "subject_domain_id", ""),
                                value(row, "dimension_definition_id", ""),
                                integer(row.get("dimension_revision")),
                                value(row, "description", ""),
                                value(row, "grain_statement", ""),
                                value(row, "fact_shape", ""),
                                value(row, "time_semantics_type", ""),
                                Arrays.stream(value(row, "time_fields", "").split(","))
                                        .map(String::trim)
                                        .filter(v -> !v.isBlank())
                                        .toList(),
                                value(row, "consumption_scenario", ""),
                                List.copyOf(mapped),
                                List.copyOf(bindings),
                                List.copyOf(dependencies),
                                List.copyOf(dimensions),
                                List.copyOf(metrics)));
            }
            if (result.isEmpty()) throw invalid("模板中没有模型定义");
            if (fields.stream().anyMatch(row -> !keys.contains(row.get("model_key")))
                    || refs.stream().anyMatch(row -> !keys.contains(row.get("model_key"))))
                throw invalid("字段或引用指向不存在的model_key");
            return new Preview(
                    1,
                    ModelWorkbookIO.sha256(bytes),
                    List.copyOf(sheets),
                    "models",
                    List.copyOf(result),
                    List.of(),
                    List.of(
                            "预览不创建模型或物理表；应用后仅保存模型定义草稿，加工逻辑需在工作区维护。",
                            "模型引用保持填写的原ID和固定版本，不按名称推断或自动替换；维度表需选择当前有权引用的维度定义。"));
        } catch (java.io.IOException failure) {
            throw invalid("工作簿读取失败");
        }
    }

    public static byte[] template() {
        try (var workbook = new XSSFWorkbook()) {
            var models = workbook.createSheet("models");
            writeRow(models, 0, MODEL_HEADERS);
            writeRow(
                    models,
                    1,
                    List.of(
                            "1",
                            "sample",
                            "原始台账",
                            "SOURCE",
                            "ODS_RAW",
                            "ods_sample",
                            "",
                            "",
                            "",
                            "",
                            "",
                            "",
                            "仅为模型定义示例",
                            "",
                            "",
                            "",
                            "",
                            "",
                            "",
                            ""));
            var fields = workbook.createSheet("fields");
            writeRow(fields, 0, FIELD_HEADERS);
            writeRow(
                    fields,
                    1,
                    List.of(
                            "sample",
                            "id",
                            "标识",
                            "bigint",
                            "KEY",
                            "false",
                            "INTERNAL",
                            "",
                            "",
                            "",
                            "",
                            "",
                            "false",
                            "",
                            "",
                            "",
                            ""));
            writeRow(
                    fields,
                    2,
                    List.of(
                            "sample",
                            "name",
                            "名称",
                            "text",
                            "ATTRIBUTE",
                            "true",
                            "INTERNAL",
                            "",
                            "",
                            "",
                            "",
                            "",
                            "false",
                            "",
                            "",
                            "",
                            ""));
            writeRow(
                    workbook.createSheet("references"),
                    0,
                    List.of("model_key", "kind", "id", "revision"));
            var help = workbook.createSheet("使用说明");
            writeRow(help, 0, List.of("模板版本1；删除示例后填写。model_key仅关联本工作簿中的模型和字段，不是平台模型ID。"));
            writeRow(help, 1, List.of("预览不执行SQL，不创建表、不导入业务行。公式、宏、外部链接不被接受。"));
            writeRow(help, 2, List.of("业务归属可在草稿阶段完善；维度定义和标准等引用必须使用真实ID和固定版本。"));
            return ModelWorkbookIO.write(workbook);
        } catch (java.io.IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static List<Map<String, String>> rows(
            Sheet sheet, List<String> requiredHeaders, int limit) {
        if (sheet == null) throw invalid("缺少工作表：" + requiredHeaders.getFirst());
        var header = sheet.getRow(0);
        if (header == null) throw invalid("工作表缺少表头");
        Map<String, Integer> columns = new LinkedHashMap<>();
        for (var cell : header) {
            String key = ModelWorkbookIO.text(cell);
            if (!key.isEmpty() && columns.put(key, cell.getColumnIndex()) != null)
                throw invalid("工作表表头重复");
        }
        if (!columns.keySet().containsAll(requiredHeaders)) throw invalid("工作表字段不完整，请使用版本1模板");
        List<Map<String, String>> result = new ArrayList<>();
        for (int i = 1; i <= sheet.getLastRowNum(); i++) {
            var row = sheet.getRow(i);
            if (row == null) continue;
            Map<String, String> value = new LinkedHashMap<>();
            for (String key : requiredHeaders)
                value.put(key, ModelWorkbookIO.text(row.getCell(columns.get(key))));
            if (value.values().stream().allMatch(String::isBlank)) continue;
            if (result.size() >= limit) throw invalid("工作表超出允许行数：" + limit);
            result.add(value);
        }
        return List.copyOf(result);
    }

    public static void writeRow(Sheet sheet, int number, List<?> values) {
        var row = sheet.createRow(number);
        for (int i = 0; i < values.size(); i++) {
            var cell = row.createCell(i, CellType.STRING);
            cell.setCellValue(values.get(i) == null ? "" : String.valueOf(values.get(i)));
        }
    }

    private static List<ModelField> recognize(Sheet sheet, int headerIndex, String classification) {
        var header = sheet.getRow(headerIndex);
        if (header == null || header.getLastCellNum() < 1 || header.getLastCellNum() > 200)
            throw invalid("表头须包含1至200列");
        List<ModelField> result = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (int index = 0; index < header.getLastCellNum(); index++) {
            String label = ModelWorkbookIO.text(header.getCell(index));
            if (label.isBlank()) throw invalid("表头不能包含空列");
            String name = label.matches("[a-z_][a-z0-9_]{0,62}") ? label : "field_" + (index + 1);
            if (!names.add(name)) throw invalid("表头重复，请先完善源文件");
            String type = null;
            for (int r = headerIndex + 1;
                    r <= Math.min(sheet.getLastRowNum(), headerIndex + 200);
                    r++) {
                var row = sheet.getRow(r);
                var cell = row == null ? null : row.getCell(index);
                if (cell == null || cell.getCellType() == CellType.BLANK) continue;
                String next =
                        switch (cell.getCellType()) {
                            case BOOLEAN -> "boolean";
                            case NUMERIC ->
                                    DateUtil.isCellDateFormatted(cell)
                                            ? "timestamp"
                                            : Math.rint(cell.getNumericCellValue())
                                                            == cell.getNumericCellValue()
                                                    ? "bigint"
                                                    : "numeric";
                            default -> "text";
                        };
                type =
                        type == null
                                ? next
                                : type.equals(next)
                                        ? type
                                        : ("numeric".equals(type) && "bigint".equals(next)
                                                        || "bigint".equals(type)
                                                                && "numeric".equals(next))
                                                ? "numeric"
                                                : "text";
            }
            result.add(
                    new ModelField(
                            name,
                            label,
                            type == null ? "text" : type,
                            true,
                            null,
                            FieldRole.ATTRIBUTE,
                            classification,
                            null,
                            false,
                            null));
        }
        return List.copyOf(result);
    }

    private static String value(Map<String, String> row, String key, String fallback) {
        String value = row.get(key);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String required(Map<String, String> row, String key) {
        String value = blank(row.get(key));
        if (value == null) throw invalid("缺少字段：" + key);
        return value;
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static UUID uuid(String value) {
        if (blank(value) == null) return null;
        if (!value.matches("[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}"))
            throw invalid("引用ID必须是UUID");
        return UUID.fromString(value);
    }

    private static Integer integer(String value) {
        if (blank(value) == null) return null;
        try {
            int n = Integer.parseInt(value);
            if (n < 1) throw invalid("版本必须为正整数");
            return n;
        } catch (NumberFormatException failure) {
            throw invalid("版本必须为正整数");
        }
    }

    private static int requiredInteger(String value) {
        Integer n = integer(value);
        if (n == null) throw invalid("引用必须填写固定版本");
        return n;
    }

    private static boolean bool(Map<String, String> row, String key, boolean fallback) {
        String value = blank(row.get(key));
        if (value == null) return fallback;
        if ("true".equalsIgnoreCase(value)) return true;
        if ("false".equalsIgnoreCase(value)) return false;
        throw invalid(key + "必须为true或false");
    }
}
