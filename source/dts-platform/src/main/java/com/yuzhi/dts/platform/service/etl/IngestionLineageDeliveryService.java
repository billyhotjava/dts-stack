package com.yuzhi.dts.platform.service.etl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.catalog.lineage.IngestionLineageWriter;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/** Catalog-owned current projection and immutable per-attempt delivery acknowledgements. */
@Service
public class IngestionLineageDeliveryService {
    private static final TypeReference<Map<String, Object>> RESPONSE_TYPE = new TypeReference<>() {};
    private final JdbcTemplate jdbc;
    private final OdsTableMappingSyncService mappings;
    private final ObjectMapper mapper;

    public IngestionLineageDeliveryService(JdbcTemplate jdbc, OdsTableMappingSyncService mappings, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mappings = mappings;
        this.mapper = mapper;
    }

    /** Task-owner deletion notification removes delivery bookkeeping; physical assets and lineage facts stay. */
    @Transactional
    public void removeDeletedTaskReceipt(long taskId) {
        if (taskId<=0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Task id must be positive");
        jdbc.update("delete from catalog_ingestion_lineage_receipt where task_id=?",taskId);
    }

    @Transactional
    public OdsTableMappingSyncService.SyncResult syncFromIngestionPayload(
        Map<String, Object> payload, IngestionLineageWriter.LineageObservation observation
    ) {
        if (payload == null || !(payload.get("task") instanceof Map<?, ?> task)
            || !(payload.get("execution") instanceof Map<?, ?> execution)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少任务或执行信息");
        }
        long taskId = positiveId(task.get("id"), "task.id");
        long sequence = positiveId(execution.get("id"), "execution.id");
        if (execution.containsKey("executionSequence")
            && sequence != positiveId(execution.get("executionSequence"), "execution.executionSequence")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "执行顺序与执行记录编号不一致");
        }
        if (!"success".equalsIgnoreCase(String.valueOf(execution.get("status")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅支持已提交成功的数据执行通知");
        }
        Instant createdAt = creationTime(execution.get("createdAt"));
        String executionRef = reference(execution.get("executionId"), "execution.executionId", 255);
        String batchRef = optionalBatch(execution.get("batchId"));
        jdbc.execute("set local lock_timeout = '5s'");
        jdbc.update("insert into catalog_ingestion_lineage_receipt(task_id) values (?) on conflict (task_id) do nothing", taskId);
        Receipt current = current(taskId);
        Delivery prior = delivery(taskId, sequence);
        if (prior != null) {
            requireIdentity(prior.receipt(), sequence, createdAt, executionRef, batchRef);
            return prior.receipt().result();
        }
        if (current.sequence() != null) {
            if (current.sequence() == sequence) {
                requireIdentity(current, sequence, createdAt, executionRef, batchRef);
                saveDelivery(taskId, current);
                return current.result();
            }
            int order = createdAt.compareTo(current.createdAt());
            if (order < 0 || (order == 0 && sequence < current.sequence())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "旧执行通知不能覆盖当前目录记录");
            }
        }
        var result = mappings.syncFromIngestionPayload(payload, observation);
        if (result.synced()) {
            jdbc.update("update catalog_ingestion_lineage_receipt set execution_sequence=?, attempt_created_at=?, execution_ref=?, "
                    + "batch_ref=?, tables=?, message=?, accepted_at=now() where task_id=?",
                sequence, java.sql.Timestamp.from(createdAt), executionRef, batchRef, result.tables(), result.message(), taskId);
            saveDelivery(taskId, current(taskId));
        }
        return result;
    }

    /** The receiver's transaction holds the task row until the event and acknowledgement commit together. */
    @Transactional(propagation = Propagation.MANDATORY)
    public NativeDelivery beginOpenLineage(Map<String, Object> payload) {
        if (payload == null || !(payload.get("job") instanceof Map<?, ?> job)
            || !(payload.get("run") instanceof Map<?, ?> run) || !(payload.get("facets") instanceof Map<?, ?> facets)
            || !(facets.get("dtsIngestion") instanceof Map<?, ?> fact)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "接入运行血缘缺少原执行身份");
        }
        long taskId = positiveId(fact.get("taskId"), "facets.dtsIngestion.taskId");
        long sequence = positiveId(fact.get("executionId"), "facets.dtsIngestion.executionId");
        if (!"dts-ingestion".equals(job.get("namespace")) || !("ingestion-task-" + taskId).equals(job.get("name"))
            || !"COMPLETE".equals(payload.get("eventType"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "接入运行血缘的命名空间、任务标识或成功事件不正确");
        }
        String runId = reference(run.get("runId"), "run.runId", 255);
        String taskName = reference(fact.get("taskName"), "facets.dtsIngestion.taskName", 200);
        String jobType = reference(fact.get("jobType"), "facets.dtsIngestion.jobType", 32);
        reference(fact.get("sourceType"), "facets.dtsIngestion.sourceType", 50);
        if (!List.of("API_TASK", "ADDAX_TASK").contains(jobType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "接入运行血缘的任务类型不支持");
        }
        Instant createdAt = creationTime(fact.get("createdAt"));
        String batchRef = optionalBatch(fact.get("batchId"));
        jdbc.execute("set local lock_timeout = '5s'");
        var pointers = jdbc.query("select task_id from catalog_ingestion_lineage_receipt where task_id=? for update",
            (row, number) -> row.getLong(1), taskId);
        if (pointers.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "运行血缘尚未关联已登记的接入批次");
        }
        Receipt current = current(taskId);
        Delivery accepted = delivery(taskId, sequence);
        if (accepted == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "运行血缘尚未关联已登记的接入批次");
        }
        requireIdentity(accepted.receipt(), sequence, createdAt, runId, batchRef);
        if (accepted.nativeResponse() != null) {
            try {
                return new NativeDelivery(taskId, sequence, taskName, jobType, mapper.readValue(accepted.nativeResponse(), RESPONSE_TYPE));
            } catch (JsonProcessingException failure) {
                throw new IllegalStateException("运行血缘接收回执无法读取", failure);
            }
        }
        var claim = new NativeDelivery(taskId, sequence, taskName, jobType, null);
        if (!Objects.equals(current.sequence(), sequence)) {
            var result = Map.<String, Object>of("runId", runId, "deliveryStatus", "SUPERSEDED");
            completeOpenLineage(claim, result);
            return new NativeDelivery(taskId, sequence, taskName, jobType, result);
        }
        return claim;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void completeOpenLineage(NativeDelivery delivery, Map<String, Object> result) {
        final String response;
        try {
            response = mapper.writeValueAsString(result);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("运行血缘接收回执无法保存", failure);
        }
        int changed = jdbc.update("update catalog_ingestion_lineage_delivery set native_response=?::jsonb, "
                + "native_accepted_at=now() where task_id=? and execution_sequence=?",
            response, delivery.taskId(), delivery.sequence());
        if (changed != 1) throw new IllegalStateException("原执行的运行血缘回执不存在");
    }

    private Receipt current(long taskId) {
        return jdbc.queryForObject("select execution_sequence, attempt_created_at, execution_ref, batch_ref, tables, message, accepted_at "
                + "from catalog_ingestion_lineage_receipt where task_id=? for update",
            (row, number) -> new Receipt(row.getObject("execution_sequence", Long.class),
                row.getTimestamp("attempt_created_at") == null ? null : row.getTimestamp("attempt_created_at").toInstant(),
                row.getString("execution_ref"), row.getString("batch_ref"), row.getObject("tables", Integer.class),
                row.getString("message"), row.getTimestamp("accepted_at") == null ? null : row.getTimestamp("accepted_at").toInstant()),
            taskId);
    }

    private Delivery delivery(long taskId, long sequence) {
        var rows = jdbc.query("select execution_sequence, attempt_created_at, execution_ref, batch_ref, catalog_tables, "
                + "catalog_message, catalog_accepted_at, native_response from catalog_ingestion_lineage_delivery "
                + "where task_id=? and execution_sequence=?",
            (row, number) -> new Delivery(new Receipt(row.getLong("execution_sequence"),
                row.getTimestamp("attempt_created_at").toInstant(), row.getString("execution_ref"), row.getString("batch_ref"),
                row.getInt("catalog_tables"), row.getString("catalog_message"), row.getTimestamp("catalog_accepted_at").toInstant()),
                row.getString("native_response")), taskId, sequence);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private void saveDelivery(long taskId, Receipt receipt) {
        jdbc.update("insert into catalog_ingestion_lineage_delivery(task_id, execution_sequence, attempt_created_at, "
                + "execution_ref, batch_ref, catalog_tables, catalog_message, catalog_accepted_at) values(?,?,?,?,?,?,?,?)",
            taskId, receipt.sequence(), java.sql.Timestamp.from(receipt.createdAt()), receipt.executionRef(), receipt.batchRef(),
            receipt.tables(), receipt.message(), java.sql.Timestamp.from(receipt.acceptedAt()));
    }

    private void requireIdentity(Receipt receipt, long sequence, Instant createdAt, String executionRef, String batchRef) {
        if (receipt.sequence() != sequence || !executionRef.equals(receipt.executionRef())
            || !Objects.equals(batchRef, receipt.batchRef()) || !createdAt.equals(receipt.createdAt())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "同一执行编号的通知身份不一致");
        }
    }

    private String optionalBatch(Object value) {
        return value == null ? null : reference(value, "batchId", 128);
    }

    private Instant creationTime(Object value) {
        if (!(value instanceof String text)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "原执行createdAt必须为创建时间");
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException failure) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "原执行createdAt必须为ISO-8601时间", failure);
        }
    }

    private long positiveId(Object value, String field) {
        final long id;
        try {
            id = Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException failure) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 必须为正整数", failure);
        }
        if (id <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 必须为正整数");
        return id;
    }

    private String reference(Object value, String field, int limit) {
        if (!(value instanceof String text) || !StringUtils.hasText(text) || text.length() > limit) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 缺失或长度不合法");
        }
        return text;
    }

    public record NativeDelivery(long taskId, long sequence, String taskName, String jobType, Map<String, Object> cachedResponse) {}
    private record Delivery(Receipt receipt, String nativeResponse) {}
    private record Receipt(Long sequence, Instant createdAt, String executionRef, String batchRef, Integer tables, String message, Instant acceptedAt) {
        OdsTableMappingSyncService.SyncResult result() { return new OdsTableMappingSyncService.SyncResult(true, tables, message); }
    }
}
