package com.yuzhi.dts.platform.service.modeling.imports.sources;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.catalog.CatalogSourceReferenceReadPort;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.SourceBindingSnapshot;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Finds, for the dbt sources an import needs, the platform catalog tables they correspond to (S106 F3-T01/T02).
 *
 * <p>Order: a source already confirmed in the plan; the offline kit's asset key (a catalog table id); then the
 * convention "source name = namespace, table name = physical table", matched exactly and case-insensitively.
 * Several matches are never resolved automatically. Every candidate must be visible to the importing actor
 * through the catalog's own check; an invisible table is reported exactly like a missing one. Sources that are
 * not found are also grouped by source name, so "42 tables of source crm" reads as one root cause.
 */
@Service
public class ModelImportSourceCandidateService {

    static final int MAX_SOURCES = 5_000;

    public enum Status {
        CONFIRMED,
        MATCHED,
        AMBIGUOUS,
        NOT_FOUND,
    }

    public record SourceQuery(String dbtUniqueId, String sourceName, String tableName, String assetKey) {}

    public record Candidate(UUID tableId, String namespace, String tableName, String displayName) {}

    public record SourceCandidates(String dbtUniqueId, Status status, UUID bindingId, List<Candidate> candidates) {}

    public record RootCause(String sourceName, int sources, List<String> tables) {}

    public record Resolution(List<SourceCandidates> sources, List<RootCause> notFound, Map<Status, Integer> counts) {}

    private final ModelSpecImportPreviewRepository previewRepository;
    private final CatalogSourceReferenceReadPort catalog;
    private final ModelSpecPlanWriteAccessPort planAccess;
    private final WarehousePlanActorProvider actorProvider;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final String tenantId;

    public ModelImportSourceCandidateService(
        ModelSpecImportPreviewRepository previewRepository,
        CatalogSourceReferenceReadPort catalog,
        ModelSpecPlanWriteAccessPort planAccess,
        WarehousePlanActorProvider actorProvider,
        JdbcTemplate jdbcTemplate,
        ObjectMapper objectMapper,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenantId
    ) {
        this.previewRepository = previewRepository;
        this.catalog = catalog;
        this.planAccess = planAccess;
        this.actorProvider = actorProvider;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.tenantId = tenantId;
    }

    @Transactional(readOnly = true)
    public Resolution resolve(UUID planId, List<SourceQuery> queries) {
        var actor = actorProvider.currentActor();
        String actorId = actor == null ? null : actor.ownerId();
        if (planId == null || actorId == null || actorId.isBlank() || !planAccess.canMaintain(tenantId, planId, actorId)) {
            throw new ModelSpecException("MODEL_IMPORT_SOURCE_PLAN_NOT_FOUND", "Warehouse plan not found", ModelSpecException.Kind.NOT_FOUND);
        }
        List<SourceQuery> requested = queries == null ? List.of() : queries.stream().filter(query -> query != null && query.dbtUniqueId() != null).toList();
        if (requested.size() > MAX_SOURCES) {
            throw new ModelSpecException("MODEL_IMPORT_SOURCE_QUERY_TOO_LARGE", "Too many sources to resolve", ModelSpecException.Kind.BAD_REQUEST);
        }
        String department = actor.ownerDepartmentId();
        Map<UUID, UUID> confirmedByTable = new LinkedHashMap<>();
        Map<String, UUID> confirmedByName = new LinkedHashMap<>();
        for (SourceBindingSnapshot binding : previewRepository.findSourceBindings(tenantId, planId)) {
            if (!"CONFIRMED".equals(binding.confirmationStatus())) continue;
            JsonNode locator = locator(binding.locatorJson());
            if ("CATALOG_TABLE".equals(binding.sourceType())) {
                UUID table = uuid(text(locator.path("assetId").asText(null), binding.sourceId()));
                if (table != null) confirmedByTable.putIfAbsent(table, binding.id());
            }
            String namespace = locator.path("namespace").asText(null);
            String objectName = locator.path("objectName").asText(null);
            if (namespace != null && objectName != null) confirmedByName.putIfAbsent(key(namespace, objectName), binding.id());
        }
        Map<String, List<Candidate>> byName = conventionMatches(requested);
        Map<UUID, Boolean> visibility = new LinkedHashMap<>();

        List<SourceCandidates> results = new ArrayList<>();
        Map<String, List<String>> notFound = new TreeMap<>();
        Map<Status, Integer> counts = new LinkedHashMap<>();
        for (Status status : Status.values()) counts.put(status, 0);
        for (SourceQuery query : requested) {
            UUID assetKey = uuid(query.assetKey());
            String nameKey = query.sourceName() == null || query.tableName() == null ? null : key(query.sourceName(), query.tableName());
            UUID confirmed = assetKey != null ? confirmedByTable.get(assetKey) : null;
            if (confirmed == null && assetKey == null && nameKey != null) confirmed = confirmedByName.get(nameKey);
            SourceCandidates result;
            if (confirmed != null) {
                result = new SourceCandidates(query.dbtUniqueId(), Status.CONFIRMED, confirmed, List.of());
            } else {
                List<Candidate> candidates = assetKey != null
                    ? catalogTable(assetKey).map(List::of).orElse(List.of())
                    : byName.getOrDefault(nameKey, List.of());
                List<Candidate> visible = candidates.stream()
                    .filter(candidate -> visibility.computeIfAbsent(candidate.tableId(), id -> visible(id, department)))
                    .toList();
                Status status = visible.isEmpty() ? Status.NOT_FOUND : visible.size() == 1 ? Status.MATCHED : Status.AMBIGUOUS;
                result = new SourceCandidates(query.dbtUniqueId(), status, null, visible);
                if (status == Status.NOT_FOUND) {
                    notFound.computeIfAbsent(query.sourceName() == null ? "" : query.sourceName(), ignored -> new ArrayList<>())
                        .add(query.tableName() == null ? query.dbtUniqueId() : query.tableName());
                }
            }
            counts.merge(result.status(), 1, Integer::sum);
            results.add(result);
        }
        List<RootCause> causes = notFound.entrySet().stream()
            .map(entry -> new RootCause(entry.getKey(), entry.getValue().size(), List.copyOf(entry.getValue())))
            .sorted((left, right) -> Integer.compare(right.sources(), left.sources()))
            .toList();
        return new Resolution(List.copyOf(results), causes, Map.copyOf(counts));
    }

    /** One query for all convention lookups: namespace (dataset database) and physical table name. */
    private Map<String, List<Candidate>> conventionMatches(List<SourceQuery> queries) {
        List<String> namespaces = new ArrayList<>();
        List<String> tables = new ArrayList<>();
        for (SourceQuery query : queries) {
            if (uuid(query.assetKey()) != null || query.sourceName() == null || query.tableName() == null) continue;
            namespaces.add(query.sourceName().toLowerCase(Locale.ROOT));
            tables.add(query.tableName().toLowerCase(Locale.ROOT));
        }
        Map<String, List<Candidate>> result = new LinkedHashMap<>();
        if (namespaces.isEmpty()) return result;
        jdbcTemplate.query(
            """
            select t.id, d.hive_database, coalesce(t.name, d.hive_table) as table_name, d.name as dataset_name
              from catalog_table_schema t
              join catalog_dataset d on d.id = t.dataset_id
              join unnest(?::text[], ?::text[]) as wanted(namespace, table_name)
                on lower(d.hive_database) = wanted.namespace
               and lower(coalesce(t.name, d.hive_table)) = wanted.table_name
             where coalesce(d.enabled, true)
             order by t.id
            """,
            (org.springframework.jdbc.core.RowCallbackHandler) row -> {
                Candidate candidate = new Candidate(
                    row.getObject("id", UUID.class),
                    row.getString("hive_database"),
                    row.getString("table_name"),
                    row.getString("dataset_name")
                );
                result.computeIfAbsent(key(candidate.namespace(), candidate.tableName()), ignored -> new ArrayList<>()).add(candidate);
            },
            namespaces.toArray(String[]::new),
            tables.toArray(String[]::new)
        );
        return result;
    }

    private java.util.Optional<Candidate> catalogTable(UUID tableId) {
        return jdbcTemplate.query(
            """
            select t.id, d.hive_database, coalesce(t.name, d.hive_table) as table_name, d.name as dataset_name
              from catalog_table_schema t
              join catalog_dataset d on d.id = t.dataset_id
             where t.id = ?
            """,
            (row, index) -> new Candidate(
                row.getObject("id", UUID.class),
                row.getString("hive_database"),
                row.getString("table_name"),
                row.getString("dataset_name")
            ),
            tableId
        ).stream().findFirst();
    }

    private boolean visible(UUID tableId, String department) {
        try {
            return catalog.resolveTable(tableId, department).status() == CatalogSourceReferenceReadPort.SourceStatus.AVAILABLE;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private JsonNode locator(String json) {
        try {
            return json == null ? objectMapper.createObjectNode() : objectMapper.readTree(json);
        } catch (Exception failure) {
            return objectMapper.createObjectNode();
        }
    }

    private static String key(String namespace, String table) {
        return namespace.trim().toLowerCase(Locale.ROOT) + "." + table.trim().toLowerCase(Locale.ROOT);
    }

    private static String text(String first, String second) {
        return first != null && !first.isBlank() ? first : second;
    }

    private static UUID uuid(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
