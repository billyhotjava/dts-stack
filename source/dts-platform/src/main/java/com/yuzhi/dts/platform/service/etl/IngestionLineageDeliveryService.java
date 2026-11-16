package com.yuzhi.dts.platform.service.etl;

import com.yuzhi.dts.platform.service.catalog.lineage.IngestionLineageWriter;
import java.util.Map;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/** Catalog-owned receipt: serialize accepted ingestion facts before changing current mappings. */
@Service
public class IngestionLineageDeliveryService {
    private final JdbcTemplate jdbc;
    private final OdsTableMappingSyncService mappings;

    public IngestionLineageDeliveryService(JdbcTemplate jdbc, OdsTableMappingSyncService mappings) {
        this.jdbc = jdbc;
        this.mappings = mappings;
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
        String batchRef = execution.get("batchId") == null
            ? null : reference(execution.get("batchId"), "execution.batchId", 128);

        jdbc.execute("set local lock_timeout = '5s'");
        jdbc.update("insert into catalog_ingestion_lineage_receipt(task_id) values (?) on conflict (task_id) do nothing", taskId);
        Receipt previous = jdbc.queryForObject(
            "select execution_sequence, attempt_created_at, execution_ref, batch_ref, tables, message "
                + "from catalog_ingestion_lineage_receipt where task_id=? for update",
            (row, number) -> {
                var originalTime = row.getTimestamp("attempt_created_at");
                return new Receipt(row.getObject("execution_sequence", Long.class),
                    originalTime == null ? null : originalTime.toInstant(), row.getString("execution_ref"),
                    row.getString("batch_ref"), row.getObject("tables", Integer.class), row.getString("message"));
            },
            taskId
        );
        if (previous.sequence() != null) {
            if (previous.sequence() == sequence) {
                if (!executionRef.equals(previous.executionRef()) || !Objects.equals(batchRef, previous.batchRef())
                    || !createdAt.equals(previous.createdAt())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "同一执行编号的通知身份不一致");
                }
                return new OdsTableMappingSyncService.SyncResult(true, previous.tables(), previous.message());
            }
            int order = createdAt.compareTo(previous.createdAt());
            if (order < 0 || (order == 0 && sequence < previous.sequence())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "旧执行通知不能覆盖当前目录记录");
            }
        }

        OdsTableMappingSyncService.SyncResult result = mappings.syncFromIngestionPayload(payload, observation);
        if (result.synced()) {
            jdbc.update("update catalog_ingestion_lineage_receipt set execution_sequence=?, attempt_created_at=?, execution_ref=?, "
                    + "batch_ref=?, tables=?, message=?, accepted_at=now() where task_id=?",
                sequence, java.sql.Timestamp.from(createdAt), executionRef, batchRef, result.tables(), result.message(), taskId);
        }
        return result;
    }

    private Instant creationTime(Object value) {
        if (!(value instanceof String text)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "execution.createdAt 必须为原执行创建时间");
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException failure) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "execution.createdAt 必须为ISO-8601时间", failure);
        }
    }

    private long positiveId(Object value, String field) {
        try {
            long id = Long.parseLong(String.valueOf(value));
            if (id <= 0) {
                throw new NumberFormatException("non-positive identifier");
            }
            return id;
        } catch (NumberFormatException failure) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 必须为正整数", failure);
        }
    }

    private String reference(Object value, String field, int limit) {
        if (!(value instanceof String text) || !StringUtils.hasText(text) || text.length() > limit) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 缺失或长度不合法");
        }
        return text;
    }

    private record Receipt(Long sequence, Instant createdAt, String executionRef, String batchRef, Integer tables, String message) {}
}
