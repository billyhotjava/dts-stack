package com.yuzhi.dts.analytics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.yuzhi.dts.analytics.domain.AnalyticsExploreSession;
import com.yuzhi.dts.analytics.domain.AnalyticsReportRun;
import com.yuzhi.dts.analytics.domain.AnalyticsReportTemplate;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenVersion;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsExploreSessionRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsReportRunRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsReportTemplateRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenVersionRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsUserRepository;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional
public class ReportFactoryService {

    private static final int SCREEN_REPORT_COMPONENT_LIMIT_PER_PAGE = 10;

    private final AnalyticsReportTemplateRepository reportTemplateRepository;
    private final AnalyticsReportRunRepository reportRunRepository;
    private final AnalyticsExploreSessionRepository exploreSessionRepository;
    private final AnalyticsScreenRepository screenRepository;
    private final AnalyticsScreenVersionRepository screenVersionRepository;
    private final ObjectMapper objectMapper;
    private final ReportWordRenderer reportWordRenderer;
    private final ReportPdfRenderer reportPdfRenderer;
    private final ReportExcelRenderer reportExcelRenderer;
    private ScreenPermissionService screenPermissionService;
    private AnalyticsUserRepository userRepository;

    public ReportFactoryService(
            AnalyticsReportTemplateRepository reportTemplateRepository,
            AnalyticsReportRunRepository reportRunRepository,
            AnalyticsExploreSessionRepository exploreSessionRepository,
            AnalyticsScreenRepository screenRepository,
            AnalyticsScreenVersionRepository screenVersionRepository,
            ObjectMapper objectMapper) {
        this(
                reportTemplateRepository,
                reportRunRepository,
                exploreSessionRepository,
                screenRepository,
                screenVersionRepository,
                objectMapper,
                new ReportWordRenderer(),
                new ReportPdfRenderer(),
                new ReportExcelRenderer());
    }

    public ReportFactoryService(
            AnalyticsReportTemplateRepository reportTemplateRepository,
            AnalyticsReportRunRepository reportRunRepository,
            AnalyticsExploreSessionRepository exploreSessionRepository,
            AnalyticsScreenRepository screenRepository,
            AnalyticsScreenVersionRepository screenVersionRepository,
            ObjectMapper objectMapper,
            ReportWordRenderer reportWordRenderer) {
        this(
                reportTemplateRepository,
                reportRunRepository,
                exploreSessionRepository,
                screenRepository,
                screenVersionRepository,
                objectMapper,
                reportWordRenderer,
                new ReportPdfRenderer(),
                new ReportExcelRenderer());
    }

    @Autowired
    public ReportFactoryService(
            AnalyticsReportTemplateRepository reportTemplateRepository,
            AnalyticsReportRunRepository reportRunRepository,
            AnalyticsExploreSessionRepository exploreSessionRepository,
            AnalyticsScreenRepository screenRepository,
            AnalyticsScreenVersionRepository screenVersionRepository,
            ObjectMapper objectMapper,
            ReportWordRenderer reportWordRenderer,
            ReportPdfRenderer reportPdfRenderer,
            ReportExcelRenderer reportExcelRenderer) {
        this.reportTemplateRepository = reportTemplateRepository;
        this.reportRunRepository = reportRunRepository;
        this.exploreSessionRepository = exploreSessionRepository;
        this.screenRepository = screenRepository;
        this.screenVersionRepository = screenVersionRepository;
        this.objectMapper = objectMapper;
        this.reportWordRenderer = reportWordRenderer;
        this.reportPdfRenderer = reportPdfRenderer;
        this.reportExcelRenderer = reportExcelRenderer;
    }

    @Autowired(required = false)
    void setScreenPermissionService(ScreenPermissionService screenPermissionService) {
        this.screenPermissionService = screenPermissionService;
    }

    @Autowired(required = false)
    void setUserRepository(AnalyticsUserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listTemplates(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return reportTemplateRepository.findAllByArchivedFalseOrderByUpdatedAtDesc(PageRequest.of(0, safeLimit)).stream()
                .map(this::toTemplateResponse)
                .toList();
    }

    public Map<String, Object> saveTemplate(Long templateId, JsonNode body, Long actorUserId) {
        if (body == null || !body.isObject()) {
            throw new IllegalArgumentException("payload must be object");
        }
        AnalyticsReportTemplate row = templateId == null
                ? new AnalyticsReportTemplate()
                : reportTemplateRepository
                        .findById(templateId)
                        .orElseThrow(() -> new IllegalArgumentException("report template not found"));

        String name = trimToNull(body.path("name").asText(null));
        if (name == null) {
            throw new IllegalArgumentException("name is required");
        }
        row.setName(name);
        row.setDescription(trimToNull(body.path("description").asText(null)));
        if (body.has("spec")) {
            if (!body.path("spec").isObject()) {
                throw new IllegalArgumentException("spec must be object");
            }
            row.setSpecJson(toJson(body.path("spec")));
        } else if (row.getSpecJson() == null) {
            row.setSpecJson(toJson(defaultTemplateSpec()));
        }
        if (body.has("published")) {
            row.setPublished(body.path("published").asBoolean(false));
        }
        if (templateId != null) {
            row.setVersionNo(Math.max(1, row.getVersionNo() + 1));
        } else {
            row.setVersionNo(1);
            row.setCreatorId(actorUserId);
            row.setArchived(false);
        }
        return toTemplateResponse(reportTemplateRepository.save(row));
    }

    public void archiveTemplate(long templateId) {
        AnalyticsReportTemplate row = reportTemplateRepository
                .findById(templateId)
                .orElseThrow(() -> new IllegalArgumentException("report template not found"));
        row.setArchived(true);
        reportTemplateRepository.save(row);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listRuns(Long actorUserId, boolean superuser, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        List<AnalyticsReportRun> rows = superuser
                ? reportRunRepository.findAllByOrderByCreatedAtDesc(PageRequest.of(0, safeLimit))
                : reportRunRepository.findAllByCreatorIdOrderByCreatedAtDesc(actorUserId, PageRequest.of(0, safeLimit));
        return rows.stream().map(this::toRunResponse).toList();
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getRun(long runId, Long actorUserId, boolean superuser) {
        AnalyticsReportRun run = reportRunRepository
                .findById(runId)
                .orElseThrow(() -> new IllegalArgumentException("report run not found"));
        if (!superuser && (run.getCreatorId() == null || !run.getCreatorId().equals(actorUserId))) {
            throw new IllegalArgumentException("forbidden");
        }
        return toRunResponse(run);
    }

    public Map<String, Object> generate(JsonNode body, Long actorUserId) {
        return generate(body, actorUserId, false);
    }

    public Map<String, Object> generate(JsonNode body, Long actorUserId, boolean superuser) {
        if (body == null || !body.isObject()) {
            throw new IllegalArgumentException("payload must be object");
        }
        Long templateId = body.path("templateId").canConvertToLong() ? body.path("templateId").asLong() : null;
        String sourceType = trimToNull(body.path("sourceType").asText(null));
        long sourceId = body.path("sourceId").asLong(0);
        if (sourceType == null || sourceId <= 0) {
            throw new IllegalArgumentException("sourceType/sourceId are required");
        }
        sourceType = sourceType.toLowerCase(Locale.ROOT);
        if (!"session".equals(sourceType) && !"screen".equals(sourceType)) {
            throw new IllegalArgumentException("sourceType must be session or screen");
        }
        String outputFormat = trimToNull(body.path("outputFormat").asText(null));
        if (outputFormat == null) {
            outputFormat = "html";
        }
        outputFormat = outputFormat.toLowerCase(Locale.ROOT);
        if ("word".equals(outputFormat)) {
            outputFormat = "docx";
        }
        if ("excel".equals(outputFormat)) {
            outputFormat = "xlsx";
        }
        if (!"html".equals(outputFormat)
                && !"markdown".equals(outputFormat)
                && !"docx".equals(outputFormat)
                && !"pdf".equals(outputFormat)
                && !"xlsx".equals(outputFormat)) {
            throw new IllegalArgumentException("outputFormat must be html/markdown/docx/pdf/xlsx");
        }

        AnalyticsReportTemplate template = null;
        if (templateId != null && templateId > 0) {
            template = reportTemplateRepository.findById(templateId).orElse(null);
        }
        JsonNode templateSpec = template == null ? defaultTemplateSpec() : parseJson(template.getSpecJson());
        if (templateSpec == null || !templateSpec.isObject()) {
            templateSpec = defaultTemplateSpec();
        }

        ReportContent content = "session".equals(sourceType)
                ? buildFromSession(sourceId, templateSpec, actorUserId, superuser)
                : buildFromScreen(sourceId, templateSpec, actorUserId, superuser);

        AnalyticsReportRun run = new AnalyticsReportRun();
        run.setTemplateId(template == null ? null : template.getId());
        run.setSourceType(sourceType);
        run.setSourceId(sourceId);
        run.setStatus("completed");
        run.setOutputFormat(outputFormat);
        run.setSummaryJson(toJson(content.summary()));
        run.setContentMarkdown(content.markdown());
        run.setContentHtml(content.html());
        run.setDistributionJson(toJson(normalizeDistribution(body.path("distribution"))));
        run.setCreatorId(actorUserId);
        run = reportRunRepository.save(run);
        return toRunResponse(run);
    }

    @Transactional(readOnly = true)
    public AnalyticsReportRun getAuthorizedRun(long runId, Long actorUserId, boolean superuser) {
        AnalyticsReportRun run = reportRunRepository
                .findById(runId)
                .orElseThrow(() -> new IllegalArgumentException("report run not found"));
        if (!superuser && (run.getCreatorId() == null || !run.getCreatorId().equals(actorUserId))) {
            throw new IllegalArgumentException("forbidden");
        }
        return run;
    }

    public byte[] exportRun(long runId, String format, Long actorUserId, boolean superuser) {
        return exportRun(runId, format, actorUserId, superuser, ReportPdfRenderer.ExportMetadata.empty());
    }

    public byte[] exportRun(
            long runId,
            String format,
            Long actorUserId,
            boolean superuser,
            ReportPdfRenderer.ExportMetadata exportMetadata) {
        AnalyticsReportRun run = getAuthorizedRun(runId, actorUserId, superuser);
        String safeFormat = trimToNull(format);
        if (safeFormat == null) {
            safeFormat = "html";
        }
        safeFormat = safeFormat.toLowerCase(Locale.ROOT);
        if ("docx".equals(safeFormat) || "word".equals(safeFormat)) {
            String title = trimToNull(parseJson(run.getSummaryJson()).path("title").asText(null));
            if (title == null) {
                title = "报告 #" + runId;
            }
            String markdown = trimToNull(run.getContentMarkdown());
            String content = markdown != null ? markdown : stripHtml(run.getContentHtml());
            return reportWordRenderer.renderMarkdown(title, content);
        }
        if ("pdf".equals(safeFormat)) {
            String title = trimToNull(parseJson(run.getSummaryJson()).path("title").asText(null));
            if (title == null) {
                title = "报告 #" + runId;
            }
            String markdown = trimToNull(run.getContentMarkdown());
            String content = markdown != null ? markdown : stripHtml(run.getContentHtml());
            ReportPdfRenderer.ExportMetadata safeMetadata =
                    exportMetadata == null ? ReportPdfRenderer.ExportMetadata.empty() : exportMetadata;
            return reportPdfRenderer.renderMarkdown(title, content, safeMetadata);
        }
        if ("xlsx".equals(safeFormat) || "excel".equals(safeFormat)) {
            JsonNode summary = parseJson(run.getSummaryJson());
            String title = trimToNull(summary.path("title").asText(null));
            if (title == null) {
                title = "报告 #" + runId;
            }
            return reportExcelRenderer.renderReport(title, run.getContentMarkdown(), summary);
        }
        if ("markdown".equals(safeFormat)) {
            return safeText(run.getContentMarkdown()).getBytes(StandardCharsets.UTF_8);
        }
        return safeText(run.getContentHtml()).getBytes(StandardCharsets.UTF_8);
    }

    private ReportContent buildFromSession(
            long sessionId, JsonNode templateSpec, Long actorUserId, boolean superuser) {
        AnalyticsExploreSession session = exploreSessionRepository
                .findById(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("explore session not found"));
        if (!superuser
                && (session.getCreatorId() == null
                        || actorUserId == null
                        || !session.getCreatorId().equals(actorUserId))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "forbidden: no access to explore session");
        }

        JsonNode steps = parseJson(session.getStepsJson());
        ArrayNode stepArray = steps != null && steps.isArray() ? (ArrayNode) steps : objectMapper.createArrayNode();
        String title = trimToNull(session.getTitle()) == null ? "分析会话报告" : session.getTitle();
        String question = safeText(session.getQuestionText());
        String conclusion = safeText(session.getConclusionText());

        StringBuilder md = new StringBuilder();
        md.append("# ").append(title).append("\n\n");
        md.append("## 问题背景\n").append(question.isBlank() ? "（未填写）" : question).append("\n\n");
        md.append("## 探索路径\n");
        int index = 1;
        for (JsonNode step : stepArray) {
            String stepTitle = trimToNull(step.path("title").asText(null));
            if (stepTitle == null) {
                stepTitle = "步骤 " + index;
            }
            md.append(index).append(". ").append(stepTitle).append("\n");
            index++;
        }
        if (stepArray.isEmpty()) {
            md.append("1. （暂无步骤）\n");
        }
        md.append("\n## 结论与风险\n");
        md.append(conclusion.isBlank() ? "（未填写）" : conclusion).append("\n\n");
        md.append("## 下一步建议\n");
        md.append("- 复核关键指标口径与过滤条件。\n");
        md.append("- 将关键图表加入大屏或告警面板。\n");
        md.append("- 对异常波动补充根因分析。\n");

        String html = markdownToHtml(md.toString());
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("title", title);
        summary.put("sourceType", "session");
        summary.put("sourceId", sessionId);
        summary.put("stepCount", stepArray.size());
        summary.put("templateSections", sectionTitles(templateSpec));
        summary.put("generatedAt", Instant.now());
        return new ReportContent(md.toString(), html, summary);
    }

    private ReportContent buildFromScreen(
            long screenId, JsonNode templateSpec, Long actorUserId, boolean superuser) {
        AnalyticsScreen screen = screenRepository
                .findById(screenId)
                .orElseThrow(() -> new IllegalArgumentException("screen not found"));
        if (!superuser && !canReadScreen(screen, actorUserId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "forbidden: no access to screen");
        }
        AnalyticsScreenVersion version = screenVersionRepository
                .findFirstByScreenIdAndCurrentPublishedTrue(screenId)
                .orElseGet(() -> screenVersionRepository
                        .findFirstByScreenIdOrderByVersionNoDesc(screenId)
                        .orElseThrow(() -> new IllegalArgumentException("screen version not found")));

        List<ScreenReportPage> pages = screenReportPages(version);
        int componentCount = pages.stream().mapToInt(page -> page.components().size()).sum();
        String title = trimToNull(version.getName()) == null ? "大屏报告" : version.getName();

        StringBuilder md = new StringBuilder();
        md.append("# ").append(title).append("\n\n");
        md.append("## 大屏概览\n");
        md.append("- 分辨率：").append(version.getWidth()).append(" x ").append(version.getHeight()).append("\n");
        md.append("- 主题：").append(safeText(version.getTheme())).append("\n");
        md.append("- 页面数：").append(pages.size()).append("\n");
        md.append("- 组件数：").append(componentCount).append("\n\n");
        md.append("## 关键组件\n");
        for (ScreenReportPage page : pages) {
            if (page.name() != null) {
                md.append("- ").append(page.name()).append("（").append(page.components().size()).append(" 个组件）\n\n");
            }
            appendScreenReportComponents(md, page.components());
        }
        md.append("## 风险提示\n");
        md.append("- 检查关键卡片的数据源可用性。\n");
        md.append("- 确认筛选变量默认值符合发布口径。\n");
        md.append("- 建议增加巡检与告警联动。\n");

        String html = markdownToHtml(md.toString());
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("title", title);
        summary.put("sourceType", "screen");
        summary.put("sourceId", screenId);
        summary.put("screenId", screen.getId());
        summary.put("screenVersion", version.getVersionNo());
        summary.put("pageCount", pages.size());
        summary.put("componentCount", componentCount);
        summary.put("templateSections", sectionTitles(templateSpec));
        summary.put("generatedAt", Instant.now());
        return new ReportContent(md.toString(), html, summary);
    }

    private List<ScreenReportPage> screenReportPages(AnalyticsScreenVersion version) {
        JsonNode pages = parseJson(version.getPagesJson());
        if (!pages.isArray() || pages.isEmpty()) {
            JsonNode components = parseJson(version.getComponentsJson());
            return List.of(new ScreenReportPage(null, components instanceof ArrayNode array ? array : objectMapper.createArrayNode()));
        }
        List<ScreenReportPage> result = new ArrayList<>();
        for (JsonNode page : pages) {
            String name = trimToNull(page.path("name").asText("").replace('\r', ' ').replace('\n', ' '));
            ArrayNode components = page.path("components") instanceof ArrayNode array ? array : objectMapper.createArrayNode();
            result.add(new ScreenReportPage(name == null ? "页面 " + (result.size() + 1) : name, components));
        }
        return result;
    }

    private void appendScreenReportComponents(StringBuilder markdown, ArrayNode components) {
        int listed = Math.min(components.size(), SCREEN_REPORT_COMPONENT_LIMIT_PER_PAGE);
        for (int index = 0; index < listed; index++) {
            JsonNode component = components.get(index);
            String type = component.path("type").asText("");
            String name = component.path("name").asText("");
            markdown.append(index + 1).append(". ").append(name.isBlank() ? type : name).append(" (").append(type).append(")\n");
        }
        if (listed == 0) {
            markdown.append("1. （暂无组件）\n");
        } else if (listed < components.size()) {
            markdown.append("\n其余 ").append(components.size() - listed).append(" 个组件未列出。\n");
        }
        markdown.append("\n");
    }

    private boolean canReadScreen(AnalyticsScreen screen, Long actorUserId) {
        if (actorUserId == null) {
            return false;
        }
        if (screen.getCreatorId() != null && screen.getCreatorId().equals(actorUserId)) {
            return true;
        }
        if (screenPermissionService != null && userRepository != null) {
            AnalyticsUser actor = userRepository.findById(actorUserId).orElse(null);
            if (actor != null) {
                PlatformContext context = RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs
                        ? PlatformContext.from(attrs.getRequest())
                        : new PlatformContext(null, null, null);
                return screenPermissionService.snapshot(screen, actor, context).canRead();
            }
        }
        return false;
    }

    private Map<String, Object> toTemplateResponse(AnalyticsReportTemplate row) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", row.getId());
        out.put("name", row.getName());
        out.put("description", row.getDescription());
        out.put("spec", parseJson(row.getSpecJson()));
        out.put("versionNo", row.getVersionNo());
        out.put("published", row.isPublished());
        out.put("archived", row.isArchived());
        out.put("creatorId", row.getCreatorId());
        out.put("createdAt", row.getCreatedAt());
        out.put("updatedAt", row.getUpdatedAt());
        return out;
    }

    private Map<String, Object> toRunResponse(AnalyticsReportRun run) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", run.getId());
        out.put("templateId", run.getTemplateId());
        out.put("sourceType", run.getSourceType());
        out.put("sourceId", run.getSourceId());
        out.put("status", run.getStatus());
        out.put("outputFormat", run.getOutputFormat());
        out.put("summary", parseJson(run.getSummaryJson()));
        out.put("distribution", parseJson(run.getDistributionJson()));
        out.put("creatorId", run.getCreatorId());
        out.put("createdAt", run.getCreatedAt());
        out.put("updatedAt", run.getUpdatedAt());
        return out;
    }

    private JsonNode normalizeDistribution(JsonNode distribution) {
        if (distribution != null && distribution.isObject()) {
            return distribution;
        }
        return objectMapper.createObjectNode();
    }

    private JsonNode defaultTemplateSpec() {
        var node = objectMapper.createObjectNode();
        var sections = node.putArray("sections");
        sections.add("问题背景");
        sections.add("关键洞察");
        sections.add("风险与建议");
        node.put("layout", "default");
        return node;
    }

    private List<String> sectionTitles(JsonNode templateSpec) {
        if (templateSpec == null || !templateSpec.isObject() || !templateSpec.path("sections").isArray()) {
            return List.of();
        }
        List<String> out = new java.util.ArrayList<>();
        for (JsonNode item : templateSpec.path("sections")) {
            String value = trimToNull(item == null ? null : item.asText(null));
            if (value != null) {
                out.add(value);
            }
        }
        return out;
    }

    private JsonNode parseJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            JsonNode node = objectMapper.readTree(raw);
            return node == null ? objectMapper.createObjectNode() : node;
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }

    private String markdownToHtml(String markdown) {
        if (markdown == null || markdown.isBlank()) {
            return "<html><body></body></html>";
        }
        String[] lines = markdown.split("\\r?\\n");
        StringBuilder html = new StringBuilder();
        html.append("<html><body>");
        boolean inList = false;
        for (String line : lines) {
            String text = line == null ? "" : line.trim();
            if (text.isBlank()) {
                if (inList) {
                    html.append("</ol>");
                    inList = false;
                }
                continue;
            }
            if (text.startsWith("# ")) {
                if (inList) {
                    html.append("</ol>");
                    inList = false;
                }
                html.append("<h1>").append(escapeHtml(text.substring(2))).append("</h1>");
            } else if (text.startsWith("## ")) {
                if (inList) {
                    html.append("</ol>");
                    inList = false;
                }
                html.append("<h2>").append(escapeHtml(text.substring(3))).append("</h2>");
            } else if (text.matches("^\\d+\\.\\s+.*$")) {
                if (!inList) {
                    html.append("<ol>");
                    inList = true;
                }
                String item = text.replaceFirst("^\\d+\\.\\s+", "");
                html.append("<li>").append(escapeHtml(item)).append("</li>");
            } else if (text.startsWith("- ")) {
                if (!inList) {
                    html.append("<ol>");
                    inList = true;
                }
                html.append("<li>").append(escapeHtml(text.substring(2))).append("</li>");
            } else {
                if (inList) {
                    html.append("</ol>");
                    inList = false;
                }
                html.append("<p>").append(escapeHtml(text)).append("</p>");
            }
        }
        if (inList) {
            html.append("</ol>");
        }
        html.append("</body></html>");
        return html.toString();
    }

    private String escapeHtml(String text) {
        String value = text == null ? "" : text;
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }

    private String stripHtml(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        return html
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</(p|div|h[1-6]|li|tr)>", "\n")
                .replaceAll("<[^>]+>", "")
                .replace("&nbsp;", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&amp;", "&")
                .trim();
    }

    private String safeText(String value) {
        return value == null ? "" : value;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isBlank() ? null : trimmed;
    }

    private record ReportContent(String markdown, String html, Map<String, Object> summary) {}

    private record ScreenReportPage(String name, ArrayNode components) {}
}
