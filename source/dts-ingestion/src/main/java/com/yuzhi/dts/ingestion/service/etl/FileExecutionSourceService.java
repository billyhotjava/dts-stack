package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.service.IngestionAccessContractService;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** File identity belongs to the execution revision; a legacy insertion sequence is never a source row proof. */
@Service
public class FileExecutionSourceService {
    private final IngestionExecutionRepository executions;
    private final IngestionAccessContractService contracts;
    private final ObjectMapper mapper;
    public FileExecutionSourceService(IngestionExecutionRepository executions, IngestionAccessContractService contracts,
                                      ObjectMapper mapper) {
        this.executions = executions; this.contracts = contracts; this.mapper = mapper;
    }

    public record Reference(String fileId, String fileHash, String fileType, String originalName,
                            String sheetName, Integer sheetIndex, String rowNumberKind, int contractVersion,
                            boolean positionVerified, String reason) {}

    public JsonNode freeze(IngestionTask task) {
        JsonNode source = task.getSourceConfig();
        if (source == null || !source.hasNonNull("_fileId")) return null;
        return identity(source).put("contractVersion", 0).put("positionVerified", false)
            .put("rowNumberKind", "UNVERIFIED")
            .put("reason", "本次文件已固定，原始行位置将在执行准备完成后核验");
    }

    public JsonNode capture(IngestionTask task, Map<String, Object> job) {
        JsonNode source = task.getSourceConfig();
        if (source == null || !source.hasNonNull("_fileId")) return null;
        JsonNode reader = mapper.valueToTree(job).path("job").path("content").path(0).path("reader");
        JsonNode parameters = reader.path("parameter");
        boolean excel = "excelreader".equalsIgnoreCase(reader.path("name").asText())
            && parameters.path("sourceRowNumberContractVersion").asInt() == 1
            && "WORKSHEET_ROW".equals(parameters.path("sourceRowNumberKind").asText());
        boolean csv = "dtscsvreader".equalsIgnoreCase(reader.path("name").asText())
            && parameters.path("sourceRowNumberContractVersion").asInt() == 1
            && "CSV_RECORD".equals(parameters.path("sourceRowNumberKind").asText());
        String expectedPath = source.path("_containerPath").asText(source.path("path").asText(""));
        JsonNode actualPath = parameters.path("path");
        boolean sameFile = !expectedPath.isBlank() && (actualPath.isTextual() ? expectedPath.equals(actualPath.asText())
            : actualPath.isArray() && actualPath.size() == 1 && expectedPath.equals(actualPath.path(0).asText()));
        boolean verified = sameFile && parameters.path("includeSourceRowNumber").asBoolean() && (excel || csv);
        ObjectNode snapshot = identity(source);
        snapshot.remove("sheetName"); snapshot.remove("sheetIndex");
        if (excel) {
            if (!parameters.path("sheetName").asText("").isBlank()) snapshot.put("sheetName", parameters.path("sheetName").asText());
            else snapshot.put("sheetIndex", parameters.path("sheetIndex").asInt(0));
        }
        snapshot.put("version", 1).put("positionVerified", verified)
            .put("rowNumberKind", csv ? "CSV_RECORD" : excel ? "WORKSHEET_ROW" : "UNVERIFIED")
            .put("contractVersion", verified ? 1 : 0);
        return snapshot;
    }

    @Transactional(readOnly = true)
    public Reference get(long taskId, long executionId) {
        IngestionExecution execution = executions.findById(executionId)
            .orElseThrow(() -> new NoSuchElementException("EXECUTION_NOT_FOUND"));
        if (!execution.getTask().getId().equals(taskId)) throw new NoSuchElementException("EXECUTION_NOT_FOUND");
        JsonNode source = execution.getFileSourceSnapshot();
        if (source == null && execution.getTaskRevisionId() != null) {
            IngestionTask revision = contracts.materializeExecutionTask(execution.getTask(), execution.getTaskRevisionId());
            if (revision.getSourceConfig() != null && revision.getSourceConfig().hasNonNull("_fileId"))
                source = identity(revision.getSourceConfig());
        }
        if (source == null) return new Reference(null, null, null, null, null, null,
            "UNVERIFIED", 0, false, "本次运行未保留可核验的固定文件来源");
        boolean verified = source.path("version").asInt() == 1 && source.path("positionVerified").asBoolean();
        return new Reference(text(source, "fileId"), text(source, "fileHash"), text(source, "fileType"),
            text(source, "originalName"), text(source, "sheetName"),
            source.path("sheetIndex").isIntegralNumber() ? source.path("sheetIndex").asInt() : null,
            source.path("rowNumberKind").asText("UNVERIFIED"), source.path("contractVersion").asInt(), verified,
            verified ? null : "可以手工查看固定版本的原文件；该运行的落库序号不能自动当作原文件行号");
    }

    private ObjectNode identity(JsonNode source) {
        ObjectNode result = mapper.createObjectNode();
        for (String field : new String[]{"fileId", "originalName", "sheetName", "sheetIndex"}) {
            if (source.hasNonNull("_" + field)) result.set(field, source.get("_" + field).deepCopy());
        }
        if (source.hasNonNull("_fileHash")) result.set("fileHash", source.get("_fileHash").deepCopy());
        result.put("fileType", resolveNormalizedFileType(source));
        return result;
    }

    private static String resolveNormalizedFileType(JsonNode source) {
        String declared = text(source, "_fileType");
        if (declared == null) {
            declared = text(source, "fileType");
        }
        String mapped = mapFileTypeToken(declared);
        if (mapped != null) {
            return mapped;
        }
        String originalName = text(source, "_originalName");
        if (originalName == null) {
            originalName = text(source, "originalName");
        }
        if (originalName != null) {
            int dot = originalName.lastIndexOf('.');
            if (dot >= 0 && dot < originalName.length() - 1) {
                String fromExt = mapFileTypeToken(originalName.substring(dot + 1));
                if (fromExt != null) {
                    return fromExt;
                }
            }
        }
        return "excel";
    }

    private static String mapFileTypeToken(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (normalized.startsWith(".")) {
            normalized = normalized.substring(1);
        }
        return switch (normalized) {
            case "csv" -> "csv";
            case "res" -> "res";
            case "json", "jsonl", "ndjson", "jsonfilereader", "jsonreader" -> "json";
            case "log", "txt", "text", "logfilereader", "logreader" -> "log";
            case "excel", "xlsx", "xls", "excelreader" -> "excel";
            default -> null;
        };
    }

    private static String text(JsonNode node, String field) { return node.path(field).isTextual() ? node.path(field).asText() : null; }
}
