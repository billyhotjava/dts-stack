package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelPublishedReleaseReadRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelWorkbenchCatalogRepository;
import com.yuzhi.dts.platform.service.modeling.ModelWorkbenchCatalogContract.CatalogEntry;
import com.yuzhi.dts.platform.service.modeling.ModelWorkbenchCatalogContract.CatalogPage;
import com.yuzhi.dts.platform.service.modeling.ModelWorkbenchCatalogContract.CatalogQuery;
import com.yuzhi.dts.platform.service.modeling.ModelWorkbenchCatalogContract.EntryKind;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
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

    @Autowired
    private ModelSpecPlanWriteAccessPort plans;
    @Autowired
    private ModelDeliveryStatusQueryService delivery;
    @Autowired
    private ModelCurrentProgressQueryService progress;
    @Autowired
    private com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider actors;
    @Autowired(required = false)
    private JdbcTemplate jdbcTemplate;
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
        if (normalized.status() == null) return fetchPage(effectiveTenantId, effectiveVisibleDomainIds, normalized);
        return filterProgress(effectiveTenantId, effectiveVisibleDomainIds, normalized);
    }

    private CatalogPage fetchPage(String tenantId, Set<UUID> visibleDomainIds, CatalogQuery query) {
        if (jdbcTemplate != null) {
            return queryWithUpdatedAt(tenantId, visibleDomainIds, query);
        }
        CatalogPage page = repository.page(tenantId, visibleDomainIds, query);
        if (query.sort() == null || page.content().isEmpty()) {
            return page;
        }
        List<CatalogEntry> sorted = new ArrayList<>(page.content());
        sorted.sort(comparatorForSort(query.sort()));
        return new CatalogPage(
            sorted,
            page.totalElements(),
            page.page(),
            page.size(),
            page.totalPages(),
            page.matchingModelIds()
        );
    }

    private CatalogPage queryWithUpdatedAt(String tenantId, Set<UUID> visibleDomainIds, CatalogQuery query) {
        List<UUID> domains = visibleDomainIds.stream().sorted().toList();
        SqlQuery catalog = catalogSql(tenantId, domains, query);
        Long total = jdbcTemplate.queryForObject(
            catalog.sql() + " select count(*) from catalog" + catalog.whereClause(),
            Long.class,
            catalog.arguments().toArray()
        );
        long totalElements = total == null ? 0 : total;
        if (totalElements == 0) return CatalogPage.empty(query.page(), query.size());

        ArrayList<Object> pageArguments = new ArrayList<>(catalog.arguments());
        pageArguments.add(query.size());
        pageArguments.add((long) query.page() * query.size());
        List<CatalogEntry> content = jdbcTemplate.query(
            catalog.sql() +
            " select entry_kind, id, name, code, plan_id, domain_id, object_type, layer, status, revision, updated_at" +
            " from catalog" +
            catalog.whereClause() +
            orderByClause(query.sort()) +
            " limit ? offset ?",
            (row, rowNumber) -> {
                Timestamp updatedTs = row.getTimestamp("updated_at");
                Instant updatedAt = updatedTs == null ? null : updatedTs.toInstant();
                return new CatalogEntry(
                    EntryKind.valueOf(row.getString("entry_kind")),
                    row.getObject("id", UUID.class),
                    row.getString("name"),
                    row.getString("code"),
                    row.getObject("plan_id", UUID.class),
                    row.getObject("domain_id", UUID.class),
                    row.getString("object_type"),
                    row.getString("layer"),
                    row.getString("status"),
                    row.getInt("revision"),
                    updatedAt
                );
            },
            pageArguments.toArray()
        );
        long pageCount = (totalElements + query.size() - 1) / query.size();
        return new CatalogPage(
            content,
            totalElements,
            query.page(),
            query.size(),
            (int) Math.min(Integer.MAX_VALUE, pageCount)
        );
    }

    static String orderByClause(String sort) {
        String effective = sort == null ? ModelWorkbenchCatalogContract.SORT_UPDATED_AT_DESC : sort;
        return switch (effective) {
            case ModelWorkbenchCatalogContract.SORT_UPDATED_AT_ASC ->
                " order by updated_at asc nulls last, lower(name) asc, entry_kind asc, id asc";
            case ModelWorkbenchCatalogContract.SORT_NAME_ASC ->
                " order by lower(name) asc, entry_kind asc, id asc";
            case ModelWorkbenchCatalogContract.SORT_NAME_DESC ->
                " order by lower(name) desc, entry_kind asc, id asc";
            default ->
                " order by updated_at desc nulls last, lower(name) asc, entry_kind asc, id asc";
        };
    }

    static Comparator<CatalogEntry> comparatorForSort(String sort) {
        String effective = sort == null ? ModelWorkbenchCatalogContract.SORT_UPDATED_AT_DESC : sort;
        Comparator<CatalogEntry> nameAsc = Comparator.comparing(
            entry -> entry.name() == null ? "" : entry.name().toLowerCase(Locale.ROOT)
        );
        Comparator<CatalogEntry> tieBreaker = nameAsc
            .thenComparing(entry -> entry.kind() == null ? "" : entry.kind().name())
            .thenComparing(entry -> entry.id() == null ? "" : entry.id().toString());
        return switch (effective) {
            case ModelWorkbenchCatalogContract.SORT_UPDATED_AT_ASC ->
                Comparator.comparing(CatalogEntry::updatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(tieBreaker);
            case ModelWorkbenchCatalogContract.SORT_NAME_ASC -> tieBreaker;
            case ModelWorkbenchCatalogContract.SORT_NAME_DESC ->
                nameAsc.reversed()
                    .thenComparing(entry -> entry.kind() == null ? "" : entry.kind().name())
                    .thenComparing(entry -> entry.id() == null ? "" : entry.id().toString());
            default ->
                Comparator.comparing(CatalogEntry::updatedAt, Comparator.nullsLast(Comparator.reverseOrder()))
                    .thenComparing(tieBreaker);
        };
    }

    private static SqlQuery catalogSql(String tenantId, List<UUID> domains, CatalogQuery query) {
        String placeholders = domains.isEmpty() ? "null::uuid" : String.join(", ", Collections.nCopies(domains.size(), "?"));
        String sql = """
            with catalog as (
                select 'MODEL_SPEC' as entry_kind,
                       s.id, s.name,
                       coalesce(nullif(r.snapshot_json #>> '{implementationPolicy,physicalName}', ''), '—') as code,
                       s.plan_id, s.domain_id, s.model_type as object_type, s.layer, s.status, s.revision,
                       coalesce(s.last_modified_date, s.created_date) as updated_at
                  from modeling_model_spec s
                  left join modeling_model_spec_revision r
                    on r.tenant_id = s.tenant_id
                   and r.model_spec_id = s.id
                   and r.revision = s.revision
                   and r.contract_version = 2
                 where s.tenant_id = ?
                   and s.contract_version = 2
                   and s.status <> 'RETIRED_TO_TEMPLATE'
                   and s.import_reset_id is null
                   and (s.domain_id in (%s) or (s.domain_id is null and s.status = 'DRAFT'))
                   and exists(select 1 from modeling_warehouse_plan p where p.tenant_id=s.tenant_id and p.id=s.plan_id and (? or p.owner_department_id=?))
            )
            """.formatted(placeholders);
        ArrayList<Object> arguments = new ArrayList<>();
        arguments.add(tenantId);
        arguments.addAll(domains);

        var actor = com.yuzhi.dts.platform.security.modeling.ModelingIdentity.current();
        arguments.add(actor != null && com.yuzhi.dts.platform.security.modeling.ModelingIdentity.institute(actor));
        arguments.add(actor == null ? "" : Objects.toString(actor.deptCode(), ""));
        StringBuilder where = new StringBuilder(" where 1 = 1");
        if (query.query() != null) {
            where.append(" and (position(? in lower(name)) > 0 or position(? in lower(code)) > 0)");
            String searchText = query.query().toLowerCase(Locale.ROOT);
            arguments.add(searchText);
            arguments.add(searchText);
        }
        if (query.planId() != null) {
            where.append(" and plan_id = ?");
            arguments.add(query.planId());
        }
        if (query.domainId() != null) {
            where.append(" and domain_id = ?");
            arguments.add(query.domainId());
        }
        if (query.objectType() != null) {
            where.append(" and object_type = ?");
            arguments.add(query.objectType());
        }
        if (query.layer() != null) {
            where.append(" and layer = ?");
            arguments.add(query.layer().name());
        }
        return new SqlQuery(sql, where.toString(), List.copyOf(arguments));
    }

    private record SqlQuery(String sql, String whereClause, List<Object> arguments) {}

    private CatalogPage filterProgress(String tenant, Set<UUID> domains, CatalogQuery request) {
        var matches = new ArrayList<CatalogEntry>();
        var actor = actors.currentActor();
        for (int page = 0; ; page++) {
            var window = fetchPage(tenant, domains, new CatalogQuery(page, ModelPublishedReleaseReadRepository.MAX_MODELS, request.query(),
                request.planId(), request.domainId(), request.objectType(), request.layer(), null, request.sort()));
            if (window.totalElements() > MAX_STATUS_MODELS) throw new ModelSpecException(
                "MODEL_PROGRESS_FILTER_WINDOW_TOO_LARGE", "按当前状态筛选最多支持 500 个模型，请先选择所属部门、数据域或搜索模型",
                ModelSpecException.Kind.BAD_REQUEST);
            var summaries = delivery.workbenchSummaries(tenant, actor == null ? null : actor.ownerId(),
                window.content().stream().map(CatalogEntry::id).toList(), null);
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
        if (jdbcTemplate == null && request.sort() != null) {
            matches.sort(comparatorForSort(request.sort()));
        }
        long start = (long) request.page() * request.size();
        var content = start >= matches.size() ? List.<CatalogEntry>of()
            : matches.subList((int) start, Math.min(matches.size(), (int) start + request.size()));
        return new CatalogPage(content, matches.size(), request.page(), request.size(),
            (matches.size() + request.size() - 1) / request.size(),
            matches.stream().map(CatalogEntry::id).toList());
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
        String sort = normalizeSort(request.sort());
        return new CatalogQuery(
            request.page(),
            request.size(),
            query,
            request.planId(),
            request.domainId(),
            objectType,
            request.layer(),
            status,
            sort
        );
    }

    static String normalizeSort(String value) {
        String trimmed = trimToNull(value);
        if (trimmed == null) return null;
        String normalized = trimmed.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
        return switch (normalized) {
            case "updatedat", "updatedat,desc", "lastmodifiedat", "lastmodifiedat,desc" ->
                ModelWorkbenchCatalogContract.SORT_UPDATED_AT_DESC;
            case "updatedat,asc", "lastmodifiedat,asc" ->
                ModelWorkbenchCatalogContract.SORT_UPDATED_AT_ASC;
            case "name", "name,asc" ->
                ModelWorkbenchCatalogContract.SORT_NAME_ASC;
            case "name,desc" ->
                ModelWorkbenchCatalogContract.SORT_NAME_DESC;
            default -> throw new ModelSpecException(
                "MODEL_WORKBENCH_SORT_INVALID",
                "排序参数无效，支持按更新时间或名称排序",
                ModelSpecException.Kind.BAD_REQUEST
            );
        };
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
