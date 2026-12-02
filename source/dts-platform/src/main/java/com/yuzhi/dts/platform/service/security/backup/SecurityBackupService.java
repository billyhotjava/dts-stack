package com.yuzhi.dts.platform.service.security.backup;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.security.SecurityBackupPlan;
import com.yuzhi.dts.platform.domain.security.SecurityBackupRun;
import com.yuzhi.dts.platform.domain.security.SecurityDisasterRecoveryDrill;
import com.yuzhi.dts.platform.repository.security.SecurityBackupPlanRepository;
import com.yuzhi.dts.platform.repository.security.SecurityBackupRunRepository;
import com.yuzhi.dts.platform.repository.security.SecurityDisasterRecoveryDrillRepository;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@Transactional
public class SecurityBackupService {

    private static final int DEFAULT_EXECUTION_TIMEOUT_SECONDS = 600;
    private static final int MAX_INCREMENTAL_CHAIN_DEPTH = 64;

    private final SecurityBackupPlanRepository planRepository;
    private final SecurityBackupRunRepository runRepository;
    private final SecurityDisasterRecoveryDrillRepository drillRepository;
    private final ObjectMapper objectMapper;
    private final BackupCommandExecutor commandExecutor;
    private final JdbcBackupSnapshotExecutor snapshotExecutor;

    public SecurityBackupService(
        SecurityBackupPlanRepository planRepository,
        SecurityBackupRunRepository runRepository,
        SecurityDisasterRecoveryDrillRepository drillRepository,
        ObjectMapper objectMapper
    ) {
        this(planRepository, runRepository, drillRepository, objectMapper, null, null);
    }

    public SecurityBackupService(
        SecurityBackupPlanRepository planRepository,
        SecurityBackupRunRepository runRepository,
        SecurityDisasterRecoveryDrillRepository drillRepository,
        ObjectMapper objectMapper,
        @Nullable BackupCommandExecutor commandExecutor
    ) {
        this(planRepository, runRepository, drillRepository, objectMapper, commandExecutor, null);
    }

    @Autowired
    public SecurityBackupService(
        SecurityBackupPlanRepository planRepository,
        SecurityBackupRunRepository runRepository,
        SecurityDisasterRecoveryDrillRepository drillRepository,
        ObjectMapper objectMapper,
        @Nullable BackupCommandExecutor commandExecutor,
        @Nullable JdbcBackupSnapshotExecutor snapshotExecutor
    ) {
        this.planRepository = planRepository;
        this.runRepository = runRepository;
        this.drillRepository = drillRepository;
        this.objectMapper = objectMapper;
        this.commandExecutor = commandExecutor;
        this.snapshotExecutor = snapshotExecutor;
    }

    @Transactional(readOnly = true)
    public List<SecurityBackupPlan> listPlans() {
        return planRepository.findAll();
    }

    public SecurityBackupPlan createPlan(SecurityBackupPlan plan) {
        if (plan == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        normalizePlan(plan);
        if (!StringUtils.hasText(plan.getTargetKey())) {
            throw new IllegalArgumentException("targetKey 不能为空");
        }
        if (!StringUtils.hasText(plan.getTitle())) {
            throw new IllegalArgumentException("title 不能为空");
        }
        plan.setId(null);
        if (plan.getEnabled() == null) {
            plan.setEnabled(Boolean.TRUE);
        }
        return planRepository.save(plan);
    }

    public SecurityBackupPlan updatePlan(UUID id, SecurityBackupPlan patch) {
        SecurityBackupPlan existing = planRepository.findById(id).orElseThrow(() -> new IllegalArgumentException("备份策略不存在"));
        if (patch == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        if (StringUtils.hasText(patch.getTargetKey())) {
            existing.setTargetKey(trimToLen(patch.getTargetKey(), 64));
        }
        if (StringUtils.hasText(patch.getTitle())) {
            existing.setTitle(trimToLen(patch.getTitle(), 128));
        }
        if (patch.getDescription() != null) {
            existing.setDescription(trimToLen(patch.getDescription(), 512));
        }
        if (patch.getSchedule() != null) {
            existing.setSchedule(trimToLen(patch.getSchedule(), 128));
        }
        if (patch.getRetentionDays() != null) {
            existing.setRetentionDays(patch.getRetentionDays());
        }
        if (patch.getEnabled() != null) {
            existing.setEnabled(patch.getEnabled());
        }
        if (patch.getNotes() != null) {
            existing.setNotes(trimToLen(patch.getNotes(), 2048));
        }
        if (StringUtils.hasText(patch.getBackupType())) {
            existing.setBackupType(normalizeBackupType(patch.getBackupType()));
        }
        if (StringUtils.hasText(patch.getScopeType())) {
            existing.setScopeType(normalizeScopeType(patch.getScopeType()));
        }
        if (patch.getCronExpression() != null) {
            existing.setCronExpression(trimToLen(patch.getCronExpression(), 128));
        }
        if (patch.getStoragePath() != null) {
            existing.setStoragePath(trimToLen(patch.getStoragePath(), 512));
        }
        return planRepository.save(existing);
    }

    public SecurityBackupRun triggerPlan(UUID planId, String actor) {
        SecurityBackupPlan plan = planRepository.findById(planId).orElseThrow(() -> new IllegalArgumentException("备份策略不存在"));
        Instant startedAt = Instant.now();
        String backupType = normalizeBackupType(plan.getBackupType());
        String scopeType = normalizeScopeType(plan.getScopeType());
        String storageBase = StringUtils.hasText(plan.getStoragePath()) ? plan.getStoragePath().trim() : "/var/backups/dts";
        String safeTargetKey = sanitizePathSegment(plan.getTargetKey());
        String uniqueSuffix = UUID.randomUUID().toString().substring(0, 8);
        String fileName =
            safeTargetKey + "-" + backupType.toLowerCase(Locale.ROOT) + "-" + startedAt.getEpochSecond() + "-" + uniqueSuffix + ".bak";
        Path targetArtifactPath = Path.of(storageBase, fileName);
        String triggeredBy = StringUtils.hasText(actor) ? actor.trim() : "scheduler";

        UUID baseRunId = null;
        String baseArtifactUri = null;
        String baseChecksum = null;
        Instant sinceTimestamp = null;
        if ("INCREMENTAL".equals(backupType)) {
            SecurityBackupRun parentRun = findLatestSuccessfulRun(planId);
            if (parentRun != null) {
                baseRunId = parentRun.getId();
                baseArtifactUri = parentRun.getArtifactUri();
                baseChecksum = extractChecksum(parseDetailsMap(parentRun.getDetailsJson()));
                sinceTimestamp = parentRun.getFinishedAt() != null ? parentRun.getFinishedAt() : parentRun.getStartedAt();
            }
        }

        BackupCommandExecutor.BackupExecutionResult execResult;
        if (commandExecutor == null) {
            execResult = new BackupCommandExecutor.BackupExecutionResult(
                -1,
                false,
                "",
                "",
                targetArtifactPath,
                "未配置备份执行器 BackupCommandExecutor，无法执行备份"
            );
        } else {
            BackupCommandExecutor.BackupExecutionRequest req = new BackupCommandExecutor.BackupExecutionRequest(
                plan.getId(),
                plan.getTargetKey(),
                backupType,
                scopeType,
                targetArtifactPath,
                plan.getRetentionDays(),
                DEFAULT_EXECUTION_TIMEOUT_SECONDS,
                baseRunId,
                baseArtifactUri,
                baseChecksum,
                sinceTimestamp
            );
            try {
                execResult = commandExecutor.execute(req);
                if (execResult == null) {
                    execResult = new BackupCommandExecutor.BackupExecutionResult(
                        -1,
                        false,
                        "",
                        "",
                        targetArtifactPath,
                        "备份执行器返回空结果"
                    );
                }
            } catch (Exception ex) {
                execResult = new BackupCommandExecutor.BackupExecutionResult(
                    -1,
                    false,
                    "",
                    "",
                    targetArtifactPath,
                    "执行备份命令发生异常：" + (StringUtils.hasText(ex.getMessage()) ? ex.getMessage() : ex.getClass().getSimpleName())
                );
            }
        }

        Path resolvedArtifact = execResult.producedArtifactPath() != null ? execResult.producedArtifactPath() : targetArtifactPath;
        String finalResult = "FAILED";
        String finalArtifactUri = null;
        String errorMessage = null;
        Long artifactSizeBytes = null;
        String artifactSha256 = null;

        if (!execResult.succeededProcess()) {
            errorMessage = StringUtils.hasText(execResult.errorMessage())
                ? execResult.errorMessage().trim()
                : (execResult.timedOut() ? "备份命令执行超时" : "备份命令执行失败，退出码=" + execResult.exitCode());
        } else if (resolvedArtifact == null || !Files.exists(resolvedArtifact) || !Files.isRegularFile(resolvedArtifact)) {
            errorMessage = "备份命令返回退出码 0，但未产出有效备份文件：" + resolvedArtifact;
        } else {
            try {
                long size = Files.size(resolvedArtifact);
                if (size <= 0L) {
                    errorMessage = "备份制品文件为空（0 字节）：" + resolvedArtifact;
                } else {
                    artifactSha256 = computeFileSha256(resolvedArtifact);
                    artifactSizeBytes = size;
                    finalArtifactUri = resolvedArtifact.toAbsolutePath().toString();
                    finalResult = "SUCCESS";
                }
            } catch (Exception ex) {
                errorMessage = "校验备份制品文件失败：" + ex.getMessage();
            }
        }

        Instant finishedAt = Instant.now();
        Map<String, Object> execMeta = execResult.metadata() != null ? execResult.metadata() : Map.of();
        String engine = text(execMeta.get("engine"));
        if (!StringUtils.hasText(engine)) {
            engine = "EXTERNAL_COMMAND";
        }
        String effectiveMode = text(execMeta.get("effectiveMode"));
        if (!StringUtils.hasText(effectiveMode)) {
            effectiveMode = "INCREMENTAL".equals(backupType) && baseRunId == null ? "FULL_BASELINE" : backupType;
        }
        Long tableCount = numberVal(execMeta.get("tableCount"));
        Long totalRows = numberVal(execMeta.get("totalRows"));
        String recordedParentRunId = text(execMeta.get("parentRunId"));
        if (!StringUtils.hasText(recordedParentRunId) && baseRunId != null && "INCREMENTAL".equals(effectiveMode)) {
            recordedParentRunId = baseRunId.toString();
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("engine", engine);
        details.put("backupType", backupType);
        details.put("effectiveMode", effectiveMode);
        details.put("scopeType", scopeType);
        details.put("triggeredBy", triggeredBy);
        details.put("schedule", plan.getCronExpression() != null ? plan.getCronExpression() : Objects.toString(plan.getSchedule(), ""));
        details.put("exitCode", execResult.exitCode());
        details.put("timedOut", execResult.timedOut());
        details.put("attemptedArtifactPath", resolvedArtifact != null ? resolvedArtifact.toAbsolutePath().toString() : null);
        if (artifactSizeBytes != null) {
            details.put("artifactSizeBytes", artifactSizeBytes);
        }
        if (artifactSha256 != null) {
            details.put("sha256", artifactSha256);
        }
        if (tableCount != null) {
            details.put("tableCount", tableCount);
        }
        if (totalRows != null) {
            details.put("totalRows", totalRows);
        }
        if (execMeta.containsKey("truncatedTables")) {
            details.put("truncatedTables", execMeta.get("truncatedTables"));
        }
        if (execMeta.containsKey("storageFallbackUsed")) {
            details.put("storageFallbackUsed", execMeta.get("storageFallbackUsed"));
        }
        if (execMeta.containsKey("requestedStoragePath")) {
            details.put("requestedStoragePath", execMeta.get("requestedStoragePath"));
        }
        if (StringUtils.hasText(recordedParentRunId)) {
            details.put("parentRunId", recordedParentRunId);
            String pUri = text(execMeta.get("parentArtifactUri"));
            details.put("parentArtifactUri", StringUtils.hasText(pUri) ? pUri : baseArtifactUri);
            String pSha = text(execMeta.get("parentChecksum"));
            details.put("parentChecksum", StringUtils.hasText(pSha) ? pSha : baseChecksum);
            if (sinceTimestamp != null) {
                details.put("sinceTimestamp", sinceTimestamp.toString());
            }
        }
        if (StringUtils.hasText(errorMessage)) {
            details.put("errorMessage", trimToLen(errorMessage, 1024));
        }
        if (StringUtils.hasText(execResult.stdout())) {
            details.put("stdout", trimToLen(execResult.stdout(), 2048));
        }
        if (StringUtils.hasText(execResult.stderr())) {
            details.put("stderr", trimToLen(execResult.stderr(), 2048));
        }

        String executionNotes = buildExecutionNotes(
            engine,
            effectiveMode,
            tableCount,
            totalRows,
            recordedParentRunId,
            artifactSha256,
            finalResult
        );
        details.put("notes", executionNotes);

        String summary;
        if ("SUCCESS".equals(finalResult)) {
            if (tableCount != null && totalRows != null) {
                summary = String.format(
                    "完成 %s 备份（引擎=%s，模式=%s，范围=%s，表=%d，行=%d，大小=%d 字节，SHA-256=%s，触发人=%s%s）",
                    backupType,
                    engine,
                    effectiveMode,
                    scopeType,
                    tableCount,
                    totalRows,
                    artifactSizeBytes,
                    artifactSha256,
                    triggeredBy,
                    StringUtils.hasText(recordedParentRunId) ? "，父节点=" + recordedParentRunId : ""
                );
            } else {
                summary = String.format(
                    "完成 %s 备份（引擎=%s，范围=%s，大小=%d 字节，SHA-256=%s，触发人=%s）",
                    backupType,
                    engine,
                    scopeType,
                    artifactSizeBytes,
                    artifactSha256,
                    triggeredBy
                );
            }
        } else {
            summary = String.format(
                "执行 %s 备份失败（范围=%s，触发人=%s）：%s",
                backupType,
                scopeType,
                triggeredBy,
                errorMessage
            );
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("result", finalResult);
        body.put("startedAt", startedAt.toString());
        body.put("finishedAt", finishedAt.toString());
        body.put("artifactUri", finalArtifactUri);
        body.put("summary", summary);
        body.put("details", details);

        plan.setLastTriggeredAt(startedAt);
        plan.setNotes(trimToLen(executionNotes, 2048));
        planRepository.save(plan);
        return recordRun(planId, body);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> verifyRun(UUID runId) {
        SecurityBackupRun run = runRepository.findById(runId).orElseThrow(() -> new IllegalArgumentException("备份运行记录不存在：" + runId));
        if (!"SUCCESS".equalsIgnoreCase(run.getResult())) {
            throw new IllegalArgumentException("仅支持对成功完成的备份记录执行校验，当前状态：" + run.getResult());
        }
        List<SecurityBackupRun> chain = resolveRunChain(run);
        return resolveSnapshotExecutor().verifyAndRestore(run, chain, true);
    }

    public Map<String, Object> restoreRun(UUID runId, boolean dryRun, String actor) {
        return restoreRun(runId, dryRun, actor, null);
    }

    public Map<String, Object> restoreRun(UUID runId, boolean dryRun, String actor, @Nullable String targetSchema) {
        SecurityBackupRun run = runRepository.findById(runId).orElseThrow(() -> new IllegalArgumentException("备份运行记录不存在：" + runId));
        if (!"SUCCESS".equalsIgnoreCase(run.getResult())) {
            throw new IllegalArgumentException("仅支持对成功完成的备份记录执行恢复验证，当前状态：" + run.getResult());
        }
        Instant drillStartedAt = Instant.now();
        String operator = StringUtils.hasText(actor) ? actor.trim() : "system";
        List<SecurityBackupRun> chain = resolveRunChain(run);
        Map<String, Object> report = resolveSnapshotExecutor().verifyAndRestore(run, chain, dryRun, targetSchema);

        Instant backupTime = run.getFinishedAt() != null ? run.getFinishedAt() : run.getStartedAt();
        int rpoMinutes = backupTime != null
            ? (int) Math.max(0L, Math.min(Integer.MAX_VALUE, Duration.between(backupTime, drillStartedAt).toMinutes()))
            : 0;
        int rtoMinutes = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, Duration.between(drillStartedAt, Instant.now()).toMinutes()));

        boolean verified = Boolean.TRUE.equals(report.get("verified"));
        boolean restored = Boolean.TRUE.equals(report.get("restored"));
        String restoreMode = text(report.get("restoreMode"));
        if (!StringUtils.hasText(restoreMode)) {
            restoreMode = dryRun ? "VERIFY_ONLY" : (restored ? "ISOLATED_RESTORE" : "VERIFY_ONLY");
        }
        boolean schemaOk = dryRun || restored || "EXTERNAL_CLI_GUIDANCE".equals(restoreMode) || !Boolean.FALSE.equals(report.get("schemaCompatible"));
        String drillResult = (verified && schemaOk) ? "SUCCESS" : "FAILED";

        SecurityBackupPlan plan = run.getPlan();
        String planTitle = plan != null && StringUtils.hasText(plan.getTitle()) ? plan.getTitle() : runId.toString();
        String checksum = text(report.get("checksum"));
        String isolatedSchema = text(report.get("isolatedSchema"));
        Long chainDepth = numberVal(report.get("chainDepth"));
        Long tableCount = numberVal(report.get("tableCount"));
        Long totalRows = numberVal(report.get("totalRows"));
        Long replayedRows = numberVal(report.get("replayedRows"));
        Long deletedRowsReplayed = numberVal(report.get("deletedRowsReplayed"));

        String scenarioPrefix = switch (restoreMode) {
            case "ISOLATED_RESTORE" -> "备份隔离 Schema 恢复回放（ISOLATED_RESTORE）：";
            case "EXTERNAL_CLI_GUIDANCE" -> "外部备份制品校验与恢复指引：";
            default -> "备份恢复预演校验（VERIFY_ONLY）：";
        };
        String summaryText;
        if ("ISOLATED_RESTORE".equals(restoreMode)) {
            summaryText = String.format(
                "隔离恢复回放通过（模式=ISOLATED_RESTORE，Schema=%s，运行=%s，执行人=%s，链深=%d，表=%d，回放行=%d，删除回放=%d，最终行=%d，SHA-256=%s）",
                isolatedSchema != null ? isolatedSchema : "-",
                runId,
                operator,
                chainDepth != null ? chainDepth : 1L,
                tableCount != null ? tableCount : 0L,
                replayedRows != null ? replayedRows : 0L,
                deletedRowsReplayed != null ? deletedRowsReplayed : 0L,
                totalRows != null ? totalRows : 0L,
                checksum != null ? checksum : "-"
            );
        } else {
            summaryText = String.format(
                "%s（模式=%s，运行=%s，执行人=%s，链深=%d，表=%d，行=%d，SHA-256=%s）",
                dryRun ? "恢复预演校验通过（仅校验未写入）" : (schemaOk ? "外部备份校验通过" : "受控恢复验证存在结构差异"),
                restoreMode,
                runId,
                operator,
                chainDepth != null ? chainDepth : 1L,
                tableCount != null ? tableCount : 0L,
                totalRows != null ? totalRows : 0L,
                checksum != null ? checksum : "-"
            );
        }

        SecurityDisasterRecoveryDrill drill = new SecurityDisasterRecoveryDrill();
        drill.setDrillDate(LocalDate.now());
        drill.setTargetKey(plan != null ? plan.getTargetKey() : null);
        drill.setScenario(scenarioPrefix + planTitle);
        drill.setResult(drillResult);
        drill.setRpoMinutes(rpoMinutes);
        drill.setRtoMinutes(rtoMinutes);
        drill.setEvidenceUri(run.getArtifactUri());
        drill.setSummary(summaryText);
        drill.setDetailsJson(writeCompactDrillDetails(report, runId, operator, dryRun, restoreMode));
        SecurityDisasterRecoveryDrill savedDrill = recordDrill(drill);

        Map<String, Object> enriched = new LinkedHashMap<>(report);
        enriched.put("restoreMode", restoreMode);
        enriched.put("actor", operator);
        enriched.put("drillRecorded", Boolean.TRUE);
        enriched.put("drillId", savedDrill != null && savedDrill.getId() != null ? savedDrill.getId().toString() : null);
        return enriched;
    }

    public void deletePlan(UUID id) {
        planRepository.deleteById(id);
    }

    @Transactional(readOnly = true)
    public List<SecurityBackupRun> listRuns(UUID planId) {
        return runRepository.findTop50ByPlanIdOrderByStartedAtDesc(planId);
    }

    public SecurityBackupRun recordRun(UUID planId, Map<String, Object> body) {
        SecurityBackupPlan plan = planRepository.findById(planId).orElseThrow(() -> new IllegalArgumentException("备份策略不存在"));
        Map<String, Object> payload = body == null ? Map.of() : new LinkedHashMap<>(body);
        String result = Objects.toString(payload.getOrDefault("result", payload.getOrDefault("status", "SUCCESS")), "SUCCESS");
        String normalizedResult = normalizeResult(result);
        SecurityBackupRun run = new SecurityBackupRun();
        run.setPlan(plan);
        run.setResult(normalizedResult);
        run.setSummary(trimToLen(text(payload.get("summary")), 1024));
        run.setArtifactUri(trimToLen(text(payload.get("artifactUri")), 512));
        run.setStartedAt(parseInstant(text(payload.get("startedAt"))).orElse(Instant.now()));
        run.setFinishedAt(parseInstant(text(payload.get("finishedAt"))).orElse(null));
        run.setDetailsJson(writeJson(payload.get("details")));
        SecurityBackupRun saved = runRepository.save(run);

        plan.setLastRunAt(saved.getFinishedAt() != null ? saved.getFinishedAt() : saved.getStartedAt());
        plan.setLastResult(saved.getResult());
        planRepository.save(plan);
        return saved;
    }

    @Transactional(readOnly = true)
    public List<SecurityDisasterRecoveryDrill> listDrills() {
        return drillRepository.findTop50ByOrderByDrillDateDesc();
    }

    public SecurityDisasterRecoveryDrill recordDrill(SecurityDisasterRecoveryDrill drill) {
        if (drill == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        if (drill.getDrillDate() == null) {
            drill.setDrillDate(LocalDate.now());
        }
        if (!StringUtils.hasText(drill.getScenario())) {
            throw new IllegalArgumentException("scenario 不能为空");
        }
        if (!StringUtils.hasText(drill.getResult())) {
            drill.setResult("SUCCESS");
        }
        drill.setId(null);
        drill.setScenario(trimToLen(drill.getScenario(), 256));
        drill.setTargetKey(trimToLen(drill.getTargetKey(), 64));
        drill.setResult(normalizeResult(drill.getResult()));
        drill.setSummary(trimToLen(drill.getSummary(), 1024));
        drill.setEvidenceUri(trimToLen(drill.getEvidenceUri(), 512));
        drill.setDetailsJson(trimToLen(drill.getDetailsJson(), 8192));
        return drillRepository.save(drill);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> exportReport() {
        List<SecurityBackupPlan> plans = planRepository.findAll();
        List<SecurityDisasterRecoveryDrill> drills = drillRepository.findTop50ByOrderByDrillDateDesc();
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("generatedAt", Instant.now().toString());
        report.put("plans", plans.stream().map(this::toPlanDto).toList());
        report.put("drills", drills.stream().map(this::toDrillDto).toList());
        report.put("markdown", buildMarkdown(plans, drills));
        return report;
    }

    public String normalizeResult(String raw) {
        String v = raw == null ? "" : raw.trim().toUpperCase();
        if (v.isEmpty()) {
            return "SUCCESS";
        }
        return switch (v) {
            case "OK", "PASS", "SUCCESS" -> "SUCCESS";
            case "FAIL", "FAILED", "ERROR" -> "FAILED";
            case "RUNNING", "PENDING" -> v;
            default -> v;
        };
    }

    @Nullable
    private SecurityBackupRun findLatestSuccessfulRun(UUID planId) {
        List<SecurityBackupRun> recent = runRepository.findTop50ByPlanIdOrderByStartedAtDesc(planId);
        if (recent == null || recent.isEmpty()) {
            return null;
        }
        for (SecurityBackupRun candidate : recent) {
            if (candidate != null && "SUCCESS".equalsIgnoreCase(candidate.getResult()) && StringUtils.hasText(candidate.getArtifactUri())) {
                return candidate;
            }
        }
        return null;
    }

    private List<SecurityBackupRun> resolveRunChain(SecurityBackupRun targetRun) {
        Map<UUID, SecurityBackupRun> runIndex = new HashMap<>();
        if (targetRun.getPlan() != null && targetRun.getPlan().getId() != null) {
            List<SecurityBackupRun> planRuns = runRepository.findTop50ByPlanIdOrderByStartedAtDesc(targetRun.getPlan().getId());
            if (planRuns != null) {
                for (SecurityBackupRun r : planRuns) {
                    if (r != null && r.getId() != null) {
                        runIndex.put(r.getId(), r);
                    }
                }
            }
        }
        if (targetRun.getId() != null) {
            runIndex.put(targetRun.getId(), targetRun);
        }

        List<SecurityBackupRun> reversedChain = new ArrayList<>();
        Set<UUID> visited = new HashSet<>();
        SecurityBackupRun current = targetRun;

        for (int depth = 0; depth < MAX_INCREMENTAL_CHAIN_DEPTH && current != null; depth++) {
            if (current.getId() != null && !visited.add(current.getId())) {
                break;
            }
            reversedChain.add(current);

            Map<String, Object> details = parseDetailsMap(current.getDetailsJson());
            String parentRunIdStr = text(details.get("parentRunId"));
            if (!StringUtils.hasText(parentRunIdStr)) {
                break;
            }
            UUID parentUuid = parseUuid(parentRunIdStr);
            SecurityBackupRun parent = null;
            if (parentUuid != null) {
                parent = runIndex.get(parentUuid);
                if (parent == null) {
                    parent = runRepository.findById(parentUuid).orElse(null);
                }
            }
            if (parent != null) {
                current = parent;
                continue;
            }

            // Parent record absent from DB: synthesize lightweight reference from manifest metadata so disk & SHA-256 are still verified
            String parentUri = text(details.get("parentArtifactUri"));
            String parentSha = text(details.get("parentChecksum"));
            if (!StringUtils.hasText(parentUri)) {
                throw new IllegalStateException("增量备份链父节点记录不存在且缺少父制品路径，parentRunId=" + parentRunIdStr);
            }
            SecurityBackupRun syntheticParent = new SecurityBackupRun();
            syntheticParent.setId(parentUuid);
            syntheticParent.setPlan(current.getPlan());
            syntheticParent.setResult("SUCCESS");
            syntheticParent.setArtifactUri(parentUri);
            if (StringUtils.hasText(parentSha)) {
                syntheticParent.setDetailsJson(writeJson(Map.of("sha256", parentSha)));
            }
            reversedChain.add(syntheticParent);
            break;
        }

        Collections.reverse(reversedChain);
        return reversedChain;
    }

    private JdbcBackupSnapshotExecutor resolveSnapshotExecutor() {
        if (snapshotExecutor != null) {
            return snapshotExecutor;
        }
        if (commandExecutor instanceof DefaultBackupCommandExecutor def && def.getJdbcSnapshotExecutor() != null) {
            return def.getJdbcSnapshotExecutor();
        }
        return new JdbcBackupSnapshotExecutor(null, objectMapper);
    }

    private String buildExecutionNotes(
        String engine,
        String effectiveMode,
        @Nullable Long tableCount,
        @Nullable Long totalRows,
        @Nullable String parentRunId,
        @Nullable String sha256,
        String result
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("engine=").append(engine);
        sb.append(", mode=").append(effectiveMode);
        if (tableCount != null) {
            sb.append(", tables=").append(tableCount);
        }
        if (totalRows != null) {
            sb.append(", rows=").append(totalRows);
        }
        if (StringUtils.hasText(parentRunId)) {
            sb.append(", parentRunId=").append(parentRunId);
        }
        if (StringUtils.hasText(sha256)) {
            sb.append(", sha256=").append(sha256.length() > 12 ? sha256.substring(0, 12) : sha256);
        }
        sb.append(", result=").append(result);
        return sb.toString();
    }

    private String writeCompactDrillDetails(
        Map<String, Object> report,
        UUID runId,
        String actor,
        boolean dryRun,
        String restoreMode
    ) {
        Map<String, Object> compact = new LinkedHashMap<>();
        compact.put("runId", runId.toString());
        compact.put("planId", report.get("planId"));
        compact.put("dryRun", dryRun);
        compact.put("restoreMode", restoreMode);
        compact.put("restored", Boolean.TRUE.equals(report.get("restored")));
        compact.put("actor", actor);
        compact.put("verified", report.get("verified"));
        compact.put("checksum", report.get("checksum"));
        compact.put("sha256", report.get("checksum"));
        compact.put("checksumMatched", report.get("checksumMatched"));
        compact.put("artifactFormat", report.get("artifactFormat"));
        compact.put("effectiveMode", report.get("effectiveMode"));
        compact.put("chainDepth", report.get("chainDepth"));
        compact.put("tableCount", report.get("tableCount"));
        compact.put("totalRows", report.get("totalRows"));
        if (report.containsKey("isolatedSchema")) {
            compact.put("isolatedSchema", report.get("isolatedSchema"));
        }
        if (report.containsKey("replayedTables")) {
            compact.put("replayedTables", report.get("replayedTables"));
        }
        if (report.containsKey("replayedRows")) {
            compact.put("replayedRows", report.get("replayedRows"));
        }
        if (report.containsKey("deletedRowsReplayed")) {
            compact.put("deletedRowsReplayed", report.get("deletedRowsReplayed"));
        }
        if (report.containsKey("schemaCompatible")) {
            compact.put("schemaCompatible", report.get("schemaCompatible"));
        }
        if (report.containsKey("restoreStatus")) {
            compact.put("restoreStatus", report.get("restoreStatus"));
        }
        if (report.containsKey("restoreCommand")) {
            compact.put("restoreCommand", report.get("restoreCommand"));
        }
        compact.put("verifiedAt", report.get("verifiedAt"));
        String json = writeJson(compact);
        return json != null && json.length() <= 8192 ? json : null;
    }

    private Map<String, Object> parseDetailsMap(@Nullable String detailsJson) {
        if (!StringUtils.hasText(detailsJson)) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(detailsJson, new TypeReference<>() {});
            return parsed != null ? parsed : Map.of();
        } catch (Exception ex) {
            return Map.of();
        }
    }

    @Nullable
    private String extractChecksum(Map<String, Object> details) {
        String sha = text(details.get("sha256"));
        if (StringUtils.hasText(sha)) {
            return sha;
        }
        return text(details.get("checksum"));
    }

    @Nullable
    private Long numberVal(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        if (value instanceof String s && StringUtils.hasText(s)) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    @Nullable
    private UUID parseUuid(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private String sanitizePathSegment(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "default";
        }
        String sanitized = raw.trim().replaceAll("[^A-Za-z0-9._-]", "_");
        while (sanitized.contains("..")) {
            sanitized = sanitized.replace("..", "_");
        }
        return sanitized.isEmpty() ? "default" : sanitized;
    }

    private String computeFileSha256(Path file) throws IOException {
        return JdbcBackupSnapshotExecutor.computeFileSha256(file);
    }

    private Map<String, Object> toPlanDto(SecurityBackupPlan plan) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", plan.getId() != null ? plan.getId().toString() : null);
        dto.put("targetKey", plan.getTargetKey());
        dto.put("title", plan.getTitle());
        dto.put("description", plan.getDescription());
        dto.put("schedule", plan.getSchedule());
        dto.put("retentionDays", plan.getRetentionDays());
        dto.put("enabled", plan.getEnabled());
        dto.put("lastRunAt", plan.getLastRunAt() != null ? plan.getLastRunAt().toString() : null);
        dto.put("lastResult", plan.getLastResult());
        dto.put("notes", plan.getNotes());
        dto.put("backupType", plan.getBackupType());
        dto.put("scopeType", plan.getScopeType());
        dto.put("cronExpression", plan.getCronExpression());
        dto.put("storagePath", plan.getStoragePath());
        dto.put("lastTriggeredAt", plan.getLastTriggeredAt() != null ? plan.getLastTriggeredAt().toString() : null);
        return dto;
    }

    private Map<String, Object> toDrillDto(SecurityDisasterRecoveryDrill drill) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", drill.getId() != null ? drill.getId().toString() : null);
        dto.put("drillDate", drill.getDrillDate() != null ? drill.getDrillDate().toString() : null);
        dto.put("scenario", drill.getScenario());
        dto.put("targetKey", drill.getTargetKey());
        dto.put("result", drill.getResult());
        dto.put("rpoMinutes", drill.getRpoMinutes());
        dto.put("rtoMinutes", drill.getRtoMinutes());
        dto.put("summary", drill.getSummary());
        dto.put("evidenceUri", drill.getEvidenceUri());
        dto.put("detailsJson", drill.getDetailsJson());
        return dto;
    }

    private void normalizePlan(SecurityBackupPlan plan) {
        plan.setTargetKey(trimToLen(plan.getTargetKey(), 64));
        plan.setTitle(trimToLen(plan.getTitle(), 128));
        plan.setDescription(trimToLen(plan.getDescription(), 512));
        plan.setSchedule(trimToLen(plan.getSchedule(), 128));
        plan.setNotes(trimToLen(plan.getNotes(), 2048));
        plan.setBackupType(normalizeBackupType(plan.getBackupType()));
        plan.setScopeType(normalizeScopeType(plan.getScopeType()));
        plan.setCronExpression(trimToLen(plan.getCronExpression(), 128));
        plan.setStoragePath(trimToLen(plan.getStoragePath(), 512));
    }

    private String normalizeBackupType(String raw) {
        if (!StringUtils.hasText(raw)) return "FULL";
        String upper = raw.trim().toUpperCase();
        return "INCREMENTAL".equals(upper) ? "INCREMENTAL" : "FULL";
    }

    private String normalizeScopeType(String raw) {
        if (!StringUtils.hasText(raw)) return "FULL_DB";
        String upper = raw.trim().toUpperCase();
        return switch (upper) {
            case "FULL_DB", "SCHEMA", "CONFIG", "DATASET" -> upper;
            default -> "FULL_DB";
        };
    }

    private String buildMarkdown(List<SecurityBackupPlan> plans, List<SecurityDisasterRecoveryDrill> drills) {
        StringBuilder sb = new StringBuilder();
        sb.append("# 备份恢复与灾备演练报告\n\n");
        sb.append("- 生成时间：").append(Instant.now()).append("\n");
        sb.append("- 备份策略数：").append(plans.size()).append("\n");
        sb.append("- 演练记录数：").append(drills.size()).append("\n\n");

        sb.append("## 备份策略清单\n\n");
        if (plans.isEmpty()) {
            sb.append("- （暂无）\n\n");
        } else {
            for (SecurityBackupPlan plan : plans) {
                sb.append("- ").append(Objects.toString(plan.getTitle(), "未命名")).append("（")
                    .append(Objects.toString(plan.getTargetKey(), "-")).append("）");
                sb.append("：启用=").append(Boolean.TRUE.equals(plan.getEnabled()) ? "是" : "否");
                if (plan.getLastRunAt() != null) {
                    sb.append("，最近执行=").append(plan.getLastRunAt());
                }
                if (StringUtils.hasText(plan.getLastResult())) {
                    sb.append("，结果=").append(plan.getLastResult());
                }
                sb.append("\n");
            }
            sb.append("\n");
        }

        sb.append("## 灾备演练记录\n\n");
        if (drills.isEmpty()) {
            sb.append("- （暂无）\n");
        } else {
            for (SecurityDisasterRecoveryDrill drill : drills) {
                sb.append("- ").append(drill.getDrillDate()).append("：").append(drill.getScenario());
                sb.append("（结果=").append(drill.getResult()).append("）");
                if (drill.getRtoMinutes() != null) {
                    sb.append("，RTO=").append(drill.getRtoMinutes()).append("min");
                }
                if (drill.getRpoMinutes() != null) {
                    sb.append("，RPO=").append(drill.getRpoMinutes()).append("min");
                }
                sb.append("\n");
            }
        }
        return sb.toString();
    }

    private Optional<Instant> parseInstant(String raw) {
        if (!StringUtils.hasText(raw)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Instant.parse(raw.trim()));
        } catch (DateTimeParseException ex) {
            return Optional.empty();
        }
    }

    private String text(Object value) {
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }

    private String trimToLen(String raw, int max) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private String writeJson(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String s) {
            String trimmed = s.trim();
            return trimmed.isEmpty() ? null : trimmed;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return null;
        }
    }
}
