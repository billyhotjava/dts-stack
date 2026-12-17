package com.yuzhi.dts.ingestion.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.security.DepartmentVisibilitySupport;
import com.yuzhi.dts.ingestion.service.etl.IngestionTargetResolver;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/** Short metadata reservations; no database transaction or executor thread waits for a free slot. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class IngestionResourceAdmission {
    private static final int DEFAULT_TARGET_WAIT_MAX_SECONDS = 3600;

    private final EntityManager entityManager;
    private final IngestionExecutionRepository executions;
    private final ObjectMapper mapper;
    private final MeterRegistry metrics;
    private final IngestionTargetResolver targetResolver;
    private final int maxActive;
    private final int maxQueued;
    private final int maxWaitSeconds;
    private final int targetWaitMaxSeconds;
    private final AtomicLong activeGauge = new AtomicLong();
    private final AtomicLong queuedGauge = new AtomicLong();

    public IngestionResourceAdmission(
        EntityManager entityManager,
        IngestionExecutionRepository executions,
        ObjectMapper mapper,
        MeterRegistry metrics,
        int maxActive,
        int maxQueued,
        int maxWaitSeconds
    ) {
        this(entityManager, executions, mapper, metrics, maxActive, maxQueued, maxWaitSeconds, DEFAULT_TARGET_WAIT_MAX_SECONDS, new IngestionTargetResolver());
    }

    @Autowired
    public IngestionResourceAdmission(
        EntityManager entityManager,
        IngestionExecutionRepository executions,
        ObjectMapper mapper,
        MeterRegistry metrics,
        @Value("${dts.ingestion.admission.max-active:8}") int maxActive,
        @Value("${dts.ingestion.admission.max-queued:200}") int maxQueued,
        @Value("${dts.ingestion.admission.max-wait-seconds:30}") int maxWaitSeconds,
        @Value("${dts.ingestion.admission.target-wait-max-seconds:3600}") int targetWaitMaxSeconds,
        IngestionTargetResolver targetResolver
    ) {
        if (maxActive < 1 || maxActive > 1024 || maxQueued < 1 || maxQueued > 10000
            || maxWaitSeconds < 1 || maxWaitSeconds > 86400
            || targetWaitMaxSeconds < 1 || targetWaitMaxSeconds > 86400) {
            throw new IllegalArgumentException("INGESTION_RESOURCE_BUDGET_INVALID");
        }
        this.entityManager = entityManager;
        this.executions = executions;
        this.mapper = mapper;
        this.metrics = metrics;
        this.targetResolver = targetResolver == null ? new IngestionTargetResolver() : targetResolver;
        this.maxActive = maxActive;
        this.maxQueued = maxQueued;
        this.maxWaitSeconds = maxWaitSeconds;
        this.targetWaitMaxSeconds = Math.max(maxWaitSeconds, targetWaitMaxSeconds);
        metrics.gauge("dts.ingestion.resource.active", activeGauge);
        metrics.gauge("dts.ingestion.resource.queued", queuedGauge);
    }

    public boolean submit(IngestionExecution execution, IngestionTask task) {
        ObjectNode snapshot = spec(task, execution.getId()).json(mapper).put("version", 2).put("reserved", false);
        freezeWindow(snapshot, task.getSyncConfig());
        if ("BACKFILL_RANGE".equalsIgnoreCase(execution.getTriggerMode())) snapshot.put("exclusive", true);
        execution.setAdmissionSnapshot(snapshot);
        executions.saveAndFlush(execution);
        boolean scheduled = "SCHEDULED".equalsIgnoreCase(execution.getTriggerMode());
        boolean queuedPolicy = "QUEUE".equalsIgnoreCase(task.getSyncConfig() == null ? ""
            : task.getSyncConfig().path("governance").path("rejectPolicy").asText());
        ReservationResult result = reserveDetailed(execution);
        if (result.admitted()) return true;
        // A confirmed RES batch shares one physical table. Persist waiting executions for the existing dispatcher.
        boolean resBatch = task.getSourceConfig() != null && "res".equals(task.getSourceConfig().path("_fileType").asText())
            && task.getSourceConfig().path("_resCase").hasNonNull("batchId");
        boolean shouldQueue = resBatch || queuedPolicy || (scheduled && result.sharedTargetConflict());
        if (!shouldQueue) {
            metrics.counter("dts.ingestion.admission", "outcome", "rejected").increment();
            throw new IllegalStateException(result.reason());
        }
        applyWaitMetadata(execution, result, Instant.now());
        executions.saveAndFlush(execution);
        metrics.counter("dts.ingestion.admission", "outcome", "queued").increment();
        return false;
    }

    /** Old DAGs are already running when observed; conservatively count them as occupied resources. */
    public void observe(IngestionExecution execution, IngestionTask task) {
        execution.setAdmissionSnapshot(spec(task, execution.getId()).json(mapper).put("version", 2)
            .put("reserved", true).put("observed", false).put("legacyScheduled", true));
        metrics.counter("dts.ingestion.admission", "outcome", "legacy_observed").increment();
    }

    public boolean dispatch(IngestionExecution execution) {
        if (!"preparing".equalsIgnoreCase(execution.getStatus()) || execution.getPreparationClaimId() != null) return false;
        Instant now = Instant.now();
        JsonNode snapshot = execution.getAdmissionSnapshot();
        boolean waitingOnTarget = snapshot != null && snapshot.hasNonNull("waitingForTarget");

        // Orphan preparing records or post-target-wait records expire under maxWaitSeconds from short timeout base.
        if (!waitingOnTarget && resolveShortTimeoutBase(execution, snapshot).plusSeconds(maxWaitSeconds).isBefore(now)) {
            expireExecution(execution, "GOVERNANCE_QUEUE_TIMEOUT：资源等待超过配置时限，本次执行未启动");
            return false;
        }

        // Queue items explicitly waiting on a same-table predecessor use the dedicated targetWaitMaxSeconds budget.
        if (waitingOnTarget && execution.getCreatedAt().plusSeconds(targetWaitMaxSeconds).isBefore(now)) {
            expireExecutionForTargetTimeout(execution, snapshot);
            return false;
        }

        ReservationResult result = reserveDetailed(execution);
        if (result.admitted()) {
            execution.setErrorMessage(null);
            ObjectNode mutable = (ObjectNode) execution.getAdmissionSnapshot();
            clearAllWaitMetadata(mutable);
            mutable.put("dispatchedAt", now.toString());
            return true;
        }

        if (result.sharedTargetConflict() && result.blocker() != null) {
            // Still blocked by a healthy active predecessor on the same physical table -> stay under targetWaitMaxSeconds.
            if (execution.getCreatedAt().plusSeconds(targetWaitMaxSeconds).isBefore(now)) {
                expireExecutionForTargetTimeout(execution, result);
                return false;
            }
            applyWaitMetadata(execution, result, now);
            return false;
        }

        // Predecessor finished (or never existed); fall back to the short resource timeout anchored at target wait end.
        Instant shortWindowBase = resolveShortTimeoutBase(execution, snapshot);
        if (shortWindowBase.plusSeconds(maxWaitSeconds).isBefore(now)) {
            expireExecution(execution, "GOVERNANCE_QUEUE_TIMEOUT：资源等待超过配置时限，本次执行未启动");
            return false;
        }
        if (snapshot instanceof ObjectNode mutable) {
            clearTargetWaitOnly(mutable, now);
        }
        execution.setErrorMessage(result.reason() + "；正在等待可用资源");
        return false;
    }

    private Instant resolveShortTimeoutBase(IngestionExecution execution, JsonNode snapshot) {
        Instant base = execution.getCreatedAt();
        if (snapshot != null) {
            for (String field : List.of("lastBlockedAt", "targetWaitEndedAt", "dispatchedAt")) {
                if (snapshot.hasNonNull(field)) {
                    try {
                        Instant candidate = Instant.parse(snapshot.path(field).asText());
                        if (candidate.isAfter(base)) {
                            base = candidate;
                        }
                    } catch (Exception ignored) {
                        // Keep existing base when timestamp cannot be parsed.
                    }
                }
            }
        }
        return base;
    }

    private void expireExecution(IngestionExecution execution, String errorMessage) {
        if (execution.getAdmissionSnapshot() instanceof ObjectNode mutable) {
            clearTargetWaitOnly(mutable, null);
        }
        execution.setStatus("failed");
        execution.setEndTime(Instant.now());
        execution.setErrorMessage(errorMessage);
        execution.setFailureCategory("GOVERNANCE_QUEUE_TIMEOUT");
        execution.setFailureAdvice("请检查运行任务和资源额度后重新提交");
        if (execution.getTask() != null && execution.getTask().getId() != null
            && !executions.existsLaterAttempt(execution.getTask().getId(), execution.getId())) {
            execution.getTask().setLastExecutionStatus("failed");
        }
        metrics.counter("dts.ingestion.admission", "outcome", "expired").increment();
    }

    private void expireExecutionForTargetTimeout(IngestionExecution execution, JsonNode snapshot) {
        String target = snapshot.path("waitingForTarget").asText("目标表");
        Long blockerTaskId = snapshot.hasNonNull("waitingForTaskId") ? snapshot.path("waitingForTaskId").asLong() : null;
        String blockerTaskName = snapshot.path("waitingForTaskName").asText(null);
        String blockerDept = snapshot.path("waitingForOwnerDept").asText(null);
        Long blockerExecId = snapshot.hasNonNull("waitingForExecutionId") ? snapshot.path("waitingForExecutionId").asLong() : null;
        recordTargetTimeoutAndExpire(execution, target, blockerTaskId, blockerTaskName, blockerDept, blockerExecId);
    }

    private void expireExecutionForTargetTimeout(IngestionExecution execution, ReservationResult result) {
        Spec blocker = result.blocker();
        String target = result.conflictTarget() == null ? "目标表" : result.conflictTarget();
        recordTargetTimeoutAndExpire(
            execution,
            target,
            blocker == null ? null : blocker.taskId(),
            blocker == null ? null : blocker.taskName(),
            blocker == null ? null : blocker.ownerDept(),
            blocker == null ? null : blocker.executionId()
        );
    }

    private void recordTargetTimeoutAndExpire(
        IngestionExecution execution,
        String target,
        Long blockerTaskId,
        String blockerTaskName,
        String blockerDept,
        Long blockerExecId
    ) {
        Long selfTaskId = resolveExecutionTaskId(execution);
        String neutralMsg = DepartmentVisibilitySupport.formatNeutralTargetWaitTimeout(
            target, selfTaskId, blockerTaskId, blockerExecId
        );
        expireExecution(execution, neutralMsg);
        if (execution.getAdmissionSnapshot() instanceof ObjectNode mutable) {
            mutable.put("timeoutTarget", target == null ? "目标表" : target);
            if (blockerTaskId != null) mutable.put("timeoutBlockerTaskId", blockerTaskId);
            if (StringUtils.hasText(blockerTaskName)) mutable.put("timeoutBlockerTaskName", blockerTaskName);
            if (StringUtils.hasText(blockerDept)) mutable.put("timeoutBlockerOwnerDept", blockerDept);
            if (blockerExecId != null) mutable.put("timeoutBlockerExecutionId", blockerExecId);
            mutable.put(DepartmentVisibilitySupport.SNAPSHOT_ERROR_KIND, DepartmentVisibilitySupport.KIND_TIMEOUT_TARGET);
        }
    }

    private void applyWaitMetadata(IngestionExecution execution, ReservationResult result, Instant now) {
        Long selfTaskId = resolveExecutionTaskId(execution);
        if (execution.getAdmissionSnapshot() instanceof ObjectNode snapshot) {
            if (result.sharedTargetConflict() && result.blocker() != null) {
                snapshot.put("waitingForTarget", result.conflictTarget() == null ? "" : result.conflictTarget());
                snapshot.put("waitingForTaskId", result.blocker().taskId());
                if (StringUtils.hasText(result.blocker().taskName())) {
                    snapshot.put("waitingForTaskName", result.blocker().taskName());
                } else {
                    snapshot.remove("waitingForTaskName");
                }
                if (StringUtils.hasText(result.blocker().ownerDept())) {
                    snapshot.put("waitingForOwnerDept", result.blocker().ownerDept());
                } else {
                    snapshot.remove("waitingForOwnerDept");
                }
                if (result.blocker().executionId() != null) {
                    snapshot.put("waitingForExecutionId", result.blocker().executionId());
                } else {
                    snapshot.remove("waitingForExecutionId");
                }
                snapshot.remove("targetWaitEndedAt");
                snapshot.put("lastBlockedAt", now.toString());
                snapshot.put(DepartmentVisibilitySupport.SNAPSHOT_ERROR_KIND, DepartmentVisibilitySupport.KIND_WAITING_TARGET);
                String neutralConflict = DepartmentVisibilitySupport.formatNeutralActiveTargetConflict(
                    result.conflictTarget(),
                    selfTaskId,
                    result.blocker().taskId(),
                    result.blocker().executionId()
                );
                execution.setErrorMessage(neutralConflict + "；正在排队等待前序执行结束");
                return;
            }
            clearTargetWaitOnly(snapshot, now);
        }
        execution.setErrorMessage(result.reason() + "；正在排队等待前序执行结束");
    }

    private static Long resolveExecutionTaskId(IngestionExecution execution) {
        if (execution.getTask() != null && execution.getTask().getId() != null) {
            return execution.getTask().getId();
        }
        JsonNode snap = execution.getAdmissionSnapshot();
        return snap != null && snap.hasNonNull("taskId") ? snap.path("taskId").asLong() : null;
    }

    private static void clearTargetWaitOnly(ObjectNode snapshot, Instant endedAt) {
        boolean hadTargetWait = snapshot.hasNonNull("waitingForTarget");
        snapshot.remove("waitingForTarget");
        snapshot.remove("waitingForTaskId");
        snapshot.remove("waitingForTaskName");
        snapshot.remove("waitingForOwnerDept");
        snapshot.remove("waitingForExecutionId");
        snapshot.remove(DepartmentVisibilitySupport.SNAPSHOT_ERROR_KIND);
        if (hadTargetWait && endedAt != null) {
            snapshot.put("targetWaitEndedAt", endedAt.toString());
        }
    }

    private static void clearAllWaitMetadata(ObjectNode snapshot) {
        clearTargetWaitOnly(snapshot, null);
        snapshot.remove("lastBlockedAt");
        snapshot.remove("targetWaitEndedAt");
    }

    public void dispatchRejected(IngestionExecution execution) {
        if (!"preparing".equalsIgnoreCase(execution.getStatus()) || execution.getPreparationClaimId() != null) return;
        ObjectNode snapshot = (ObjectNode) execution.getAdmissionSnapshot();
        snapshot.put("reserved", false).remove("dispatchedAt");
        execution.setErrorMessage("PREPARATION_QUEUE_OVERLOADED：准备队列已满，将在等待时限内重新调度");
        metrics.counter("dts.ingestion.admission", "outcome", "dispatch_rejected").increment();
    }

    private ReservationResult reserveDetailed(IngestionExecution execution) {
        JsonNode snapshot = execution.getAdmissionSnapshot();
        if (snapshot.path("reserved").asBoolean() && !snapshot.path("observed").asBoolean()) {
            return ReservationResult.admittedResult();
        }
        // Serializes only the bounded metadata count + reservation update, never an external execution.
        boolean locked = Boolean.TRUE.equals(entityManager.createNativeQuery(
            "select pg_try_advisory_xact_lock(hashtextextended('dts:ingestion:resource-admission',0))").getSingleResult());
        // Without this lock a new request cannot prove bounded queue capacity; do not enqueue it uncounted.
        if (!locked) throw new IllegalStateException("RESOURCE_ADMISSION_BUSY：资源预约正在处理，请稍后重试");
        var rows = executions.findResourceOccupants(PageRequest.of(0, maxActive + maxQueued + 2));
        if (rows.size() > maxActive + maxQueued) throw new IllegalStateException("RESOURCE_QUEUE_CAPACITY：活动执行已超过配置容量");
        Spec requested = Spec.from(snapshot);
        List<Spec> occupied = new ArrayList<>();
        List<Waiting> waiting = new ArrayList<>();
        for (var row : rows) {
            if (row.getId().equals(execution.getId())) continue;
            JsonNode frozen = parse(row.getSnapshot());
            if (frozen == null) {
                JsonNode revision = parse(row.getTaskSnapshot());
                if (revision == null) {
                    return ReservationResult.blockedResult("RESOURCE_LEGACY_RUN_UNRESOLVED：历史运行缺少固定版本，请先完成停止或恢复核验", false, null, null);
                }
                occupied.add(spec(revision, row.getTaskId(), row.getTaskName(), row.getOwnerDept(), row.getId()));
            } else if (frozen.path("reserved").asBoolean()) {
                occupied.add(Spec.from(frozen, row.getTaskName(), row.getOwnerDept(), row.getId()));
            } else if ("preparing".equalsIgnoreCase(row.getStatus())
                || ("running".equalsIgnoreCase(row.getStatus()) && frozen.path("observed").asBoolean())) {
                waiting.add(new Waiting(row.getId(), Spec.from(frozen, row.getTaskName(), row.getOwnerDept(), row.getId()), withinWindow(frozen)));
            }
        }
        activeGauge.set(occupied.size() + (snapshot.path("reserved").asBoolean() ? 1 : 0));
        queuedGauge.set(waiting.size() + (snapshot.path("reserved").asBoolean() ? 0 : 1));
        if (!snapshot.path("reserved").asBoolean() && waiting.size() >= maxQueued) {
            throw new IllegalStateException("RESOURCE_QUEUE_CAPACITY：资源等待队列已满");
        }
        if (!withinWindow(snapshot)) {
            return ReservationResult.blockedResult("EXECUTION_WINDOW_CLOSED：当前不在允许执行窗口内", false, null, null);
        }
        var current = new Waiting(execution.getId(), requested, true);
        waiting.sort(WAIT_ORDER);
        // Reserve available slots for older/higher-priority eligible requests, skipping blocked resources.
        for (Waiting earlier : waiting) {
            if (!earlier.windowOpen()) continue;
            if (WAIT_ORDER.compare(earlier, current) >= 0) continue;
            if (evaluateBlock(earlier.spec(), occupied, maxActive) == null) occupied.add(earlier.spec());
        }
        ReservationResult block = evaluateBlock(requested, occupied, maxActive);
        if (block != null) return block;
        if (!snapshot.path("reserved").asBoolean()) {
            activeGauge.incrementAndGet();
            queuedGauge.decrementAndGet();
        }
        ((ObjectNode) snapshot).put("reserved", true).put("observed", false);
        metrics.counter("dts.ingestion.admission", "outcome", "reserved").increment();
        if (execution.getCreatedAt() != null) {
            metrics.timer("dts.ingestion.queue.wait").record(Duration.between(execution.getCreatedAt(), Instant.now()));
        }
        executions.saveAndFlush(execution);
        return ReservationResult.admittedResult();
    }

    static String blocked(Spec requested, List<Spec> active, int maxActive) {
        ReservationResult result = evaluateBlock(requested, active, maxActive);
        return result == null ? null : result.reason();
    }

    static ReservationResult evaluateBlock(Spec requested, List<Spec> active, int maxActive) {
        // Check same-table exclusivity BEFORE global active capacity so scheduled/queued executions on an active
        // target table always classify as sharedTargetConflict even when all worker slots are occupied.
        for (Spec other : active) {
            String overlapping = findOverlappingTarget(requested.targets(), other.targets());
            if (overlapping != null) {
                String tableDisplay = extractDisplayTable(overlapping);
                String msg = DepartmentVisibilitySupport.formatActiveTargetConflict(
                    tableDisplay,
                    requested.taskId(),
                    other.taskId(),
                    other.taskName(),
                    other.ownerDept(),
                    other.executionId()
                );
                return ReservationResult.blockedResult(msg, true, other, tableDisplay);
            }
        }
        if (active.size() >= maxActive) {
            return ReservationResult.blockedResult("RESOURCE_ACTIVE_LIMIT：运行资源已达上限", false, null, null);
        }
        int tasks = 0, sources = 0, projects = 0;
        int taskLimit = requested.taskLimit(), sourceLimit = requested.sourceLimit(), projectLimit = requested.projectLimit();
        for (Spec other : active) {
            if (requested.taskId() == other.taskId()) {
                tasks++;
                taskLimit = minimum(taskLimit, other.taskLimit());
            }
            if (!requested.source().isEmpty() && requested.source().equals(other.source())) {
                sources++;
                sourceLimit = minimum(sourceLimit, other.sourceLimit());
            }
            if (requested.project().equals(other.project())) {
                projects++;
                projectLimit = minimum(projectLimit, other.projectLimit());
            }
        }
        if (taskLimit > 0 && tasks >= taskLimit) {
            return ReservationResult.blockedResult("TASK_CONCURRENCY_LIMIT：任务运行数已达上限", false, null, null);
        }
        if (sourceLimit > 0 && sources >= sourceLimit) {
            return ReservationResult.blockedResult("SOURCE_CONCURRENCY_LIMIT：来源运行数已达上限", false, null, null);
        }
        if (projectLimit > 0 && projects >= projectLimit) {
            return ReservationResult.blockedResult("PROJECT_CONCURRENCY_LIMIT：项目运行数已达上限", false, null, null);
        }
        return null;
    }

    private static int minimum(int left, int right) {
        return left == 0 ? right : right == 0 ? left : Math.min(left, right);
    }

    private static String findOverlappingTarget(Set<String> left, Set<String> right) {
        for (String a : left) {
            for (String b : right) {
                if (a.equals(b)) return a;
                if (a.endsWith("|*") && b.startsWith(a.substring(0, a.length() - 1))) return b;
                if (b.endsWith("|*") && a.startsWith(b.substring(0, b.length() - 1))) return a;
            }
        }
        return null;
    }

    private static String extractDisplayTable(String physicalKey) {
        if (!StringUtils.hasText(physicalKey)) return "目标表";
        int sep = physicalKey.indexOf('|');
        String tail = sep >= 0 ? physicalKey.substring(sep + 1) : physicalKey;
        return "*".equals(tail) || tail.isBlank() ? "目标库" : tail;
    }

    private Spec spec(IngestionTask task, Long executionId) {
        ObjectNode node = mapper.createObjectNode()
            .put("syncMode", task.getSyncMode())
            .put("sourceType", task.getSourceType());
        if (task.getSourceDataSourceId() != null) node.put("sourceDataSourceId", task.getSourceDataSourceId().toString());
        node.set("sourceConfig", task.getSourceConfig());
        node.set("destinationConfig", task.getDestinationConfig());
        node.set("tableMapping", task.getTableMapping());
        node.set("syncConfig", task.getSyncConfig());
        return spec(node, task.getId(), task.getName(), task.getOwnerDept(), executionId);
    }

    private Spec spec(JsonNode task, long taskId, String taskName, String ownerDept, Long executionId) {
        JsonNode governance = task.path("syncConfig").path("governance");

        Set<String> tables = new LinkedHashSet<>();
        for (var resolved : targetResolver.resolveSnapshotTargets(task)) {
            tables.add(resolved.physicalKey());
        }
        // Tasks with no resolved target table do not lock the entire target datasource;
        // task/source/project concurrency limits still govern them.
        if (tables.size() > 1_000) throw new IllegalArgumentException("RESOURCE_TARGET_LIMIT：单任务目标表超过1000个");
        boolean exclusive = true; // All executions on the same physical table are mutually exclusive under F2/S14/T02.
        int taskLimit = governance.path("maxConcurrentRuns").asInt(1);
        if ("bounded_replay".equals(task.path("syncConfig").path("incrementalPolicy").path("strategy").asText())) taskLimit = 1;
        String priority = governance.path("priority").asText("MEDIUM").toUpperCase(Locale.ROOT);
        String project = governance.path("projectKey").asText("default").trim().toLowerCase(Locale.ROOT);
        return new Spec(
            taskId,
            taskName,
            ownerDept,
            executionId,
            task.path("sourceDataSourceId").asText(""),
            project.isEmpty() ? "default" : project,
            Math.max(1, taskLimit),
            Math.max(0, governance.path("sourceConcurrencyLimit").asInt()),
            Math.max(0, governance.path("projectConcurrencyLimit").asInt()),
            Set.copyOf(tables),
            exclusive,
            Set.of("P0", "HIGH", "CRITICAL", "URGENT").contains(priority) ? 3 : Set.of("P2", "LOW").contains(priority) ? 1 : 2
        );
    }

    private JsonNode parse(String value) {
        if (value == null) return null;
        try {
            return mapper.readTree(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("RESOURCE_SNAPSHOT_INVALID", failure);
        }
    }

    private static void freezeWindow(ObjectNode snapshot, JsonNode sync) {
        if (sync == null) return;
        JsonNode governance = sync.path("governance");
        String start = governance.path("windowStart").asText("").trim();
        String end = governance.path("windowEnd").asText("").trim();
        if (start.isEmpty() && end.isEmpty()) return;
        if (start.isEmpty() || end.isEmpty()) throw new IllegalArgumentException("EXECUTION_WINDOW_INVALID：请同时填写执行窗口的开始和结束时间");
        String zone = governance.path("windowTimezone").asText("").trim();
        snapshot.put("windowStart", LocalTime.parse(start).toString())
            .put("windowEnd", LocalTime.parse(end).toString())
            .put("windowTimezone", ZoneId.of(zone.isEmpty() ? "Asia/Shanghai" : zone).getId());
    }

    private static boolean withinWindow(JsonNode snapshot) {
        if (!snapshot.hasNonNull("windowStart")) return true;
        LocalTime start = LocalTime.parse(snapshot.path("windowStart").asText());
        LocalTime end = LocalTime.parse(snapshot.path("windowEnd").asText());
        LocalTime now = LocalTime.now(ZoneId.of(snapshot.path("windowTimezone").asText()));
        return start.equals(end) || (start.isBefore(end)
            ? !now.isBefore(start) && now.isBefore(end)
            : !now.isBefore(start) || now.isBefore(end));
    }

    private record Waiting(long id, Spec spec, boolean windowOpen) {}

    // Execution IDs order submissions consistently across entity and native-query projections.
    private static final Comparator<Waiting> WAIT_ORDER = Comparator.<Waiting>comparingInt(value -> value.spec().priority()).reversed()
        .thenComparingLong(Waiting::id);

    record ReservationResult(boolean admitted, String reason, boolean sharedTargetConflict, Spec blocker, String conflictTarget) {
        static ReservationResult admittedResult() {
            return new ReservationResult(true, null, false, null, null);
        }

        static ReservationResult blockedResult(String reason, boolean sharedTargetConflict, Spec blocker, String conflictTarget) {
            return new ReservationResult(false, reason, sharedTargetConflict, blocker, conflictTarget);
        }
    }

    record Spec(
        long taskId,
        String taskName,
        String ownerDept,
        Long executionId,
        String source,
        String project,
        int taskLimit,
        int sourceLimit,
        int projectLimit,
        Set<String> targets,
        boolean exclusive,
        int priority
    ) {
        Spec(
            long taskId,
            String source,
            String project,
            int taskLimit,
            int sourceLimit,
            int projectLimit,
            Set<String> targets,
            boolean exclusive,
            int priority
        ) {
            this(taskId, null, null, null, source, project, taskLimit, sourceLimit, projectLimit, targets, exclusive, priority);
        }

        ObjectNode json(ObjectMapper mapper) {
            ObjectNode result = mapper.createObjectNode()
                .put("taskId", taskId)
                .put("source", source)
                .put("project", project)
                .put("taskLimit", taskLimit)
                .put("sourceLimit", sourceLimit)
                .put("projectLimit", projectLimit)
                .put("exclusive", exclusive)
                .put("priority", priority);
            if (StringUtils.hasText(taskName)) result.put("taskName", taskName);
            if (StringUtils.hasText(ownerDept)) result.put("ownerDept", ownerDept);
            if (executionId != null) result.put("executionId", executionId);
            targets.stream().sorted().forEach(result.putArray("targets")::add);
            return result;
        }

        static Spec from(JsonNode json) {
            return from(json, null, null, null);
        }

        static Spec from(JsonNode json, String fallbackTaskName, String fallbackOwnerDept, Long fallbackExecutionId) {
            Set<String> targets = new LinkedHashSet<>();
            json.path("targets").forEach(value -> targets.add(value.asText()));
            String name = json.hasNonNull("taskName") ? json.path("taskName").asText() : fallbackTaskName;
            String dept = json.hasNonNull("ownerDept") ? json.path("ownerDept").asText() : fallbackOwnerDept;
            Long execId = json.hasNonNull("executionId") ? json.path("executionId").asLong() : fallbackExecutionId;
            return new Spec(
                json.path("taskId").asLong(),
                name,
                dept,
                execId,
                json.path("source").asText(),
                json.path("project").asText(),
                json.path("taskLimit").asInt(),
                json.path("sourceLimit").asInt(),
                json.path("projectLimit").asInt(),
                Set.copyOf(targets),
                json.path("exclusive").asBoolean(true),
                json.path("priority").asInt()
            );
        }
    }
}
