package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelWorkbenchCatalogRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelPublishedReleaseReadRepository;
import com.yuzhi.dts.platform.service.modeling.ModelWorkbenchCatalogContract.CatalogPage;
import com.yuzhi.dts.platform.service.modeling.ModelWorkbenchCatalogContract.CatalogQuery;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Applies authorization and bounded-window rules to the model workbench projection. */
@Service
public class ModelWorkbenchCatalogQueryService {

    private static final int MAX_PAGE = 1_000_000;
    private static final int MAX_SIZE = 100;
    private static final int MAX_QUERY_LENGTH = 128;
    private static final Set<String> OBJECT_TYPES = Set.of(
        "SOURCE",
        "DIMENSION",
        "FACT",
        "SUMMARY",
        "APPLICATION"
    );
    private static final Set<String> STATUSES = Set.of("NOT_READY", "PROCESSING", "READY", "NEEDS_ATTENTION");
    private static final int MAX_STATUS_MODELS = 500;

    @org.springframework.beans.factory.annotation.Autowired
    private ModelSpecPlanWriteAccessPort plans;
    @org.springframework.beans.factory.annotation.Autowired
    private ModelDeliveryStatusQueryService delivery;
    @org.springframework.beans.factory.annotation.Autowired
    private ModelCurrentProgressQueryService progress;
    @org.springframework.beans.factory.annotation.Autowired
    private com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider actors;
    private final ModelWorkbenchCatalogRepository repository;
    private final ModelSpecDomainReadAccessPort domainReadAccess;

    public ModelWorkbenchCatalogQueryService(
        ModelWorkbenchCatalogRepository repository,
        ModelSpecDomainReadAccessPort domainReadAccess
    ) {
        this.repository = repository;
        this.domainReadAccess = domainReadAccess;
    }

    @Transactional(readOnly = true)
    public CatalogPage query(String tenantId, CatalogQuery request) {
        CatalogQuery normalized = normalize(request);
        String effectiveTenantId = tenantId == null ? null : tenantId.trim();
        if (effectiveTenantId == null || effectiveTenantId.isEmpty()) {
            throw invalidWindow("A server tenant is required");
        }

        if (normalized.planId() != null && !plans.canReadPlan(effectiveTenantId, normalized.planId())) throw new ModelSpecException("MODEL_SPEC_NOT_FOUND", "模型不存在或不可见", ModelSpecException.Kind.NOT_FOUND);
        Set<UUID> visibleDomainIds = domainReadAccess.visibleDomainIds();
        Set<UUID> effectiveVisibleDomainIds = visibleDomainIds == null
            ? Set.of()
            : visibleDomainIds.stream().filter(Objects::nonNull).collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (
            (effectiveVisibleDomainIds.isEmpty() && normalized.planId() == null) ||
            (normalized.domainId() != null && !effectiveVisibleDomainIds.contains(normalized.domainId()))
        ) {
            return CatalogPage.empty(normalized.page(), normalized.size());
        }
        if (normalized.status() == null) return repository.page(effectiveTenantId, effectiveVisibleDomainIds, normalized);
        return filterProgress(effectiveTenantId, effectiveVisibleDomainIds, normalized);
    }

    private CatalogPage filterProgress(String tenant, Set<UUID> domains, CatalogQuery request) {
        var matches = new java.util.ArrayList<ModelWorkbenchCatalogContract.CatalogEntry>();
        var actor = actors.currentActor();
        for (int page = 0; ; page++) {
            var window = repository.page(tenant, domains, new CatalogQuery(page, ModelPublishedReleaseReadRepository.MAX_MODELS, request.query(),
                request.planId(), request.domainId(), request.objectType(), request.layer(), null));
            if (window.totalElements() > MAX_STATUS_MODELS) throw new ModelSpecException(
                "MODEL_PROGRESS_FILTER_WINDOW_TOO_LARGE", "按当前状态筛选最多支持 500 个模型，请先选择所属部门、数据域或搜索模型",
                ModelSpecException.Kind.BAD_REQUEST);
            var summaries = delivery.workbenchSummaries(tenant, actor == null ? null : actor.ownerId(),
                window.content().stream().map(ModelWorkbenchCatalogContract.CatalogEntry::id).toList(), null);
            var states = progress.current(tenant, null, summaries.stream().filter(row -> "OK".equals(row.readState()))
                .map(ModelCurrentProgressQueryService::workbenchRequest).toList());
            var byId = summaries.stream().collect(java.util.stream.Collectors.toMap(
                ModelDeliveryStatusQueryService.WorkbenchSummaryView::modelSpecId,
                row -> "FAILED".equals(row.readState()) ? ModelCurrentProgressResolver.readFailed()
                    : states.getOrDefault(row.modelSpecId(), ModelCurrentProgressResolver.readFailed())));
            for (var entry : window.content()) {
                var state = byId.getOrDefault(entry.id(), ModelCurrentProgressResolver.readFailed());
                if (request.status().equals(state.state().name())) matches.add(entry);
            }
            if (page + 1 >= window.totalPages()) break;
        }
        long start = (long) request.page() * request.size();
        var content = start >= matches.size() ? java.util.List.<ModelWorkbenchCatalogContract.CatalogEntry>of()
            : matches.subList((int) start, Math.min(matches.size(), (int) start + request.size()));
        return new CatalogPage(content, matches.size(), request.page(), request.size(),
            (matches.size() + request.size() - 1) / request.size(),
            matches.stream().map(ModelWorkbenchCatalogContract.CatalogEntry::id).toList());
    }

    private static CatalogQuery normalize(CatalogQuery request) {
        if (request == null || request.page() < 0 || request.page() > MAX_PAGE || request.size() < 1 || request.size() > MAX_SIZE) {
            throw invalidWindow("The workbench page must be bounded to 1-100 rows");
        }
        String query = trimToNull(request.query());
        if (query != null && query.length() > MAX_QUERY_LENGTH) {
            throw invalidWindow("The workbench search text cannot exceed 128 characters");
        }
        String objectType = upper(request.objectType());
        if (objectType != null && !OBJECT_TYPES.contains(objectType)) {
            throw invalidWindow("The workbench object type is invalid");
        }
        String status = upper(request.status());
        if (status != null && !STATUSES.contains(status)) {
            throw invalidWindow("The workbench status is invalid");
        }
        return new CatalogQuery(
            request.page(),
            request.size(),
            query,
            request.planId(),
            request.domainId(),
            objectType,
            request.layer(),
            status
        );
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String upper(String value) {
        String trimmed = trimToNull(value);
        return trimmed == null ? null : trimmed.toUpperCase(Locale.ROOT);
    }

    private static ModelSpecException invalidWindow(String message) {
        return new ModelSpecException(
            "MODEL_WORKBENCH_PAGE_WINDOW_INVALID",
            message,
            ModelSpecException.Kind.BAD_REQUEST
        );
    }
}
