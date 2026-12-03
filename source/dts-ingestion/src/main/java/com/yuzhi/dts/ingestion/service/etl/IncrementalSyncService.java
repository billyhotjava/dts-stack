package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionIncrementalAudit;
import com.yuzhi.dts.ingestion.domain.IngestionIncrementalState;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionIncrementalAuditRepository;
import com.yuzhi.dts.ingestion.repository.IngestionIncrementalStateRepository;
import com.yuzhi.dts.ingestion.service.dto.IngestionIncrementalAuditDTO;
import com.yuzhi.dts.ingestion.service.dto.IngestionIncrementalAuditSummaryDTO;
import com.yuzhi.dts.ingestion.service.dto.IngestionIncrementalStateDTO;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class IncrementalSyncService {

    private static final Logger LOG = LoggerFactory.getLogger(IncrementalSyncService.class);
    private static final Pattern SAFE_SQL_IDENTIFIER = Pattern.compile("^[A-Za-z0-9_.$\"]+$");
    private static final String COMPOSITE_WATERMARK_SEP = "|";

    private final IngestionIncrementalStateRepository stateRepository;
    private final IngestionIncrementalAuditRepository auditRepository;
    private final IngestionSourceResolver sourceResolver;
    private final JdbcMetadataService jdbcMetadataService;
    private final ObjectMapper objectMapper;

    public IncrementalSyncService(
        IngestionIncrementalStateRepository stateRepository,
        IngestionIncrementalAuditRepository auditRepository,
        IngestionSourceResolver sourceResolver,
        JdbcMetadataService jdbcMetadataService,
        ObjectMapper objectMapper
    ) {
        this.stateRepository = stateRepository;
        this.auditRepository = auditRepository;
        this.sourceResolver = sourceResolver;
        this.jdbcMetadataService = jdbcMetadataService;
        this.objectMapper = objectMapper;
    }

    /** Captured outside the ingestion metadata transaction, then persisted before the external run starts. */
    public void prepareReadSnapshot(IngestionTask task, IngestionSourceResolver.ResolvedSource source,
        IngestionExecution execution) throws Exception {
        if (!isIncrementalTask(task) || isBackfill(execution)) return;
        if (isFileSourceType(task.getSourceType())) throw new IllegalStateException("文件源不支持增量同步，请改为全量同步");
        if (execution.getIncrementalReadSnapshot() != null) {
            readSnapshot(task, execution);
            return;
        }
        IncrementalConfig config = parseConfig(task);
        if (!StringUtils.hasText(config.column())) throw new IllegalStateException("增量同步缺少增量列配置");
        if (task.getSourceDataSourceId() == null) throw new IllegalStateException("增量同步缺少源数据源");
        if (hasQuerySql(task, source)) throw new IllegalStateException("增量同步暂不支持 querySql，请改为表模式并配置 readerWhere");
        List<String> tables = resolveSourceTables(task, source);
        if (tables.isEmpty()) throw new IllegalStateException("增量同步缺少源表配置");
        String baseWhere = resolveBaseWhere(task, source);
        IncrementalReplayPolicy replay = IncrementalReplayPolicy.of(task);
        boolean strictAppend = IncrementalReplayPolicy.isStrictAppend(task);
        var jdbcInfo = sourceResolver.resolveJdbcInfo(task.getSourceDataSourceId());
        IncrementalWatermarkSql.validate(config.type(), config.sourceTimeZone(), jdbcInfo.jdbcUrl());
        List<ReadRange> ranges = new ArrayList<>();
        for (String table : tables) {
            if (replay != null) try (Connection connection = jdbcMetadataService.openConnection(jdbcInfo)) {
                replay.validateSource(connection, table);
            }
            var state = stateRepository.findByTaskIdAndSourceTableIgnoreCase(task.getId(), table).orElse(null);
            String rawCheckpoint = state == null ? null : normalize(state.getLastSuccessWatermark());
            CompositeWatermark checkpointParts = splitCompositeWatermark(rawCheckpoint);
            String checkpoint = checkpointParts.watermark();
            String lower = checkpoint == null ? normalize(config.initialWatermark()) : checkpoint;
            String lastTieValue = checkpointParts.tieBreaker() != null
                ? checkpointParts.tieBreaker()
                : (checkpoint == null ? config.initialTieBreakerValue() : null);
            if (replay != null && checkpoint != null) lower = replay.lower(lower, config.type(), config.sourceTimeZone());
            boolean hasTieBreaker = StringUtils.hasText(config.tieBreakerColumn());
            boolean useTieBreakerLower = replay == null && hasTieBreaker && StringUtils.hasText(lastTieValue);
            // Safe lower bound:
            // - bounded_replay (lookback): inclusive >=
            // - tie-breaker with cursor: composite (col > W OR (col = W AND tie > T))
            // - confirmed strictly increasing append-only values: > the last completed batch, >= any configured starting value
            // - no declared policy or tie-breaker cursor: retain the existing inclusive boundary
            boolean boundaryInclusive = !useTieBreakerLower && !(strictAppend && checkpoint != null);
            String lowerWhere = IncrementalWatermarkSql.buildLowerBoundPredicate(
                config.column(),
                config.type(),
                lower,
                config.sourceTimeZone(),
                jdbcInfo.jdbcUrl(),
                boundaryInclusive,
                useTieBreakerLower ? config.tieBreakerColumn() : null,
                useTieBreakerLower ? config.tieBreakerType() : null,
                useTieBreakerLower ? lastTieValue : null
            );
            String queryWhere = combineWhere(baseWhere, lowerWhere);
            String upper = querySourceMaxWatermark(jdbcInfo, table, config.column(), queryWhere, config.type());
            String upperTie = null;
            if (upper != null && replay == null && hasTieBreaker) {
                upperTie = querySourceMaxTieBreaker(
                    jdbcInfo,
                    table,
                    config.column(),
                    config.type(),
                    upper,
                    config.tieBreakerColumn(),
                    config.tieBreakerType(),
                    queryWhere,
                    config.sourceTimeZone()
                );
            }
            String upperComposite = (replay == null && hasTieBreaker && StringUtils.hasText(upperTie))
                ? formatCompositeWatermark(upper, upperTie)
                : upper;
            String upperPredicate;
            if (upper == null) {
                upperPredicate = null;
            } else if (replay == null && hasTieBreaker && StringUtils.hasText(upperTie)) {
                String upperLit = IncrementalWatermarkSql.literal(config.type(), upper, config.sourceTimeZone(), jdbcInfo.jdbcUrl());
                String upperTieLit = IncrementalWatermarkSql.literal(config.tieBreakerType(), upperTie, config.sourceTimeZone(), jdbcInfo.jdbcUrl());
                upperPredicate = "(" + config.column() + " < " + upperLit
                    + " OR (" + config.column() + " = " + upperLit + " AND " + config.tieBreakerColumn() + " <= " + upperTieLit + "))";
            } else {
                upperPredicate = config.column() + " <= "
                    + IncrementalWatermarkSql.literal(config.type(), upper, config.sourceTimeZone(), jdbcInfo.jdbcUrl());
            }
            String boundedWhere = upper == null ? "1=0" : combineWhere(lowerWhere, upperPredicate);
            ranges.add(new ReadRange(table, rawCheckpoint, lower, upperComposite, combineWhere(baseWhere, boundedWhere)));
        }
        execution.setIncrementalReadSnapshot(objectMapper.valueToTree(new ReadSnapshot(1, task.getId(),
            task.getSourceDataSourceId(), execution.getTaskRevisionId(), execution.getEffectiveConfigChecksum(),
            config.column(), config.type(), Instant.now().toString(), ranges, config.sourceTimeZone(),
            config.tieBreakerColumn(), config.tieBreakerType())));
    }

    public Map<String, Object> buildReaderRuntimeOverrides(IngestionTask task,
        IngestionSourceResolver.ResolvedSource source, IngestionExecution execution) {
        if (!isIncrementalTask(task)) return Map.of();
        if (isFileSourceType(task.getSourceType())) throw new IllegalStateException("文件源不支持增量同步，请改为全量同步");
        ReadSnapshot snapshot = readSnapshot(task, execution);
        var expectedTables = snapshot.tables().stream().map(ReadRange::sourceTable).collect(java.util.stream.Collectors.toSet());
        if (!expectedTables.equals(new java.util.HashSet<>(resolveSourceTables(task, source)))) {
            throw new IllegalStateException("INCREMENTAL_READ_SCOPE_CHANGED：本次源表范围与已保存的抽取范围不一致");
        }
        Map<String, String> perTableWhere = new java.util.LinkedHashMap<>();
        Map<String, Set<String>> aliases = new java.util.LinkedHashMap<>();
        for (ReadRange range : snapshot.tables()) {
            String table = range.sourceTable();
            perTableWhere.put(table, range.where());
            perTableWhere.put(table.toLowerCase(Locale.ROOT), range.where());
            String stripped = stripSchema(table);
            aliases.computeIfAbsent(stripped, key -> new LinkedHashSet<>()).add(range.where());
            aliases.computeIfAbsent(stripped.toLowerCase(Locale.ROOT), key -> new LinkedHashSet<>()).add(range.where());
        }
        aliases.forEach((alias, conditions) -> {
            if (conditions.size() == 1) perTableWhere.putIfAbsent(alias, conditions.iterator().next());
        });
        IncrementalReplayPolicy replay = IncrementalReplayPolicy.of(task);
        return replay == null ? Map.of("_perTableWhere", perTableWhere)
            : Map.of("_perTableWhere", perTableWhere, "_incrementalWriteKeys", replay.keys());
    }

    private ReadSnapshot readSnapshot(IngestionTask task, IngestionExecution execution) {
        JsonNode raw = execution.getIncrementalReadSnapshot();
        if (raw == null) throw new IllegalStateException("INCREMENTAL_READ_SNAPSHOT_REQUIRED：缺少已保存的增量抽取范围，请重新执行");
        ReadSnapshot snapshot = objectMapper.convertValue(raw, ReadSnapshot.class);
        if (snapshot.schemaVersion() != 1 || !java.util.Objects.equals(task.getId(), snapshot.taskId()) ||
            !java.util.Objects.equals(task.getSourceDataSourceId(), snapshot.dataSourceId()) ||
            !java.util.Objects.equals(execution.getTaskRevisionId(), snapshot.taskRevisionId()) ||
            !java.util.Objects.equals(execution.getEffectiveConfigChecksum(), snapshot.configChecksum()) ||
            snapshot.tables() == null || snapshot.tables().isEmpty()) {
            throw new IllegalStateException("INCREMENTAL_READ_SNAPSHOT_INVALID：增量抽取范围与执行版本不一致");
        }
        return snapshot;
    }

    private boolean isBackfill(IngestionExecution execution) {
        return execution != null && "BACKFILL_RANGE".equalsIgnoreCase(normalize(execution.getTriggerMode()));
    }

    private String combineWhere(String first, String second) {
        if (!StringUtils.hasText(first)) return second;
        if (!StringUtils.hasText(second)) return first;
        return "(" + first + ") AND (" + second + ")";
    }

    public record ReadRange(String sourceTable, String checkpointWatermark, String lowerWatermark,
        String upperWatermark, String where) {}
    public record ReadSnapshot(int schemaVersion, Long taskId, java.util.UUID dataSourceId, Long taskRevisionId,
        String configChecksum, String column, String type, String capturedAt, List<ReadRange> tables, String sourceTimeZone,
        String tieBreakerColumn, String tieBreakerType) {
        public ReadSnapshot(int schemaVersion, Long taskId, java.util.UUID dataSourceId, Long taskRevisionId,
            String configChecksum, String column, String type, String capturedAt, List<ReadRange> tables) {
            this(schemaVersion, taskId, dataSourceId, taskRevisionId, configChecksum, column, type, capturedAt, tables, null, null, null);
        }

        public ReadSnapshot(int schemaVersion, Long taskId, java.util.UUID dataSourceId, Long taskRevisionId,
            String configChecksum, String column, String type, String capturedAt, List<ReadRange> tables, String sourceTimeZone) {
            this(schemaVersion, taskId, dataSourceId, taskRevisionId, configChecksum, column, type, capturedAt, tables, sourceTimeZone, null, null);
        }
    }

    public String validateBackfillWindow(IngestionTask task, String column, Instant windowStart, Instant windowEnd) {
        if (task == null || task.getId() == null) {
            throw new IllegalArgumentException("任务不存在");
        }
        if (!isIncrementalTask(task)) {
            throw new IllegalStateException("按时间范围补数仅支持增量任务");
        }
        if (isFileSourceType(task.getSourceType())) {
            throw new IllegalStateException("文件源不支持按时间范围补数");
        }
        if (windowStart == null || windowEnd == null) {
            throw new IllegalArgumentException("windowStart and windowEnd are required");
        }
        if (!windowStart.isBefore(windowEnd)) {
            throw new IllegalArgumentException("windowStart must be before windowEnd");
        }
        IncrementalConfig config = parseConfig(task);
        if (!isTimeWindowBackfillType(config.type())) {
            throw new IllegalStateException("按时间范围补数仅支持时间类型增量列；主键/数值增量请使用整批重跑");
        }
        String resolvedColumn = normalize(column);
        if (!StringUtils.hasText(resolvedColumn)) {
            resolvedColumn = config.column();
        }
        if (!StringUtils.hasText(resolvedColumn)) {
            throw new IllegalStateException("补数缺少增量列配置");
        }
        if (!SAFE_SQL_IDENTIFIER.matcher(resolvedColumn).matches()) {
            throw new IllegalStateException("补数字段包含非法字符");
        }
        return resolvedColumn;
    }

    public Map<String, Object> buildBackfillReaderRuntimeOverrides(
        IngestionTask task,
        IngestionSourceResolver.ResolvedSource resolvedSource,
        String column,
        Instant windowStart,
        Instant windowEnd
    ) throws Exception {
        String resolvedColumn = validateBackfillWindow(task, column, windowStart, windowEnd);
        if (hasQuerySql(task, resolvedSource)) {
            throw new IllegalStateException("按时间范围补数暂不支持 querySql，请改为表模式并配置 readerWhere");
        }
        IncrementalConfig config = parseConfig(task);
        List<String> sourceTables = resolveSourceTables(task, resolvedSource);
        if (sourceTables.isEmpty()) throw new IllegalStateException("INCREMENTAL_BACKFILL_TABLE_REQUIRED：补数缺少源表配置");
        String baseWhere = resolveBaseWhere(task, resolvedSource);
        var jdbcInfo = sourceResolver.resolveJdbcInfo(task.getSourceDataSourceId());
        IncrementalWatermarkSql.validate(config.type(), config.sourceTimeZone(), jdbcInfo.jdbcUrl());
        String lower = resolvedColumn + " >= " + IncrementalWatermarkSql.literal(config.type(),
            IncrementalWatermarkSql.fromInstant(config.type(), windowStart, config.sourceTimeZone()), config.sourceTimeZone(), jdbcInfo.jdbcUrl());
        String upper = resolvedColumn + " < " + IncrementalWatermarkSql.literal(config.type(),
            IncrementalWatermarkSql.fromInstant(config.type(), windowEnd, config.sourceTimeZone()), config.sourceTimeZone(), jdbcInfo.jdbcUrl());
        String backfillWhere = "(" + lower + ") AND (" + upper + ")";
        IncrementalReplayPolicy replay = IncrementalReplayPolicy.of(task);
        Map<String, String> perTableWhere = new java.util.LinkedHashMap<>();
        for (String sourceTable : sourceTables) {
            if (replay != null) try (Connection connection = jdbcMetadataService.openConnection(jdbcInfo)) {
                replay.validateSource(connection, sourceTable);
            }
            String combinedWhere = StringUtils.hasText(baseWhere)
                ? "(" + baseWhere + ") AND (" + backfillWhere + ")"
                : backfillWhere;
            perTableWhere.put(sourceTable, combinedWhere);
            perTableWhere.put(sourceTable.toLowerCase(Locale.ROOT), combinedWhere);
            String stripped = stripSchema(sourceTable);
            if (StringUtils.hasText(stripped)) {
                perTableWhere.put(stripped, combinedWhere);
                perTableWhere.put(stripped.toLowerCase(Locale.ROOT), combinedWhere);
            }
        }
        LOG.info(
            "[backfill] runtime where prepared task={} tables={} column={} window=[{}, {})",
            task.getId(),
            sourceTables.size(),
            resolvedColumn,
            windowStart,
            windowEnd
        );
        return replay == null ? Map.of("_perTableWhere", perTableWhere)
            : Map.of("_perTableWhere", perTableWhere, "_incrementalWriteKeys", replay.keys());
    }

    @org.springframework.transaction.annotation.Transactional
    public void updateCheckpointOnSuccess(IngestionTask task, IngestionExecution execution) {
        if (!isIncrementalTask(task) || execution == null || !"success".equalsIgnoreCase(execution.getStatus()) ||
            isBackfill(execution) || isFileSourceType(task.getSourceType())) return;
        if (execution.getIncrementalReadSnapshot() == null) {
            if (StringUtils.hasText(parseConfig(task).column())) {
                LOG.warn("[incremental] checkpoint not advanced code=INCREMENTAL_READ_SNAPSHOT_REQUIRED task={} execution={}; verify or rerun the historical execution",
                    task.getId(), execution.getId());
            }
            return;
        }
        ReadSnapshot snapshot = readSnapshot(task, execution);
        for (ReadRange range : snapshot.tables()) {
            if (!StringUtils.hasText(range.upperWatermark())) continue;
            var existing = stateRepository.findForCheckpointUpdate(task.getId(), range.sourceTable());
            var state = existing.orElseGet(IngestionIncrementalState::new);
            String before = normalize(state.getLastSuccessWatermark());
            if (StringUtils.hasText(execution.getExecutionId()) &&
                java.util.Objects.equals(state.getLastRunId(), execution.getExecutionId()) &&
                watermarksEqual(snapshot.type(), snapshot.tieBreakerType(), before, range.upperWatermark(), snapshot.sourceTimeZone())) continue;
            String after = before;
            boolean checkpointMatches = watermarksEqual(
                snapshot.type(),
                snapshot.tieBreakerType(),
                before,
                range.checkpointWatermark(),
                snapshot.sourceTimeZone()
            );
            if (checkpointMatches) {
                boolean advancesForward = before == null
                    || compareCompositeWatermarks(
                        snapshot.type(),
                        snapshot.tieBreakerType(),
                        range.upperWatermark(),
                        before,
                        snapshot.sourceTimeZone()
                    ) > 0;
                if (advancesForward) {
                    if (state.getId() == null) {
                        state.setTaskId(task.getId()); state.setSourceTable(range.sourceTable()); state.setCreatedAt(Instant.now());
                    }
                    after = range.upperWatermark();
                    state.setLastSuccessWatermark(after);
                    state.setLastRunId(execution.getExecutionId());
                    state.setUpdatedAt(Instant.now());
                    stateRepository.save(state);
                }
            } else {
                LOG.warn("[incremental] checkpoint preserved code=INCREMENTAL_CHECKPOINT_CHANGED task={} execution={} table={}",
                    task.getId(), execution.getId(), range.sourceTable());
            }
            IngestionIncrementalAudit audit = new IngestionIncrementalAudit();
            audit.setTaskId(task.getId()); audit.setExecutionId(execution.getId());
            audit.setExecutionRunId(execution.getExecutionId()); audit.setSourceTable(range.sourceTable());
            audit.setIncrementalColumn(snapshot.column()); audit.setBeforeWatermark(before); audit.setAfterWatermark(after);
            audit.setAdvanced(!watermarksEqual(snapshot.type(), snapshot.tieBreakerType(), before, after, snapshot.sourceTimeZone())); audit.setCreatedAt(Instant.now());
            auditRepository.save(audit);
        }
    }

    public void clearCheckpointByTaskId(Long taskId) {
        if (taskId == null) {
            return;
        }
        auditRepository.deleteByTaskId(taskId);
        stateRepository.deleteByTaskId(taskId);
    }

    public List<IngestionIncrementalStateDTO> listCheckpointStates(Long taskId) {
        if (taskId == null) {
            return List.of();
        }
        return stateRepository.findByTaskIdOrderByUpdatedAtDescSourceTableAsc(taskId).stream().map(state -> {
            IngestionIncrementalStateDTO dto = new IngestionIncrementalStateDTO();
            dto.setId(state.getId());
            dto.setTaskId(state.getTaskId());
            dto.setSourceTable(state.getSourceTable());
            dto.setLastSuccessWatermark(state.getLastSuccessWatermark());
            dto.setLastRunId(state.getLastRunId());
            dto.setUpdatedAt(state.getUpdatedAt());
            dto.setCreatedAt(state.getCreatedAt());
            return dto;
        }).toList();
    }

    public List<IngestionIncrementalAuditDTO> listCheckpointAudits(Long taskId, Long executionId) {
        if (taskId == null) {
            return List.of();
        }
        List<IngestionIncrementalAudit> audits = executionId == null
            ? auditRepository.findByTaskIdOrderByCreatedAtDescSourceTableAsc(taskId)
            : auditRepository.findByTaskIdAndExecutionIdOrderByCreatedAtDescSourceTableAsc(taskId, executionId);
        return audits.stream().limit(500).map(this::toAuditDto).toList();
    }

    public Page<IngestionIncrementalAuditDTO> listCheckpointAuditsPage(
        Long taskId,
        Long executionId,
        Collection<Long> executionIds,
        Instant from,
        Instant to,
        Pageable pageable,
        String tableName,
        String status
    ) {
        if (taskId == null) {
            return Page.empty();
        }
        Pageable effectivePageable = pageable;
        if (effectivePageable == null || effectivePageable.isUnpaged()) {
            effectivePageable = org.springframework.data.domain.PageRequest.of(
                0,
                100,
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("sourceTable"))
            );
        }
        Specification<IngestionIncrementalAudit> spec = buildAuditSpec(taskId, executionId, executionIds, from, to, tableName, status);
        Page<IngestionIncrementalAudit> page = auditRepository.findAll(spec, effectivePageable);
        List<IngestionIncrementalAuditDTO> content = page.getContent().stream().map(this::toAuditDto).toList();
        return new PageImpl<>(content, page.getPageable(), page.getTotalElements());
    }

    public IngestionIncrementalAuditSummaryDTO summarizeCheckpointAudits(
        Long taskId,
        Long executionId,
        Collection<Long> executionIds,
        Instant from,
        Instant to,
        String tableName,
        String status
    ) {
        if (taskId == null) {
            return new IngestionIncrementalAuditSummaryDTO();
        }
        Specification<IngestionIncrementalAudit> spec = buildAuditSpec(taskId, executionId, executionIds, from, to, tableName, status);
        List<IngestionIncrementalAudit> audits = auditRepository.findAll(spec, Sort.by(Sort.Order.desc("createdAt")));
        IngestionIncrementalAuditSummaryDTO summary = new IngestionIncrementalAuditSummaryDTO();
        long total = audits.size();
        long advanced = audits.stream().filter(audit -> Boolean.TRUE.equals(audit.getAdvanced())).count();
        long unchanged = Math.max(0, total - advanced);
        summary.setTotal(total);
        summary.setAdvanced(advanced);
        summary.setUnchanged(unchanged);
        summary.setAdvancedRate(total <= 0 ? 0 : (int) Math.round((advanced * 100.0d) / total));
        return summary;
    }

    private Specification<IngestionIncrementalAudit> buildAuditSpec(
        Long taskId,
        Long executionId,
        Collection<Long> executionIds,
        Instant from,
        Instant to,
        String tableName,
        String status
    ) {
        Specification<IngestionIncrementalAudit> spec = (root, query, cb) -> cb.equal(root.get("taskId"), taskId);
        if (executionId != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("executionId"), executionId));
        } else if (executionIds != null && !executionIds.isEmpty()) {
            spec = spec.and((root, query, cb) -> root.get("executionId").in(executionIds));
        }
        if (from != null) {
            spec = spec.and((root, query, cb) -> cb.greaterThanOrEqualTo(root.get("createdAt"), from));
        }
        if (to != null) {
            spec = spec.and((root, query, cb) -> cb.lessThanOrEqualTo(root.get("createdAt"), to));
        }
        String normalizedTableName = normalize(tableName);
        if (StringUtils.hasText(normalizedTableName)) {
            spec =
                spec.and((root, query, cb) ->
                    cb.like(cb.lower(root.get("sourceTable")), "%" + normalizedTableName.toLowerCase(Locale.ROOT) + "%")
                );
        }
        Boolean advancedFilter = parseAdvancedStatus(status);
        if (advancedFilter != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("advanced"), advancedFilter));
        }
        return spec;
    }

    private Boolean parseAdvancedStatus(String status) {
        String normalized = normalize(status);
        if (!StringUtils.hasText(normalized)) {
            return null;
        }
        String lower = normalized.toLowerCase(Locale.ROOT);
        if ("advanced".equals(lower) || "changed".equals(lower) || "advanced_only".equals(lower)) {
            return Boolean.TRUE;
        }
        if ("unchanged".equals(lower) || "stale".equals(lower) || "unchanged_only".equals(lower)) {
            return Boolean.FALSE;
        }
        return null;
    }

    private IngestionIncrementalAuditDTO toAuditDto(IngestionIncrementalAudit audit) {
        IngestionIncrementalAuditDTO dto = new IngestionIncrementalAuditDTO();
        dto.setId(audit.getId());
        dto.setTaskId(audit.getTaskId());
        dto.setExecutionId(audit.getExecutionId());
        dto.setExecutionRunId(audit.getExecutionRunId());
        dto.setSourceTable(audit.getSourceTable());
        dto.setIncrementalColumn(audit.getIncrementalColumn());
        dto.setBeforeWatermark(audit.getBeforeWatermark());
        dto.setAfterWatermark(audit.getAfterWatermark());
        dto.setAdvanced(audit.getAdvanced());
        dto.setCreatedAt(audit.getCreatedAt());
        return dto;
    }

    private boolean isIncrementalTask(IngestionTask task) {
        return task != null && "incremental".equalsIgnoreCase(normalize(task.getSyncMode()));
    }

    private boolean hasQuerySql(IngestionTask task, IngestionSourceResolver.ResolvedSource resolvedSource) {
        Map<String, Object> sourceConfig = jsonToMap(task == null ? null : task.getSourceConfig());
        if (hasNonEmpty(sourceConfig.get("querySql"))) {
            return true;
        }
        if (resolvedSource == null || resolvedSource.readerConfig() == null) {
            return false;
        }
        return hasNonEmpty(resolvedSource.readerConfig().get("querySql"));
    }

    private boolean hasNonEmpty(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof String str) {
            return StringUtils.hasText(str);
        }
        if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                if (item != null && StringUtils.hasText(item.toString())) {
                    return true;
                }
            }
        }
        return false;
    }

    private String resolveBaseWhere(IngestionTask task, IngestionSourceResolver.ResolvedSource resolvedSource) {
        Map<String, Object> sourceConfig = jsonToMap(task == null ? null : task.getSourceConfig());
        String where = normalize(sourceConfig.get("where"));
        if (StringUtils.hasText(where)) {
            return where;
        }
        if (resolvedSource == null || resolvedSource.readerConfig() == null) {
            return null;
        }
        return normalize(resolvedSource.readerConfig().get("where"));
    }

    private String querySourceMaxTieBreaker(
        JdbcMetadataService.JdbcConnectionInfo jdbcInfo,
        String sourceTable,
        String watermarkColumn,
        String watermarkType,
        String upperWatermark,
        String tieBreakerColumn,
        String tieBreakerType,
        String queryWhere,
        String sourceTimeZone
    ) throws Exception {
        if (!SAFE_SQL_IDENTIFIER.matcher(sourceTable).matches()
            || !SAFE_SQL_IDENTIFIER.matcher(watermarkColumn).matches()
            || !SAFE_SQL_IDENTIFIER.matcher(tieBreakerColumn).matches()) {
            throw new IllegalStateException("增量表名或列名包含非法字符");
        }
        String eqPredicate = watermarkColumn + " = "
            + IncrementalWatermarkSql.literal(watermarkType, upperWatermark, sourceTimeZone, jdbcInfo.jdbcUrl());
        String fullWhere = combineWhere(queryWhere, eqPredicate);
        return querySourceMaxWatermark(jdbcInfo, sourceTable, tieBreakerColumn, fullWhere, tieBreakerType);
    }

    private String querySourceMaxWatermark(JdbcMetadataService.JdbcConnectionInfo jdbcInfo, String sourceTable, String column, String where, String type) throws Exception {
        if (!SAFE_SQL_IDENTIFIER.matcher(sourceTable).matches() || !SAFE_SQL_IDENTIFIER.matcher(column).matches()) {
            throw new IllegalStateException("增量表名或列名包含非法字符");
        }
        try (Connection connection = jdbcMetadataService.openConnection(jdbcInfo);
             Statement stmt = connection.createStatement()) {
            stmt.setQueryTimeout(JdbcConnectionTimeouts.queryTimeoutSeconds(jdbcInfo));
            try (ResultSet rs = stmt.executeQuery("SELECT MAX(" + column + ") FROM " + sourceTable
                + (StringUtils.hasText(where) ? " WHERE " + where : ""))) {
                if (!rs.next()) return null;
                Object value = switch (IncrementalWatermarkSql.type(type)) {
                    case "datetime" -> {
                        java.time.LocalDateTime ldt = rs.getObject(1, java.time.LocalDateTime.class);
                        yield ldt == null ? null : java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(ldt);
                    }
                    case "date" -> rs.getObject(1, java.time.LocalDate.class);
                    case "timestamptz" -> {
                        java.time.OffsetDateTime odt = rs.getObject(1, java.time.OffsetDateTime.class);
                        yield odt == null ? null : odt.toInstant();
                    }
                    case "number" -> rs.getBigDecimal(1);
                    default -> rs.getString(1);
                };
                return value == null ? null : value.toString();
            }
        }
    }

    private List<String> resolveSourceTables(IngestionTask task, IngestionSourceResolver.ResolvedSource resolvedSource) {
        List<String> tables = extractSourceTablesFromMapping(task == null ? null : task.getTableMapping());
        if (tables.isEmpty()) tables = extractTables(jsonToMap(task == null ? null : task.getSourceConfig()));
        if (tables.isEmpty() && resolvedSource != null) tables = extractTables(resolvedSource.readerConfig());
        return tables.stream()
            .map(this::normalize)
            .filter(StringUtils::hasText)
            .distinct()
            .toList();
    }

    private List<String> extractSourceTablesFromMapping(JsonNode mappingNode) {
        if (mappingNode == null || !mappingNode.isArray()) {
            return List.of();
        }
        LinkedHashSet<String> tables = new LinkedHashSet<>();
        for (JsonNode item : mappingNode) {
            if (item == null || item.isNull()) {
                continue;
            }
            String source = normalize(item.get("source"));
            if (StringUtils.hasText(source)) {
                tables.add(source);
            }
        }
        return List.copyOf(tables);
    }

    private List<String> extractTables(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> tables = new LinkedHashSet<>();
        collectTables(config.get("table"), tables);
        collectTables(config.get("tables"), tables);
        Object connObj = config.get("connection");
        if (connObj instanceof Map<?, ?> map) {
            collectTables(map.get("table"), tables);
            collectTables(map.get("tables"), tables);
        } else if (connObj instanceof Iterable<?> iterable) {
            for (Object entry : iterable) {
                if (entry instanceof Map<?, ?> map) {
                    collectTables(map.get("table"), tables);
                    collectTables(map.get("tables"), tables);
                }
            }
        }
        return List.copyOf(tables);
    }

    private void collectTables(Object tableObj, LinkedHashSet<String> sink) {
        if (tableObj == null || sink == null) {
            return;
        }
        if (tableObj instanceof String str) {
            String normalized = normalize(str);
            if (StringUtils.hasText(normalized)) {
                sink.add(normalized);
            }
            return;
        }
        if (tableObj instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                if (item == null) {
                    continue;
                }
                String normalized = normalize(item);
                if (StringUtils.hasText(normalized)) {
                    sink.add(normalized);
                }
            }
        }
    }

    private String stripSchema(String table) {
        String normalized = normalize(table);
        if (!StringUtils.hasText(normalized)) {
            return normalized;
        }
        int idx = normalized.lastIndexOf('.');
        if (idx > -1 && idx < normalized.length() - 1) {
            return normalized.substring(idx + 1);
        }
        return normalized;
    }

    private IncrementalConfig parseConfig(IngestionTask task) {
        Map<String, Object> raw = jsonToMap(task == null ? null : task.getSyncConfig());
        String column = normalize(raw.get("incrementalColumn"));
        String type = normalize(raw.get("incrementalType"));
        String initial = normalize(raw.get("initialWatermark"));
        if (!StringUtils.hasText(type)) {
            type = "datetime";
        }
        Map<String, Object> policyMap = raw.get("incrementalPolicy") instanceof Map<?, ?> map
            ? toStringObjectMap(map)
            : Map.of();
        String tieBreakerColumn = firstNonBlank(
            normalize(raw.get("tieBreakerColumn")),
            normalize(raw.get("incrementalTieBreakerColumn")),
            normalize(policyMap.get("tieBreakerColumn"))
        );
        String rawTieType = firstNonBlank(
            normalize(raw.get("tieBreakerType")),
            normalize(raw.get("incrementalTieBreakerType")),
            normalize(policyMap.get("tieBreakerType"))
        );
        String tieBreakerType = StringUtils.hasText(rawTieType) ? IncrementalWatermarkSql.type(rawTieType) : "number";
        String initialTie = firstNonBlank(
            normalize(raw.get("initialTieBreakerValue")),
            normalize(raw.get("lastTieBreakerValue")),
            normalize(policyMap.get("initialTieBreakerValue"))
        );
        return new IncrementalConfig(
            column,
            IncrementalWatermarkSql.type(type),
            initial,
            normalize(raw.get("sourceTimeZone")),
            tieBreakerColumn,
            tieBreakerType,
            initialTie
        );
    }

    private Map<String, Object> toStringObjectMap(Map<?, ?> raw) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        raw.forEach((k, v) -> {
            if (k != null) out.put(String.valueOf(k), v);
        });
        return out;
    }

    private String firstNonBlank(String... values) {
        if (values == null) return null;
        for (String v : values) {
            if (StringUtils.hasText(v)) return v;
        }
        return null;
    }

    private Map<String, Object> jsonToMap(JsonNode node) {
        if (node == null || node.isNull()) {
            return Map.of();
        }
        try {
            return objectMapper.convertValue(node, new TypeReference<Map<String, Object>>() {});
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private boolean isFileSourceType(String sourceType) {
        String normalized = normalize(sourceType);
        if (!StringUtils.hasText(normalized)) {
            return false;
        }
        String lower = normalized.toLowerCase(Locale.ROOT);
        return "excel".equals(lower) || "csv".equals(lower) || "excelreader".equals(lower) || "txtfilereader".equals(lower);
    }

    private boolean isTimeWindowBackfillType(String type) {
        return Set.of("datetime", "date", "timestamptz").contains(IncrementalWatermarkSql.type(type));
    }

    private boolean watermarksEqual(String type, String tieType, String left, String right, String sourceTimeZone) {
        if (left == null && right == null) {
            return true;
        }
        if (left == null || right == null) {
            return false;
        }
        try {
            return compareCompositeWatermarks(type, tieType, left, right, sourceTimeZone) == 0;
        } catch (RuntimeException ex) {
            return java.util.Objects.equals(left, right);
        }
    }

    private int compareCompositeWatermarks(String type, String tieType, String left, String right, String sourceTimeZone) {
        if (left == null && right == null) return 0;
        if (left == null) return -1;
        if (right == null) return 1;
        CompositeWatermark l = splitCompositeWatermark(left);
        CompositeWatermark r = splitCompositeWatermark(right);
        int cmp = IncrementalWatermarkSql.compareWatermarks(type, l.watermark(), r.watermark(), sourceTimeZone);
        if (cmp != 0) {
            return cmp;
        }
        if (l.tieBreaker() == null && r.tieBreaker() == null) {
            return 0;
        }
        if (l.tieBreaker() == null) return -1;
        if (r.tieBreaker() == null) return 1;
        String resolvedTieType = StringUtils.hasText(tieType) ? tieType : "number";
        return IncrementalWatermarkSql.compareWatermarks(resolvedTieType, l.tieBreaker(), r.tieBreaker(), sourceTimeZone);
    }

    private CompositeWatermark splitCompositeWatermark(String raw) {
        String normalized = normalize(raw);
        if (normalized == null) {
            return new CompositeWatermark(null, null);
        }
        int sep = normalized.indexOf(COMPOSITE_WATERMARK_SEP);
        if (sep < 0) {
            return new CompositeWatermark(normalized, null);
        }
        String wm = normalize(normalized.substring(0, sep));
        String tie = normalize(normalized.substring(sep + 1));
        return new CompositeWatermark(wm, tie);
    }

    private String formatCompositeWatermark(String watermark, String tieBreaker) {
        String wm = normalize(watermark);
        if (wm == null) return null;
        String tie = normalize(tieBreaker);
        return tie == null ? wm : wm + COMPOSITE_WATERMARK_SEP + tie;
    }

    private String normalize(Object value) {
        if (value == null) {
            return null;
        }
        String raw = value instanceof JsonNode node ? node.asText(null) : value.toString();
        String text = raw == null ? null : raw.trim();
        return StringUtils.hasText(text) ? text : null;
    }

    private record CompositeWatermark(String watermark, String tieBreaker) {}

    private record IncrementalConfig(
        String column,
        String type,
        String initialWatermark,
        String sourceTimeZone,
        String tieBreakerColumn,
        String tieBreakerType,
        String initialTieBreakerValue
    ) {}
}
