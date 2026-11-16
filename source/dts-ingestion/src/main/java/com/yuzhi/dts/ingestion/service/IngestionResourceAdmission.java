package com.yuzhi.dts.ingestion.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Short metadata reservations; no database transaction or executor thread waits for a free slot. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class IngestionResourceAdmission {
    private final EntityManager entityManager;
    private final IngestionExecutionRepository executions;
    private final ObjectMapper mapper;
    private final MeterRegistry metrics;
    private final int maxActive;
    private final int maxQueued;
    private final int maxWaitSeconds;
    private final AtomicLong activeGauge = new AtomicLong();
    private final AtomicLong queuedGauge = new AtomicLong();

    public IngestionResourceAdmission(EntityManager entityManager, IngestionExecutionRepository executions,
        ObjectMapper mapper, MeterRegistry metrics,
        @Value("${dts.ingestion.admission.max-active:8}") int maxActive,
        @Value("${dts.ingestion.admission.max-queued:200}") int maxQueued,
        @Value("${dts.ingestion.admission.max-wait-seconds:30}") int maxWaitSeconds) {
        if (maxActive < 1 || maxActive > 1024 || maxQueued < 1 || maxQueued > 10000
            || maxWaitSeconds < 1 || maxWaitSeconds > 86400) throw new IllegalArgumentException("INGESTION_RESOURCE_BUDGET_INVALID");
        this.entityManager = entityManager;
        this.executions = executions;
        this.mapper = mapper;
        this.metrics = metrics;
        this.maxActive = maxActive;
        this.maxQueued = maxQueued;
        this.maxWaitSeconds = maxWaitSeconds;
        metrics.gauge("dts.ingestion.resource.active", activeGauge);
        metrics.gauge("dts.ingestion.resource.queued", queuedGauge);
    }

    public boolean submit(IngestionExecution execution, IngestionTask task) {
        ObjectNode snapshot = spec(task).json(mapper).put("version", 1).put("reserved", false);
        freezeWindow(snapshot, task.getSyncConfig());
        if ("BACKFILL_RANGE".equalsIgnoreCase(execution.getTriggerMode())) snapshot.put("exclusive", true);
        execution.setAdmissionSnapshot(snapshot);
        executions.saveAndFlush(execution);
        boolean queued = "QUEUE".equalsIgnoreCase(task.getSyncConfig() == null ? ""
            : task.getSyncConfig().path("governance").path("rejectPolicy").asText());
        String reason = reserve(execution);
        if (reason == null) return true;
        if (!queued) {
            metrics.counter("dts.ingestion.admission", "outcome", "rejected").increment();
            throw new IllegalStateException(reason);
        }
        execution.setErrorMessage(reason + "；正在等待可用资源");
        metrics.counter("dts.ingestion.admission", "outcome", "queued").increment();
        return false;
    }

    /** Old DAGs are already running when observed; conservatively count them as occupied resources. */
    public void observe(IngestionExecution execution, IngestionTask task) {
        execution.setAdmissionSnapshot(spec(task).json(mapper).put("version", 1)
            .put("reserved", true).put("observed", false).put("legacyScheduled", true));
        metrics.counter("dts.ingestion.admission", "outcome", "legacy_observed").increment();
    }

    public void requireScheduledSlot(IngestionExecution execution, IngestionTask task) {
        if (execution.getAdmissionSnapshot() != null && execution.getAdmissionSnapshot().path("reserved").asBoolean()
            && !execution.getAdmissionSnapshot().path("observed").asBoolean()) return;
        if (execution.getAdmissionSnapshot() == null) observe(execution, task);
        String reason = reserve(execution);
        if (reason != null) throw new IllegalStateException(reason);
    }

    public boolean dispatch(IngestionExecution execution) {
        if (!"preparing".equalsIgnoreCase(execution.getStatus()) || execution.getPreparationClaimId() != null) return false;
        // A resource reservation alone must not allow an unclaimed executor-queue entry to wait forever.
        if (execution.getCreatedAt().plusSeconds(maxWaitSeconds).isBefore(Instant.now())) {
            execution.setStatus("failed");
            execution.setEndTime(Instant.now());
            execution.setErrorMessage("GOVERNANCE_QUEUE_TIMEOUT：资源等待超过配置时限，本次执行未启动");
            execution.setFailureCategory("GOVERNANCE_QUEUE_TIMEOUT");
            execution.setFailureAdvice("请检查运行任务和资源额度后重新提交");
            if (!executions.existsLaterAttempt(execution.getTask().getId(), execution.getId()))
                execution.getTask().setLastExecutionStatus("failed");
            metrics.counter("dts.ingestion.admission", "outcome", "expired").increment();
            return false;
        }
        String reason = reserve(execution);
        if (reason != null) {
            execution.setErrorMessage(reason + "；正在等待可用资源");
            return false;
        }
        execution.setErrorMessage(null);
        ((ObjectNode) execution.getAdmissionSnapshot()).put("dispatchedAt", Instant.now().toString());
        return true;
    }

    public void dispatchRejected(IngestionExecution execution) {
        if (!"preparing".equalsIgnoreCase(execution.getStatus()) || execution.getPreparationClaimId() != null) return;
        ObjectNode snapshot = (ObjectNode) execution.getAdmissionSnapshot();
        snapshot.put("reserved", false).remove("dispatchedAt");
        execution.setErrorMessage("PREPARATION_QUEUE_OVERLOADED：准备队列已满，将在等待时限内重新调度");
        metrics.counter("dts.ingestion.admission", "outcome", "dispatch_rejected").increment();
    }

    private String reserve(IngestionExecution execution) {
        JsonNode snapshot = execution.getAdmissionSnapshot();
        if (snapshot.path("reserved").asBoolean() && !snapshot.path("observed").asBoolean()) return null;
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
                if (revision == null) return "RESOURCE_LEGACY_RUN_UNRESOLVED：历史运行缺少固定版本，请先完成停止或恢复核验";
                occupied.add(spec(revision, row.getTaskId()));
            } else if (frozen.path("reserved").asBoolean()) {
                occupied.add(Spec.from(frozen));
            } else if ("preparing".equalsIgnoreCase(row.getStatus())
                || ("running".equalsIgnoreCase(row.getStatus()) && frozen.path("observed").asBoolean())) {
                waiting.add(new Waiting(row.getId(), row.getCreatedAt(), Spec.from(frozen), withinWindow(frozen)));
            }
        }
        activeGauge.set(occupied.size() + (snapshot.path("reserved").asBoolean() ? 1 : 0));
        queuedGauge.set(waiting.size() + (snapshot.path("reserved").asBoolean() ? 0 : 1));
        if (!snapshot.path("reserved").asBoolean() && waiting.size() >= maxQueued)
            throw new IllegalStateException("RESOURCE_QUEUE_CAPACITY：资源等待队列已满");
        if (!withinWindow(snapshot)) return "EXECUTION_WINDOW_CLOSED：当前不在允许执行窗口内";
        var current = new Waiting(execution.getId(), execution.getCreatedAt(), requested, true);
        waiting.sort(WAIT_ORDER);
        // Reserve available slots for older/higher-priority eligible requests, skipping blocked resources.
        for (Waiting earlier : waiting) {
            if (!earlier.windowOpen()) continue;
            if (WAIT_ORDER.compare(earlier, current) >= 0) continue;
            if (blocked(earlier.spec(), occupied, maxActive) == null) occupied.add(earlier.spec());
        }
        String reason = blocked(requested, occupied, maxActive);
        if (reason != null) return reason;
        if (!snapshot.path("reserved").asBoolean()) { activeGauge.incrementAndGet(); queuedGauge.decrementAndGet(); }
        ((ObjectNode) snapshot).put("reserved", true).put("observed", false);
        metrics.counter("dts.ingestion.admission", "outcome", "reserved").increment();
        if (execution.getCreatedAt() != null) metrics.timer("dts.ingestion.queue.wait")
            .record(Duration.between(execution.getCreatedAt(), Instant.now()));
        executions.saveAndFlush(execution);
        return null;
    }

    static String blocked(Spec requested, List<Spec> active, int maxActive) {
        if (active.size() >= maxActive) return "RESOURCE_ACTIVE_LIMIT：运行资源已达上限";
        int tasks = 0, sources = 0, projects = 0;
        int taskLimit = requested.taskLimit(), sourceLimit = requested.sourceLimit(), projectLimit = requested.projectLimit();
        for (Spec other : active) {
            if (requested.taskId() == other.taskId()) { tasks++; taskLimit = minimum(taskLimit, other.taskLimit()); }
            if (!requested.source().isEmpty() && requested.source().equals(other.source())) {
                sources++; sourceLimit = minimum(sourceLimit, other.sourceLimit());
            }
            if (requested.project().equals(other.project())) { projects++; projectLimit = minimum(projectLimit, other.projectLimit()); }
            if ((requested.exclusive() || other.exclusive()) && targetsOverlap(requested.targets(), other.targets()))
                return "SHARED_TARGET_CONFLICT：目标正在执行替换写入，请等待该运行停止并完成提交核验";
        }
        if (taskLimit > 0 && tasks >= taskLimit) return "TASK_CONCURRENCY_LIMIT：任务运行数已达上限";
        if (sourceLimit > 0 && sources >= sourceLimit) return "SOURCE_CONCURRENCY_LIMIT：来源运行数已达上限";
        if (projectLimit > 0 && projects >= projectLimit) return "PROJECT_CONCURRENCY_LIMIT：项目运行数已达上限";
        return null;
    }

    private static int minimum(int left, int right) { return left == 0 ? right : right == 0 ? left : Math.min(left, right); }

    private static boolean targetsOverlap(Set<String> left, Set<String> right) {
        for (String a : left) for (String b : right) {
            if (a.equals(b) || (a.endsWith("|*") && b.startsWith(a.substring(0, a.length() - 1)))
                || (b.endsWith("|*") && a.startsWith(b.substring(0, b.length() - 1)))) return true;
        }
        return false;
    }

    private Spec spec(IngestionTask task) {
        ObjectNode node = mapper.createObjectNode().put("syncMode", task.getSyncMode());
        if (task.getSourceDataSourceId() != null) node.put("sourceDataSourceId", task.getSourceDataSourceId().toString());
        node.set("sourceConfig", task.getSourceConfig());
        node.set("destinationConfig", task.getDestinationConfig());
        node.set("tableMapping", task.getTableMapping());
        node.set("syncConfig", task.getSyncConfig());
        return spec(node, task.getId());
    }

    private Spec spec(JsonNode task, long taskId) {
        JsonNode governance = task.path("syncConfig").path("governance");
        JsonNode destination = task.path("destinationConfig");
        JsonNode landing = task.path("sourceConfig").path("_fileLanding");
        String connection = "default";
        for (String field : List.of("targetDataSourceId", "destinationDataSourceId", "dataSourceId")) {
            if (!destination.path(field).asText("").isBlank()) { connection = destination.path(field).asText().trim(); break; }
        }
        if ("default".equals(connection) && !destination.path("jdbcUrl").asText("").isBlank())
            connection = digest(destination.path("jdbcUrl").asText().split("[?;]", 2)[0].toLowerCase(Locale.ROOT));
        Set<String> tables = new LinkedHashSet<>();
        JsonNode bound = destination.path("modelTarget");
        if (bound.isObject()) addTarget(tables, connection, bound.path("schemaName").asText("public") + "." + bound.path("tableName").asText());
        if (landing.isObject()) addTarget(tables, connection, landing.path("targetTable").asText());
        for (JsonNode mapping : task.path("tableMapping")) addTarget(tables, connection, mapping.path("target").asText());
        JsonNode configured = destination.path("table");
        if (configured.isArray()) for (JsonNode table : configured) addTarget(tables, connection, table.asText());
        else addTarget(tables, connection, configured.asText(""));
        if (tables.isEmpty()) tables.add(connection + "|*");
        if (tables.size() > 256) throw new IllegalArgumentException("RESOURCE_TARGET_LIMIT：单任务目标表超过256个");
        boolean scopedFile = "create_new".equals(landing.path("landingMode").asText()) && !bound.isObject();
        boolean exclusive = "recreate_existing".equals(landing.path("landingMode").asText())
            || ("full_refresh".equalsIgnoreCase(task.path("syncMode").asText()) && !scopedFile);
        int taskLimit = governance.path("maxConcurrentRuns").asInt(1);
        if ("bounded_replay".equals(task.path("syncConfig").path("incrementalPolicy").path("strategy").asText())) taskLimit = 1;
        String priority = governance.path("priority").asText("MEDIUM").toUpperCase(Locale.ROOT);
        String project = governance.path("projectKey").asText("default").trim().toLowerCase(Locale.ROOT);
        return new Spec(taskId, task.path("sourceDataSourceId").asText(""), project.isEmpty() ? "default" : project,
            Math.max(1, taskLimit), Math.max(0, governance.path("sourceConcurrencyLimit").asInt()),
            Math.max(0, governance.path("projectConcurrencyLimit").asInt()), Set.copyOf(tables), exclusive,
            Set.of("P0", "HIGH", "CRITICAL", "URGENT").contains(priority) ? 3 : Set.of("P2", "LOW").contains(priority) ? 1 : 2);
    }

    private static void addTarget(Set<String> targets, String connection, String table) {
        if (table == null || table.isBlank()) return;
        String normalized = table.trim().replace("\"", "").toLowerCase(Locale.ROOT);
        if (!normalized.contains(".")) normalized = "public." + normalized;
        targets.add(connection + "|" + normalized);
    }

    private static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException failure) { throw new IllegalStateException("SHA-256 unavailable", failure); }
    }

    private JsonNode parse(String value) {
        if (value == null) return null;
        try { return mapper.readTree(value); }
        catch (JsonProcessingException failure) { throw new IllegalStateException("RESOURCE_SNAPSHOT_INVALID", failure); }
    }

    private static void freezeWindow(ObjectNode snapshot, JsonNode sync) {
        if (sync == null) return;
        JsonNode governance = sync.path("governance");
        String start = governance.path("windowStart").asText("").trim();
        String end = governance.path("windowEnd").asText("").trim();
        if (start.isEmpty() && end.isEmpty()) return;
        if (start.isEmpty() || end.isEmpty()) throw new IllegalArgumentException("EXECUTION_WINDOW_INVALID：请同时填写执行窗口的开始和结束时间");
        String zone = governance.path("windowTimezone").asText("").trim();
        snapshot.put("windowStart", LocalTime.parse(start).toString()).put("windowEnd", LocalTime.parse(end).toString())
            .put("windowTimezone", ZoneId.of(zone.isEmpty() ? "Asia/Shanghai" : zone).getId());
    }

    private static boolean withinWindow(JsonNode snapshot) {
        if (!snapshot.hasNonNull("windowStart")) return true;
        LocalTime start = LocalTime.parse(snapshot.path("windowStart").asText());
        LocalTime end = LocalTime.parse(snapshot.path("windowEnd").asText());
        LocalTime now = LocalTime.now(ZoneId.of(snapshot.path("windowTimezone").asText()));
        return start.equals(end) || (start.isBefore(end)
            ? !now.isBefore(start) && now.isBefore(end) : !now.isBefore(start) || now.isBefore(end));
    }

    private record Waiting(long id, Instant createdAt, Spec spec, boolean windowOpen) {}
    private static final Comparator<Waiting> WAIT_ORDER = Comparator.<Waiting>comparingInt(value -> value.spec().priority()).reversed()
        .thenComparing(Waiting::createdAt).thenComparingLong(Waiting::id);

    record Spec(long taskId, String source, String project, int taskLimit, int sourceLimit, int projectLimit,
                Set<String> targets, boolean exclusive, int priority) {
        ObjectNode json(ObjectMapper mapper) {
            ObjectNode result = mapper.createObjectNode().put("taskId", taskId).put("source", source).put("project", project)
                .put("taskLimit", taskLimit).put("sourceLimit", sourceLimit).put("projectLimit", projectLimit)
                .put("exclusive", exclusive).put("priority", priority);
            targets.stream().sorted().forEach(result.putArray("targets")::add);
            return result;
        }
        static Spec from(JsonNode json) {
            Set<String> targets = new LinkedHashSet<>();
            json.path("targets").forEach(value -> targets.add(value.asText()));
            return new Spec(json.path("taskId").asLong(), json.path("source").asText(), json.path("project").asText(),
                json.path("taskLimit").asInt(), json.path("sourceLimit").asInt(), json.path("projectLimit").asInt(),
                Set.copyOf(targets), json.path("exclusive").asBoolean(), json.path("priority").asInt());
        }
    }
}
