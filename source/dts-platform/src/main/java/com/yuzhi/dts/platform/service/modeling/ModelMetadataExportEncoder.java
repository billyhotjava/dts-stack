package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Whitelisted revision metadata only; writes all spreadsheet values as text, never as formulas. */
public final class ModelMetadataExportEncoder {
    private ModelMetadataExportEncoder() {}

    public static byte[] encode(List<ModelSpecView> selected, ObjectMapper json) {
        try (var workbook = new XSSFWorkbook();
                var out = new ByteArrayOutputStream()) {
            var modelSheet = workbook.createSheet("models");
            ModelMetadataWorkbook.writeRow(modelSheet, 0, ModelMetadataWorkbook.MODEL_HEADERS);
            var fieldSheet = workbook.createSheet("fields");
            ModelMetadataWorkbook.writeRow(fieldSheet, 0, ModelMetadataWorkbook.FIELD_HEADERS);
            var refsSheet = workbook.createSheet("references");
            ModelMetadataWorkbook.writeRow(
                    refsSheet, 0, List.of("model_key", "kind", "id", "revision"));
            List<Map<String, Object>> documents = new ArrayList<>();
            int modelRow = 1, fieldRow = 1, refRow = 1;
            StringBuilder dictionary =
                    new StringBuilder(
                            "<!doctype html><html lang=\"zh-CN\"><meta"
                                + " charset=\"utf-8\"><title>模型数据字典</title><style>body{font-family:sans-serif;margin:24px;color:#1c2942}table{border-collapse:collapse;width:100%;margin-bottom:24px}th,td{border:1px"
                                + " solid"
                                + " #ccd5e3;padding:8px;text-align:left;overflow-wrap:anywhere}th{background:#edf2fa}</style><body><h1>固定修订模型数据字典</h1><p>仅含模型元数据及固定引用，不含业务数据、SQL、连接信息或密码。结构默认值及自动生成方式属于加工配置，未记录在该修订定义中的内容不作推断。</p>");
            for (var model : selected) {
                String key = "m_" + model.id().toString().replace("-", "") + "_" + model.revision();
                var definition = model.dimensionDefinitionRef();
                ModelMetadataWorkbook.writeRow(
                        modelSheet,
                        modelRow++,
                        Arrays.asList(
                                "1",
                                key,
                                model.name(),
                                model.modelType(),
                                model.warehouseLayerCode(),
                                model.implementationPolicy() == null
                                        ? ""
                                        : model.implementationPolicy().physicalName(),
                                model.domainId(),
                                model.businessProcessId(),
                                model.dataMartId(),
                                model.subjectDomainId(),
                                definition == null ? "" : definition.dimensionDefinitionId(),
                                definition == null ? "" : definition.revision(),
                                model.description(),
                                model.revision(),
                                model.checksum(),
                                model.grain() == null ? "" : model.grain().statement(),
                                model.factShape(),
                                model.timeSemantics() == null ? "" : model.timeSemantics().type(),
                                model.timeSemantics() == null
                                        ? ""
                                        : String.join(",", model.timeSemantics().fields()),
                                model.consumptionScenario()));
                dictionary
                        .append("<h2>")
                        .append(html(model.name()))
                        .append(" · r")
                        .append(model.revision())
                        .append("</h2><p>")
                        .append(html(model.checksum()))
                        .append(
                                "</p><table><thead><tr><th>字段</th><th>显示名</th><th>类型</th><th>作用</th><th>可空</th><th>密级</th><th>固定标准引用</th></tr></thead><tbody>");
                for (var field : model.fields()) {
                    var b =
                            model.standardBindings().stream()
                                    .filter(v -> v.fieldName().equals(field.name()))
                                    .findFirst()
                                    .orElse(null);
                    ModelMetadataWorkbook.writeRow(
                            fieldSheet,
                            fieldRow++,
                            Arrays.asList(
                                    key,
                                    field.name(),
                                    field.displayName(),
                                    field.dataType(),
                                    field.role(),
                                    field.nullable(),
                                    field.securityLevel(),
                                    b == null ? "" : b.standardElementId(),
                                    b == null ? "" : b.standardElementVersion(),
                                    b == null ? "" : b.referenceCode(),
                                    b == null ? "" : b.referenceCodeVersion(),
                                    field.dimensionAttributeCode(),
                                    field.redundant(),
                                    field.redundancySourceRef(),
                                    field.sourceFieldRef(),
                                    b == null ? "" : b.measurementUnitId(),
                                    b == null ? "" : b.measurementUnitVersion()));
                    dictionary
                            .append("<tr><td>")
                            .append(html(field.name()))
                            .append("</td><td>")
                            .append(html(field.displayName()))
                            .append("</td><td>")
                            .append(html(field.dataType()))
                            .append("</td><td>")
                            .append(html(field.role()))
                            .append("</td><td>")
                            .append(Boolean.TRUE.equals(field.nullable()) ? "是" : "否")
                            .append("</td><td>")
                            .append(html(field.securityLevel()))
                            .append("</td><td>")
                            .append(html(b))
                            .append("</td></tr>");
                }
                dictionary.append("</tbody></table>");
                for (var ref : model.dependsOn())
                    ModelMetadataWorkbook.writeRow(
                            refsSheet,
                            refRow++,
                            List.of(key, "MODEL", ref.modelSpecId(), ref.revision()));
                for (var ref : model.dimensionRefs())
                    ModelMetadataWorkbook.writeRow(
                            refsSheet,
                            refRow++,
                            List.of(key, "DIMENSION", ref.modelSpecId(), ref.revision()));
                for (var ref : model.metricRefs())
                    ModelMetadataWorkbook.writeRow(
                            refsSheet,
                            refRow++,
                            List.of(key, "METRIC", ref.metricId(), ref.version()));
                Map<String, Object> document = new LinkedHashMap<>();
                document.put("modelSpecId", model.id());
                document.put("revision", model.revision());
                document.put("checksum", model.checksum());
                document.put("name", model.name());
                document.put("modelType", model.modelType());
                document.put("warehouseLayerCode", model.warehouseLayerCode());
                document.put("domainId", model.domainId());
                document.put("businessProcessId", model.businessProcessId());
                document.put("dataMartId", model.dataMartId());
                document.put("subjectDomainId", model.subjectDomainId());
                document.put("fields", model.fields());
                document.put("standardBindings", model.standardBindings());
                document.put("dimensionDefinitionRef", model.dimensionDefinitionRef());
                document.put("dependsOn", model.dependsOn());
                document.put("dimensionRefs", model.dimensionRefs());
                document.put("metricRefs", model.metricRefs());
                document.put("grain", model.grain());
                document.put("factShape", model.factShape());
                document.put("timeSemantics", model.timeSemantics());
                document.put("description", model.description());
                documents.add(document);
            }
            Map<String, byte[]> files = new LinkedHashMap<>();
            files.put("model-metadata-v1.xlsx", ModelWorkbookIO.write(workbook));
            files.put(
                    "model-definitions.json",
                    json.writeValueAsBytes(Map.of("schemaVersion", 1, "models", documents)));
            files.put(
                    "dictionary.html",
                    dictionary
                            .append("</body></html>")
                            .toString()
                            .getBytes(StandardCharsets.UTF_8));
            List<Map<String, Object>> manifest = new ArrayList<>();
            for (var entry : files.entrySet())
                manifest.add(
                        Map.of(
                                "path",
                                entry.getKey(),
                                "size",
                                entry.getValue().length,
                                "sha256",
                                ModelWorkbookIO.sha256(entry.getValue())));
            files.put(
                    "manifest.json",
                    json.writeValueAsBytes(
                            Map.of(
                                    "schemaVersion",
                                    1,
                                    "createdAt",
                                    java.time.Instant.now().toString(),
                                    "files",
                                    manifest)));
            try (var zip = new ZipOutputStream(out)) {
                for (var entry : files.entrySet()) {
                    zip.putNextEntry(new ZipEntry(entry.getKey()));
                    zip.write(entry.getValue());
                    zip.closeEntry();
                }
            }
            return out.toByteArray();
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("MODEL_METADATA_EXPORT_FAILED", failure);
        }
    }

    private static String html(Object value) {
        return Objects.toString(value, "")
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
