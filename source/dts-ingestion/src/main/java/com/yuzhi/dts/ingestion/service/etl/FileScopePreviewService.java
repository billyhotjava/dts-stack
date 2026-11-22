package com.yuzhi.dts.ingestion.service.etl;

import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.sql.Connection;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** A read-only preview. It neither creates protocol tables nor adopts historical rows. */
@Service
public class FileScopePreviewService {
    private final IngestionSourceResolver sources;
    private final JdbcMetadataService metadata;
    private final IngestionTaskRepository tasks;

    public FileScopePreviewService(IngestionSourceResolver sources, JdbcMetadataService metadata, IngestionTaskRepository tasks) {
        this.sources = sources; this.metadata = metadata; this.tasks = tasks;
    }

    public record Request(@Positive Long taskId, @NotNull UUID dataSourceId,
                          @NotBlank @Size(max=255) String targetTable,
                          @NotBlank @Size(max=128) String scopeCode, @NotBlank @Size(max=128) String periodCode) {}
    public record Preview(Long objectId, String currentBatchId, long currentRows, boolean legacyRows,
                          String blockedReason, Instant observedAt) {}

    public Preview preview(Request request) throws Exception {
        FileBatchScope.validateCode(request.scopeCode()); FileBatchScope.validateCode(request.periodCode());
        if (request.taskId() != null && !tasks.existsById(request.taskId()))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "接入任务不存在");
        String[] names = request.targetTable().trim().toLowerCase(Locale.ROOT).split("\\.", -1);
        if (names.length != 2)
            throw new IllegalArgumentException("范围预览需要已解析的目标表名 schema.table");
        for (String name : names) if (!name.matches("[a-z_][a-z0-9_]*"))
            throw new IllegalArgumentException("目标表名格式无效");
        String schema = names[0], table = names[1];
        if (IngestionTargetResolver.isForbiddenSystemOrInternal(schema, table)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                IngestionTargetResolver.forbiddenSystemOrInternalReason(schema, table));
        }
        String target = AtomicModelRefreshPlan.quote(schema) + "." + AtomicModelRefreshPlan.quote(table);
        var info = sources.resolveJdbcInfo(request.dataSourceId());
        if (info.jdbcUrl() == null || !info.jdbcUrl().startsWith("jdbc:postgresql:"))
            throw new IllegalArgumentException("按范围写入当前仅支持PostgreSQL目标");
        try (Connection c = metadata.openConnection(info)) {
            c.setReadOnly(true); c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); c.setAutoCommit(false);
            long oid = FileScopeLedger.objectId(c, target);
            if (oid == 0) {
                c.rollback();
                return new Preview(null, null, 0, false, null, Instant.now());
            }
            boolean technicalColumns;
            try (var q = c.prepareStatement("select count(*)=2 from pg_attribute where attrelid=?::oid"
                + " and attname in('_dts_task_id','_dts_batch_id') and attnum>0 and not attisdropped")) {
                q.setQueryTimeout(10); q.setLong(1, oid);
                try (var r = q.executeQuery()) { r.next(); technicalColumns = r.getBoolean(1); }
            }
            if (!technicalColumns) {
                c.rollback();
                return new Preview(oid, null, 0, true, "目标缺少批次来源字段，请先核对结构或新建目标表", Instant.now());
            }
            var view = FileScopeLedger.inspect(c, target, oid, request.taskId(), request.scopeCode(), request.periodCode());
            c.rollback();
            return new Preview(oid, view.batchId(), view.rows(), view.legacyRows(),
                view.legacyRows() ? "本任务存在未标识范围的历史数据，请先核对归属或另建任务" : null, Instant.now());
        }
    }
}
