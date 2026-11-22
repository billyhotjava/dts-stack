package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Physical-table-based ODS data readiness service for pre-run checks (F3/S16/T02).
 * Queries ingestion writers by physical table identity rather than modelTarget binding,
 * lists each writing task's latest commit, and respects physical-table-level historical confirmation.
 */
@Service
public class OdsPhysicalReadinessService {

    private final OdsIngestionEvidenceClient ingestionEvidenceClient;
    private final OdsTemplateRepository templateRepository;
    private final DbtConfigService dbtConfigService;

    @Autowired
    public OdsPhysicalReadinessService(
        OdsIngestionEvidenceClient ingestionEvidenceClient,
        OdsTemplateRepository templateRepository,
        DbtConfigService dbtConfigService
    ) {
        this.ingestionEvidenceClient = ingestionEvidenceClient;
        this.templateRepository = templateRepository;
        this.dbtConfigService = dbtConfigService;
    }

    public record WriterTaskCommit(
        String taskId,
        String taskName,
        String department,
        boolean hasCommittedBatch,
        String version
    ) {}

    public record TableReadiness(
        String schemaName,
        String tableName,
        boolean ready,
        boolean confirmedHistorically,
        boolean ingestionQueryFailed,
        String statusCode,
        String message,
        List<WriterTaskCommit> writers
    ) {
        public TableReadiness {
            writers = writers == null ? List.of() : List.copyOf(writers);
        }
    }

    @Transactional(readOnly = true)
    public List<TableReadiness> checkPhysicalTables(String tenantId, List<String> tableNames) {
        if (tableNames == null || tableNames.isEmpty()) {
            return List.of();
        }
        var runtime = loadRuntimeTarget();
        UUID dataSourceId = runtime.dataSourceId();
        String schema = runtime.schema();
        List<String> normalized = tableNames.stream()
            .filter(StringUtils::hasText)
            .map(t -> t.trim().toLowerCase(Locale.ROOT))
            .distinct()
            .toList();

        List<OdsIngestionEvidenceClient.TargetUsage> usages = List.of();
        boolean queryFailed = false;
        if (dataSourceId != null) {
            try {
                usages = ingestionEvidenceClient.queryPhysicalTableWriters(dataSourceId, schema, normalized);
            } catch (RuntimeException ex) {
                queryFailed = true;
            }
        }

        List<TableReadiness> results = new ArrayList<>(normalized.size());
        for (String table : normalized) {
            boolean confirmed = templateRepository.hasTableReadinessConfirmation(tenantId, dataSourceId, schema, table);
            List<WriterTaskCommit> writers = new ArrayList<>();
            boolean anyCommitted = false;
            for (OdsIngestionEvidenceClient.TargetUsage u : usages) {
                if (u.tableName() == null || !u.tableName().equalsIgnoreCase(table)) {
                    continue;
                }
                List<String> taskIds = u.taskIds() == null ? List.of() : u.taskIds();
                boolean committed = StringUtils.hasText(u.version()) || u.tasks() > 0;
                if (committed) {
                    anyCommitted = true;
                }
                if (taskIds.isEmpty()) {
                    writers.add(new WriterTaskCommit(null, u.taskName(), u.department(), committed, u.version()));
                } else {
                    for (String tid : taskIds) {
                        writers.add(new WriterTaskCommit(tid, u.taskName(), u.department(), committed, u.version()));
                    }
                }
            }
            boolean ready = confirmed || anyCommitted;
            String code = ready
                ? (confirmed ? "READY_CONFIRMED" : "READY_INGESTED")
                : (queryFailed ? "INGESTION_EVIDENCE_UNVERIFIED" : "AWAITING_INGESTION_BATCH");
            String msg = ready
                ? (confirmed ? "物理表 " + schema + "." + table + " 已确认历史数据就绪" : "物理表 " + schema + "." + table + " 已有接入提交批次")
                : (queryFailed
                    ? "接入批次记录暂未核实，可确认历史数据就绪后继续"
                    : "物理表 " + schema + "." + table + " 暂无已提交接入批次，请先运行接入任务或确认已有历史数据");
            results.add(new TableReadiness(schema, table, ready, confirmed, queryFailed, code, msg, writers));
        }
        return List.copyOf(results);
    }

    @Transactional
    public void confirmHistoricalReadiness(
        String tenantId,
        String schemaName,
        String tableName,
        String actor,
        String note
    ) {
        var runtime = loadRuntimeTarget();
        String effectiveSchema = StringUtils.hasText(schemaName) ? schemaName.trim().toLowerCase(Locale.ROOT) : runtime.schema();
        templateRepository.upsertTableReadinessConfirmation(
            tenantId,
            runtime.dataSourceId(),
            runtime.database(),
            effectiveSchema,
            tableName,
            null,
            actor,
            Instant.now(),
            note
        );
    }

    private RuntimeTarget loadRuntimeTarget() {
        if (dbtConfigService != null) {
            try {
                var cfg = dbtConfigService.loadRuntimeConfig();
                if (cfg != null) {
                    String schema = StringUtils.hasText(cfg.schema()) ? cfg.schema().trim().toLowerCase(Locale.ROOT) : "public";
                    String db = cfg.database() == null ? "" : cfg.database().trim();
                    return new RuntimeTarget(cfg.targetDataSourceId(), db, schema);
                }
            } catch (RuntimeException ignored) {}
        }
        return new RuntimeTarget(null, "", "public");
    }

    private record RuntimeTarget(UUID dataSourceId, String database, String schema) {}
}
