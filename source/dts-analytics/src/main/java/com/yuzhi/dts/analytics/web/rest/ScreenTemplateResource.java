package com.yuzhi.dts.analytics.web.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenAssetAuditLog;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenTemplate;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenTemplateVersion;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenTemplateRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenTemplateVersionRepository;
import com.yuzhi.dts.analytics.service.AnalyticsConsumerClassificationService;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.ScreenOwnershipService;
import com.yuzhi.dts.analytics.service.ScreenPermissionService;
import com.yuzhi.dts.analytics.service.ScreenAssetAuditService;
import com.yuzhi.dts.analytics.service.ScreenTemplateVersionService;
import com.yuzhi.dts.analytics.web.support.MetabaseAuth;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/screen-templates")
@Transactional
public class ScreenTemplateResource {

    private static final String BLOCK_CATEGORY = "designer-block";
    private static final String PUBLISH_ACTION = "template.list";
    private static final Set<String> PRIVATE_BLOCK_KEYS = Set.of(
            "data", "rows", "rowdata", "staticdata", "rawdata", "value", "values", "datacategories", "categories", "tasks",
            "datasource", "apiconfig", "databaseconfig", "sqlconfig", "datasetconfig", "metricconfig", "cardconfig", "query",
            "querybody", "parameterbindings", "params", "authorization", "credentials", "password", "secret", "token",
            "drilldown", "actions", "interaction", "exports", "bindings", "visibilityrule", "defaultvalue", "selectedvalue",
            "html", "inlinehtml", "markdown", "text", "body", "geojson", "svgmap", "jumpurltemplate", "intentpayloadtemplate");
    private static final Set<String> BLOCK_ASSET_KEYS = Set.of("src", "url", "backgroundimage", "geojsonurl", "imageurl", "videourl");

    private final AnalyticsSessionService sessionService;
    private final AnalyticsScreenTemplateRepository screenTemplateRepository;
    private final AnalyticsScreenTemplateVersionRepository screenTemplateVersionRepository;
    private final AnalyticsScreenRepository screenRepository;
    private final ScreenPermissionService screenPermissionService;
    private final ScreenAssetAuditService screenAssetAuditService;
    private final ScreenTemplateVersionService screenTemplateVersionService;
    private final AnalyticsConsumerClassificationService classificationService;
    private final ScreenOwnershipService screenOwnershipService;
    private final ObjectMapper objectMapper;

    public ScreenTemplateResource(
            AnalyticsSessionService sessionService,
            AnalyticsScreenTemplateRepository screenTemplateRepository,
            AnalyticsScreenTemplateVersionRepository screenTemplateVersionRepository,
            AnalyticsScreenRepository screenRepository,
            ScreenPermissionService screenPermissionService,
            ScreenAssetAuditService screenAssetAuditService,
            ScreenTemplateVersionService screenTemplateVersionService,
            AnalyticsConsumerClassificationService classificationService,
            ObjectMapper objectMapper) {
        this(
                sessionService,
                screenTemplateRepository,
                screenTemplateVersionRepository,
                screenRepository,
                screenPermissionService,
                screenAssetAuditService,
                screenTemplateVersionService,
                classificationService,
                null,
                objectMapper);
    }

    @Autowired
    public ScreenTemplateResource(
            AnalyticsSessionService sessionService,
            AnalyticsScreenTemplateRepository screenTemplateRepository,
            AnalyticsScreenTemplateVersionRepository screenTemplateVersionRepository,
            AnalyticsScreenRepository screenRepository,
            ScreenPermissionService screenPermissionService,
            ScreenAssetAuditService screenAssetAuditService,
            ScreenTemplateVersionService screenTemplateVersionService,
            AnalyticsConsumerClassificationService classificationService,
            ScreenOwnershipService screenOwnershipService,
            ObjectMapper objectMapper) {
        this.sessionService = sessionService;
        this.screenTemplateRepository = screenTemplateRepository;
        this.screenTemplateVersionRepository = screenTemplateVersionRepository;
        this.screenRepository = screenRepository;
        this.screenPermissionService = screenPermissionService;
        this.screenAssetAuditService = screenAssetAuditService;
        this.screenTemplateVersionService = screenTemplateVersionService;
        this.classificationService = classificationService;
        this.screenOwnershipService = screenOwnershipService;
        this.objectMapper = objectMapper;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> list(
            @RequestParam(value = "q", required = false) String keyword,
            @RequestParam(value = "category", required = false) String category,
            @RequestParam(value = "tag", required = false) String tag,
            @RequestParam(value = "visibility", required = false) String visibility,
            @RequestParam(value = "listed", required = false) Boolean listed,
            HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return unauthorized();
        }

        PlatformContext context = PlatformContext.from(request);
        String normalizedKeyword = trimToNull(keyword);
        String normalizedCategory = trimToNull(category);
        String normalizedTag = trimToNull(tag);
        String normalizedVisibility = trimToNull(visibility);

        List<ObjectNode> result = screenTemplateRepository.findAllByArchivedFalseOrderByUpdatedAtDesc().stream()
                .filter(t -> canReadTemplate(t, user.get(), context))
                .filter(t -> filterCategory(t, normalizedCategory))
                .filter(t -> filterVisibility(t, normalizedVisibility))
                .filter(t -> filterListed(t, listed))
                .map(t -> templateView(t, user.get()))
                .filter(Objects::nonNull)
                .filter(view -> filterKeyword(view.template(), normalizedKeyword))
                .filter(view -> filterTag(view.template(), normalizedTag))
                .map(view -> toViewRow(view, false, user.get()))
                .toList();

        return ResponseEntity.ok(result);
    }

    @GetMapping(path = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> get(@PathVariable("id") long id, HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return unauthorized();
        }

        AnalyticsScreenTemplate template = screenTemplateRepository.findByIdAndArchivedFalse(id).orElse(null);
        if (template == null) {
            return ResponseEntity.notFound().build();
        }
        PlatformContext context = PlatformContext.from(request);
        if (!canReadTemplate(template, user.get(), context)) {
            return forbidden();
        }
        TemplateView view = templateView(template, user.get());
        return view == null ? forbidden() : ResponseEntity.ok(toViewRow(view, true, user.get()));
    }

    @GetMapping(path = "/{id}/versions", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> versions(
            @PathVariable("id") long id,
            @RequestParam(value = "limit", required = false, defaultValue = "50") int limit,
            HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return unauthorized();
        }

        AnalyticsScreenTemplate template = screenTemplateRepository.findByIdAndArchivedFalse(id).orElse(null);
        if (template == null) {
            return ResponseEntity.notFound().build();
        }
        PlatformContext context = PlatformContext.from(request);
        if (!canReadTemplate(template, user.get(), context)) {
            return forbidden();
        }

        boolean publishedOnly = isDesignerBlock(template.getCategory()) && !canManageTemplate(template, user.get());
        if (publishedOnly && templateView(template, user.get()) == null) return forbidden();
        List<AnalyticsScreenTemplateVersion> visibleVersions = publishedOnly
                ? screenTemplateVersionRepository.findAllByTemplateIdAndActionOrderByVersionNoDesc(
                        template.getId(), PUBLISH_ACTION, PageRequest.of(0, Math.max(1, Math.min(limit, 200))))
                : screenTemplateVersionService.listVersions(template.getId(), limit);
        List<ObjectNode> result = visibleVersions.stream()
                .map(this::toTemplateVersionRow)
                .toList();
        return ResponseEntity.ok(result);
    }

    @GetMapping(path = "/{id}/versions/{versionNo}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> version(
            @PathVariable("id") long id,
            @PathVariable("versionNo") int versionNo,
            HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) return unauthorized();
        AnalyticsScreenTemplate template = screenTemplateRepository.findByIdAndArchivedFalse(id).orElse(null);
        if (template == null) return ResponseEntity.notFound().build();
        if (!canReadTemplate(template, user.get(), PlatformContext.from(request))) return forbidden();
        boolean publishedOnly = isDesignerBlock(template.getCategory()) && !canManageTemplate(template, user.get());
        if (publishedOnly && templateView(template, user.get()) == null) return forbidden();
        AnalyticsScreenTemplateVersion version = screenTemplateVersionRepository.findByTemplateIdAndVersionNo(id, versionNo).orElse(null);
        if (version == null || (publishedOnly && !PUBLISH_ACTION.equals(version.getAction()))) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(toTemplateVersionRow(version));
    }

    @PostMapping(path = "/{id}/restore/{versionNo}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> restoreVersion(
            @PathVariable("id") long id,
            @PathVariable("versionNo") int versionNo,
            HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return unauthorized();
        }

        AnalyticsScreenTemplate template = screenTemplateRepository.findByIdAndArchivedFalse(id).orElse(null);
        if (template == null) {
            return ResponseEntity.notFound().build();
        }
        if (!canManageTemplate(template, user.get())) {
            return forbidden();
        }
        AnalyticsScreenTemplateVersion version = screenTemplateVersionRepository
                .findByTemplateIdAndVersionNo(template.getId(), versionNo)
                .orElse(null);
        if (version == null) {
            return ResponseEntity.notFound().build();
        }

        Map<String, Object> before = toTemplateAuditSnapshot(template);
        boolean block = isDesignerBlock(template.getCategory());
        String scope = template.getVisibilityScope();
        String department = template.getOwnerDept();
        boolean listed = template.isListed();
        applyTemplateSnapshot(template, version.getSnapshotJson());
        if (block) {
            template.setCategory(BLOCK_CATEGORY);
            template.setVisibilityScope(scope);
            template.setOwnerDept(department);
            template.setListed(listed);
        }
        template = screenTemplateRepository.save(template);
        int nextVersion = screenTemplateVersionService.appendVersion(template, user.get().getId(), "template.restore", versionNo);
        template.setTemplateVersion(nextVersion);
        template = screenTemplateRepository.save(template);

        screenAssetAuditService.log(
                "template",
                template.getId(),
                user.get().getId(),
                "template.restore",
                "version:" + versionNo,
                "success",
                Map.of("before", before, "after", toTemplateAuditSnapshot(template), "restoredFromVersion", versionNo),
                requestIdFrom(request));
        return ResponseEntity.ok(toViewRow(templateView(template, user.get()), true, user.get()));
    }

    @PutMapping(path = "/{id}/listing", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> updateListing(
            @PathVariable("id") long id,
            @RequestBody(required = false) JsonNode body,
            HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return unauthorized();
        }
        AnalyticsScreenTemplate template = screenTemplateRepository.findByIdAndArchivedFalse(id).orElse(null);
        if (template == null) {
            return ResponseEntity.notFound().build();
        }
        if (!canManageTemplate(template, user.get())) {
            return forbidden();
        }

        boolean listed = body == null || body.path("listed").asBoolean(true);
        Map<String, Object> before = toTemplateAuditSnapshot(template);
        if (listed && isDesignerBlock(template.getCategory())) {
            String department = trimToNull(template.getOwnerDept());
            if (department == null) department = trimToNull(PlatformContext.from(request).dept());
            if (!"team".equals(template.getVisibilityScope()) || department == null) {
                return ResponseEntity.badRequest().body(Map.of("message", "发布区块需要部门共享范围及有效的所属部门。"));
            }
            template.setOwnerDept(department);
        }
        template.setListed(listed);
        template = screenTemplateRepository.save(template);
        AnalyticsScreenTemplate snapshot = listed && isDesignerBlock(template.getCategory()) ? blockPublication(template) : template;
        int nextVersion = screenTemplateVersionService.appendVersion(
                snapshot,
                user.get().getId(),
                listed ? PUBLISH_ACTION : "template.unlist",
                null);
        template.setTemplateVersion(nextVersion);
        template = screenTemplateRepository.save(template);

        screenAssetAuditService.log(
                "template",
                template.getId(),
                user.get().getId(),
                listed ? PUBLISH_ACTION : "template.unlist",
                "manual",
                "success",
                Map.of("before", before, "after", toTemplateAuditSnapshot(template)),
                requestIdFrom(request));
        return ResponseEntity.ok(toViewRow(templateView(template, user.get()), true, user.get()));
    }

    @GetMapping(path = "/audit", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> audit(
            @RequestParam(value = "limit", required = false, defaultValue = "100") int limit,
            HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return unauthorized();
        }
        if (!user.get().isSuperuser()) {
            return forbidden();
        }

        List<ObjectNode> rows = screenAssetAuditService.listRecent("template", limit).stream()
                .map(this::toTemplateAuditRow)
                .toList();
        return ResponseEntity.ok(rows);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> create(@RequestBody(required = false) JsonNode body, HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return unauthorized();
        }
        PlatformContext context = PlatformContext.from(request);

        AnalyticsScreenTemplate template = new AnalyticsScreenTemplate();
        applyTemplatePayload(template, body);
        if (trimToNull(template.getName()) == null) {
            template.setName("未命名模板");
        }
        if (trimToNull(template.getCategory()) == null) {
            template.setCategory("custom");
        }
        if (trimToNull(template.getComponentsJson()) == null) {
            template.setComponentsJson("[]");
        }
        if (trimToNull(template.getVariablesJson()) == null) {
            template.setVariablesJson("[]");
        }
        if (trimToNull(template.getTagsJson()) == null) {
            template.setTagsJson("[]");
        }
        if (isProtectedCategory(template.getCategory()) && !user.get().isSuperuser()) {
            screenAssetAuditService.log(
                    "template",
                    null,
                    user.get().getId(),
                    "template.create",
                    "manual",
                    "rejected",
                    rejectedCategoryDetails(template.getCategory()),
                    requestIdFrom(request));
            return forbidden();
        }
        template.setCreatorId(user.get().getId());
        template.setOwnerDept(context.dept());
        if (trimToNull(template.getVisibilityScope()) == null) {
            template.setVisibilityScope("team");
        }
        if (body == null || !body.has("listed")) {
            template.setListed(true);
        }
        if (isDesignerBlock(template.getCategory())) {
            if ("global".equals(template.getVisibilityScope())) return invalidBlockScope();
            template.setListed(false);
        }
        template.setArchived(false);

        template = screenTemplateRepository.save(template);
        int firstVersion = screenTemplateVersionService.appendVersion(template, user.get().getId(), "template.create", null);
        template.setTemplateVersion(firstVersion);
        template = screenTemplateRepository.save(template);
        screenAssetAuditService.log(
                "template",
                template.getId(),
                user.get().getId(),
                "template.create",
                "manual",
                "success",
                toTemplateAuditSnapshot(template),
                requestIdFrom(request));
        return ResponseEntity.ok(toViewRow(templateView(template, user.get()), true, user.get()));
    }

    @PostMapping(path = "/from-screen/{screenId}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> createFromScreen(
            @PathVariable("screenId") long screenId,
            @RequestBody(required = false) JsonNode body,
            HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return unauthorized();
        }

        AnalyticsScreen screen = screenRepository.findById(screenId).orElse(null);
        if (screen == null || screen.isArchived()) {
            return ResponseEntity.notFound().build();
        }

        PlatformContext context = PlatformContext.from(request);
        if (!screenPermissionService.snapshot(screen, user.get(), context).canRead()) {
            return forbidden();
        }

        AnalyticsScreenTemplate template = new AnalyticsScreenTemplate();
        template.setName(screen.getName() == null ? "未命名模板" : screen.getName());
        template.setDescription(screen.getDescription());
        template.setCategory("custom");
        template.setThumbnail("🧩");
        template.setTagsJson("[]");
        template.setWidth(screen.getWidth() == null ? 1920 : screen.getWidth());
        template.setHeight(screen.getHeight() == null ? 1080 : screen.getHeight());
        template.setBackgroundColor(screen.getBackgroundColor());
        template.setBackgroundImage(screen.getBackgroundImage());
        template.setTheme(screen.getTheme());
        template.setComponentsJson(defaultJson(screen.getComponentsJson(), "[]"));
        template.setVariablesJson(defaultJson(screen.getVariablesJson(), "[]"));
        template.setPagesJson(screen.getPagesJson());
        template.setCarouselJson(screen.getCarouselJson());
        template.setV2SpecJson(screen.getV2SpecJson());
        template.setSourceScreenId(screen.getId());
        template.setVisibilityScope("team");
        template.setOwnerDept(context.dept());
        template.setListed(true);
        template.setTemplateVersion(1);
        template.setCreatorId(user.get().getId());
        template.setArchived(false);

        applyTemplatePayload(template, body);
        if (isDesignerBlock(template.getCategory())) {
            if ("global".equals(template.getVisibilityScope())) return invalidBlockScope();
            template.setListed(false);
        }
        if (trimToNull(template.getName()) == null) {
            template.setName(screen.getName() == null ? "未命名模板" : screen.getName());
        }
        if (isProtectedCategory(template.getCategory()) && !user.get().isSuperuser()) {
            screenAssetAuditService.log(
                    "template",
                    null,
                    user.get().getId(),
                    "template.create_from_screen",
                    "screen:" + screen.getId(),
                    "rejected",
                    rejectedCategoryDetails(template.getCategory()),
                    requestIdFrom(request));
            return forbidden();
        }

        template = screenTemplateRepository.save(template);
        int firstVersion = screenTemplateVersionService.appendVersion(
                template,
                user.get().getId(),
                "template.create_from_screen",
                null);
        template.setTemplateVersion(firstVersion);
        template = screenTemplateRepository.save(template);
        screenAssetAuditService.log(
                "template",
                template.getId(),
                user.get().getId(),
                "template.create_from_screen",
                "screen:" + screen.getId(),
                "success",
                toTemplateAuditSnapshot(template),
                requestIdFrom(request));
        return ResponseEntity.ok(toViewRow(templateView(template, user.get()), true, user.get()));
    }

    @PutMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> update(
            @PathVariable("id") long id,
            @RequestBody(required = false) JsonNode body,
            HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return unauthorized();
        }

        AnalyticsScreenTemplate template = screenTemplateRepository.findByIdAndArchivedFalse(id).orElse(null);
        if (template == null) {
            return ResponseEntity.notFound().build();
        }
        if (!canManageTemplate(template, user.get())) {
            screenAssetAuditService.log(
                    "template",
                    template.getId(),
                    user.get().getId(),
                    "template.update",
                    "manual",
                    "rejected",
                    Map.of("reason", "permission denied"),
                    requestIdFrom(request));
            return forbidden();
        }

        if (body != null) {
            boolean block = isDesignerBlock(template.getCategory());
            String wantedCategory = trimToNull(body.path("category").asText(null));
            if (wantedCategory != null && block != isDesignerBlock(wantedCategory)) {
                return ResponseEntity.badRequest().body(Map.of("message", "区块与普通模板不能互相转换。"));
            }
            if (block && (body.has("visibilityScope") || body.has("listed"))) {
                String wantedScope = normalizeVisibilityScope(body.path("visibilityScope").asText(template.getVisibilityScope()));
                if ("global".equals(wantedScope)) return invalidBlockScope();
                if (body.has("listed") || (template.isListed() && !wantedScope.equals(template.getVisibilityScope()))) {
                    return ResponseEntity.badRequest().body(Map.of("message", "请通过区块发布操作变更发布状态，修改共享范围前请先撤回发布。"));
                }
            }
        }
        Map<String, Object> before = toTemplateAuditSnapshot(template);
        applyTemplatePayload(template, body);
        if (isProtectedCategory(template.getCategory()) && !user.get().isSuperuser()) {
            screenAssetAuditService.log(
                    "template",
                    template.getId(),
                    user.get().getId(),
                    "template.update",
                    "manual",
                    "rejected",
                    rejectedCategoryDetails(template.getCategory()),
                    requestIdFrom(request));
            return forbidden();
        }
        template = screenTemplateRepository.save(template);
        int nextVersion = screenTemplateVersionService.appendVersion(template, user.get().getId(), "template.update", null);
        template.setTemplateVersion(nextVersion);
        template = screenTemplateRepository.save(template);
        screenAssetAuditService.log(
                "template",
                template.getId(),
                user.get().getId(),
                "template.update",
                "manual",
                "success",
                Map.of("before", before, "after", toTemplateAuditSnapshot(template)),
                requestIdFrom(request));
        return ResponseEntity.ok(toViewRow(templateView(template, user.get()), true, user.get()));
    }

    @DeleteMapping(path = "/{id}")
    public ResponseEntity<?> delete(@PathVariable("id") long id, HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return unauthorized();
        }

        AnalyticsScreenTemplate template = screenTemplateRepository.findByIdAndArchivedFalse(id).orElse(null);
        if (template == null) {
            return ResponseEntity.notFound().build();
        }
        if (!canManageTemplate(template, user.get())) {
            screenAssetAuditService.log(
                    "template",
                    template.getId(),
                    user.get().getId(),
                    "template.delete",
                    "manual",
                    "rejected",
                    Map.of("reason", "permission denied"),
                    requestIdFrom(request));
            return forbidden();
        }

        Map<String, Object> before = toTemplateAuditSnapshot(template);
        template.setArchived(true);
        screenTemplateRepository.save(template);
        screenAssetAuditService.log(
                "template",
                template.getId(),
                user.get().getId(),
                "template.delete",
                "manual",
                "success",
                before,
                requestIdFrom(request));
        return ResponseEntity.noContent().build();
    }

    @PostMapping(path = "/{id}/create-screen", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> createScreenFromTemplate(
            @PathVariable("id") long id,
            @RequestBody(required = false) JsonNode body,
            HttpServletRequest request) {
        Optional<AnalyticsUser> user = MetabaseAuth.currentUser(sessionService, request);
        if (user.isEmpty()) {
            return unauthorized();
        }

        AnalyticsScreenTemplate template = screenTemplateRepository.findByIdAndArchivedFalse(id).orElse(null);
        if (template == null) {
            return ResponseEntity.notFound().build();
        }
        PlatformContext context = PlatformContext.from(request);
        if (!canReadTemplate(template, user.get(), context)) {
            return forbidden();
        }

        TemplateView visible = templateView(template, user.get());
        if (visible == null) return forbidden();
        template = visible.template();

        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setName(trimToNull(body == null ? null : body.path("name").asText(null)) == null
                ? template.getName()
                : body.path("name").asText());
        screen.setDescription(body != null && body.has("description")
                ? body.path("description").asText(null)
                : template.getDescription());
        screen.setWidth(template.getWidth() == null ? 1920 : template.getWidth());
        screen.setHeight(template.getHeight() == null ? 1080 : template.getHeight());
        screen.setBackgroundColor(template.getBackgroundColor());
        screen.setBackgroundImage(template.getBackgroundImage());
        screen.setTheme(template.getTheme());
        screen.setComponentsJson(defaultJson(template.getComponentsJson(), "[]"));
        screen.setVariablesJson(defaultJson(template.getVariablesJson(), "[]"));
        screen.setPagesJson(defaultJson(template.getPagesJson(), "[]"));
        screen.setCarouselJson(template.getCarouselJson());
        screen.setV2SpecJson(template.getV2SpecJson());
        String manualFloor = body != null && body.has("classification")
            ? ScreenResource.normalizeRequiredClassification(body.path("classification").asText(null))
            : "INTERNAL";
        screen.setClassification(manualFloor);
        screen.setManualClassificationFloor(manualFloor);
        if (body != null && body.has("domainId")) {
            screen.setDomainId(trimToNull(body.path("domainId").asText(null)));
        }
        AnalyticsUser creator = user.orElseThrow();
        screen.setCreatorId(creator.getId());
        screen.setArchived(false);

        screen = screenRepository.save(screen);
        ScreenResource.prepareScreenClassification(classificationService, screen);
        if (screenOwnershipService != null) {
            String creatorGranteeId = creator.getPlatformUsername() != null && !creator.getPlatformUsername().isBlank()
                    ? creator.getPlatformUsername()
                    : String.valueOf(creator.getId());
            screenOwnershipService.createGrant(screen.getId(), "USER", creatorGranteeId, "OWNER", creator.getId());
        }
        Map<String, Object> createScreenAudit = new LinkedHashMap<>();
        createScreenAudit.put("targetScreenId", screen.getId());
        createScreenAudit.put("targetScreenName", screen.getName());
        createScreenAudit.put("templateVersion", template.getTemplateVersion());
        screenAssetAuditService.log(
                "template",
                template.getId(),
                creator.getId(),
                "template.create_screen",
                "template:" + template.getId(),
                "success",
                createScreenAudit,
                requestIdFrom(request));

        ObjectNode response = objectMapper.createObjectNode();
        response.put("id", screen.getId());
        response.put("name", screen.getName());
        response.put("description", screen.getDescription());
        response.put("width", screen.getWidth());
        response.put("height", screen.getHeight());
        response.put("backgroundColor", screen.getBackgroundColor());
        response.put("backgroundImage", screen.getBackgroundImage());
        response.put("theme", screen.getTheme());
        response.put("classification", screen.getClassification());
        response.put("domainId", screen.getDomainId());
        response.set("components", parseArray(screen.getComponentsJson()));
        response.set("globalVariables", parseArray(screen.getVariablesJson()));
        response.set("pages", parseArray(screen.getPagesJson()));
        ObjectNode carouselConfig = parseOptionalObject(screen.getCarouselJson());
        if (carouselConfig != null) {
            response.set("carouselConfig", carouselConfig);
        }
        ObjectNode v2Spec = parseOptionalObject(screen.getV2SpecJson());
        if (v2Spec != null) {
            response.set("v2Spec", v2Spec);
        }
        response.put("sourceMode", "draft");
        response.putPOJO("createdAt", screen.getCreatedAt());
        response.putPOJO("updatedAt", screen.getUpdatedAt());
        return ResponseEntity.ok(response);
    }

    private boolean filterKeyword(AnalyticsScreenTemplate template, String keyword) {
        if (keyword == null) {
            return true;
        }
        String needle = keyword.toLowerCase(Locale.ROOT);
        String hay = ((template.getName() == null ? "" : template.getName()) + " "
                + (template.getDescription() == null ? "" : template.getDescription()) + " "
                + (template.getCategory() == null ? "" : template.getCategory()))
                .toLowerCase(Locale.ROOT);
        return hay.contains(needle);
    }

    private boolean filterCategory(AnalyticsScreenTemplate template, String category) {
        if (category == null || "all".equalsIgnoreCase(category)) {
            return true;
        }
        return category.equalsIgnoreCase(template.getCategory());
    }

    private boolean filterTag(AnalyticsScreenTemplate template, String tag) {
        if (tag == null) {
            return true;
        }
        ArrayNode tags = parseArray(template.getTagsJson());
        String needle = tag.toLowerCase(Locale.ROOT);
        for (JsonNode node : tags) {
            if (node != null && node.isTextual() && node.asText("").toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private boolean filterVisibility(AnalyticsScreenTemplate template, String visibility) {
        if (visibility == null || "all".equalsIgnoreCase(visibility)) {
            return true;
        }
        return visibility.equalsIgnoreCase(normalizeVisibilityScope(template.getVisibilityScope()));
    }

    private boolean filterListed(AnalyticsScreenTemplate template, Boolean listed) {
        if (listed == null) {
            return true;
        }
        return template.isListed() == listed;
    }

    private boolean canReadTemplate(AnalyticsScreenTemplate template, AnalyticsUser user, PlatformContext context) {
        if (template == null || user == null) {
            return false;
        }
        if (user.isSuperuser()) {
            return true;
        }
        boolean isCreator = template.getCreatorId() != null && template.getCreatorId().equals(user.getId());
        if (!template.isListed() && !isCreator) {
            return false;
        }
        String scope = normalizeVisibilityScope(template.getVisibilityScope());
        if ("personal".equals(scope)) {
            return isCreator;
        }
        if ("team".equals(scope)) {
            if (isCreator) {
                return true;
            }
            return sameDept(template.getOwnerDept(), context == null ? null : context.dept());
        }
        return true;
    }

    private boolean canManageTemplate(AnalyticsScreenTemplate template, AnalyticsUser user) {
        if (user.isSuperuser()) {
            return true;
        }
        return template.getCreatorId() != null && template.getCreatorId().equals(user.getId());
    }

    private boolean isDesignerBlock(String category) {
        return BLOCK_CATEGORY.equalsIgnoreCase(category);
    }

    private AnalyticsScreenTemplate blockPublication(AnalyticsScreenTemplate draft) {
        AnalyticsScreenTemplate publication = new AnalyticsScreenTemplate();
        BeanUtils.copyProperties(draft, publication);
        publication.setSourceScreenId(null);
        publication.setSourceTemplateId(null);
        publication.setBackgroundImage(sharedBlockAsset(draft.getBackgroundImage()));
        publication.setComponentsJson(blockDesignOnly(parseArray(draft.getComponentsJson())).toString());
        publication.setVariablesJson(blockDesignOnly(parseArray(draft.getVariablesJson())).toString());
        if (draft.getThemePackJson() != null) publication.setThemePackJson(blockDesignOnly(parseObject(draft.getThemePackJson())).toString());
        return publication;
    }

    private JsonNode blockDesignOnly(JsonNode node) {
        if (node.isArray()) {
            ArrayNode items = objectMapper.createArrayNode();
            node.forEach(item -> items.add(blockDesignOnly(item)));
            return items;
        }
        if (!node.isObject()) return node;
        ObjectNode design = objectMapper.createObjectNode();
        node.fields().forEachRemaining(field -> {
            String key = field.getKey().toLowerCase(Locale.ROOT);
            if (PRIVATE_BLOCK_KEYS.contains(key) || ("headers".equals(key) && !field.getValue().isArray())) return;
            if (BLOCK_ASSET_KEYS.contains(key)) {
                String asset = sharedBlockAsset(field.getValue().asText(null));
                if (asset != null) design.put(field.getKey(), asset);
            } else {
                design.set(field.getKey(), blockDesignOnly(field.getValue()));
            }
        });
        return design;
    }

    private String sharedBlockAsset(String raw) {
        if (raw == null || raw.contains("?") || raw.contains("#") || raw.contains("..") || raw.contains("%") || raw.contains("\\")) return null;
        return raw.matches("^(?:/api)?/infra/screen-(?:images|media|assets)/[A-Za-z0-9._/-]+$") ? raw : null;
    }

    private ResponseEntity<Map<String, String>> invalidBlockScope() {
        return ResponseEntity.badRequest().body(Map.of("message", "区块共享范围可以设置为个人或部门。"));
    }

    private record TemplateView(AnalyticsScreenTemplate template, Integer publishedVersion, boolean canManage) {}

    private TemplateView templateView(AnalyticsScreenTemplate template, AnalyticsUser user) {
        boolean canManage = canManageTemplate(template, user);
        if (!isDesignerBlock(template.getCategory())) return new TemplateView(template, null, canManage);
        AnalyticsScreenTemplateVersion published = template.isListed() && "team".equals(template.getVisibilityScope())
                ? screenTemplateVersionRepository.findFirstByTemplateIdAndActionOrderByVersionNoDesc(template.getId(), PUBLISH_ACTION).orElse(null)
                : null;
        if (canManage) return new TemplateView(template, published == null ? null : published.getVersionNo(), true);
        if (published == null) return null;

        AnalyticsScreenTemplate released = new AnalyticsScreenTemplate();
        applyTemplateSnapshot(released, published.getSnapshotJson());
        if (!isDesignerBlock(released.getCategory()) || !sameDept(released.getOwnerDept(), template.getOwnerDept())) return null;
        released.setId(template.getId());
        released.setCreatorId(template.getCreatorId());
        released.setTemplateVersion(published.getVersionNo());
        return new TemplateView(released, published.getVersionNo(), false);
    }

    private ObjectNode toViewRow(TemplateView view, boolean detail, AnalyticsUser actor) {
        AnalyticsScreenTemplate template = view.template();
        ObjectNode row = detail ? toTemplateDetail(template, actor) : toTemplateSummary(template, actor);
        if (isDesignerBlock(template.getCategory())) {
            row.put("canManage", view.canManage());
            row.putPOJO("publishedVersion", view.publishedVersion());
        }
        return row;
    }

    private boolean isProtectedCategory(String category) {
        if (category == null) {
            return false;
        }
        String normalized = category.trim().toLowerCase(Locale.ROOT);
        return "builtin".equals(normalized) || "official".equals(normalized) || "industry".equals(normalized);
    }

    private ObjectNode toTemplateSummary(AnalyticsScreenTemplate template, AnalyticsUser actor) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("id", template.getId());
        node.put("name", template.getName());
        node.put("description", template.getDescription());
        node.put("category", template.getCategory());
        node.put("thumbnail", template.getThumbnail());
        node.set("tags", parseArray(template.getTagsJson()));
        node.put("theme", template.getTheme());
        node.put("width", template.getWidth());
        node.put("height", template.getHeight());
        node.put("visibilityScope", normalizeVisibilityScope(template.getVisibilityScope()));
        node.put("ownerDept", template.getOwnerDept());
        node.put("listed", template.isListed());
        node.putPOJO("sourceScreenId", template.getSourceScreenId());
        node.putPOJO("sourceTemplateId", template.getSourceTemplateId());
        node.put("templateVersion", template.getTemplateVersion() == null ? 1 : template.getTemplateVersion());
        node.set("themePack", parseObject(template.getThemePackJson()));
        ArrayNode pages = parseArray(template.getPagesJson());
        node.put("pageCount", Math.max(1, pages.size()));
        ObjectNode carouselConfig = parseOptionalObject(template.getCarouselJson());
        node.put("carouselEnabled", carouselConfig != null && carouselConfig.path("enabled").asBoolean(false));
        if (actor != null) {
            node.put("canManage", canManageTemplate(template, actor));
        }
        node.putPOJO("creatorId", template.getCreatorId());
        node.putPOJO("updatedAt", template.getUpdatedAt());
        node.putPOJO("createdAt", template.getCreatedAt());
        return node;
    }

    private ObjectNode toTemplateDetail(AnalyticsScreenTemplate template, AnalyticsUser actor) {
        ObjectNode node = toTemplateSummary(template, actor);
        node.put("backgroundColor", template.getBackgroundColor());
        node.put("backgroundImage", template.getBackgroundImage());
        node.set("components", parseArray(template.getComponentsJson()));
        node.set("globalVariables", parseArray(template.getVariablesJson()));
        node.set("pages", parseArray(template.getPagesJson()));
        ObjectNode carouselConfig = parseOptionalObject(template.getCarouselJson());
        if (carouselConfig != null) {
            node.set("carouselConfig", carouselConfig);
        }
        ObjectNode v2Spec = parseOptionalObject(template.getV2SpecJson());
        if (v2Spec != null) {
            node.set("v2Spec", v2Spec);
        }
        node.putPOJO("sourceScreenId", template.getSourceScreenId());
        node.putPOJO("sourceTemplateId", template.getSourceTemplateId());
        node.put("templateVersion", template.getTemplateVersion() == null ? 1 : template.getTemplateVersion());
        node.put("visibilityScope", normalizeVisibilityScope(template.getVisibilityScope()));
        node.put("ownerDept", template.getOwnerDept());
        node.put("listed", template.isListed());
        node.set("themePack", parseObject(template.getThemePackJson()));
        return node;
    }

    private Map<String, Object> toTemplateAuditSnapshot(AnalyticsScreenTemplate template) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("id", template.getId());
        snapshot.put("name", template.getName());
        snapshot.put("category", template.getCategory());
        snapshot.put("creatorId", template.getCreatorId());
        snapshot.put("templateVersion", template.getTemplateVersion());
        snapshot.put("visibilityScope", normalizeVisibilityScope(template.getVisibilityScope()));
        snapshot.put("ownerDept", template.getOwnerDept());
        snapshot.put("listed", template.isListed());
        snapshot.put("sourceScreenId", template.getSourceScreenId());
        snapshot.put("sourceTemplateId", template.getSourceTemplateId());
        snapshot.put("archived", template.isArchived());
        return snapshot;
    }

    private ObjectNode toTemplateVersionRow(AnalyticsScreenTemplateVersion version) {
        ObjectNode node = objectMapper.createObjectNode();
        node.putPOJO("id", version.getId());
        node.putPOJO("templateId", version.getTemplateId());
        node.put("versionNo", version.getVersionNo());
        node.put("action", version.getAction());
        node.putPOJO("actorId", version.getActorId());
        node.putPOJO("createdAt", version.getCreatedAt());
        node.putPOJO("restoredFromVersion", version.getRestoredFromVersion());
        node.set("snapshot", parseObject(version.getSnapshotJson()));
        return node;
    }

    private Map<String, Object> rejectedCategoryDetails(String category) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("reason", "protected category requires superuser");
        details.put("category", category);
        return details;
    }

    private ObjectNode toTemplateAuditRow(AnalyticsScreenAssetAuditLog log) {
        ObjectNode node = objectMapper.createObjectNode();
        node.putPOJO("id", log.getId());
        node.put("assetType", log.getAssetType());
        node.putPOJO("assetId", log.getAssetId());
        node.put("action", log.getAction());
        node.putPOJO("actorId", log.getActorId());
        node.put("source", log.getSource());
        node.put("result", log.getResult());
        node.put("requestId", log.getRequestId());
        node.putPOJO("createdAt", log.getCreatedAt());
        if (log.getDetailsJson() != null && !log.getDetailsJson().isBlank()) {
            try {
                node.set("details", objectMapper.readTree(log.getDetailsJson()));
            } catch (Exception e) {
                node.put("details", log.getDetailsJson());
            }
        } else {
            node.set("details", objectMapper.createObjectNode());
        }
        return node;
    }

    private void applyTemplatePayload(AnalyticsScreenTemplate template, JsonNode body) {
        if (template == null || body == null || body.isNull()) {
            return;
        }
        if (body.has("name")) {
            String name = trimToNull(body.path("name").asText(null));
            if (name != null) {
                template.setName(name);
            }
        }
        if (body.has("description")) {
            template.setDescription(body.path("description").isNull() ? null : body.path("description").asText(null));
        }
        if (body.has("category")) {
            String category = trimToNull(body.path("category").asText(null));
            if (category != null) {
                template.setCategory(category);
            }
        }
        if (body.has("thumbnail")) {
            template.setThumbnail(body.path("thumbnail").isNull() ? null : body.path("thumbnail").asText(null));
        }
        if (body.has("tags") && body.path("tags").isArray()) {
            template.setTagsJson(body.path("tags").toString());
        }
        if (body.has("visibilityScope")) {
            template.setVisibilityScope(normalizeVisibilityScope(body.path("visibilityScope").asText(null)));
        }
        if (body.has("listed")) {
            template.setListed(body.path("listed").asBoolean(true));
        }
        if (body.has("sourceTemplateId")) {
            if (body.path("sourceTemplateId").isNull()) {
                template.setSourceTemplateId(null);
            } else if (body.path("sourceTemplateId").canConvertToLong()) {
                template.setSourceTemplateId(body.path("sourceTemplateId").asLong());
            }
        }
        if (body.has("themePack")) {
            if (body.path("themePack").isObject()) {
                template.setThemePackJson(body.path("themePack").toString());
            } else if (body.path("themePack").isNull()) {
                template.setThemePackJson(null);
            }
        }
        if (body.has("config") && body.path("config").isObject()) {
            applyConfigPayload(template, body.path("config"));
            applyMultiPageSpecFields(template, body);
            return;
        }
        applyConfigPayload(template, body);
    }

    private void applyConfigPayload(AnalyticsScreenTemplate template, JsonNode config) {
        if (config == null || config.isNull() || !config.isObject()) {
            return;
        }
        if (config.has("width")) {
            template.setWidth(config.path("width").asInt(1920));
        }
        if (config.has("height")) {
            template.setHeight(config.path("height").asInt(1080));
        }
        if (config.has("backgroundColor")) {
            template.setBackgroundColor(config.path("backgroundColor").asText(null));
        }
        if (config.has("backgroundImage")) {
            template.setBackgroundImage(config.path("backgroundImage").isNull() ? null : config.path("backgroundImage").asText(null));
        }
        if (config.has("theme")) {
            template.setTheme(config.path("theme").isNull() ? null : config.path("theme").asText(null));
        }
        if (config.has("components") && config.path("components").isArray()) {
            template.setComponentsJson(config.path("components").toString());
        }
        if (config.has("globalVariables") && config.path("globalVariables").isArray()) {
            template.setVariablesJson(config.path("globalVariables").toString());
        }
        applyMultiPageSpecFields(template, config);
        if (config.has("themePack")) {
            if (config.path("themePack").isObject()) {
                template.setThemePackJson(config.path("themePack").toString());
            } else if (config.path("themePack").isNull()) {
                template.setThemePackJson(null);
            }
        }
    }

    private void applyMultiPageSpecFields(AnalyticsScreenTemplate template, JsonNode source) {
        if (source == null || !source.isObject()) {
            return;
        }
        if (source.has("pages")) {
            if (source.path("pages").isArray()) {
                template.setPagesJson(source.path("pages").toString());
            } else if (source.path("pages").isNull()) {
                template.setPagesJson(null);
            }
        }
        if (source.has("carouselConfig")) {
            if (source.path("carouselConfig").isObject()) {
                template.setCarouselJson(source.path("carouselConfig").toString());
            } else if (source.path("carouselConfig").isNull()) {
                template.setCarouselJson(null);
            }
        }
        if (source.has("v2Spec")) {
            if (source.path("v2Spec").isObject()) {
                template.setV2SpecJson(source.path("v2Spec").toString());
            } else if (source.path("v2Spec").isNull()) {
                template.setV2SpecJson(null);
            }
        }
    }

    private void applyTemplateSnapshot(AnalyticsScreenTemplate template, String snapshotJson) {
        ObjectNode snapshot = parseObject(snapshotJson);
        if (snapshot.isEmpty()) {
            return;
        }
        String name = trimToNull(snapshot.path("name").asText(null));
        if (name != null) {
            template.setName(name);
        }
        template.setDescription(snapshot.path("description").isNull() ? null : snapshot.path("description").asText(null));
        String category = trimToNull(snapshot.path("category").asText(null));
        if (category != null) {
            template.setCategory(category);
        }
        template.setThumbnail(snapshot.path("thumbnail").isNull() ? null : snapshot.path("thumbnail").asText(null));
        if (snapshot.has("tagsJson")) {
            template.setTagsJson(snapshot.path("tagsJson").isNull() ? "[]" : snapshot.path("tagsJson").asText("[]"));
        }
        template.setWidth(snapshot.path("width").asInt(1920));
        template.setHeight(snapshot.path("height").asInt(1080));
        template.setBackgroundColor(snapshot.path("backgroundColor").isNull() ? null : snapshot.path("backgroundColor").asText(null));
        template.setBackgroundImage(snapshot.path("backgroundImage").isNull() ? null : snapshot.path("backgroundImage").asText(null));
        template.setTheme(snapshot.path("theme").isNull() ? null : snapshot.path("theme").asText(null));
        if (snapshot.has("componentsJson")) {
            template.setComponentsJson(snapshot.path("componentsJson").asText("[]"));
        }
        if (snapshot.has("variablesJson")) {
            template.setVariablesJson(snapshot.path("variablesJson").asText("[]"));
        }
        if (snapshot.has("pagesJson")) {
            template.setPagesJson(snapshot.path("pagesJson").isNull() ? null : snapshot.path("pagesJson").asText(null));
        }
        if (snapshot.has("carouselJson")) {
            template.setCarouselJson(snapshot.path("carouselJson").isNull() ? null : snapshot.path("carouselJson").asText(null));
        }
        if (snapshot.has("v2SpecJson")) {
            template.setV2SpecJson(snapshot.path("v2SpecJson").isNull() ? null : snapshot.path("v2SpecJson").asText(null));
        }
        if (snapshot.path("sourceScreenId").canConvertToLong()) {
            template.setSourceScreenId(snapshot.path("sourceScreenId").asLong());
        } else if (snapshot.has("sourceScreenId") && snapshot.path("sourceScreenId").isNull()) {
            template.setSourceScreenId(null);
        }
        if (snapshot.path("sourceTemplateId").canConvertToLong()) {
            template.setSourceTemplateId(snapshot.path("sourceTemplateId").asLong());
        } else if (snapshot.has("sourceTemplateId") && snapshot.path("sourceTemplateId").isNull()) {
            template.setSourceTemplateId(null);
        }
        template.setVisibilityScope(normalizeVisibilityScope(snapshot.path("visibilityScope").asText(template.getVisibilityScope())));
        template.setOwnerDept(trimToNull(snapshot.path("ownerDept").asText(null)));
        if (snapshot.has("listed")) {
            template.setListed(snapshot.path("listed").asBoolean(true));
        }
        if (snapshot.has("themePackJson")) {
            template.setThemePackJson(snapshot.path("themePackJson").isNull() ? null : snapshot.path("themePackJson").asText(null));
        }
    }

    private ArrayNode parseArray(String json) {
        if (json != null && !json.isBlank()) {
            try {
                JsonNode node = objectMapper.readTree(json);
                if (node != null && node.isArray()) {
                    return (ArrayNode) node;
                }
            } catch (Exception ignored) {
                return objectMapper.createArrayNode();
            }
        }
        return objectMapper.createArrayNode();
    }

    private ObjectNode parseObject(String json) {
        ObjectNode parsed = parseOptionalObject(json);
        return parsed == null ? objectMapper.createObjectNode() : parsed;
    }

    private ObjectNode parseOptionalObject(String json) {
        if (json != null && !json.isBlank()) {
            try {
                JsonNode node = objectMapper.readTree(json);
                if (node != null && node.isObject()) {
                    return (ObjectNode) node;
                }
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    private String defaultJson(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String normalizeVisibilityScope(String raw) {
        String value = trimToNull(raw);
        if (value == null) {
            return "team";
        }
        String normalized = value.toLowerCase(Locale.ROOT);
        if ("personal".equals(normalized) || "team".equals(normalized) || "global".equals(normalized)) {
            return normalized;
        }
        return "team";
    }

    private boolean sameDept(String expectedDept, String actualDept) {
        String left = trimToNull(expectedDept);
        String right = trimToNull(actualDept);
        if (left == null || right == null) {
            return false;
        }
        return left.equalsIgnoreCase(right);
    }

    private ResponseEntity<String> unauthorized() {
        return ResponseEntity.status(401).contentType(MediaType.TEXT_PLAIN).body("Unauthorized");
    }

    private ResponseEntity<String> forbidden() {
        return ResponseEntity.status(403).contentType(MediaType.TEXT_PLAIN).body("Forbidden");
    }

    private String requestIdFrom(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String rid = trimToNull(request.getHeader("X-Request-Id"));
        if (rid != null) {
            return rid;
        }
        return trimToNull((String) request.getAttribute("requestId"));
    }
}
