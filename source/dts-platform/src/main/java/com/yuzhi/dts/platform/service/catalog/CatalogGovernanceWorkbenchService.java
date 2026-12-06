package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogClassificationEvent;
import com.yuzhi.dts.platform.domain.catalog.CatalogClassificationSnapshot;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationPropagationService.ImpactExplanation;
import com.yuzhi.dts.platform.service.catalog.CatalogLifecycleControlService.ActionView;
import com.yuzhi.dts.platform.service.catalog.CatalogLifecycleProjectionService.LifecycleView;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@Transactional(readOnly = true)
public class CatalogGovernanceWorkbenchService {

    private static final String DATASET_VOLUME_CTES = """
        metadata_profiles as (
            select e.legacy_dataset_id as dataset_id, 1 as priority, o.id, o.profile_json, o.raw_json,
                   coalesce(o.last_synced_at, o.last_modified_date) as synced_at
              from catalog_asset_extension e
              join om_asset_cache o on o.id = e.om_asset_id
             where e.legacy_dataset_id is not null
            union all
            select m.legacy_dataset_id as dataset_id, 2 as priority, o.id, o.profile_json, o.raw_json,
                   coalesce(o.last_synced_at, o.last_modified_date) as synced_at
              from catalog_asset_mapping m
              join om_asset_cache o on lower(o.fqn) = lower(m.fqn)
             where m.legacy_dataset_id is not null
        ),
        metadata_volume as (
            select distinct on (dataset_id) dataset_id,
                   coalesce(
                       (regexp_match(profile_json, '"(?:sizeInByte|size_in_byte|sizeInBytes|sizeBytes)"[[:space:]]*:[[:space:]]*([0-9]{1,18})'))[1],
                       (regexp_match(raw_json, '"(?:sizeInByte|size_in_byte|sizeInBytes|sizeBytes)"[[:space:]]*:[[:space:]]*([0-9]{1,18})'))[1]
                   )::bigint as known_bytes,
                   coalesce(
                       (regexp_match(profile_json, '"(?:rowCount|row_count|rows|numRows)"[[:space:]]*:[[:space:]]*([0-9]{1,18})'))[1],
                       (regexp_match(raw_json, '"(?:rowCount|row_count|rows|numRows)"[[:space:]]*:[[:space:]]*([0-9]{1,18})'))[1]
                   )::bigint as known_rows
              from metadata_profiles
             order by dataset_id, priority, synced_at desc nulls last, id desc
        ),
        quality_volume as (
            select distinct on (dataset_id) dataset_id, rows_total::bigint as known_rows
              from gov_quality_run
             where dataset_id is not null and rows_total >= 0 and status = 'SUCCEEDED'
             order by dataset_id, coalesce(finished_at, created_date) desc nulls last, id desc
        ),
        dataset_volume as (
            select d.id as dataset_id, m.known_bytes, coalesce(m.known_rows, q.known_rows) as known_rows
              from catalog_dataset d
              left join metadata_volume m on m.dataset_id = d.id
              left join quality_volume q on q.dataset_id = d.id
        )
        """;

    private final JdbcTemplate jdbcTemplate;
    private final CatalogClassificationService classificationService;
    private final CatalogLifecycleProjectionService lifecycleProjectionService;
    private final CatalogLifecycleControlService lifecycleControlService;
    private final CatalogClassificationPropagationService propagationService;

    public CatalogGovernanceWorkbenchService(
        JdbcTemplate jdbcTemplate,
        CatalogClassificationService classificationService,
        CatalogLifecycleProjectionService lifecycleProjectionService,
        CatalogLifecycleControlService lifecycleControlService,
        CatalogClassificationPropagationService propagationService
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.classificationService = classificationService;
        this.lifecycleProjectionService = lifecycleProjectionService;
        this.lifecycleControlService = lifecycleControlService;
        this.propagationService = propagationService;
    }

    public List<ClassificationFactView> classificationFacts(List<SubjectRequest> requests) {
        if (requests == null || requests.isEmpty()) {
            return List.of();
        }
        if (requests.size() > 200) {
            throw new IllegalArgumentException("At most 200 classification subjects may be requested");
        }
        Map<String, SubjectRequest> distinct = new LinkedHashMap<>();
        for (SubjectRequest request : requests) {
            if (request == null || !StringUtils.hasText(request.subjectKey())) {
                continue;
            }
            String type = normalizeSubjectType(request.subjectType());
            String key = request.subjectKey().trim();
            distinct.putIfAbsent(type + "\u0000" + key, new SubjectRequest(type, key));
        }
        return distinct
            .values()
            .stream()
            .map(request -> classificationFact(request.subjectType(), request.subjectKey()))
            .toList();
    }

    public ClassificationFactView classificationFact(String subjectType, String subjectKey) {
        String type = normalizeSubjectType(subjectType);
        String key = required(subjectKey, "subjectKey");
        return classificationService
            .resolve(type, key)
            .map(snapshot -> toFact(snapshot, classificationService.explain(type, key).events()))
            .orElseGet(() -> ClassificationFactView.missing(type, key));
    }

    public AssetWorkspace workspace(UUID datasetId, String subjectKey, String activeDept) {
        if (datasetId == null) {
            throw new IllegalArgumentException("datasetId is required");
        }
        return new AssetWorkspace(
            classificationFact("ASSET", subjectKey),
            lifecycleProjectionService.project(datasetId, activeDept),
            lifecycleControlService.list(datasetId, null, 100),
            propagationService.explainImpact(datasetId)
        );
    }

    public LifecycleMetrics lifecycleMetrics(String ownerDept, String classification, int days) {
        String normalizedDept = trim(ownerDept);
        String normalizedLevel = trim(classification);
        if (normalizedLevel != null) {
            normalizedLevel = normalizedLevel.toUpperCase(Locale.ROOT);
        }
        int safeDays = Math.max(1, Math.min(days, 366));
        List<LifecycleMetricRow> current = jdbcTemplate.query(
            """
            with
            """ + DATASET_VOLUME_CTES + """
            ,
            dataset_subject as (
                select d.id,
                       d.owner_dept,
                       coalesce(d.classification, 'INTERNAL')::varchar as effective_level,
                       (
                           'source:' || coalesce(d.source_id::text, 'unknown')
                           || '/schema:' || regexp_replace(
                               regexp_replace(
                                   regexp_replace(
                                       lower(trim(coalesce(nullif(trim(d.hive_database), ''), 'default'))),
                                       '[^a-z0-9_.:-]+', '_', 'g'
                                   ), '_+', '_', 'g'
                               ), '^_+|_+$', '', 'g'
                           )
                           || '/table:' || regexp_replace(
                               regexp_replace(
                                   regexp_replace(
                                       lower(trim(coalesce(nullif(trim(d.hive_table), ''), d.name))),
                                       '[^a-z0-9_.:-]+', '_', 'g'
                                   ), '_+', '_', 'g'
                               ), '^_+|_+$', '', 'g'
                           )
                       ) as subject_key
                  from catalog_dataset d
            ),
            shared_candidates as (
                select ds.id as dataset_id,
                       coalesce(b.effective_level, ds.effective_level)::varchar as effective_level,
                       ds.owner_dept
                  from catalog_classification_access_binding b
                  left join catalog_classification_snapshot s on s.id = b.snapshot_id
                  left join catalog_classification_dependency dep
                         on dep.consumer_type = b.consumer_type
                        and dep.consumer_key = b.consumer_key
                        and dep.upstream_subject_type = 'ASSET'
                  join dataset_subject ds
                    on (s.origin_ref = 'catalog-dataset:' || ds.id::text)
                    or (s.subject_type = 'ASSET' and s.subject_key = ds.subject_key)
                    or (dep.upstream_subject_key = ds.subject_key)
                    or (b.consumer_key = 'dataset:' || ds.id::text)
                 where b.status = 'ACTIVE'
                union
                select ds.id as dataset_id,
                       ds.effective_level,
                       ds.owner_dept
                  from catalog_dataset_grant g
                  join dataset_subject ds on ds.id = g.dataset_id
                 where g.valid_to is null or g.valid_to > current_timestamp
            ),
            shared_datasets as (
                select distinct on (sc.dataset_id)
                       sc.dataset_id,
                       sc.effective_level,
                       sc.owner_dept,
                       v.known_bytes, v.known_rows
                  from shared_candidates sc
                  left join dataset_volume v on v.dataset_id = sc.dataset_id
                 order by sc.dataset_id
            ),
            destroyed_datasets as (
                select distinct on (p.dataset_id)
                       p.dataset_id,
                       coalesce(a.effective_level, d.classification, 'INTERNAL')::varchar as effective_level,
                       d.owner_dept,
                       v.known_bytes, v.known_rows
                  from catalog_destruction_proof p
                  join catalog_lifecycle_control_action a on a.id = p.action_id
                  join catalog_dataset d on d.id = p.dataset_id
                  left join dataset_volume v on v.dataset_id = d.id
                 where p.result_status = 'SUCCEEDED'
                 order by p.dataset_id, p.executed_at desc, p.id desc
            ),
            buckets as (
                select 'IN_USE'::varchar as lifecycle_bucket,
                       coalesce(d.classification, 'INTERNAL')::varchar as effective_level,
                       d.owner_dept, v.known_bytes, v.known_rows
                  from catalog_dataset d
                  left join dataset_volume v on v.dataset_id=d.id
                 where d.enabled=true
                   and coalesce(d.lifecycle_status, 'ACTIVE') not in ('ARCHIVED','TRASHED','DESTROYED')
                union all
                select 'SHARED', sd.effective_level, sd.owner_dept, sd.known_bytes, sd.known_rows
                  from shared_datasets sd
                union all
                select 'ARCHIVED', coalesce(d.classification, 'INTERNAL'), d.owner_dept, v.known_bytes, v.known_rows
                  from catalog_dataset d
                  left join dataset_volume v on v.dataset_id=d.id
                 where d.lifecycle_status='ARCHIVED'
                union all
                select 'TRASH', t.effective_level, d.owner_dept, v.known_bytes, v.known_rows
                  from catalog_lifecycle_trash_fact t
                  join catalog_dataset d on d.id=t.dataset_id
                  left join dataset_volume v on v.dataset_id=d.id
                 where t.status in ('TRASHED','DESTRUCTION_CANDIDATE','RESTORE_REQUESTED')
                union all
                select 'DESTROYED', dd.effective_level, dd.owner_dept, dd.known_bytes, dd.known_rows
                  from destroyed_datasets dd
            )
            select lifecycle_bucket, effective_level, count(*) as asset_count,
                   sum(known_bytes) as known_bytes, sum(known_rows) as known_rows,
                   count(*) filter (where known_bytes is null and known_rows is null) as unknown_volume_count
              from buckets
             where (?::varchar is null or owner_dept=?)
               and (?::varchar is null or effective_level=?)
             group by lifecycle_bucket, effective_level
             order by lifecycle_bucket, effective_level
            """,
            (rs, rowNum) -> new LifecycleMetricRow(
                rs.getString("lifecycle_bucket"),
                rs.getString("effective_level"),
                rs.getLong("asset_count"),
                nullableLong(rs, "known_bytes"),
                nullableLong(rs, "known_rows"),
                rs.getLong("unknown_volume_count")
            ),
            normalizedDept,
            normalizedDept,
            normalizedLevel,
            normalizedLevel
        );
        List<LifecycleTrendRow> trends = jdbcTemplate.query(
            """
            with
            """ + DATASET_VOLUME_CTES + """
            select date_trunc('day', e.occurred_at) as day,
                   e.stage, e.status, coalesce(e.effective_level, 'INTERNAL') as effective_level,
                   count(*) as event_count,
                   sum(v.known_bytes) as known_bytes, sum(v.known_rows) as known_rows,
                   count(*) filter (where v.known_bytes is null and v.known_rows is null) as unknown_volume_count
              from catalog_lifecycle_event e
              join catalog_dataset d on d.id=e.dataset_id
              left join dataset_volume v on v.dataset_id=e.dataset_id
             where e.occurred_at >= current_timestamp - (? * interval '1 day')
               and (?::varchar is null or d.owner_dept=?)
               and (?::varchar is null or e.effective_level=?)
             group by date_trunc('day', e.occurred_at), e.stage, e.status, coalesce(e.effective_level, 'INTERNAL')
             order by day asc, e.stage, e.status, effective_level
            """,
            (rs, rowNum) -> new LifecycleTrendRow(
                instant(rs, "day"),
                rs.getString("stage"),
                rs.getString("status"),
                rs.getString("effective_level"),
                rs.getLong("event_count"),
                nullableLong(rs, "known_bytes"),
                nullableLong(rs, "known_rows"),
                rs.getLong("unknown_volume_count")
            ),
            safeDays,
            normalizedDept,
            normalizedDept,
            normalizedLevel,
            normalizedLevel
        );
        return new LifecycleMetrics(current, trends, safeDays, normalizedDept, normalizedLevel);
    }

    public List<GovernanceIssueView> governanceIssues(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return jdbcTemplate.query(
            """
            select issue_type, issue_status, subject_ref, error_message, occurred_at,
                   responsible_owner, responsible_dept, dataset_id, model_spec_id
              from (
                    select 'LINEAGE_PROPAGATION'::varchar as issue_type, j.status as issue_status,
                           j.target_asset_key as subject_ref, j.last_error as error_message,
                           coalesce(j.last_modified_date, j.created_date) as occurred_at,
                           d.owner as responsible_owner, d.owner_dept as responsible_dept,
                           j.target_dataset_id as dataset_id, null::uuid as model_spec_id
                      from catalog_classification_propagation_job j
                      join catalog_dataset d on d.id=j.target_dataset_id
                     where j.status in ('BLOCKED','FAILED','RETRY')
                    union all
                    select 'CONSUMER_RECOMPUTE', status, consumer_type || ':' || consumer_key,
                           last_error, coalesce(last_modified_date, created_date),
                           null, null, null, null
                      from catalog_classification_consumer_job
                     where status in ('BLOCKED','FAILED','RETRY','PENDING')
                    union all
                    select 'CACHE_INVALIDATION', status, aggregate_key, last_error,
                           coalesce(last_modified_date, created_date),
                           null, null, null, null
                      from catalog_classification_invalidation_outbox
                     where status in ('FAILED','RETRY','PENDING')
                    union all
                    select 'SEMANTIC_DELIVERY', sync_status, catalog_asset_key,
                           last_sync_error, updated_at,
                           null, null, null, model_spec_id
                      from modeling_catalog_model_serving_projection
                     where sync_status='SYNC_FAILED' and next_sync_at is null
              ) issues
             order by occurred_at desc nulls last
             limit ?
            """,
            (rs, rowNum) -> new GovernanceIssueView(
                rs.getString("issue_type"),
                rs.getString("issue_status"),
                redact(rs.getString("subject_ref")),
                rs.getString("error_message"),
                instant(rs, "occurred_at"),
                rs.getString("responsible_owner"),
                rs.getString("responsible_dept"),
                repairRoute(
                    rs.getString("issue_type"),
                    rs.getObject("dataset_id", UUID.class),
                    rs.getObject("model_spec_id", UUID.class)
                )
            ),
            safeLimit
        );
    }

    public List<PendingLifecycleRequestView> pendingLifecycleRequests(String ownerDept, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        String normalizedDept = trim(ownerDept);
        return jdbcTemplate.query(
            """
            select id,
                   dataset_id,
                   dataset_name,
                   owner_dept,
                   request_type,
                   status,
                   previous_lifecycle_status,
                   requested_lifecycle_status,
                   notes,
                   created_by,
                   created_date,
                   source_kind,
                   task_id,
                   target_table,
                   effective_level
              from (
                    select r.id,
                           r.dataset_id,
                           coalesce(d.name, cast(r.dataset_id as varchar)) as dataset_name,
                           coalesce(r.owner_dept, d.owner_dept) as owner_dept,
                           r.request_type,
                           r.status,
                           r.previous_lifecycle_status,
                           r.requested_lifecycle_status,
                           r.notes,
                           r.created_by,
                           r.created_date,
                           'LEGACY_REQUEST' as source_kind,
                           cast(null as bigint) as task_id,
                           cast(null as varchar) as target_table,
                           cast(null as varchar) as effective_level
                      from catalog_lifecycle_request r
                      left join catalog_dataset d on d.id = r.dataset_id
                     where upper(coalesce(r.status, '')) = 'PENDING'
                       and (?::varchar is null or coalesce(r.owner_dept, d.owner_dept) = ?)
                    union all
                    select a.id,
                           a.dataset_id,
                           coalesce(d.name, cast(a.dataset_id as varchar)) as dataset_name,
                           coalesce(a.requester_dept, d.owner_dept) as owner_dept,
                           a.action_type as request_type,
                           a.status,
                           coalesce(
                               d.lifecycle_status,
                               case when a.action_type = 'RESTORE' then 'TRASHED' else 'IN_USE' end
                           ) as previous_lifecycle_status,
                           case a.action_type
                               when 'CREATE' then 'CREATED'
                               when 'STORE' then 'STORED'
                               when 'ARCHIVE' then 'ARCHIVED'
                               when 'TRASH' then 'TRASHED'
                               when 'RESTORE' then 'IN_USE'
                               when 'PERMANENT_DESTROY' then 'DESTROYED'
                               else a.stage
                           end as requested_lifecycle_status,
                           a.reason as notes,
                           a.requester as created_by,
                           a.created_date,
                           'CONTROL_ACTION' as source_kind,
                           cast(null as bigint) as task_id,
                           cast(null as varchar) as target_table,
                           a.effective_level
                      from catalog_lifecycle_control_action a
                      left join catalog_dataset d on d.id = a.dataset_id
                     where upper(coalesce(a.status, '')) in ('PENDING', 'SECOND_APPROVAL_PENDING')
                       and (a.expires_at is null or a.expires_at > current_timestamp)
                       and (?::varchar is null or coalesce(a.requester_dept, d.owner_dept) = ?)
                    union all
                    select s.id,
                           cast(null as uuid) as dataset_id,
                           coalesce(nullif(s.task_name, ''), '接入任务 #' || cast(s.task_id as varchar))
                               || ' · ' || s.target_table_key as dataset_name,
                           s.owner_dept,
                           'INGESTION_STORAGE' as request_type,
                           s.status,
                           'UNAPPROVED' as previous_lifecycle_status,
                           'STORAGE_APPROVED' as requested_lifecycle_status,
                           s.reason as notes,
                           s.requester as created_by,
                           s.created_date,
                           'INGESTION_STORAGE' as source_kind,
                           s.task_id,
                           s.target_table_key as target_table,
                           cast(null as varchar) as effective_level
                      from ingestion_storage_approval_request s
                     where upper(coalesce(s.status, '')) = 'PENDING'
                       and (?::varchar is null or s.owner_dept = ?)
              ) pending_all
             order by created_date desc nulls last
             limit ?
            """,
            (rs, rowNum) -> {
                Object rawTaskId = rs.getObject("task_id");
                Long taskId = rawTaskId instanceof Number num ? num.longValue() : null;
                return new PendingLifecycleRequestView(
                    rs.getObject("id", UUID.class),
                    rs.getObject("dataset_id", UUID.class),
                    rs.getString("dataset_name"),
                    rs.getString("owner_dept"),
                    rs.getString("request_type"),
                    rs.getString("status"),
                    rs.getString("previous_lifecycle_status"),
                    rs.getString("requested_lifecycle_status"),
                    rs.getString("notes"),
                    rs.getString("created_by"),
                    instant(rs, "created_date"),
                    rs.getString("source_kind"),
                    taskId,
                    rs.getString("target_table"),
                    rs.getString("effective_level")
                );
            },
            normalizedDept,
            normalizedDept,
            normalizedDept,
            normalizedDept,
            normalizedDept,
            normalizedDept,
            safeLimit
        );
    }

    private ClassificationFactView toFact(
        CatalogClassificationSnapshot snapshot,
        List<CatalogClassificationEvent> events
    ) {
        List<ClassificationEventView> eventViews = events
            .stream()
            .limit(20)
            .map(event -> new ClassificationEventView(
                event.getEventType(),
                event.getPreviousLevel(),
                event.getCandidateLevel(),
                event.getResultingLevel(),
                event.getTriggerType(),
                redact(event.getTriggerRef()),
                event.getOccurredAt(),
                event.getSnapshotVersion()
            ))
            .toList();
        CatalogClassificationEvent highest = events
            .stream()
            .filter(event -> Objects.equals(snapshot.getEffectiveLevel(), event.getResultingLevel()))
            .findFirst()
            .orElse(null);
        return new ClassificationFactView(
            snapshot.getSubjectType(),
            snapshot.getSubjectKey(),
            true,
            snapshot.getDeclaredLevel(),
            snapshot.getDetectedLevel(),
            snapshot.getManualFloor(),
            snapshot.getEffectiveLevel(),
            snapshot.getOriginType(),
            redact(snapshot.getOriginRef()),
            highest == null ? snapshot.getOriginType() : highest.getTriggerType(),
            highest == null ? redact(snapshot.getOriginRef()) : redact(highest.getTriggerRef()),
            snapshot.getPropagationStatus(),
            snapshot.getRecordVersion() == null ? 0L : snapshot.getRecordVersion(),
            snapshot.getId(),
            snapshot.getSealedAt(),
            eventViews
        );
    }

    private static String normalizeSubjectType(String subjectType) {
        return StringUtils.hasText(subjectType) ? subjectType.trim().toUpperCase(Locale.ROOT) : "ASSET";
    }

    private static String required(String value, String field) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value.trim();
    }

    private static String trim(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var timestamp = rs.getTimestamp(column);
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static String redact(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.trim().getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder("ref:");
            for (int i = 0; i < 6; i++) {
                out.append(String.format("%02x", hash[i]));
            }
            return out.toString();
        } catch (Exception exception) {
            return "ref:redacted";
        }
    }

    private static String repairRoute(String issueType, UUID datasetId, UUID modelSpecId) {
        if ("LINEAGE_PROPAGATION".equals(issueType) && datasetId != null) {
            return "/catalog/datasets/" + datasetId + "?tab=lineage-impact";
        }
        if ("SEMANTIC_DELIVERY".equals(issueType) && modelSpecId != null) {
            return "/modeling/models/" + modelSpecId + "?activeStage=logical&tab=design";
        }
        return "/catalog/assets?view=table";
    }

    public record SubjectRequest(String subjectType, String subjectKey) {}

    public record ClassificationEventView(
        String eventType,
        String previousLevel,
        String candidateLevel,
        String resultingLevel,
        String triggerType,
        String triggerRef,
        Instant occurredAt,
        long snapshotVersion
    ) {}

    public record ClassificationFactView(
        String subjectType,
        String subjectKey,
        boolean sealed,
        String declaredLevel,
        String detectedLevel,
        String manualFloor,
        String effectiveLevel,
        String originType,
        String originRef,
        String highestSourceType,
        String highestSourceRef,
        String propagationStatus,
        long snapshotVersion,
        UUID snapshotId,
        Instant sealedAt,
        List<ClassificationEventView> events
    ) {
        static ClassificationFactView missing(String subjectType, String subjectKey) {
            return new ClassificationFactView(
                subjectType,
                subjectKey,
                false,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                "UNSEALED",
                0L,
                null,
                null,
                List.of()
            );
        }
    }

    public record AssetWorkspace(
        ClassificationFactView classification,
        LifecycleView lifecycle,
        List<ActionView> actions,
        ImpactExplanation classificationImpact
    ) {}

    public record LifecycleMetricRow(
        String lifecycleBucket,
        String effectiveLevel,
        long assetCount,
        Long knownBytes,
        Long knownRows,
        long unknownVolumeCount
    ) {}

    public record LifecycleTrendRow(
        Instant day,
        String stage,
        String status,
        String effectiveLevel,
        long eventCount,
        Long knownBytes,
        Long knownRows,
        long unknownVolumeCount
    ) {}

    public record LifecycleMetrics(
        List<LifecycleMetricRow> current,
        List<LifecycleTrendRow> trends,
        int days,
        String ownerDept,
        String classification
    ) {}

    public record GovernanceIssueView(
        String issueType,
        String status,
        String redactedSubjectRef,
        String errorMessage,
        Instant occurredAt,
        String responsibleOwner,
        String responsibleDept,
        String repairRoute
    ) {}

    public record PendingLifecycleRequestView(
        UUID id,
        UUID datasetId,
        String datasetName,
        String ownerDept,
        String requestType,
        String status,
        String previousLifecycleStatus,
        String requestedLifecycleStatus,
        String notes,
        String createdBy,
        Instant createdAt,
        String sourceKind,
        Long taskId,
        String targetTable,
        String effectiveLevel
    ) {
        public PendingLifecycleRequestView(
            UUID id,
            UUID datasetId,
            String datasetName,
            String ownerDept,
            String requestType,
            String status,
            String previousLifecycleStatus,
            String requestedLifecycleStatus,
            String notes,
            String createdBy,
            Instant createdAt
        ) {
            this(
                id,
                datasetId,
                datasetName,
                ownerDept,
                requestType,
                status,
                previousLifecycleStatus,
                requestedLifecycleStatus,
                notes,
                createdBy,
                createdAt,
                "LEGACY_REQUEST",
                null,
                null,
                null
            );
        }
    }
}
