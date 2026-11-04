package com.yuzhi.dts.platform.service.modeling.imports.reset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.TransitionCommand;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService.ExpectedVersion;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Retires every model that one dbt project imported into a warehouse plan, so the same package can be imported
 * again as new models. Nothing is deleted: models become ARCHIVED, implementations and receipts stay readable, and the
 * retired rows stop claiming the plan name, dimension code and dbt ownership (see 20261014_01_model_import_reset).
 */
@Service
public class ModelSpecImportResetService {

    /** Candidate states that no longer hold the model. PUBLISHED still does and is rolled back first, unless its models are archived. */
    private static final Set<String> RELEASED_CANDIDATE_STATES = Set.of(
        "CANCELLED", "STALE", "REJECTED", "ROLLED_BACK",
        // A finished structure build is a record of created tables; it holds no model and cannot be cancelled.
        "STRUCTURE_READY", "STRUCTURE_FAILED"
    );

    /**
     * A passed trial cannot be cancelled and has no way forward once its models are deleted. A published batch of models
     * that were archived without a rollback cannot be rolled back either: the workbench does not open archived models.
     * When the batch holds only archived models of this reset, the reset itself marks it STALE; the reimported models
     * get new ids, and a plan's published scope already leaves archived models out.
     */
    private static final Set<String> RETIRED_WITH_RESET_STATES = Set.of("QUALITY_PASSED", "PUBLISHED");

    /**
     * {@code dbtUniqueIds} narrows the scope to selected models (S106 F5-T03: retiring models a package declares
     * in dts_retire.yml); null or empty keeps the whole-project reset. Models outside the subset that still
     * reference a selected model block the retirement like any other external reference.
     */
    public record ResetScopeRequest(UUID planId, String projectKey, List<String> dbtUniqueIds) {
        public ResetScopeRequest(UUID planId, String projectKey) {
            this(planId, projectKey, null);
        }
    }

    public record ResetRequest(UUID planId, String projectKey, String scopeChecksum, String reason, List<String> dbtUniqueIds) {
        public ResetRequest(UUID planId, String projectKey, String scopeChecksum, String reason) {
            this(planId, projectKey, scopeChecksum, reason, null);
        }
    }

    public record Blocker(String code, UUID modelSpecId, String modelName, String detail, UUID candidateId) {
        public Blocker(String code, UUID modelSpecId, String modelName, String detail) {
            this(code, modelSpecId, modelName, detail, null);
        }
    }

    public record ResetItem(UUID modelSpecId, String name, String dbtUniqueId, String status, int revision) {}

    /** {@code retiredCandidates} lists the old batches the reset marks STALE; they do not block the reset. */
    public record ResetPreview(
        UUID planId,
        String projectKey,
        String scopeChecksum,
        List<ResetItem> items,
        List<Blocker> blockers,
        List<Blocker> retiredCandidates
    ) {
        public ResetPreview {
            retiredCandidates = retiredCandidates == null ? List.of() : List.copyOf(retiredCandidates);
        }

        public boolean resettable() {
            return !items.isEmpty() && blockers.isEmpty();
        }
    }

    public record ResetResult(UUID resetId, UUID planId, String projectKey, int modelCount, boolean replayed) {}

    record ScopeRow(UUID modelSpecId, String name, String dbtUniqueId, String status, int revision, String checksum, Set<UUID> references) {}

    private final JdbcTemplate jdbcTemplate;
    private final ModelSpecApplicationService modelSpecs;
    private final ObjectMapper objectMapper;
    private final ModelSpecPlanWriteAccessPort planAccess;
    private final Clock clock;
    private ModelReleaseCandidateService candidates;

    @Autowired
    public ModelSpecImportResetService(
        JdbcTemplate jdbcTemplate,
        ModelSpecApplicationService modelSpecs,
        ObjectMapper objectMapper,
        ModelSpecPlanWriteAccessPort planAccess
    ) {
        this(jdbcTemplate, modelSpecs, objectMapper, planAccess, Clock.systemUTC());
    }

    ModelSpecImportResetService(
        JdbcTemplate jdbcTemplate,
        ModelSpecApplicationService modelSpecs,
        ObjectMapper objectMapper,
        ModelSpecPlanWriteAccessPort planAccess,
        Clock clock
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.modelSpecs = modelSpecs;
        this.objectMapper = objectMapper;
        this.planAccess = planAccess;
        this.clock = clock;
    }

    @Autowired(required = false)
    void useCandidates(ModelReleaseCandidateService candidates) {
        this.candidates = candidates;
    }

    @Transactional(readOnly = true)
    public ResetPreview preview(String tenantId, String actorId, ResetScopeRequest request) {
        requireScope(request == null ? null : request.planId(), request == null ? null : request.projectKey());
        requireMaintainer(tenantId, actorId, request.planId());
        return previewScope(tenantId, request.planId(), request.projectKey().trim(), subset(request.dbtUniqueIds()));
    }

    @Transactional
    public ResetResult reset(String tenantId, String actorId, String idempotencyKey, ResetRequest request) {
        requireScope(request == null ? null : request.planId(), request == null ? null : request.projectKey());
        requireMaintainer(tenantId, actorId, request.planId());
        if (!StringUtils.hasText(idempotencyKey) || idempotencyKey.length() > 256) {
            throw failure("MODEL_IMPORT_RESET_IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key is required", ModelSpecException.Kind.BAD_REQUEST, Map.of());
        }
        String projectKey = request.projectKey().trim();
        // Serialize resets and imports of the same dbt project in one tenant.
        jdbcTemplate.query("select pg_advisory_xact_lock(hashtextextended(?, 0))", result -> {}, "model-import-reset:" + tenantId + ":" + projectKey);
        List<Map<String, Object>> replay = jdbcTemplate.queryForList(
            "select id, plan_id, project_key, scope_checksum, model_count from modeling_model_import_reset where tenant_id = ? and idempotency_key = ?",
            tenantId,
            idempotencyKey
        );
        if (!replay.isEmpty()) {
            Map<String, Object> row = replay.getFirst();
            if (!request.planId().equals(row.get("plan_id")) || !projectKey.equals(row.get("project_key")) || !Objects.equals(request.scopeChecksum(), row.get("scope_checksum"))) {
                throw failure("MODEL_IMPORT_RESET_IDEMPOTENCY_CONFLICT", "The Idempotency-Key was used for a different reset", ModelSpecException.Kind.CONFLICT, Map.of());
            }
            return new ResetResult((UUID) row.get("id"), request.planId(), projectKey, ((Number) row.get("model_count")).intValue(), true);
        }
        List<String> subset = subset(request.dbtUniqueIds());
        ResetPreview preview = previewScope(tenantId, request.planId(), projectKey, subset);
        if (preview.items().isEmpty()) {
            throw failure("MODEL_IMPORT_RESET_EMPTY", "No active imported model belongs to this dbt project in the plan", ModelSpecException.Kind.CONFLICT, Map.of());
        }
        if (!preview.scopeChecksum().equals(request.scopeChecksum())) {
            throw failure("MODEL_IMPORT_RESET_SCOPE_CHANGED", "The reset scope changed after the preview; preview again", ModelSpecException.Kind.CONFLICT, Map.of("scopeChecksum", preview.scopeChecksum()));
        }
        if (!preview.blockers().isEmpty()) {
            throw failure("MODEL_IMPORT_RESET_BLOCKED", "Resolve the listed blockers before resetting", ModelSpecException.Kind.CONFLICT, Map.of("blockers", preview.blockers()));
        }
        retireOldCandidates(tenantId, actorId, idempotencyKey, preview.retiredCandidates(), request.reason());
        UUID resetId = UUID.randomUUID();
        Map<UUID, ScopeRow> scope = new LinkedHashMap<>();
        loadScope(tenantId, request.planId(), projectKey, subset).forEach(row -> scope.put(row.modelSpecId(), row));
        for (ScopeRow row : downstreamFirst(scope)) {
            modelSpecs.retireForImportReset(tenantId, actorId, row.modelSpecId(), new ExpectedVersion(row.modelSpecId(), row.revision(), row.checksum()), resetId);
        }
        try {
            jdbcTemplate.update(
                """
                insert into modeling_model_import_reset
                    (id, tenant_id, plan_id, project_key, scope_checksum, idempotency_key, reason, model_count, items_json, created_by, created_date)
                values (?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?)
                """,
                resetId,
                tenantId,
                request.planId(),
                projectKey,
                preview.scopeChecksum(),
                idempotencyKey,
                request.reason() == null ? null : request.reason().strip(),
                preview.items().size(),
                objectMapper.writeValueAsString(preview.items()),
                actorId,
                Timestamp.from(clock.instant())
            );
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException("Import reset items could not be serialized", failure);
        }
        return new ResetResult(resetId, request.planId(), projectKey, preview.items().size(), false);
    }

    private ResetPreview previewScope(String tenantId, UUID planId, String projectKey, List<String> subset) {
        List<ScopeRow> rows = loadScope(tenantId, planId, projectKey, subset);
        Set<UUID> ids = new HashSet<>();
        rows.forEach(row -> ids.add(row.modelSpecId()));
        Map<UUID, String> names = new LinkedHashMap<>();
        rows.forEach(row -> names.put(row.modelSpecId(), row.name()));
        Set<UUID> archived = new HashSet<>();
        rows.stream().filter(row -> "ARCHIVED".equals(row.status())).forEach(row -> archived.add(row.modelSpecId()));
        List<Blocker> blockers = new ArrayList<>();
        List<Blocker> retired = new ArrayList<>();
        if (!ids.isEmpty()) {
            String[] idArray = ids.stream().map(UUID::toString).toArray(String[]::new);
            jdbcTemplate.query(
                """
                select distinct e.model_spec_id, c.status, c.id,
                       not exists (
                           select 1 from modeling_model_release_candidate_entry other
                            where other.tenant_id = c.tenant_id and other.candidate_id = c.id
                              and not (other.model_spec_id = any (cast(? as uuid[])))
                       ) as only_scope
                  from modeling_model_release_candidate_entry e
                  join modeling_model_release_candidate c on c.tenant_id = e.tenant_id and c.id = e.candidate_id
                 where e.tenant_id = ? and e.model_spec_id = any (cast(? as uuid[]))
                 order by 1, 3
                """,
                result -> {
                    String status = result.getString("status");
                    if (RELEASED_CANDIDATE_STATES.contains(status)) return;
                    UUID modelSpecId = result.getObject("model_spec_id", UUID.class);
                    if (RETIRED_WITH_RESET_STATES.contains(status) && result.getBoolean("only_scope") && archived.contains(modelSpecId)) {
                        retired.add(new Blocker(
                            "MODEL_IMPORT_RESET_RETIRES_CANDIDATE",
                            modelSpecId,
                            names.get(modelSpecId),
                            "Release candidate " + result.getObject("id", UUID.class) + " (" + status + ") becomes STALE with the reset",
                            result.getObject("id", UUID.class)
                        ));
                        return;
                    }
                    blockers.add(new Blocker(
                        "PUBLISHED".equals(status) ? "MODEL_IMPORT_RESET_PUBLISHED" : "MODEL_IMPORT_RESET_ACTIVE_CANDIDATE",
                        modelSpecId,
                        names.get(modelSpecId),
                        "PUBLISHED".equals(status)
                            ? "Roll back release candidate " + result.getObject("id", UUID.class) + " first"
                            : "Cancel release candidate " + result.getObject("id", UUID.class) + " (" + status + ") first",
                        result.getObject("id", UUID.class)
                    ));
                },
                idArray,
                tenantId,
                idArray
            );
            jdbcTemplate.query(
                """
                select distinct e.model_spec_id, e.binding_id
                  from modeling_plan_execution_binding_entry e
                 where e.tenant_id = ? and e.model_spec_id = any (cast(? as uuid[]))
                """,
                result -> {
                    UUID modelSpecId = result.getObject("model_spec_id", UUID.class);
                    // An archived model is already out of its plan's published scope; the next deploy drops the entry.
                    if (archived.contains(modelSpecId)) return;
                    blockers.add(new Blocker("MODEL_IMPORT_RESET_EXECUTION_BINDING", modelSpecId, names.get(modelSpecId),
                        "Remove the model from execution binding " + result.getObject("binding_id", UUID.class) + " first"));
                },
                tenantId,
                idArray
            );
            jdbcTemplate.query(
                """
                select s.id, s.name, ref.model_spec_id
                  from modeling_model_spec s
                  cross join lateral (
                      select dependency ->> 'modelSpecId' as model_spec_id from jsonb_array_elements(coalesce(s.depends_on, '[]'::jsonb)) dependency
                      union
                      select dimension_ref ->> 'modelSpecId' from jsonb_array_elements(coalesce(s.dimension_refs, '[]'::jsonb)) dimension_ref
                  ) ref
                 where s.tenant_id = ? and s.contract_version = 2 and s.status <> 'ARCHIVED'
                   and ref.model_spec_id = any (cast(? as text[]))
                   and not (s.id = any (cast(? as uuid[])))
                 order by 2
                """,
                result -> {
                    UUID referenced = UUID.fromString(result.getString("model_spec_id"));
                    blockers.add(new Blocker("MODEL_IMPORT_RESET_EXTERNAL_REFERENCE", referenced, names.get(referenced),
                        "Referenced by model " + result.getString("name") + " (" + result.getObject("id", UUID.class) + ") outside this import"));
                },
                tenantId,
                idArray,
                idArray
            );
        }
        List<ResetItem> items = rows.stream()
            .map(row -> new ResetItem(row.modelSpecId(), row.name(), row.dbtUniqueId(), row.status(), row.revision()))
            .toList();
        StringBuilder scopeIdentity = new StringBuilder(planId + "\n" + projectKey + "\n");
        rows.forEach(row -> scopeIdentity.append(row.modelSpecId()).append(':').append(row.revision()).append(':').append(row.checksum()).append('\n'));
        // The batches the reset ends are part of what the user confirms.
        retiredCandidateIds(retired).forEach(id -> scopeIdentity.append("retire:").append(id).append('\n'));
        return new ResetPreview(
            planId,
            projectKey,
            ModelPackageChecksum.sha256Text(scopeIdentity.toString()),
            items,
            List.copyOf(blockers),
            List.copyOf(retired)
        );
    }

    private static Set<UUID> retiredCandidateIds(List<Blocker> retired) {
        Set<UUID> ids = new TreeSet<>();
        retired.forEach(candidate -> ids.add(candidate.candidateId()));
        return ids;
    }

    private void retireOldCandidates(String tenantId, String actorId, String idempotencyKey, List<Blocker> retired, String reason) {
        Set<UUID> candidateIds = retiredCandidateIds(retired);
        if (candidateIds.isEmpty()) return;
        if (candidates == null) {
            throw new IllegalStateException("Release candidate service is required to retire old batches");
        }
        String text = StringUtils.hasText(reason) ? reason.strip() : "重新导入已删除模型";
        for (UUID candidateId : candidateIds) {
            int version = jdbcTemplate.queryForObject(
                "select version from modeling_model_release_candidate where tenant_id = ? and id = ?",
                Integer.class,
                tenantId,
                candidateId
            );
            candidates.retireForImportReset(
                tenantId,
                actorId,
                candidateId,
                new TransitionCommand(
                    version,
                    DeliveryStatus.STALE,
                    "import-reset-retire:" + ModelPackageChecksum.sha256Text(idempotencyKey + "\n" + candidateId),
                    text
                )
            );
        }
    }

    private List<ScopeRow> loadScope(String tenantId, UUID planId, String projectKey, List<String> subset) {
        List<ScopeRow> rows = jdbcTemplate.query(
            """
            select s.id, s.name, i.dbt_unique_id, s.status, s.revision, s.current_checksum,
                   coalesce((
                       select jsonb_agg(ref.model_spec_id) from (
                           select dependency ->> 'modelSpecId' as model_spec_id from jsonb_array_elements(coalesce(s.depends_on, '[]'::jsonb)) dependency
                           union
                           select dimension_ref ->> 'modelSpecId' from jsonb_array_elements(coalesce(s.dimension_refs, '[]'::jsonb)) dimension_ref
                       ) ref where ref.model_spec_id is not null
                   ), '[]'::jsonb)::text as references_json
              from modeling_model_implementation i
              join modeling_model_spec s on s.tenant_id = i.tenant_id and s.id = i.model_spec_id
             where i.tenant_id = ? and i.plan_id = ? and i.project_key = ?
               and i.import_reset_id is null and s.import_reset_id is null and s.contract_version = 2
             order by s.name, s.id
            """,
            (result, rowNumber) -> new ScopeRow(
                result.getObject("id", UUID.class),
                result.getString("name"),
                result.getString("dbt_unique_id"),
                result.getString("status"),
                result.getInt("revision"),
                result.getString("current_checksum"),
                references(result.getString("references_json"))
            ),
            tenantId,
            planId,
            projectKey
        );
        if (subset == null) {
            return rows;
        }
        Set<String> selected = Set.copyOf(subset);
        return rows.stream().filter(row -> selected.contains(row.dbtUniqueId())).toList();
    }

    private static final int MAX_SUBSET = 5_000;

    /** Null keeps the whole-project scope; a provided list must name at least one dbt model. */
    private static List<String> subset(List<String> dbtUniqueIds) {
        if (dbtUniqueIds == null || dbtUniqueIds.isEmpty()) {
            return null;
        }
        if (dbtUniqueIds.size() > MAX_SUBSET || dbtUniqueIds.stream().anyMatch(id -> !StringUtils.hasText(id) || id.length() > 512)) {
            throw failure("MODEL_IMPORT_RESET_REQUEST_INVALID", "dbtUniqueIds must list up to 5000 dbt model ids", ModelSpecException.Kind.BAD_REQUEST, Map.of());
        }
        return dbtUniqueIds.stream().map(String::trim).distinct().sorted().toList();
    }

    private Set<UUID> references(String json) {
        Set<UUID> result = new LinkedHashSet<>();
        try {
            for (var node : objectMapper.readTree(json)) {
                try {
                    result.add(UUID.fromString(node.asText()));
                } catch (IllegalArgumentException ignored) {
                    // Malformed references cannot point into the scope.
                }
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException("Model references could not be read", failure);
        }
        return result;
    }

    /** Orders the scope so every model is retired before the in-scope models it references. */
    static List<ScopeRow> downstreamFirst(Map<UUID, ScopeRow> scope) {
        List<ScopeRow> ordered = new ArrayList<>();
        Set<UUID> done = new HashSet<>();
        Set<UUID> visiting = new HashSet<>();
        for (UUID id : scope.keySet()) visitReferrers(id, scope, done, visiting, ordered);
        return ordered;
    }

    private static void visitReferrers(UUID id, Map<UUID, ScopeRow> scope, Set<UUID> done, Set<UUID> visiting, List<ScopeRow> ordered) {
        if (done.contains(id)) return;
        if (!visiting.add(id)) {
            throw failure("MODEL_IMPORT_RESET_REFERENCE_CYCLE", "Imported models reference each other in a cycle", ModelSpecException.Kind.CONFLICT, Map.of("modelSpecId", id));
        }
        for (ScopeRow other : scope.values()) {
            if (other.references().contains(id)) visitReferrers(other.modelSpecId(), scope, done, visiting, ordered);
        }
        visiting.remove(id);
        done.add(id);
        ordered.add(scope.get(id));
    }

    private void requireMaintainer(String tenantId, String actorId, UUID planId) {
        if (!StringUtils.hasText(actorId) || !planAccess.canMaintain(tenantId, planId, actorId)) {
            // Same answer as a missing plan, so the endpoint does not reveal other departments' plans.
            throw failure("MODEL_IMPORT_RESET_PLAN_NOT_FOUND", "Warehouse plan not found", ModelSpecException.Kind.NOT_FOUND, Map.of());
        }
    }

    private static void requireScope(UUID planId, String projectKey) {
        if (planId == null || !StringUtils.hasText(projectKey) || projectKey.trim().length() > 128) {
            throw failure("MODEL_IMPORT_RESET_REQUEST_INVALID", "planId and projectKey are required", ModelSpecException.Kind.BAD_REQUEST, Map.of());
        }
    }

    private static ModelSpecException failure(String code, String message, ModelSpecException.Kind kind, Map<String, Object> details) {
        return new ModelSpecException(code, message, kind, details);
    }
}
