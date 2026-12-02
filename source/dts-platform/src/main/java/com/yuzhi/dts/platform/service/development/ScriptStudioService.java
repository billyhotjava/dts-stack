package com.yuzhi.dts.platform.service.development;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.development.DevScriptAsset;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.development.DevScriptRun;
import com.yuzhi.dts.platform.domain.development.DevScriptVersion;
import com.yuzhi.dts.platform.security.DepartmentUtils;
import com.yuzhi.dts.platform.repository.development.DevScriptAssetRepository;
import com.yuzhi.dts.platform.repository.development.DevScriptRunRepository;
import com.yuzhi.dts.platform.repository.development.DevScriptVersionRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.governance.PgStatementExecutor;
import com.yuzhi.dts.platform.service.modeling.DataStandardSecurity;
import com.yuzhi.dts.platform.service.security.OrganizationVisibilityService;
import com.yuzhi.dts.platform.service.development.dto.ScriptAssetResponse;
import com.yuzhi.dts.platform.service.development.dto.ScriptCreateRequest;
import com.yuzhi.dts.platform.service.development.dto.ScriptRunRequest;
import com.yuzhi.dts.platform.service.development.dto.ScriptRunResponse;
import com.yuzhi.dts.platform.service.development.dto.ScriptSaveVersionRequest;
import com.yuzhi.dts.platform.service.development.dto.ScriptUpdateRequest;
import com.yuzhi.dts.platform.service.development.dto.ScriptVersionResponse;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ScriptStudioService {

    private static final int DEFAULT_TIMEOUT_SECONDS = 60;
    private static final int MAX_TIMEOUT_SECONDS = 300;
    private static final int MAX_OUTPUT_BYTES = 64 * 1024;

    private final DevScriptAssetRepository assetRepository;
    private final DevScriptVersionRepository versionRepository;
    private final DevScriptRunRepository runRepository;
    private final AuditService auditService;
    private final OrganizationVisibilityService organizationVisibilityService;
    private final DataStandardSecurity security;

    @Autowired(required = false)
    private PgStatementExecutor pgStatementExecutor;

    @Autowired(required = false)
    private ObjectMapper objectMapper;

    private Executor asyncExecutor = CompletableFuture::runAsync;

    void setAsyncExecutor(Executor asyncExecutor) {
        this.asyncExecutor = asyncExecutor != null ? asyncExecutor : CompletableFuture::runAsync;
    }

    public ScriptStudioService(
        DevScriptAssetRepository assetRepository,
        DevScriptVersionRepository versionRepository,
        DevScriptRunRepository runRepository,
        AuditService auditService,
        OrganizationVisibilityService organizationVisibilityService,
        DataStandardSecurity security
    ) {
        this.assetRepository = assetRepository;
        this.versionRepository = versionRepository;
        this.runRepository = runRepository;
        this.auditService = auditService;
        this.organizationVisibilityService = organizationVisibilityService;
        this.security = security;
    }

    @Transactional(readOnly = true)
    public List<ScriptAssetResponse> listScripts(String activeDeptHeader) {
        String activeDept = security.resolveActiveDept(activeDeptHeader);
        boolean instituteScope = security.hasInstituteScope();
        return assetRepository
            .findByEnabledTrueOrderByLastModifiedDateDesc()
            .stream()
            .filter(asset -> isOwnerDeptVisible(asset != null ? asset.getOwnerDept() : null, activeDept, instituteScope))
            .map(this::toAssetResponse)
            .toList();
    }

    @Transactional(readOnly = true)
    public List<ScriptVersionResponse> listVersions(UUID scriptId, String activeDeptHeader) {
        requireReadableAsset(scriptId, activeDeptHeader);
        return versionRepository.findByAsset_IdOrderByVersionNoDesc(scriptId).stream().map(this::toVersionResponse).toList();
    }

    @Transactional(readOnly = true)
    public List<ScriptRunResponse> listRuns(UUID scriptId, String activeDeptHeader) {
        requireReadableAsset(scriptId, activeDeptHeader);
        return runRepository.findTop50ByAsset_IdOrderByCreatedDateDesc(scriptId).stream().map(this::toRunResponse).toList();
    }

    @Transactional(readOnly = true)
    public ScriptRunResponse getRun(UUID runId, String activeDeptHeader) {
        DevScriptRun run = requireRun(runId);
        ensureReadable(run.getAsset(), activeDeptHeader);
        return toRunResponse(run);
    }

    @Transactional
    public ScriptAssetResponse createScript(ScriptCreateRequest request, String activeDeptHeader, Principal principal) {
        if (request == null || !StringUtils.hasText(request.name())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "脚本名称不能为空");
        }
        if (!StringUtils.hasText(request.content())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "脚本内容不能为空");
        }

        DevScriptAsset asset = new DevScriptAsset();
        asset.setName(request.name().trim());
        asset.setDescription(trimToNull(request.description()));
        asset.setScriptType(normalizeScriptType(request.scriptType()));
        asset.setStatus("DRAFT");
        asset.setLatestVersionNo(1);
        asset.setOwnerDept(resolveOwnerDeptForUpsert(request.ownerDept(), null, activeDeptHeader));
        asset.setEnabled(Boolean.TRUE);
        asset = assetRepository.save(asset);

        DevScriptVersion version = new DevScriptVersion();
        version.setAsset(asset);
        version.setVersionNo(1);
        version.setStatus("DRAFT");
        version.setContent(request.content().trim());
        version.setChangeSummary("初始化版本");
        versionRepository.save(version);

        audit("CREATE", "dev.script", asset.getId().toString(), "创建脚本", principal, Map.of("name", asset.getName(), "type", asset.getScriptType()));
        return toAssetResponse(asset);
    }

    @Transactional
    public ScriptAssetResponse updateScript(UUID scriptId, ScriptUpdateRequest request, String activeDeptHeader, Principal principal) {
        DevScriptAsset asset = requireWritableAsset(scriptId, activeDeptHeader);
        if (request != null) {
            if (StringUtils.hasText(request.name())) {
                asset.setName(request.name().trim());
            }
            if (request.description() != null) {
                asset.setDescription(trimToNull(request.description()));
            }
            if (StringUtils.hasText(request.scriptType())) {
                asset.setScriptType(normalizeScriptType(request.scriptType()));
            }
            if (StringUtils.hasText(request.status())) {
                asset.setStatus(normalizeAssetStatus(request.status()));
            }
            if (request.ownerDept() != null || !security.hasInstituteScope()) {
                asset.setOwnerDept(resolveOwnerDeptForUpsert(request.ownerDept(), asset.getOwnerDept(), activeDeptHeader));
            }
            if (request.enabled() != null) {
                asset.setEnabled(request.enabled());
            }
        }
        asset = assetRepository.save(asset);
        audit("UPDATE", "dev.script", asset.getId().toString(), "更新脚本元信息", principal, Map.of("status", asset.getStatus()));
        return toAssetResponse(asset);
    }

    @Transactional
    public ScriptVersionResponse saveVersion(UUID scriptId, ScriptSaveVersionRequest request, String activeDeptHeader, Principal principal) {
        DevScriptAsset asset = requireWritableAsset(scriptId, activeDeptHeader);
        if (request == null || !StringUtils.hasText(request.content())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "脚本内容不能为空");
        }

        int nextVersionNo = asset.getLatestVersionNo() == null ? 1 : asset.getLatestVersionNo() + 1;
        DevScriptVersion version = new DevScriptVersion();
        version.setAsset(asset);
        version.setVersionNo(nextVersionNo);
        version.setStatus(normalizeVersionStatus(request.status()));
        version.setContent(request.content().trim());
        version.setChangeSummary(trimToNull(request.changeSummary()));
        version = versionRepository.save(version);

        asset.setLatestVersionNo(nextVersionNo);
        asset.setStatus(version.getStatus());
        assetRepository.save(asset);

        audit(
            "UPDATE",
            "dev.script.version",
            version.getId().toString(),
            "保存脚本版本",
            principal,
            Map.of("scriptId", scriptId.toString(), "versionNo", nextVersionNo)
        );
        return toVersionResponse(version);
    }

    @Transactional
    public ScriptRunResponse runScript(UUID scriptId, ScriptRunRequest request, String activeDeptHeader, Principal principal) {
        DevScriptAsset asset = requireWritableAsset(scriptId, activeDeptHeader);
        DevScriptVersion version = resolveVersion(scriptId, request != null ? request.versionNo() : null);

        int timeoutSeconds = resolveTimeoutSeconds(request != null ? request.timeoutSeconds() : null);

        DevScriptRun run = new DevScriptRun();
        run.setAsset(asset);
        run.setVersionNo(version.getVersionNo());
        run.setExecutionId("script_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        run.setStatus("PENDING");
        run.setTriggeredBy(resolvePrincipal(principal));
        run.setTimeoutSeconds(timeoutSeconds);
        run.setEngineType(asset.getScriptType());
        run.setLogText("任务已提交，等待执行器调度...");
        run = runRepository.save(run);

        audit(
            "EXECUTE",
            "dev.script.run",
            run.getId().toString(),
            "触发脚本运行",
            principal,
            Map.of(
                "scriptId", scriptId.toString(),
                "executionId", run.getExecutionId(),
                "versionNo", run.getVersionNo(),
                "engineType", asset.getScriptType(),
                "timeoutSeconds", timeoutSeconds
            )
        );

        UUID runId = run.getId();
        String scriptContent = version.getContent();
        String scriptType = asset.getScriptType();
        Runnable dispatch = () -> asyncExecutor.execute(() -> executeRun(runId, scriptType, scriptContent, timeoutSeconds));
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        dispatch.run();
                    }
                }
            );
        } else {
            dispatch.run();
        }

        return toRunResponse(run);
    }

    private void executeRun(UUID runId, String scriptType, String content, int timeoutSeconds) {
        DevScriptRun run = runRepository.findById(runId).orElse(null);
        if (run == null) {
            return;
        }
        Instant started = Instant.now();
        run.setStartedAt(started);
        run.setStatus("RUNNING");
        run.setFailureType(null);
        run.setErrorMessage(null);
        run.setExitCode(null);
        run.setOutputPreviewJson(null);
        StringBuilder logs = new StringBuilder();
        logs.append("[").append(started).append("] 启动真实脚本执行\n");
        logs
            .append("executionId=").append(run.getExecutionId())
            .append(", type=").append(scriptType)
            .append(", version=").append(run.getVersionNo())
            .append(", timeoutSeconds=").append(timeoutSeconds)
            .append("\n");
        run.setLogText(logs.toString());
        runRepository.save(run);

        try {
            if (!StringUtils.hasText(content)) {
                throw new ScriptExecutionException("VALIDATION_ERROR", "脚本内容为空，无法执行");
            }
            String normalizedType = scriptType == null ? "SQL" : scriptType.trim().toUpperCase();
            if ("SQL".equals(normalizedType)) {
                executeSql(run, content, logs);
            } else if ("PYTHON".equals(normalizedType)) {
                executeSubprocess(run, List.of("python3"), ".py", content, timeoutSeconds, logs);
            } else if ("SHELL".equals(normalizedType)) {
                executeSubprocess(run, List.of("bash"), ".sh", content, timeoutSeconds, logs);
            } else {
                throw new ScriptExecutionException("ENGINE_UNAVAILABLE", "当前环境未配置 " + normalizedType + " 执行引擎，请使用 SQL / PYTHON / SHELL");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            run.setStatus("CANCELED");
            run.setFailureType("CANCELED");
            run.setErrorMessage("运行被中断");
            logs.append("结果：CANCELED\n");
        } catch (ScriptExecutionException ex) {
            run.setStatus("FAILED");
            run.setFailureType(ex.failureType());
            run.setErrorMessage(ex.getMessage());
            logs.append("结果：FAILED, failureType=").append(ex.failureType()).append(", message=").append(ex.getMessage()).append("\n");
        } catch (Exception ex) {
            run.setStatus("FAILED");
            run.setFailureType("SYSTEM_ERROR");
            run.setErrorMessage(resolveMessage(ex));
            logs.append("结果：FAILED, failureType=SYSTEM_ERROR, message=").append(resolveMessage(ex)).append("\n");
        }

        Instant finished = Instant.now();
        run.setFinishedAt(finished);
        run.setDurationMs(Duration.between(started, finished).toMillis());
        run.setLogText(logs.toString());
        runRepository.save(run);
    }

    private void executeSql(DevScriptRun run, String sql, StringBuilder logs) {
        if (pgStatementExecutor == null) {
            throw new ScriptExecutionException("ENGINE_UNAVAILABLE", "SQL 执行器未初始化");
        }
        String trimmed = sql.trim();
        if (trimmed.endsWith(";")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        }
        logs.append("引擎：PostgreSQL 受控只读查询执行器（最多返回 100 行预览）\n");
        List<Map<String, Object>> rows;
        try {
            rows = pgStatementExecutor.executeQualityCheck(trimmed, 100);
        } catch (IllegalArgumentException ex) {
            throw new ScriptExecutionException("VALIDATION_ERROR", ex.getMessage());
        }
        run.setExitCode(0);
        run.setStatus("SUCCESS");
        run.setOutputPreviewJson(serializePreview(rows));
        logs.append("查询执行成功，返回行数=").append(rows.size()).append("\n");
        logs.append("结果：SUCCESS (exitCode=0)\n");
    }

    private void executeSubprocess(
        DevScriptRun run,
        List<String> interpreter,
        String suffix,
        String content,
        int timeoutSeconds,
        StringBuilder logs
    ) throws Exception {
        Path workDir = Files.createTempDirectory("dts-script-run-");
        try {
            Path scriptFile = workDir.resolve("script" + suffix);
            Files.writeString(scriptFile, content, StandardCharsets.UTF_8);
            java.util.ArrayList<String> command = new java.util.ArrayList<>(interpreter);
            command.add(scriptFile.toAbsolutePath().toString());

            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);
            pb.directory(workDir.toFile());
            sanitizeEnvironment(pb.environment(), workDir);
            Process process = pb.start();

            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            AtomicBoolean outputTruncated = new AtomicBoolean(false);
            CompletableFuture<Void> reader = CompletableFuture.runAsync(() -> {
                try (InputStream in = process.getInputStream()) {
                    byte[] chunk = new byte[4096];
                    int n;
                    while ((n = in.read(chunk)) != -1) {
                        if (buffer.size() < MAX_OUTPUT_BYTES) {
                            int allowed = Math.min(n, MAX_OUTPUT_BYTES - buffer.size());
                            buffer.write(chunk, 0, allowed);
                            if (allowed < n) {
                                outputTruncated.set(true);
                            }
                        } else {
                            outputTruncated.set(true);
                        }
                    }
                } catch (Exception ignored) {}
            });

            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                process.waitFor(2, TimeUnit.SECONDS);
                reader.completeOnTimeout(null, 2, TimeUnit.SECONDS).join();
                String partial = buffer.toString(StandardCharsets.UTF_8);
                if (!partial.isEmpty()) {
                    logs.append("--- 输出（超时前截断） ---\n").append(partial).append("\n");
                }
                if (outputTruncated.get()) {
                    logs.append("... [输出已超过 64KB 上限，已截断] ...\n");
                }
                run.setExitCode(-1);
                throw new ScriptExecutionException("TIMEOUT", "脚本执行超过超时阈值 (" + timeoutSeconds + "s) 已强制终止");
            }

            reader.get(5, TimeUnit.SECONDS);
            int exitCode = process.exitValue();
            String output = buffer.toString(StandardCharsets.UTF_8);
            run.setExitCode(exitCode);
            if (!output.isEmpty()) {
                logs.append("--- 标准输出 / 错误输出 ---\n").append(output);
                if (!output.endsWith("\n")) {
                    logs.append("\n");
                }
            }
            if (outputTruncated.get()) {
                logs.append("... [输出已超过 64KB 上限，已截断] ...\n");
            }
            if (exitCode == 0) {
                run.setStatus("SUCCESS");
                logs.append("结果：SUCCESS (exitCode=0)\n");
            } else {
                throw new ScriptExecutionException("RUNTIME_ERROR", "进程以非零退出码结束 (exitCode=" + exitCode + ")");
            }
        } finally {
            deleteDirectoryRecursively(workDir);
        }
    }

    static void sanitizeEnvironment(Map<String, String> env, Path workDir) {
        if (env == null) {
            return;
        }
        String inheritedPath = env.get("PATH");
        String inheritedLang = env.get("LANG");
        String inheritedLcAll = env.get("LC_ALL");
        env.clear();
        env.put("PATH", StringUtils.hasText(inheritedPath) ? inheritedPath : "/usr/local/bin:/usr/bin:/bin");
        env.put("LANG", StringUtils.hasText(inheritedLang) ? inheritedLang : "C.UTF-8");
        env.put("LC_ALL", StringUtils.hasText(inheritedLcAll) ? inheritedLcAll : "C.UTF-8");
        env.put("HOME", workDir.toAbsolutePath().toString());
    }

    static void deleteDirectoryRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception ignored) {}
            });
        } catch (Exception ignored) {}
    }

    private String serializePreview(List<Map<String, Object>> rows) {
        if (rows == null) return "[]";
        try {
            ObjectMapper mapper = objectMapper != null ? objectMapper : new ObjectMapper();
            return mapper.writeValueAsString(rows);
        } catch (Exception ex) {
            return "[]";
        }
    }

    private int resolveTimeoutSeconds(Integer requested) {
        if (requested == null || requested <= 0) return DEFAULT_TIMEOUT_SECONDS;
        return Math.max(1, Math.min(requested, MAX_TIMEOUT_SECONDS));
    }

    private DevScriptAsset requireAsset(UUID scriptId) {
        return assetRepository
            .findById(scriptId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "脚本不存在"));
    }

    private DevScriptAsset requireReadableAsset(UUID scriptId, String activeDeptHeader) {
        DevScriptAsset asset = requireAsset(scriptId);
        ensureReadable(asset, activeDeptHeader);
        return asset;
    }

    private DevScriptAsset requireWritableAsset(UUID scriptId, String activeDeptHeader) {
        DevScriptAsset asset = requireAsset(scriptId);
        ensureReadable(asset, activeDeptHeader);
        return asset;
    }

    private DevScriptRun requireRun(UUID runId) {
        return runRepository
            .findById(runId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "运行记录不存在"));
    }

    private DevScriptVersion resolveVersion(UUID scriptId, Integer versionNo) {
        if (versionNo != null) {
            return versionRepository
                .findByAsset_IdAndVersionNo(scriptId, versionNo)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "指定版本不存在"));
        }
        return versionRepository
            .findTopByAsset_IdOrderByVersionNoDesc(scriptId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "脚本尚无可运行版本"));
    }

    private ScriptAssetResponse toAssetResponse(DevScriptAsset asset) {
        String latestContent = versionRepository
            .findTopByAsset_IdOrderByVersionNoDesc(asset.getId())
            .map(DevScriptVersion::getContent)
            .orElse(null);
        return new ScriptAssetResponse(
            asset.getId(),
            asset.getName(),
            asset.getDescription(),
            asset.getScriptType(),
            asset.getStatus(),
            asset.getLatestVersionNo(),
            asset.getOwnerDept(),
            asset.getEnabled(),
            latestContent,
            asset.getCreatedBy(),
            asset.getCreatedDate(),
            asset.getLastModifiedDate()
        );
    }

    private ScriptVersionResponse toVersionResponse(DevScriptVersion version) {
        return new ScriptVersionResponse(
            version.getId(),
            version.getAsset().getId(),
            version.getVersionNo(),
            version.getStatus(),
            version.getContent(),
            version.getChangeSummary(),
            version.getCreatedBy(),
            version.getCreatedDate()
        );
    }

    private ScriptRunResponse toRunResponse(DevScriptRun run) {
        return new ScriptRunResponse(
            run.getId(),
            run.getAsset().getId(),
            run.getVersionNo(),
            run.getExecutionId(),
            run.getStatus(),
            run.getFailureType(),
            run.getErrorMessage(),
            run.getLogText(),
            run.getStartedAt(),
            run.getFinishedAt(),
            run.getDurationMs(),
            run.getTriggeredBy(),
            run.getCreatedDate(),
            run.getExitCode(),
            run.getOutputPreviewJson(),
            run.getTimeoutSeconds(),
            run.getEngineType()
        );
    }

    private String normalizeScriptType(String value) {
        String normalized = StringUtils.hasText(value) ? value.trim().toUpperCase() : "PYTHON";
        if ("SQL".equals(normalized) || "PYTHON".equals(normalized) || "SHELL".equals(normalized) || "SPARK".equals(normalized)) {
            return normalized;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的脚本类型: " + value);
    }

    private String normalizeVersionStatus(String value) {
        String normalized = StringUtils.hasText(value) ? value.trim().toUpperCase() : "DRAFT";
        if ("DRAFT".equals(normalized) || "READY".equals(normalized)) {
            return normalized;
        }
        return "DRAFT";
    }

    private String normalizeAssetStatus(String value) {
        String normalized = value.trim().toUpperCase();
        if ("DRAFT".equals(normalized) || "READY".equals(normalized) || "DISABLED".equals(normalized)) {
            return normalized;
        }
        return "DRAFT";
    }

    private void audit(
        String action,
        String module,
        String subject,
        String summary,
        Principal principal,
        Map<String, Object> extras
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", summary);
        payload.put("operator", resolvePrincipal(principal));
        if (extras != null && !extras.isEmpty()) {
            payload.putAll(extras);
        }
        auditService.auditAction(((module) + "_" + (action)).toUpperCase().replace('.', '_').replace('-', '_'), AuditStage.SUCCESS, subject, payload);
    }

    private String resolvePrincipal(Principal principal) {
        if (principal != null && StringUtils.hasText(principal.getName())) {
            return principal.getName();
        }
        return "system";
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }

    private void ensureReadable(DevScriptAsset asset, String activeDeptHeader) {
        String activeDept = security.resolveActiveDept(activeDeptHeader);
        boolean instituteScope = security.hasInstituteScope();
        if (!isOwnerDeptVisible(asset != null ? asset.getOwnerDept() : null, activeDept, instituteScope)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前账号无权访问该脚本");
        }
    }

    private boolean isOwnerDeptVisible(String ownerDept, String activeDept, boolean instituteScope) {
        String trimmedOwner = trimToNull(ownerDept);
        if (trimmedOwner == null) {
            return true;
        }
        if (instituteScope) {
            return true;
        }
        if (organizationVisibilityService.isRoot(trimmedOwner)) {
            return true;
        }
        if (!StringUtils.hasText(activeDept)) {
            return false;
        }
        return DepartmentUtils.matches(trimmedOwner, activeDept);
    }

    private String resolveOwnerDeptForUpsert(String requestedOwnerDept, String existingOwnerDept, String activeDeptHeader) {
        if (security.hasInstituteScope()) {
            String resolved = trimToNull(requestedOwnerDept);
            return resolved != null ? resolved : trimToNull(existingOwnerDept);
        }
        String activeDept = trimToNull(security.resolveActiveDept(activeDeptHeader));
        if (activeDept == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少当前部门上下文");
        }
        return activeDept;
    }

    private String resolveMessage(Exception ex) {
        if (ex.getMessage() != null) {
            return ex.getMessage();
        }
        return ex.getClass().getSimpleName();
    }

    private static final class ScriptExecutionException extends RuntimeException {
        private final String failureType;

        private ScriptExecutionException(String failureType, String message) {
            super(message);
            this.failureType = failureType;
        }

        private String failureType() {
            return failureType;
        }
    }
}
