package com.yuzhi.dts.analytics.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenImport;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenImportRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenImportRepository.Summary;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Screen JSON imports (sprint108 F1-T02): the records that let "import new revision" merge over on-site changes and be
 * reverted. The rules are in worklog/v2.2.3/sprint108/assets/01-合并规则与示例.md §10. Writing the screen itself stays
 * in ScreenResource's shared draft write step; this class only checks requests and keeps the records.
 */
@Service
public class ScreenImportService {

    public static final int MAX_PACKAGE_BYTES = 2 * 1024 * 1024;
    /** Non-reverted imports that keep both texts; the next one keeps only its package (§10.3). */
    static final int KEEP_FULL = 20;
    private static final Pattern SOURCE_KEY = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,127}$");
    private static final Set<String> MERGE_BASE_SOURCES = Set.of(
        AnalyticsScreenImport.BASE_STORED, AnalyticsScreenImport.BASE_FILE, AnalyticsScreenImport.BASE_NONE);
    private static final List<String> SUMMARY_COUNTS =
        List.of("takeIncoming", "keepLocal", "conflicts", "added", "removedIncoming", "localOnly");
    private static final int MAX_SUMMARY_CHOICES = 2000;

    private final AnalyticsScreenImportRepository importRepository;
    private final ObjectMapper objectMapper;

    public ScreenImportService(AnalyticsScreenImportRepository importRepository, ObjectMapper objectMapper) {
        this.importRepository = importRepository;
        this.objectMapper = objectMapper;
    }

    /** A request the import endpoints refuse, with the status and code the editor shows. */
    public static class ImportRejected extends RuntimeException {
        private final HttpStatus status;
        private final String code;
        private final String reason;

        ImportRejected(HttpStatus status, String code, String message) {
            this(status, code, message, null);
        }

        ImportRejected(HttpStatus status, String code, String message, String reason) {
            super(message);
            this.status = status;
            this.code = code;
            this.reason = reason;
        }

        public HttpStatus getStatus() {
            return status;
        }

        public String getCode() {
            return code;
        }

        public String getReason() {
            return reason;
        }
    }

    public record ImportFile(String fileName, String packageText, String packageSha256, String sourceKey, String revision) {}

    public record MergeRequest(
        ImportFile file,
        Long baseImportId,
        String baseSource,
        Instant expectedUpdatedAt,
        JsonNode mergedConfig,
        JsonNode summary
    ) {}

    /* ---------- requests ---------- */

    /** {@code { fileName, packageText }}, shared by POST /api/screens importSource and the merge request. */
    public ImportFile readImportFile(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw invalid("INVALID_PACKAGE", "缺少导入文件");
        }
        String fileName = text(node.path("fileName"));
        String packageText = node.path("packageText").isTextual() ? node.path("packageText").asText() : null;
        if (fileName == null || fileName.length() > 255) {
            throw invalid("INVALID_PACKAGE", "导入文件名为空或超过 255 个字符");
        }
        if (packageText == null) {
            throw invalid("INVALID_PACKAGE", "缺少导入文件内容");
        }
        byte[] bytes = packageText.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_PACKAGE_BYTES) {
            throw new ImportRejected(HttpStatus.PAYLOAD_TOO_LARGE, "PACKAGE_TOO_LARGE", "导入文件超过 2 MB");
        }
        JsonNode parsed;
        try {
            parsed = objectMapper.readTree(packageText);
        } catch (JsonProcessingException ex) {
            throw invalid("INVALID_PACKAGE", "导入文件不是有效的 JSON");
        }
        if (parsed == null || !parsed.isObject()) {
            throw invalid("INVALID_PACKAGE", "导入文件不是大屏 JSON 对象");
        }
        String sourceKey = text(parsed.path("id"));
        String revision = fileName.toLowerCase().endsWith(".json") ? fileName.substring(0, fileName.length() - 5) : fileName;
        return new ImportFile(
            fileName,
            packageText,
            HexFormat.of().formatHex(sha256(bytes)),
            sourceKey != null && SOURCE_KEY.matcher(sourceKey).matches() ? sourceKey : null,
            revision.isBlank() ? null : revision
        );
    }

    public MergeRequest readMergeRequest(JsonNode body) {
        if (body == null || !body.isObject()) {
            throw invalid("INVALID_REQUEST", "请求体必须是 JSON 对象");
        }
        ImportFile file = readImportFile(body);
        String baseSource = text(body.path("baseSource"));
        if (baseSource == null || !MERGE_BASE_SOURCES.contains(baseSource)) {
            throw invalid("INVALID_BASE", "baseSource 只能是 stored、file 或 none");
        }
        Long baseImportId = body.path("baseImportId").canConvertToLong() ? body.path("baseImportId").asLong() : null;
        if (AnalyticsScreenImport.BASE_STORED.equals(baseSource) && baseImportId == null) {
            throw invalid("INVALID_BASE", "用上次导入的底稿时必须给出 baseImportId");
        }
        Instant expectedUpdatedAt = parseInstant(text(body.path("expectedUpdatedAt")));
        if (expectedUpdatedAt == null) {
            throw invalid("INVALID_REQUEST", "缺少或无法识别 expectedUpdatedAt");
        }
        JsonNode mergedConfig = body.path("mergedConfig");
        if (!mergedConfig.isObject()) {
            throw invalid("INVALID_REQUEST", "缺少合并结果 mergedConfig");
        }
        JsonNode summary = body.path("summary").isObject() ? body.path("summary") : null;
        return new MergeRequest(file, baseImportId, baseSource, expectedUpdatedAt, mergedConfig, summary);
    }

    /** Checked under the screen row lock, before the merged config is written (§10.4). */
    public void checkMerge(AnalyticsScreen screen, MergeRequest request) {
        Instant updatedAt = screen.getUpdatedAt();
        // Millisecond precision: the editor may hand back the time through a JavaScript Date.
        if (updatedAt == null || !updatedAt.truncatedTo(ChronoUnit.MILLIS)
                .equals(request.expectedUpdatedAt().truncatedTo(ChronoUnit.MILLIS))) {
            throw new ImportRejected(HttpStatus.CONFLICT, "SCREEN_CHANGED", "大屏在打开导入后被保存过，请刷新后重新导入");
        }
        if (AnalyticsScreenImport.BASE_STORED.equals(request.baseSource())) {
            Long current = importRepository.findFirstByScreenIdAndRevertedAtIsNullOrderByIdDesc(screen.getId())
                .map(AnalyticsScreenImport::getId)
                .orElse(null);
            if (!request.baseImportId().equals(current)) {
                throw new ImportRejected(HttpStatus.CONFLICT, "BASE_CHANGED", "上次导入的底稿已经变了，请刷新后重新导入");
            }
        }
    }

    /** The draft to write back, checked under the screen row lock (§10.2). */
    public JsonNode planRevert(AnalyticsScreen screen, long importId) {
        AnalyticsScreenImport record = importRepository.findByIdAndScreenId(importId, screen.getId())
            .orElseThrow(() -> new ImportRejected(HttpStatus.NOT_FOUND, "NOT_FOUND", "导入记录不存在"));
        Long current = importRepository.findFirstByScreenIdAndRevertedAtIsNullOrderByIdDesc(screen.getId())
            .map(AnalyticsScreenImport::getId)
            .orElse(null);
        if (record.getRevertedAt() != null || !record.getId().equals(current)) {
            throw new ImportRejected(HttpStatus.CONFLICT, "NOT_LATEST", "只能撤回最近一次没有撤回的导入");
        }
        if (AnalyticsScreenImport.BASE_CREATE.equals(record.getBaseSource())) {
            throw new ImportRejected(HttpStatus.CONFLICT, "NOT_REVERTIBLE", "新建大屏的导入不能撤回，要删除请归档", "CREATE_RECORD");
        }
        if (record.getBeforeConfigJson() == null) {
            throw new ImportRejected(
                HttpStatus.CONFLICT, "NOT_REVERTIBLE", "导入前的草稿已清理（只保留最近 20 次），请用版本历史回滚", "BEFORE_CLEARED");
        }
        if (!contentSha256(screen).equals(record.getAfterConfigSha256())) {
            throw new ImportRejected(HttpStatus.CONFLICT, "SCREEN_CHANGED", "导入后草稿又保存过，不能撤回，请用版本历史回滚");
        }
        try {
            return objectMapper.readTree(record.getBeforeConfigJson());
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Stored draft of import " + importId + " is not JSON", ex);
        }
    }

    public List<Summary> currentBasesForSource(String sourceKey) {
        if (sourceKey == null || !SOURCE_KEY.matcher(sourceKey).matches()) {
            throw invalid("INVALID_SOURCE_KEY", "来源标识不合规");
        }
        return importRepository.findCurrentBasesBySourceKey(sourceKey, PageRequest.of(0, 20));
    }

    /* ---------- records ---------- */

    /** POST /api/screens with importSource: the first record of the screen, its base (§10.3 cleanup included). */
    public ObjectNode recordCreate(AnalyticsScreen screen, ImportFile file, Long userId, Function<Long, String> userName) {
        ObjectNode summary = objectMapper.createObjectNode();
        JsonNode components = readStored(screen.getComponentsJson(), true);
        summary.put("added", components.isArray() ? components.size() : 0);
        summary.set("classification", classificationSummary(screen, null));
        AnalyticsScreenImport record = newRecord(screen, file, AnalyticsScreenImport.BASE_CREATE, null, null, summary, userId);
        return toRecord(summaryOf(record), userName, false);
    }

    public ObjectNode recordMerge(
        AnalyticsScreen screen,
        MergeRequest request,
        String beforeContent,
        String classificationBefore,
        Long userId,
        Function<Long, String> userName
    ) {
        ObjectNode summary = objectMapper.createObjectNode();
        JsonNode sent = request.summary();
        for (String count : SUMMARY_COUNTS) {
            if (sent != null && sent.path(count).canConvertToInt()) {
                summary.put(count, sent.path(count).asInt());
            }
        }
        if (sent != null && sent.path("choices").isArray()) {
            ArrayNode choices = summary.putArray("choices");
            for (JsonNode choice : sent.path("choices")) {
                if (choices.size() >= MAX_SUMMARY_CHOICES) {
                    break;
                }
                String key = text(choice.path("key"));
                String value = text(choice.path("choice"));
                if (key != null && value != null) {
                    choices.addObject().put("key", key).put("choice", value);
                }
            }
        }
        summary.set("classification", classificationSummary(screen, classificationBefore));
        Long baseImportId = AnalyticsScreenImport.BASE_STORED.equals(request.baseSource()) ? request.baseImportId() : null;
        AnalyticsScreenImport record =
            newRecord(screen, request.file(), request.baseSource(), baseImportId, beforeContent, summary, userId);
        return toRecord(summaryOf(record), userName, true);
    }

    /** Marks the import reverted after the shared write step put its draft back (§10.2). */
    public ObjectNode markReverted(
        AnalyticsScreen screen,
        long importId,
        String classificationBefore,
        Long userId,
        Function<Long, String> userName
    ) {
        AnalyticsScreenImport record = importRepository.findByIdAndScreenId(importId, screen.getId()).orElseThrow();
        record.setRevertedBy(userId);
        record.setRevertedAt(Instant.now());
        importRepository.save(record);
        ObjectNode node = toRecord(summaryOf(record), userName, false);
        node.set("revertClassification", classificationSummary(screen, classificationBefore));
        return node;
    }

    /** GET /{id}/imports/latest: the current base with its package text. */
    public ObjectNode latest(AnalyticsScreen screen, Function<Long, String> userName) {
        AnalyticsScreenImport current = importRepository.findFirstByScreenIdAndRevertedAtIsNullOrderByIdDesc(screen.getId())
            .orElseThrow(() -> new ImportRejected(HttpStatus.NOT_FOUND, "NO_IMPORT", "这张大屏没有可用的导入记录"));
        Summary summary = summaryOf(current);
        ObjectNode node = toRecord(summary, userName, revertible(summary, current.getId(), contentSha256(screen)));
        if (current.getPackageText() == null) {
            node.putNull("packageText");
        } else {
            node.put("packageText", current.getPackageText());
        }
        return node;
    }

    /** GET /{id}/imports: newest first, without the two JSON texts. */
    public ObjectNode list(AnalyticsScreen screen, int page, int size, Function<Long, String> userName) {
        int safeSize = Math.max(1, Math.min(size, 50));
        Long currentId = importRepository.findSummaries(screen.getId(), Pageable.unpaged()).stream()
            .filter(item -> item.revertedAt() == null)
            .map(Summary::id)
            .findFirst()
            .orElse(null);
        List<Summary> items = importRepository.findSummaries(screen.getId(), PageRequest.of(Math.max(0, page), safeSize));
        String draftSha = items.stream().anyMatch(item -> item.id().equals(currentId)) ? contentSha256(screen) : null;
        ObjectNode out = objectMapper.createObjectNode();
        ArrayNode array = out.putArray("items");
        for (Summary item : items) {
            array.add(toRecord(item, userName, draftSha != null && revertible(item, currentId, draftSha)));
        }
        out.put("total", importRepository.countByScreenId(screen.getId()));
        return out;
    }

    /** §10.3, run after a merge or create inserted its record; reverts do not trigger it. */
    void cleanup(Long screenId) {
        List<Long> clearBoth = new ArrayList<>();
        List<Long> clearBefore = new ArrayList<>();
        int kept = 0;
        for (Summary item : importRepository.findSummaries(screenId, Pageable.unpaged())) {
            boolean hasText = item.packageAvailable() || item.beforeAvailable();
            if (item.revertedAt() != null) {
                if (hasText) {
                    clearBoth.add(item.id());
                }
                continue;
            }
            kept++;
            if (kept == KEEP_FULL + 1) {
                if (item.beforeAvailable()) {
                    clearBefore.add(item.id());
                }
            } else if (kept > KEEP_FULL + 1 && hasText) {
                clearBoth.add(item.id());
            }
        }
        if (!clearBoth.isEmpty()) {
            importRepository.clearTexts(clearBoth);
        }
        if (!clearBefore.isEmpty()) {
            importRepository.clearBeforeConfig(clearBefore);
        }
    }

    private AnalyticsScreenImport newRecord(
        AnalyticsScreen screen,
        ImportFile file,
        String baseSource,
        Long baseImportId,
        String beforeContent,
        ObjectNode summary,
        Long userId
    ) {
        AnalyticsScreenImport record = new AnalyticsScreenImport();
        record.setScreenId(screen.getId());
        record.setSourceKey(file.sourceKey());
        record.setRevision(file.revision());
        record.setFileName(file.fileName());
        record.setPackageSha256(file.packageSha256());
        record.setPackageText(file.packageText());
        record.setBeforeConfigJson(beforeContent);
        record.setBaseImportId(baseImportId);
        record.setBaseSource(baseSource);
        record.setSummaryJson(summary.toString());
        record.setAfterConfigSha256(contentSha256(screen));
        record.setImportedBy(userId);
        record.setImportedAt(Instant.now());
        AnalyticsScreenImport saved = importRepository.save(record);
        cleanup(screen.getId());
        return saved;
    }

    private static boolean revertible(Summary item, Long currentId, String draftSha) {
        return item.id().equals(currentId)
            && item.revertedAt() == null
            && !AnalyticsScreenImport.BASE_CREATE.equals(item.baseSource())
            && item.beforeAvailable()
            && item.afterConfigSha256().equals(draftSha);
    }

    private static Summary summaryOf(AnalyticsScreenImport record) {
        return new Summary(
            record.getId(),
            record.getScreenId(),
            record.getSourceKey(),
            record.getRevision(),
            record.getFileName(),
            record.getPackageSha256(),
            record.getBaseImportId(),
            record.getBaseSource(),
            record.getSummaryJson(),
            record.getAfterConfigSha256(),
            record.getImportedBy(),
            record.getImportedAt(),
            record.getRevertedBy(),
            record.getRevertedAt(),
            record.getPackageText() != null,
            record.getBeforeConfigJson() != null
        );
    }

    /** ImportRecord of the F1 contract. */
    public ObjectNode toRecord(Summary item, Function<Long, String> userName, boolean revertible) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("id", item.id());
        node.put("screenId", item.screenId());
        node.put("sourceKey", item.sourceKey());
        node.put("revision", item.revision());
        node.put("fileName", item.fileName());
        node.put("packageSha256", item.packageSha256());
        node.put("baseSource", item.baseSource());
        node.putPOJO("baseImportId", item.baseImportId());
        node.putPOJO("importedAt", item.importedAt());
        node.set("importedBy", user(item.importedBy(), userName));
        node.set("summary", readStored(item.summaryJson(), false));
        node.put("packageAvailable", item.packageAvailable());
        node.putPOJO("revertedAt", item.revertedAt());
        node.set("revertedBy", item.revertedBy() == null ? NullNode.getInstance() : user(item.revertedBy(), userName));
        node.put("revertible", revertible);
        return node;
    }

    private ObjectNode user(Long id, Function<Long, String> userName) {
        ObjectNode node = objectMapper.createObjectNode();
        node.putPOJO("id", id);
        node.put("name", userName.apply(id));
        return node;
    }

    /**
     * {@code summary_json.classification} (§10.5): the manual floor, the effective level before and after the write,
     * and whether the screen is blocked. Merge and revert never touch the floor; the effective level is re-derived.
     */
    ObjectNode classificationSummary(AnalyticsScreen screen, String effectiveBefore) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("manualFloor", screen.getManualClassificationFloor());
        node.put("effectiveBefore", effectiveBefore);
        node.put("effectiveAfter", screen.getClassification());
        JsonNode evidence = readStored(screen.getClassificationEvidenceJson(), false);
        String status = text(evidence.path("status"));
        boolean blocked = screen.getClassificationSnapshotId() == null && status != null && status.startsWith("BLOCKED");
        node.put("status", blocked ? status : "OK");
        if (!blocked) {
            node.putNull("reason");
        } else if (evidence.hasNonNull("reason")) {
            node.put("reason", evidence.path("reason").asText());
        } else if (evidence.has("unresolvedSources")) {
            node.put("reason", "未绑定或无法识别的数据来源：" + evidence.path("unresolvedSources"));
        } else {
            node.put("reason", "上游数据来源的密级尚未确定");
        }
        return node;
    }

    /* ---------- draft content ---------- */

    /**
     * The draft in the PUT body shape with sorted keys: what before_config_json stores and what the after/current
     * sha256 is taken over. Writing it back through the shared write step yields the same content (§10.2).
     */
    public String contentSnapshot(AnalyticsScreen screen) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("name", screen.getName());
        node.put("description", screen.getDescription());
        node.put("width", screen.getWidth());
        node.put("height", screen.getHeight());
        node.put("backgroundColor", screen.getBackgroundColor());
        node.put("backgroundImage", screen.getBackgroundImage());
        node.put("theme", screen.getTheme());
        node.put("domainId", screen.getDomainId());
        node.set("components", readStored(screen.getComponentsJson(), true));
        node.set("globalVariables", readStored(screen.getVariablesJson(), true));
        node.set("pages", readStored(screen.getPagesJson(), true));
        node.set("carouselConfig", readStored(screen.getCarouselJson(), false));
        node.set("v2Spec", readStored(screen.getV2SpecJson(), false));
        try {
            return objectMapper.writeValueAsString(sorted(node));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Screen " + screen.getId() + " content cannot be serialized", ex);
        }
    }

    public String contentSha256(AnalyticsScreen screen) {
        return HexFormat.of().formatHex(sha256(contentSnapshot(screen).getBytes(StandardCharsets.UTF_8)));
    }

    private JsonNode sorted(JsonNode node) {
        if (node.isObject()) {
            ObjectNode out = objectMapper.createObjectNode();
            Set<String> names = new TreeSet<>();
            node.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                out.set(name, sorted(node.get(name)));
            }
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = objectMapper.createArrayNode();
            node.forEach(item -> out.add(sorted(item)));
            return out;
        }
        return node;
    }

    /** Stored JSON text as a tree; a missing list is an empty array, a missing object null, unreadable text kept as text. */
    private JsonNode readStored(String json, boolean array) {
        if (json == null || json.isBlank()) {
            return array ? objectMapper.createArrayNode() : NullNode.getInstance();
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            return node == null ? NullNode.getInstance() : node;
        } catch (JsonProcessingException ex) {
            return TextNode.valueOf(json);
        }
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static Instant parseInstant(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    private static String text(JsonNode node) {
        if (node == null || !node.isTextual()) {
            return null;
        }
        String value = node.asText().trim();
        return value.isEmpty() ? null : value;
    }

    private static ImportRejected invalid(String code, String message) {
        return new ImportRejected(HttpStatus.BAD_REQUEST, code, message);
    }
}
