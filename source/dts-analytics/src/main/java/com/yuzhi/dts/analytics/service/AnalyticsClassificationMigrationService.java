package com.yuzhi.dts.analytics.service;

import com.yuzhi.dts.analytics.repository.AnalyticsCardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsDashboardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsMetricRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class AnalyticsClassificationMigrationService {
    private static final Logger LOG = LoggerFactory.getLogger(AnalyticsClassificationMigrationService.class);
    // Advance past unclassified/broken screens too, so they cannot permanently occupy the first batch.
    private long legacyFloorCursor;

    /** Item decision of a screen that kept its 06patch level (sources unclassified). */
    public static final String LEGACY_FLOOR_DECISION = "LEGACY_FLOOR";

    private final JdbcTemplate jdbcTemplate;
    private final AnalyticsCardRepository cardRepository;
    private final AnalyticsMetricRepository metricRepository;
    private final AnalyticsScreenRepository screenRepository;
    private final AnalyticsDashboardRepository dashboardRepository;
    private final AnalyticsConsumerClassificationService classificationService;

    public AnalyticsClassificationMigrationService(
        JdbcTemplate jdbcTemplate,
        AnalyticsCardRepository cardRepository,
        AnalyticsMetricRepository metricRepository,
        AnalyticsScreenRepository screenRepository,
        AnalyticsDashboardRepository dashboardRepository,
        AnalyticsConsumerClassificationService classificationService
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.cardRepository = cardRepository;
        this.metricRepository = metricRepository;
        this.screenRepository = screenRepository;
        this.dashboardRepository = dashboardRepository;
        this.classificationService = classificationService;
    }

    @Transactional
    public RunView dryRun(String idempotencyKey, int requestedBatchSize, String actor) {
        String key = required(idempotencyKey, "idempotencyKey");
        RunView existing = findByKey(key);
        if (existing != null) {
            return existing;
        }
        int batchSize = Math.max(1, Math.min(requestedBatchSize <= 0 ? 200 : requestedBatchSize, 1000));
        UUID runId = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbcTemplate.update(
            """
            insert into analytics_classification_migration_run (
                id, idempotency_key, status, batch_size, requested_by, started_at
            ) values (?, ?, 'DRY_RUN_RUNNING', ?, ?, ?)
            """,
            runId,
            key,
            batchSize,
            actor,
            now
        );
        List<ItemSeed> seeds = new ArrayList<>();
        cardRepository.findAll().forEach(card ->
            seeds.add(new ItemSeed("CARD", card.getId(), null, "DERIVE"))
        );
        metricRepository.findAll().forEach(metric ->
            seeds.add(
                new ItemSeed(
                    "METRIC",
                    metric.getId(),
                    null,
                    metric.getBaseTableId() == null ? "BLOCKED_MISSING_SOURCE" : "DERIVE"
                )
            )
        );
        screenRepository.findAll().stream().filter(screen -> !screen.isArchived()).forEach(screen ->
            seeds.add(
                new ItemSeed(
                    "SCREEN",
                    screen.getId(),
                    screen.getClassification(),
                    StringUtils.hasText(screen.getClassification()) ? "DERIVE" : "BLOCKED_MISSING_FLOOR"
                )
            )
        );
        dashboardRepository.findAll().forEach(dashboard ->
            seeds.add(new ItemSeed("DASHBOARD", dashboard.getId(), null, "DERIVE"))
        );
        long sequence = 0;
        for (ItemSeed seed : seeds) {
            jdbcTemplate.update(
                """
                insert into analytics_classification_migration_item (
                    id, run_id, sequence_no, entity_type, entity_id,
                    legacy_level, decision, status
                ) values (?, ?, ?, ?, ?, ?, ?, 'PENDING')
                """,
                UUID.randomUUID(),
                runId,
                sequence++,
                seed.entityType(),
                seed.entityId(),
                seed.legacyLevel(),
                seed.decision()
            );
        }
        jdbcTemplate.update(
            """
            update analytics_classification_migration_run
               set status='DRY_RUN_COMPLETE', total_items=?, completed_at=?
             where id=?
            """,
            seeds.size(),
            Timestamp.from(Instant.now()),
            runId
        );
        return get(runId);
    }

    public synchronized RunView applyBatch(UUID runId, int requestedBatchSize, String actor) {
        RunView run = get(runId);
        if ("PAUSED".equals(run.status())) {
            throw new IllegalStateException("Analytics classification migration is paused");
        }
        if (!List.of("DRY_RUN_COMPLETE", "APPLY_RUNNING", "FAILED").contains(run.status())) {
            throw new IllegalStateException("Analytics classification migration cannot apply from " + run.status());
        }
        int batchSize = Math.max(1, Math.min(requestedBatchSize <= 0 ? run.batchSize() : requestedBatchSize, 1000));
        jdbcTemplate.update(
            "update analytics_classification_migration_run set status='APPLY_RUNNING', completed_at=null where id=?",
            runId
        );
        List<ItemView> items = listPending(runId, batchSize, run.cursorPosition());
        long cursor = run.cursorPosition();
        for (ItemView item : items) {
            try {
                applyItem(item);
            } catch (RuntimeException failure) {
                jdbcTemplate.update(
                    """
                    update analytics_classification_migration_item
                       set status='FAILED', error_message=?
                     where id=?
                    """,
                    truncate(describe(failure)),
                    item.id()
                );
            }
            // Persist the last attempt, including a wrap, so FAILED items beyond a bad first batch get a turn.
            cursor = item.sequenceNo() + 1;
        }
        jdbcTemplate.update(
            """
            update analytics_classification_migration_run r
               set cursor_position=?,
                   applied_items=(select count(*) from analytics_classification_migration_item i where i.run_id=r.id and i.status='APPLIED'),
                   failed_items=(select count(*) from analytics_classification_migration_item i where i.run_id=r.id and i.status='FAILED'),
                   last_error=(select max(i.error_message) from analytics_classification_migration_item i where i.run_id=r.id and i.status='FAILED')
             where id=?
            """,
            cursor,
            runId
        );
        Long pending = jdbcTemplate.queryForObject(
            "select count(*) from analytics_classification_migration_item where run_id=? and status='PENDING'",
            Long.class,
            runId
        );
        if (pending != null && pending == 0) {
            Long failed = jdbcTemplate.queryForObject(
                "select count(*) from analytics_classification_migration_item where run_id=? and status='FAILED'",
                Long.class,
                runId
            );
            jdbcTemplate.update(
                "update analytics_classification_migration_run set status=?, completed_at=? where id=?",
                failed != null && failed > 0 ? "FAILED" : "APPLY_COMPLETE",
                Timestamp.from(Instant.now()),
                runId
            );
        }
        return get(runId);
    }

    @Transactional
    public RunView pause(UUID runId) {
        jdbcTemplate.update(
            "update analytics_classification_migration_run set status='PAUSED', paused_at=? where id=? and status='APPLY_RUNNING'",
            Timestamp.from(Instant.now()),
            runId
        );
        return get(runId);
    }

    @Transactional
    public RunView resume(UUID runId) {
        jdbcTemplate.update(
            "update analytics_classification_migration_run set status='APPLY_RUNNING', paused_at=null where id=? and status='PAUSED'",
            runId
        );
        return get(runId);
    }

    @Transactional(readOnly = true)
    public RunView get(UUID runId) {
        return jdbcTemplate
            .query(
                """
                select id, idempotency_key, status, batch_size, cursor_position,
                       total_items, applied_items, failed_items, requested_by,
                       started_at, completed_at, paused_at, last_error
                  from analytics_classification_migration_run where id=?
                """,
                (rs, rowNum) -> runView(rs),
                runId
            )
            .stream()
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Analytics migration run does not exist"));
    }

    @Transactional(readOnly = true)
    public List<ItemView> items(UUID runId, int limit) {
        return jdbcTemplate.query(
            """
            select id, sequence_no, entity_type, entity_id, legacy_level, decision,
                   status, snapshot_id, snapshot_version, effective_level,
                   error_message, applied_at
              from analytics_classification_migration_item
             where run_id=? order by sequence_no limit ?
            """,
            (rs, rowNum) -> itemView(rs),
            runId,
            Math.max(1, Math.min(limit, 1000))
        );
    }

    /**
     * Raise screens that kept their 06patch level once their sources are classified; at most limit
     * screens a call. Returns how many were recomputed from their sources.
     */
    public synchronized int recomputeLegacyFloorScreens(int limit) {
        List<Long> ids = legacyFloorScreenIds(limit);
        if (ids.isEmpty() && legacyFloorCursor != 0) {
            legacyFloorCursor = 0;
            ids = legacyFloorScreenIds(limit);
        }
        int raised = 0;
        for (Long id : ids) {
            try {
                var screen = screenRepository.findById(id).orElse(null);
                if (screen != null && classificationService.recomputeLegacyFloorScreen(screen)) {
                    raised++;
                }
            } catch (RuntimeException failure) {
                LOG.warn("event=legacy_floor_screen_recompute_retry screenId={} failureType={}",
                    id, failure.getClass().getSimpleName());
            } finally {
                legacyFloorCursor = id;
            }
        }
        return raised;
    }

    private List<Long> legacyFloorScreenIds(int limit) {
        return jdbcTemplate.queryForList(
            """
            select id from analytics_screen
             where not archived and classification_evidence_json like ? and id > ?
             order by id limit ?
            """,
            Long.class,
            "%\"" + AnalyticsConsumerClassificationService.LEGACY_FLOOR + "\":true%",
            legacyFloorCursor,
            Math.max(1, Math.min(limit, 1000))
        );
    }

    private void applyItem(ItemView item) {
        if (item.decision().startsWith("BLOCKED_")) {
            jdbcTemplate.update(
                "update analytics_classification_migration_item set status='SKIPPED' where id=?",
                item.id()
            );
            return;
        }
        var screen = "SCREEN".equals(item.entityType())
            ? screenRepository.findById(item.entityId()).orElseThrow(() -> new IllegalArgumentException("Screen not found"))
            : null;
        if (screen != null && screen.isArchived()) {
            jdbcTemplate.update(
                "update analytics_classification_migration_item set status='SKIPPED', decision='SKIPPED_ARCHIVED', error_message=null where id=?",
                item.id()
            );
            return;
        }
        String decision = item.decision();
        AnalyticsClassificationClient.ClassificationResult result = switch (item.entityType()) {
            case "CARD" -> classificationService.deriveCard(
                cardRepository.findById(item.entityId()).orElseThrow(() -> new IllegalArgumentException("Card not found"))
            );
            case "METRIC" -> classificationService.deriveMetric(
                metricRepository.findById(item.entityId()).orElseThrow(() -> new IllegalArgumentException("Metric not found"))
            );
            case "SCREEN" -> {
                if (!StringUtils.hasText(screen.getManualClassificationFloor())) {
                    screen.setManualClassificationFloor(item.legacyLevel());
                }
                var derivation = classificationService.deriveLegacyScreen(screen);
                if (derivation.legacyFloor()) {
                    decision = LEGACY_FLOOR_DECISION;
                }
                yield derivation.result();
            }
            case "DASHBOARD" -> {
                dashboardRepository
                    .findById(item.entityId())
                    .orElseThrow(() -> new IllegalArgumentException("Dashboard not found"));
                yield classificationService.deriveDashboard(item.entityId());
            }
            default -> throw new IllegalArgumentException("Unsupported analytics migration entity " + item.entityType());
        };
        jdbcTemplate.update(
            """
            update analytics_classification_migration_item
               set status='APPLIED', decision=?, snapshot_id=?, snapshot_version=?,
                   effective_level=?, error_message=null, applied_at=?
             where id=?
            """,
            decision,
            result.snapshotId(),
            result.snapshotVersion(),
            result.effectiveLevel(),
            Timestamp.from(Instant.now()),
            item.id()
        );
    }

    private List<ItemView> listPending(UUID runId, int limit, long cursor) {
        return jdbcTemplate.query(
            """
            select id, sequence_no, entity_type, entity_id, legacy_level, decision,
                   status, snapshot_id, snapshot_version, effective_level,
                   error_message, applied_at
              from analytics_classification_migration_item
             where run_id=? and status in ('PENDING','FAILED')
             order by case when status='PENDING' then 0 else 1 end,
                      case when sequence_no >= ? then 0 else 1 end, sequence_no limit ?
            """,
            (rs, rowNum) -> itemView(rs),
            runId,
            cursor,
            limit
        );
    }

    private RunView findByKey(String key) {
        return jdbcTemplate
            .query(
                """
                select id, idempotency_key, status, batch_size, cursor_position,
                       total_items, applied_items, failed_items, requested_by,
                       started_at, completed_at, paused_at, last_error
                  from analytics_classification_migration_run where idempotency_key=?
                """,
                (rs, rowNum) -> runView(rs),
                key
            )
            .stream()
            .findFirst()
            .orElse(null);
    }

    private RunView runView(ResultSet rs) throws SQLException {
        return new RunView(
            rs.getObject("id", UUID.class),
            rs.getString("idempotency_key"),
            rs.getString("status"),
            rs.getInt("batch_size"),
            rs.getLong("cursor_position"),
            rs.getLong("total_items"),
            rs.getLong("applied_items"),
            rs.getLong("failed_items"),
            rs.getString("requested_by"),
            instant(rs, "started_at"),
            instant(rs, "completed_at"),
            instant(rs, "paused_at"),
            rs.getString("last_error")
        );
    }

    private ItemView itemView(ResultSet rs) throws SQLException {
        return new ItemView(
            rs.getObject("id", UUID.class),
            rs.getLong("sequence_no"),
            rs.getString("entity_type"),
            rs.getLong("entity_id"),
            rs.getString("legacy_level"),
            rs.getString("decision"),
            rs.getString("status"),
            rs.getString("snapshot_id"),
            nullableLong(rs, "snapshot_version"),
            rs.getString("effective_level"),
            rs.getString("error_message"),
            instant(rs, "applied_at")
        );
    }

    private static String required(String value, String field) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value.trim();
    }

    private static String describe(RuntimeException failure) {
        if (failure instanceof AnalyticsClassificationClient.ClassificationContractException contract) {
            return contract.describe();
        }
        return failure.getMessage();
    }

    private static String truncate(String value) {
        String effective = StringUtils.hasText(value) ? value : "unknown analytics classification migration failure";
        return effective.substring(0, Math.min(effective.length(), 2048));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private record ItemSeed(String entityType, Long entityId, String legacyLevel, String decision) {}

    public record RunView(
        UUID id,
        String idempotencyKey,
        String status,
        int batchSize,
        long cursorPosition,
        long totalItems,
        long appliedItems,
        long failedItems,
        String requestedBy,
        Instant startedAt,
        Instant completedAt,
        Instant pausedAt,
        String lastError
    ) {}

    public record ItemView(
        UUID id,
        long sequenceNo,
        String entityType,
        long entityId,
        String legacyLevel,
        String decision,
        String status,
        String snapshotId,
        Long snapshotVersion,
        String effectiveLevel,
        String errorMessage,
        Instant appliedAt
    ) {}
}
