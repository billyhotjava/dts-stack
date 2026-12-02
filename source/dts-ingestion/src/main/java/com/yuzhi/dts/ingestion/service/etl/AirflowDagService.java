package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.ingestion.config.AddaxProperties;
import com.yuzhi.dts.ingestion.config.AirflowProperties;
import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.config.IngestionOutboundPlatformProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class AirflowDagService {

    private static final Logger LOG = LoggerFactory.getLogger(AirflowDagService.class);
    private static final Pattern NON_SAFE = Pattern.compile("[^a-z0-9_]+");
    private static final Pattern SAFE_DAG_ID = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.-]{0,199}");
    private static final Pattern SAFE_DRIVER_JAR = Pattern.compile("^[A-Za-z0-9._-]+\\.jar$", Pattern.CASE_INSENSITIVE);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final AirflowProperties properties;
    private final AddaxProperties addaxProperties;
    private final IngestionSettingsService settingsService;
    private final AirflowClient airflowClient;
    private final ApiProperties apiProperties;
    private final IngestionOutboundPlatformProperties outboundPlatformProperties;

    /** A DAG rendered outside Airflow's *.py discovery surface until admission commits. */
    public record StagedDag(String dagId, Path stagedPath, Path finalPath) {}

    public AirflowDagService(
        AirflowProperties properties,
        AddaxProperties addaxProperties,
        IngestionSettingsService settingsService,
        AirflowClient airflowClient
    ) {
        this(properties, addaxProperties, settingsService, airflowClient, new ApiProperties(), new IngestionOutboundPlatformProperties());
    }

    public AirflowDagService(
        AirflowProperties properties,
        AddaxProperties addaxProperties,
        IngestionSettingsService settingsService,
        AirflowClient airflowClient,
        ApiProperties apiProperties
    ) {
        this(properties, addaxProperties, settingsService, airflowClient, apiProperties, new IngestionOutboundPlatformProperties());
    }

    @Autowired
    public AirflowDagService(
        AirflowProperties properties,
        AddaxProperties addaxProperties,
        IngestionSettingsService settingsService,
        AirflowClient airflowClient,
        ApiProperties apiProperties,
        IngestionOutboundPlatformProperties outboundPlatformProperties
    ) {
        this.properties = properties;
        this.addaxProperties = addaxProperties;
        this.settingsService = settingsService;
        this.airflowClient = airflowClient;
        this.apiProperties = apiProperties;
        this.outboundPlatformProperties = outboundPlatformProperties == null
            ? new IngestionOutboundPlatformProperties()
            : outboundPlatformProperties;
    }

    /** Writes only the one-off writer DAG of a persisted execution; scheduled plans use sealed staging. */
    public String createExecutionDag(IngestionTask task, List<AddaxJobService.PerTableJob> perTableJobs) {
        if (task == null || com.yuzhi.dts.ingestion.service.etl.api.ApiConnectorTypes.isApiSourceType(task.getSourceType())) {
            throw new IllegalArgumentException("INGESTION_WRITER_DAG_REQUIRED：API 采集只允许通过封存版本提交");
        }
        return ensureDagForTask(task, perTableJobs);
    }

    public StagedDag stageDagForTask(
        IngestionTask task,
        List<AddaxJobService.PerTableJob> perTableJobs,
        Long revisionId,
        String effectiveConfigChecksum
    ) {
        if (task == null) {
            throw new IllegalArgumentException("Ingestion task is required");
        }
        if (revisionId == null || revisionId <= 0 || !StringUtils.hasText(effectiveConfigChecksum)) {
            throw new IllegalArgumentException("INGESTION_REVISION_REQUIRED：调度计划必须绑定封存修订和校验和");
        }
        String dagId = resolveDagId(task);
        if (revisionId != null) {
            dagId = bindDagIdToRevision(dagId, revisionId);
        }
        Path dagDir = resolveDagDir(task);
        if (dagDir == null) {
            throw new IllegalStateException("Airflow DAG directory is not configured");
        }
        try {
            Files.createDirectories(dagDir);
            Path finalPath = resolveDagFile(dagDir, dagId);
            Path stagedPath = dagDir.toAbsolutePath().normalize()
                .resolve("." + dagId + "." + UUID.randomUUID() + ".staged")
                .normalize();
            if (!stagedPath.getParent().equals(dagDir.toAbsolutePath().normalize())) {
                throw new IllegalArgumentException("Staged DAG must remain inside the configured DAG directory");
            }
            Files.writeString(
                stagedPath,
                buildStagedDagSource(dagId, task, perTableJobs, revisionId, effectiveConfigChecksum),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW
            );
            return new StagedDag(dagId, stagedPath, finalPath);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to stage Airflow DAG: " + ex.getMessage(), ex);
        }
    }

    public String publishStagedDag(StagedDag stagedDag) {
        if (stagedDag == null) {
            return null;
        }
        try {
            try {
                Files.move(
                    stagedDag.stagedPath(),
                    stagedDag.finalPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                );
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(stagedDag.stagedPath(), stagedDag.finalPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            try {
                Files.setPosixFilePermissions(
                    stagedDag.finalPath(),
                    java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--")
                );
            } catch (Exception ignored) {}
            return stagedDag.dagId();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to publish staged Airflow DAG: " + ex.getMessage(), ex);
        }
    }

    public void discardStagedDag(StagedDag stagedDag, boolean includePublishedFile) {
        if (stagedDag == null) {
            return;
        }
        try {
            Files.deleteIfExists(stagedDag.stagedPath());
            if (includePublishedFile) {
                Files.deleteIfExists(stagedDag.finalPath());
            }
        } catch (IOException ex) {
            LOG.warn("[airflow] failed to discard staged dag {}: {}", stagedDag.dagId(), ex.getMessage());
        }
    }

    public void discardStagedDagStrict(StagedDag stagedDag, boolean includePublishedFile) {
        if (stagedDag == null) {
            return;
        }
        try {
            Files.deleteIfExists(stagedDag.stagedPath());
            if (includePublishedFile) {
                Files.deleteIfExists(stagedDag.finalPath());
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to compensate staged DAG " + stagedDag.dagId() + ": " + ex.getMessage(), ex);
        }
    }

    public void setDagPausedStrict(String dagId, boolean paused) {
        airflowClient.setDagPausedStrict(dagId, paused);
    }

    public void retireDagStrict(String dagId, IngestionTask pathContext) {
        if (!StringUtils.hasText(dagId)) {
            return;
        }
        // Retirement is deliberately a strict pause, not deletion. Airflow may
        // still have queued/running DagRuns whose immutable revision contract is
        // embedded in this file. Keeping the paused definition lets those runs
        // finish while preventing any new schedule from being created.
        airflowClient.setDagPausedStrict(dagId, true);
    }

    private String buildStagedDagSource(
        String dagId,
        IngestionTask task,
        List<AddaxJobService.PerTableJob> perTableJobs,
        Long revisionId,
        String effectiveConfigChecksum
    ) {
        // A real operator submits through the same bounded preparation path as a manual run.
        // Airflow on_execute_callback errors do not stop the underlying writer.
        String source = buildApiDagSource(dagId, task);
        source = source.replace("is_paused_upon_creation=False", "is_paused_upon_creation=True");
        if (!source.contains("is_paused_upon_creation=")) {
            source = source.replace("    catchup=False,", "    catchup=False,\n    is_paused_upon_creation=True,");
        }
        source = source.replace(
            "INGESTION_BASE_URL =",
            "INGESTION_REVISION_ID = " + revisionId + "\n" +
            "INGESTION_CONFIG_CHECKSUM = \"" + escapePythonString(effectiveConfigChecksum) + "\"\n" +
            "INGESTION_DAG_ID = \"" + escapePythonString(dagId) + "\"\n" +
            "INGESTION_BASE_URL ="
        );
        source = source.replace(
            "\"taskId\": INGESTION_TASK_ID,",
            "\"taskId\": INGESTION_TASK_ID,\n" +
            "                    \"revisionId\": INGESTION_REVISION_ID,\n" +
            "                    \"configChecksum\": INGESTION_CONFIG_CHECKSUM,\n" +
            "                    \"airflowDagId\": INGESTION_DAG_ID,"
        );
        if (!com.yuzhi.dts.ingestion.service.etl.api.ApiConnectorTypes.isApiSourceType(task.getSourceType())) {
            source = source.replace("\"POST\", \"/internal/api-ingestion/executions\"",
                "\"POST\", \"/internal/api-ingestion/submissions\"");
        }
        return source;
    }

    /** Stable legacy DAGs may use the configured layer directory; revision/execution DAGs use the base. */
    public void deleteModelDagFile(String dagId) {
        Path base=managedDagsDirectory();
        Path layer=resolveDagDir(null).toAbsolutePath().normalize();
        if (!layer.startsWith(base)) throw new IllegalStateException("AIRFLOW_DAG_DIRECTORY_OUTSIDE_MANAGED_ROOT");
        try {
            Files.deleteIfExists(resolveDagFile(base,dagId));
            if (!base.equals(layer)) Files.deleteIfExists(resolveDagFile(layer,dagId));
        } catch (IOException failure) {
            throw new IllegalStateException("AIRFLOW_DAG_FILE_DELETE_FAILED: "+dagId,failure);
        }
    }

    public boolean deleteDagForTask(IngestionTask task) {
        if (task == null) {
            return false;
        }
        String dagId = resolveDagId(task);
        boolean deletedRemote = false;
        if (StringUtils.hasText(dagId)) {
            deletedRemote = airflowClient.deleteDag(dagId);
            if (deletedRemote) {
                LOG.info("[airflow] deleted dag {} via API", dagId);
            }
        }
        Path dagDir = resolveDagDir(task);
        if (dagDir == null) {
            return deletedRemote;
        }
        Path dagFile = resolveDagFile(dagDir, dagId);
        try {
            boolean deletedLocal = Files.deleteIfExists(dagFile);
            if (deletedLocal) {
                LOG.info("[airflow] deleted dag file {}", dagFile);
            }
            return deletedRemote || deletedLocal;
        } catch (IOException ex) {
            throw new IllegalStateException("AIRFLOW_DAG_FILE_DELETE_FAILED: " + dagId, ex);
        }
    }

    public String resolveDagIdForTask(IngestionTask task) {
        if (task == null) {
            return null;
        }
        return resolveDagId(task);
    }

    public String resolveTaskIdForTask(IngestionTask task) {
        if (task == null) {
            return null;
        }
        return resolveTaskId(task);
    }

    private String ensureDagForTask(IngestionTask task, List<AddaxJobService.PerTableJob> perTableJobs) {
        String dagId = resolveDagId(task);
        Path dagDir = resolveDagDir(task);
        if (dagDir == null) throw new IllegalStateException("AIRFLOW_DAGS_DIRECTORY_REQUIRED");
        Path dagFile = resolveDagFile(dagDir, dagId);
        String content = buildDagSource(dagId, task, perTableJobs);
        try {
            Files.createDirectories(dagDir);
            try {
                Files.writeString(dagFile, content, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            } catch (java.nio.file.FileAlreadyExistsException existing) {
                // Recovery may reuse the exact writer DAG, but never replace an admitted plan or another build.
                if (!Files.isRegularFile(dagFile, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    || !Files.readString(dagFile).equals(content)) {
                    throw new IllegalStateException("INGESTION_EXECUTION_DAG_CONFLICT：已有调度文件与本次执行不一致，请提交新的执行", existing);
                }
            }
            Files.setPosixFilePermissions(dagFile, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
            return dagId;
        } catch (IOException failure) {
            throw new IllegalStateException("INGESTION_EXECUTION_DAG_WRITE_FAILED", failure);
        }
    }

    private Path resolveDagDir(IngestionTask task) {
        String dagsDir = resolveDagsBaseDir();
        if (!StringUtils.hasText(dagsDir)) {
            return null;
        }
        String layerDir = resolveLayerDir(task);
        if (!StringUtils.hasText(layerDir)) {
            return Path.of(dagsDir);
        }
        Path base = Path.of(dagsDir);
        if (base.endsWith(layerDir)) {
            return base;
        }
        return base.resolve(layerDir);
    }

    private Path resolveDagsBasePath() {
        String dagsDir = resolveDagsBaseDir();
        return StringUtils.hasText(dagsDir) ? Path.of(dagsDir) : null;
    }

    public Path managedDagsDirectory() {
        Path configured = resolveDagsBasePath();
        if (configured == null) throw new IllegalStateException("AIRFLOW_DAGS_DIRECTORY_REQUIRED");
        return configured.toAbsolutePath().normalize();
    }

    private String resolveDagsBaseDir() {
        return normalizePath(properties.getDagsDir());
    }

    private String resolveLayerDir(IngestionTask task) {
        IngestionSettingsService.SettingsSnapshot settings = settingsService.getSettings(IngestionSettingsService.SERVICE_AIRFLOW);
        String configured = settings.getString("layerDir", null);
        if (StringUtils.hasText(configured)) {
            return configured.trim();
        }
        return null;
    }

    private String normalizePath(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }

    private String normalizePath(String value, String fallback) {
        String normalized = normalizePath(value);
        if (StringUtils.hasText(normalized)) {
            return normalized;
        }
        return StringUtils.hasText(fallback) ? fallback.trim() : "";
    }

    private String resolveDagId(IngestionTask task) {
        String baseDagId;
        if (StringUtils.hasText(task.getAirflowDagId())) {
            baseDagId = requireSafeDagId(task.getAirflowDagId());
        } else {
            String layer = normalizeSegment(resolveLayerDir(task), "ods");
            String sourceKey = normalizeSegment(resolveSourceKey(task), "source");
            String desc = normalizeSegment(task != null ? task.getName() : null, "ingestion");
            String freq = normalizeSegment(resolveFrequency(task != null ? task.getSyncSchedule() : null), "manual");
            baseDagId = requireSafeDagId(limitLength(String.format("%s_%s_%s_%s", layer, sourceKey, desc, freq), 200));
        }
        return bindDagIdToTask(baseDagId, task == null ? null : task.getId());
    }

    private String bindDagIdToTask(String baseDagId, Long taskId) {
        String safeBase = requireSafeDagId(baseDagId);
        if (taskId == null) {
            return safeBase;
        }
        String suffix = "_task_" + taskId;
        if (safeBase.endsWith(suffix) || safeBase.replaceFirst("_revision_[0-9]+$", "").endsWith(suffix)) {
            return safeBase;
        }
        return requireSafeDagId(limitLength(safeBase, 200 - suffix.length()) + suffix);
    }

    private String bindDagIdToRevision(String baseDagId, Long revisionId) {
        String safeBase = requireSafeDagId(baseDagId);
        if (revisionId == null) {
            return safeBase;
        }
        String suffix = "_revision_" + revisionId;
        if (safeBase.endsWith(suffix)) {
            return safeBase;
        }
        String withoutPriorRevision = safeBase.replaceFirst("_revision_[0-9]+$", "");
        return requireSafeDagId(limitLength(withoutPriorRevision, 200 - suffix.length()) + suffix);
    }

    private String requireSafeDagId(String value) {
        String dagId = value == null ? "" : value.trim();
        if (!SAFE_DAG_ID.matcher(dagId).matches()) {
            throw new IllegalArgumentException("Invalid Airflow DAG ID");
        }
        return dagId;
    }

    private Path resolveDagFile(Path dagDir, String dagId) {
        Path normalizedDir = dagDir.toAbsolutePath().normalize();
        Path candidate = normalizedDir.resolve(requireSafeDagId(dagId) + ".py").normalize();
        if (!candidate.startsWith(normalizedDir) || !normalizedDir.equals(candidate.getParent())) {
            throw new IllegalArgumentException("Airflow DAG file must remain inside the configured DAG directory");
        }
        return candidate;
    }

    private String resolveSourceKey(IngestionTask task) {
        if (task == null) {
            return null;
        }
        JsonNode config = task.getSourceConfig();
        if (config == null || config.isNull()) {
            return null;
        }
        return firstText(config, "sourceName", "sourceSystem", "sourceApp", "appCode", "system", "app", "name");
    }

    private String firstText(JsonNode node, String... keys) {
        if (node == null || keys == null) {
            return null;
        }
        for (String key : keys) {
            JsonNode value = node.get(key);
            String text = textValue(value);
            if (StringUtils.hasText(text)) {
                return text;
            }
        }
        return null;
    }

    private String textValue(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return node.asText();
        }
        if (node.isArray() && node.size() > 0) {
            JsonNode first = node.get(0);
            return first != null && first.isTextual() ? first.asText() : null;
        }
        return null;
    }

    private String slugify(String value) {
        if (!StringUtils.hasText(value)) {
            return "task";
        }
        String slug = NON_SAFE.matcher(value.trim().toLowerCase()).replaceAll("_");
        slug = slug.replaceAll("^_+", "").replaceAll("_+$", "");
        return StringUtils.hasText(slug) ? slug : "task";
    }

    private String normalizeSegment(String value, String fallback) {
        String slug = slugify(value);
        return StringUtils.hasText(slug) ? slug : fallback;
    }

    private String limitLength(String value, int max) {
        if (!StringUtils.hasText(value) || value.length() <= max) {
            return value;
        }
        return value.substring(0, max);
    }

    private String resolveFrequency(String schedule) {
        if (!StringUtils.hasText(schedule)) {
            return "manual";
        }
        String cron = schedule.trim().toLowerCase(Locale.ROOT);
        if ("manual".equals(cron)) {
            return "manual";
        }
        if (cron.startsWith("interval:")) {
            return "interval";
        }
        if (cron.startsWith("cron:")) {
            cron = cron.substring("cron:".length()).trim();
        }
        if ("@hourly".equals(cron) || cron.startsWith("0 *") || cron.startsWith("*/1 ")) {
            return "hourly";
        }
        if ("@daily".equals(cron) || cron.startsWith("0 0 *") || cron.startsWith("0 0 ?")) {
            return "daily";
        }
        if ("@weekly".equals(cron) || cron.matches("0\\s+0\\s+\\*\\s+\\*\\s+\\d+")) {
            return "weekly";
        }
        if ("@monthly".equals(cron) || cron.matches("0\\s+0\\s+1\\s+\\*\\s+\\*")) {
            return "monthly";
        }
        return "custom";
    }

    private String resolveTaskId(IngestionTask task) {
        String target = resolveFirstTargetTable(task);
        if (!StringUtils.hasText(target)) {
            return "addax_run";
        }
        String slug = slugify(target);
        return StringUtils.hasText(slug) ? "addax_" + slug : "addax_run";
    }

    private String resolveFirstTargetTable(IngestionTask task) {
        if (task == null) return null;
        JsonNode mapping = task.getTableMapping();
        if (mapping == null || !mapping.isArray() || mapping.size() == 0) {
            return null;
        }
        JsonNode first = mapping.get(0);
        if (first == null || first.isNull()) {
            return null;
        }
        return firstText(first, "target", "targetTable", "ods", "dest");
    }

    private String buildDagSource(String dagId, IngestionTask task, List<AddaxJobService.PerTableJob> perTableJobs) {
        if (perTableJobs != null && perTableJobs.size() > 1) {
            return buildMultiTaskDagSource(dagId, task, perTableJobs);
        }
        String sourceTag = sanitizeTag(task == null ? null : task.getSourceType(), "source");
        String nameTag = sanitizeTag(task == null ? null : task.getName(), "ingestion");
        String addaxImage = escapePythonString(resolveAddaxImage());
        String addaxJobDir = escapePythonString(resolveAddaxJobDir());
        String defaultJobPath = escapePythonString(resolveDefaultJobPath(task));
        String scheduleLiteral = buildScheduleExpression(task == null ? null : task.getSyncSchedule());
        String taskId = resolveTaskId(task);
        String lineageSupport = buildOpenLineageSupportBlock(task, null);
        String lineageCallbacks = StringUtils.hasText(lineageSupport)
            ? "        on_success_callback=make_openlineage_callback(\"COMPLETE\", LINEAGE_DATASETS),\n" +
            "        on_failure_callback=make_openlineage_callback(\"FAIL\", LINEAGE_DATASETS),\n"
            : "";

        JsonNode fileConfig = task.getSourceConfig();
        if (isFileSourceType(task) && (fileConfig == null || !fileConfig.hasNonNull("_fileId")
            || (!fileConfig.path("_fileLanding").isObject() && !ModelTargetGuard.isBound(task)))) {
            throw new IllegalStateException("INGESTION_MANAGED_FILE_REQUIRED：旧文件作业请重新上传文件并通过准入流程定义落地目标");
        }

        return """
            from __future__ import annotations

            import os
            import json
            import urllib.request
            from datetime import datetime, timedelta

            from airflow import DAG
            from airflow.models import Variable
            from airflow.utils.template import literal
            from dts_runtime.ingestion_operator import DtsIngestionDockerOperator as DockerOperator
            from docker.types import Mount

            ADDAX_IMAGE = "%s"
            ADDAX_JOB_DIR = os.getenv("ADDAX_JOB_DIR", "%s")
            ADDAX_LOG_DIR = os.getenv("ADDAX_LOG_DIR", "/opt/dts/logs/addax")
            ADDAX_DOCKER_NETWORK = os.getenv("ADDAX_DOCKER_NETWORK", "dts-core")
            ADDAX_DRIVER_DIR = os.getenv("ADDAX_DRIVER_DIR", "")
            ADDAX_DRIVER_JARS = os.getenv("ADDAX_DRIVER_JARS", "")
            DEFAULT_JOB_PATH = os.getenv("ADDAX_JOB_DEFAULT", "%s")
            %s
            %s
            %s


            with DAG(
                dag_id="%s",
                schedule=%s,
                start_date=datetime(2024, 1, 1),
                catchup=False,
                is_paused_upon_creation=False,
                default_args={"retries": 0, "execution_timeout": timedelta(seconds=%d)},
                tags=["addax", "etl", "ods", "%s", "%s"],
            ) as dag:
                run_cmd = "{{ dag_run.conf.get('job_path', '%s') }}"
                addax_run = DockerOperator(
                    task_id="%s",
                    image=ADDAX_IMAGE,
                    api_version="auto",
                    auto_remove=True,
                    docker_url="unix://var/run/docker.sock",
                    entrypoint="java",
                    command=[
                        "-cp",
                        literal(ADDAX_RUNNER_JAR),
                        ADDAX_RUNNER_CLASS,
                        run_cmd,
                    ],
                    network_mode=ADDAX_DOCKER_NETWORK,
                    mount_tmp_dir=False,
                    mounts=[
                        Mount(source=ADDAX_JOB_DIR, target="/opt/addax/jobs", type="bind"),
                        Mount(source=ADDAX_LOG_DIR, target="/opt/addax/log", type="bind"),
                        Mount(target="/decrypted", source=None, type="tmpfs", read_only=False),
                        *build_driver_mounts(),
                    ],
                    environment=build_addax_environment(),
            %s
                    tty=False,
                )
            """.formatted(addaxImage, addaxJobDir, defaultJobPath, buildAddaxCredentialSupportBlock(), lineageSupport,
                buildDriverMountsSupportBlock(task),
                dagId, scheduleLiteral, nativeExecutionTimeoutSeconds(task), sourceTag, nameTag,
                defaultJobPath, taskId, lineageCallbacks)
            + runtimeControlMarker(List.of(taskId));
    }

    /**
     * Generate a DAG with one DockerOperator per table.
     * Each operator runs Addax with its own per-table job JSON file.
     */

    private String runtimeControlMarker(List<String> writers) {
        try {
            return "\n# DTS_RUNTIME_CONTROL_WRITERS=" + JSON.writeValueAsString(writers) + "\n";
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException("RUNTIME_CONTROL_WRITERS", failure);
        }
    }

    /** Only a generated DAG declaring every writer can opt into the stop protocol. */
    public JsonNode runtimeControlSnapshot(IngestionTask task, String runId) {
        Path dagFile = resolveDagFile(resolveDagDir(task), task.getAirflowDagId());
        try {
            if (Files.size(dagFile) > 2 * 1024 * 1024) throw new IllegalStateException("RUNTIME_CONTROL_DAG_SIZE");
            String prefix = "# DTS_RUNTIME_CONTROL_WRITERS=";
            String declaration = Files.readAllLines(dagFile).stream().filter(line -> line.startsWith(prefix))
                .findFirst().orElse(null);
            if (declaration == null) throw new IllegalStateException("INGESTION_RUNTIME_CONTROL_REQUIRED：作业未声明受控写入器，请重新准入");
            List<String> writers = JSON.readValue(declaration.substring(prefix.length()),
                new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {});
            com.fasterxml.jackson.databind.node.ObjectNode snapshot = (com.fasterxml.jackson.databind.node.ObjectNode) new IngestionRuntimeControl().snapshot(dagFile, task.getAirflowDagId(), runId, writers);
            snapshot.put("requiresCommitRecovery", AtomicModelRefreshPlan.required(task));
            snapshot.put("runtimeImageContractVersion", 1);
            snapshot.put("runtimeImageRef", resolveAddaxImage());
            return snapshot;
        } catch (IOException failure) {
            throw new IllegalStateException("RUNTIME_CONTROL_DAG_READ_FAILED", failure);
        }
    }

    private String buildMultiTaskDagSource(String dagId, IngestionTask task, List<AddaxJobService.PerTableJob> perTableJobs) {
        String sourceTag = sanitizeTag(task == null ? null : task.getSourceType(), "source");
        String nameTag = sanitizeTag(task == null ? null : task.getName(), "ingestion");
        String addaxImage = escapePythonString(resolveAddaxImage());
        String addaxJobDir = escapePythonString(resolveAddaxJobDir());
        String scheduleLiteral = buildScheduleExpression(task == null ? null : task.getSyncSchedule());

        StringBuilder sb = new StringBuilder();
        sb.append("from __future__ import annotations\n\n");
        sb.append("import os\n");
        sb.append("import json\n");
        sb.append("import urllib.request\n");
        sb.append("from datetime import datetime, timedelta\n\n");
        sb.append("from airflow import DAG\n");
        sb.append("from airflow.models import Variable\n");
        sb.append("from airflow.utils.template import literal\n");
        sb.append("from dts_runtime.ingestion_operator import DtsIngestionDockerOperator as DockerOperator\n");
        sb.append("from docker.types import Mount\n\n");
        sb.append(String.format("ADDAX_IMAGE = \"%s\"\n", addaxImage));
        sb.append(String.format("ADDAX_JOB_DIR = os.getenv(\"ADDAX_JOB_DIR\", \"%s\")\n", addaxJobDir));
        sb.append("ADDAX_LOG_DIR = os.getenv(\"ADDAX_LOG_DIR\", \"/opt/dts/logs/addax\")\n");
        sb.append("ADDAX_DOCKER_NETWORK = os.getenv(\"ADDAX_DOCKER_NETWORK\", \"dts-core\")\n");
        sb.append("ADDAX_DRIVER_DIR = os.getenv(\"ADDAX_DRIVER_DIR\", \"\")\n");
        sb.append("ADDAX_DRIVER_JARS = os.getenv(\"ADDAX_DRIVER_JARS\", \"\")\n\n\n");
        sb.append(buildAddaxCredentialSupportBlock());
        sb.append("\n");
        sb.append(buildOpenLineageSupportBlock(task, null));
        sb.append(buildDriverMountsSupportBlock(task));
        sb.append("\n\n");

        sb.append(String.format("with DAG(\n"));
        sb.append(String.format("    dag_id=\"%s\",\n", escapePythonString(dagId)));
        sb.append(String.format("    schedule=%s,\n", scheduleLiteral));
        sb.append("    start_date=datetime(2024, 1, 1),\n");
        sb.append("    catchup=False,\n");
        sb.append("    is_paused_upon_creation=False,\n");
        sb.append("    default_args={\"retries\": 0, \"execution_timeout\": timedelta(seconds=")
            .append(nativeExecutionTimeoutSeconds(task)).append(")},\n");
        sb.append(String.format("    tags=[\"addax\", \"etl\", \"ods\", \"%s\", \"%s\"],\n", sourceTag, nameTag));
        sb.append(") as dag:\n");

        List<String> taskIds = taskIdsForTables(perTableJobs.stream().map(AddaxJobService.PerTableJob::tableName).toList());
        for (int i = 0; i < perTableJobs.size(); i++) {
            AddaxJobService.PerTableJob job = perTableJobs.get(i);
            String opTaskId = taskIds.get(i);
            String jobPath = escapePythonString(job.containerJobPath());
            String lineageDatasets = pythonJsonLoads(lineageDatasetsJson(task, job.tableName()));

            sb.append(String.format("    %s = DockerOperator(\n", opTaskId));
            sb.append(String.format("        task_id=\"%s\",\n", opTaskId));
            sb.append("        image=ADDAX_IMAGE,\n");
            sb.append("        api_version=\"auto\",\n");
            sb.append("        auto_remove=True,\n");
            sb.append("        docker_url=\"unix://var/run/docker.sock\",\n");
            sb.append("        entrypoint=\"java\",\n");
            sb.append("        command=[\n");
            sb.append("            \"-cp\",\n");
            sb.append("            literal(ADDAX_RUNNER_JAR),\n");
            sb.append("            ADDAX_RUNNER_CLASS,\n");
            sb.append(String.format("            \"%s\",\n", jobPath));
            sb.append("        ],\n");
            sb.append("        network_mode=ADDAX_DOCKER_NETWORK,\n");
            sb.append("        mount_tmp_dir=False,\n");
            sb.append("        mounts=[\n");
        sb.append("            Mount(source=ADDAX_JOB_DIR, target=\"/opt/addax/jobs\", type=\"bind\"),\n");
        sb.append("            Mount(source=ADDAX_LOG_DIR, target=\"/opt/addax/log\", type=\"bind\"),\n");
            sb.append("            Mount(target=\"/decrypted\", source=None, type=\"tmpfs\", read_only=False),\n");
            sb.append("            *build_driver_mounts(),\n");
            sb.append("        ],\n");
            sb.append("        environment=build_addax_environment(),\n");
            if (StringUtils.hasText(lineageDatasets)) {
                sb.append(String.format("        on_success_callback=make_openlineage_callback(\"COMPLETE\", %s),\n", lineageDatasets));
                sb.append(String.format("        on_failure_callback=make_openlineage_callback(\"FAIL\", %s),\n", lineageDatasets));
            }
            sb.append("        tty=False,\n");
            sb.append("    )\n\n");
        }

        return sb.toString() + runtimeControlMarker(taskIds);
    }

    /** Shared by DAG generation and failed-table retry selection. */
    public List<String> taskIdsForTables(List<String> tables) {
        Set<String> used = new LinkedHashSet<>();
        List<String> result = new ArrayList<>();
        for (String table : tables) {
            String base = "addax_" + slugify(table);
            String id = base;
            int suffix = 2;
            while (!used.add(id)) id = base + "_" + suffix++;
            result.add(id);
        }
        return List.copyOf(result);
    }

    private String buildAddaxCredentialSupportBlock() {
        return """
            ADDAX_RUNNER_JAR = os.getenv("ADDAX_RUNNER_JAR", "/opt/addax/addax-env-runner.jar")
            ADDAX_RUNNER_CLASS = os.getenv("ADDAX_RUNNER_CLASS", "com.yuzhi.dts.addax.AddaxEnvRunner")


            def resolve_secret(primary_name, *fallback_names):
                for name in (primary_name, *fallback_names):
                    value = os.getenv(name)
                    if value:
                        return value
                    value = Variable.get(name, default_var="")
                    if value:
                        return value
                return ""


            def build_addax_environment():
                return {
                    # S10DC-174: Addax core.json parses text dates in PRC; keep the task JVM in the same zone
                    # so every text/date conversion agrees (the image default was UTC and shifted dates a day).
                    "TZ": os.environ.get("DTS_ADDAX_TIMEZONE", "Asia/Shanghai"),
                    # Sprint-37: 上传密文解密到 tmpfs(/decrypted) 供 Addax 读取；密钥经 Airflow worker 透传，明文不落盘
                    "TMPDIR": "/decrypted",
                    "DTS_INFRA_ENCRYPTION_KEY": os.environ.get("DTS_INFRA_ENCRYPTION_KEY", ""),
                    "DTS_INFRA_KEY_VERSION": os.environ.get("DTS_INFRA_KEY_VERSION", "v1"),
                    "DTS_ADDAX_READER_PASSWORD": resolve_secret(
                        "DTS_ADDAX_READER_PASSWORD",
                        "DTS_SOURCE_DB_PASSWORD",
                        "DTS_PTR_MYSQL_PASSWORD",
                    ),
                    "DTS_TARGET_DB_PASSWORD": resolve_secret(
                        "DTS_TARGET_DB_PASSWORD",
                        "DTS_ADDAX_WRITER_PASSWORD",
                    ),
                }

            """;
    }

    private String buildDriverMountsSupportBlock(IngestionTask task) {
        List<String> targetDirs = resolveDriverMountTargetDirs(task);
        List<String> taskDriverJars = resolveReferencedDriverJars(task);
        StringBuilder sb = new StringBuilder();
        sb.append("TASK_DRIVER_JARS = [");
        for (int i = 0; i < taskDriverJars.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append('"').append(escapePythonString(taskDriverJars.get(i))).append('"');
        }
        sb.append("]\n\n\n");
        sb.append("def build_driver_mounts():\n");
        sb.append("    mounts = []\n");
        sb.append("    if not ADDAX_DRIVER_DIR:\n");
        sb.append("        return mounts\n");
        sb.append("    jar_names = []\n");
        sb.append("    for jar_name in [jar.strip() for jar in ADDAX_DRIVER_JARS.split(\",\") if jar.strip()] + TASK_DRIVER_JARS:\n");
        sb.append("        if jar_name and jar_name not in jar_names:\n");
        sb.append("            jar_names.append(jar_name)\n");
        sb.append("    if not jar_names:\n");
        sb.append("        return mounts\n");
        sb.append("    target_dirs = [\n");
        for (String targetDir : targetDirs) {
            sb.append("        \"").append(escapePythonString(targetDir)).append("\",\n");
        }
        sb.append("    ]\n");
        sb.append("    for jar_name in jar_names:\n");
        sb.append("        host_path = os.path.join(ADDAX_DRIVER_DIR, jar_name)\n");
        sb.append("        if not os.path.exists(host_path):\n");
        sb.append("            continue\n");
        sb.append("        for target_dir in target_dirs:\n");
        sb.append("            mounts.append(\n");
        sb.append("                Mount(\n");
        sb.append("                    source=host_path,\n");
        sb.append("                    target=f\"{target_dir}/{jar_name}\",\n");
        sb.append("                    type=\"bind\",\n");
        sb.append("                    read_only=True,\n");
        sb.append("                )\n");
        sb.append("            )\n");
        sb.append("    return mounts\n");
        return sb.toString();
    }

    List<String> resolveDriverMountTargetDirs(IngestionTask task) {
        Set<String> dirs = new LinkedHashSet<>();
        dirs.add("/opt/addax/plugin/reader/rdbmsreader/lib");
        dirs.add("/opt/addax/plugin/reader/rdbmsreader/libs");
        dirs.add("/opt/addax/plugin/writer/rdbmswriter/lib");
        dirs.add("/opt/addax/plugin/writer/rdbmswriter/libs");
        if (task == null) {
            return List.copyOf(dirs);
        }
        String readerPlugin = resolveJdbcPluginName(task.getSourceType(), task.getSourceConfig(), true);
        if (StringUtils.hasText(readerPlugin)) {
            dirs.add("/opt/addax/plugin/reader/" + readerPlugin + "/libs");
        }
        String writerPlugin = resolveJdbcPluginName(task.getDestinationType(), task.getDestinationConfig(), false);
        if (StringUtils.hasText(writerPlugin)) {
            dirs.add("/opt/addax/plugin/writer/" + writerPlugin + "/libs");
        }
        return List.copyOf(dirs);
    }

    List<String> resolveReferencedDriverJars(IngestionTask task) {
        if (task == null) {
            return List.of();
        }
        Set<String> jars = new LinkedHashSet<>();
        collectDriverJars(task.getSourceConfig(), jars);
        collectDriverJars(task.getDestinationConfig(), jars);
        return List.copyOf(jars);
    }

    private void collectDriverJars(JsonNode node, Set<String> out) {
        if (node == null || !node.isObject()) {
            return;
        }
        for (String key : List.of("driverVersion", "driverJar", "driverFile", "driver_version", "driver_jar")) {
            JsonNode value = node.get(key);
            if (value != null && value.isTextual()) {
                String candidate = value.asText().trim();
                if (isSafeDriverJarName(candidate)) {
                    out.add(candidate);
                }
            }
        }
        for (String nested : List.of("reader", "readerConfig", "writer", "writerConfig")) {
            JsonNode child = node.get(nested);
            if (child != null && child.isObject()) {
                collectDriverJars(child, out);
            }
        }
    }

    private boolean isSafeDriverJarName(String value) {
        return StringUtils.hasText(value) && !value.contains("..") && SAFE_DRIVER_JAR.matcher(value).matches();
    }

    private String resolveJdbcPluginName(String rawType, JsonNode config, boolean reader) {
        String candidate = normalizePluginCandidate(rawType, reader);
        if (StringUtils.hasText(candidate)) {
            return candidate;
        }
        if (config == null || !config.isObject()) {
            return null;
        }
        List<String> keys = reader
            ? List.of("readerType", "reader", "type", "name", "sourceType")
            : List.of("writerType", "writer", "type", "name", "destinationType");
        for (String key : keys) {
            JsonNode value = config.get(key);
            if (value != null && value.isTextual()) {
                candidate = normalizePluginCandidate(value.asText(), reader);
                if (StringUtils.hasText(candidate)) {
                    return candidate;
                }
            }
        }
        String jdbcUrl = extractFirstJdbcUrl(config);
        if (StringUtils.hasText(jdbcUrl)) {
            String lower = jdbcUrl.trim().toLowerCase(Locale.ROOT);
            if (lower.startsWith("jdbc:oracle:")) return reader ? "oraclereader" : "oraclewriter";
            if (lower.startsWith("jdbc:sqlserver:")) return reader ? "sqlserverreader" : "sqlserverwriter";
            if (lower.startsWith("jdbc:mysql:") || lower.startsWith("jdbc:mariadb:")) return reader ? "mysqlreader" : "mysqlwriter";
            if (lower.startsWith("jdbc:postgresql:")) return reader ? "postgresqlreader" : "postgresqlwriter";
            if (lower.startsWith("jdbc:clickhouse:")) return reader ? "clickhousereader" : "clickhousewriter";
        }
        return null;
    }

    private String normalizePluginCandidate(String rawType, boolean reader) {
        if (!StringUtils.hasText(rawType)) {
            return null;
        }
        String lower = rawType.trim().toLowerCase(Locale.ROOT);
        if (reader) {
            return switch (lower) {
                case "oracle", "oraclereader" -> "oraclereader";
                case "sqlserver", "mssql", "sqlserverreader" -> "sqlserverreader";
                case "mysql", "mariadb", "mysqlreader" -> "mysqlreader";
                case "postgres", "postgresql", "pg", "postgresqlreader" -> "postgresqlreader";
                case "clickhouse", "clickhousereader" -> "clickhousereader";
                case "db2", "db2reader" -> "db2reader";
                default -> null;
            };
        }
        return switch (lower) {
            case "oracle", "oraclewriter" -> "oraclewriter";
            case "sqlserver", "mssql", "sqlserverwriter" -> "sqlserverwriter";
            case "mysql", "mariadb", "mysqlwriter" -> "mysqlwriter";
            case "postgres", "postgresql", "pg", "postgresqlwriter" -> "postgresqlwriter";
            case "clickhouse", "clickhousewriter" -> "clickhousewriter";
            default -> null;
        };
    }

    private String extractFirstJdbcUrl(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        for (String key : List.of("jdbcUrl", "jdbc_url", "url")) {
            JsonNode value = node.get(key);
            if (value == null) {
                continue;
            }
            if (value.isTextual() && StringUtils.hasText(value.asText())) {
                return value.asText().trim();
            }
            if (value.isArray() && !value.isEmpty() && value.get(0).isTextual() && StringUtils.hasText(value.get(0).asText())) {
                return value.get(0).asText().trim();
            }
        }
        JsonNode connection = node.get("connection");
        if (connection != null) {
            if (connection.isObject()) {
                return extractFirstJdbcUrl(connection);
            }
            if (connection.isArray()) {
                for (JsonNode entry : connection) {
                    String found = extractFirstJdbcUrl(entry);
                    if (StringUtils.hasText(found)) {
                        return found;
                    }
                }
            }
        }
        return null;
    }

    private String buildOpenLineageSupportBlock(IngestionTask task, String tableName) {
        String datasetsJson = lineageDatasetsJson(task, tableName);
        if (!StringUtils.hasText(datasetsJson)) {
            return "";
        }
        String openLineageUrl = escapePythonString(resolveOpenLineageUrl());
        return """

            OPENLINEAGE_URL = os.getenv("DTS_OPENLINEAGE_URL", "%s")
            OPENLINEAGE_SERVICE = os.getenv("DTS_OPENLINEAGE_SERVICE", "dts-airflow")
            OPENLINEAGE_ENABLED = os.getenv("DTS_OPENLINEAGE_ENABLED", "true").lower() not in ("0", "false", "no")
            LINEAGE_DATASETS = %s
            _DTS_INTERNAL_HTTP_OPENER = globals().get("_DTS_INTERNAL_HTTP_OPENER") or urllib.request.build_opener(urllib.request.ProxyHandler({}))


            def emit_openlineage_event(event_type, context, datasets):
                if not OPENLINEAGE_ENABLED or not OPENLINEAGE_URL:
                    return
                inputs = datasets.get("inputs") or []
                outputs = datasets.get("outputs") or []
                if not inputs or not outputs:
                    return
                dag_run = context.get("dag_run")
                run_id = getattr(dag_run, "run_id", None) or context.get("run_id") or context.get("ts_nodash")
                payload = {
                    "eventType": event_type,
                    "eventTime": context.get("ts"),
                    "run": {"runId": run_id},
                    "job": {"namespace": "airflow", "name": context["dag"].dag_id},
                    "inputs": inputs,
                    "outputs": outputs,
                }
                data = json.dumps(payload).encode("utf-8")
                request = urllib.request.Request(
                    OPENLINEAGE_URL,
                    data=data,
                    method="POST",
                    headers={
                        "Content-Type": "application/json",
                        "X-DTS-Service": OPENLINEAGE_SERVICE,
                    },
                )
                try:
                    _DTS_INTERNAL_HTTP_OPENER.open(request, timeout=5).read()
                except Exception as exc:
                    print(f"OpenLineage emit failed: {exc}")


            def make_openlineage_callback(event_type, datasets):
                def _callback(context):
                    emit_openlineage_event(event_type, context, datasets)
                return _callback

            """.formatted(openLineageUrl, pythonJsonLoads(datasetsJson));
    }

    private String lineageDatasetsJson(IngestionTask task, String tableName) {
        JsonNode tableMapping = task == null ? null : task.getTableMapping();
        if (tableMapping == null || !tableMapping.isArray() || tableMapping.isEmpty()) {
            return "";
        }
        List<Map<String, Object>> inputs = new ArrayList<>();
        List<Map<String, Object>> outputs = new ArrayList<>();
        String tableFilter = stripQualifier(tableName);
        Map<String, Object> classificationFacet = lineageClassificationFacet(task);
        for (JsonNode mapping : tableMapping) {
            if (mapping == null || !mapping.isObject()) {
                continue;
            }
            String source = firstText(mapping, "source", "sourceTable", "stream", "table");
            String target = firstText(mapping, "target", "targetTable", "ods", "dest");
            if (StringUtils.hasText(tableFilter) && !tableFilter.equalsIgnoreCase(stripQualifier(target)) && !tableFilter.equalsIgnoreCase(stripQualifier(source))) {
                continue;
            }
            Map<String, Object> input = lineageDataset(source, "source", classificationFacet);
            Map<String, Object> output = lineageDataset(target, "ods", classificationFacet);
            if (!input.isEmpty()) {
                inputs.add(input);
            }
            if (!output.isEmpty()) {
                outputs.add(output);
            }
        }
        if (inputs.isEmpty() || outputs.isEmpty()) {
            return "";
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("inputs", inputs);
        data.put("outputs", outputs);
        try {
            return JSON.writeValueAsString(data);
        } catch (Exception ex) {
            LOG.warn("[airflow] failed to serialize OpenLineage dataset mapping for task {}: {}", task != null ? task.getId() : null, ex.getMessage());
            return "";
        }
    }

    private Map<String, Object> lineageDataset(
        String qualifiedName,
        String fallbackNamespace,
        Map<String, Object> classificationFacet
    ) {
        String value = StringUtils.hasText(qualifiedName) ? qualifiedName.trim() : null;
        if (!StringUtils.hasText(value)) {
            return Map.of();
        }
        String namespace = fallbackNamespace;
        String name = value;
        int idx = value.lastIndexOf('.');
        if (idx > 0 && idx < value.length() - 1) {
            namespace = value.substring(0, idx);
            name = value.substring(idx + 1);
        }
        Map<String, Object> dataset = new LinkedHashMap<>();
        dataset.put("namespace", namespace);
        dataset.put("name", name);
        if (classificationFacet != null && !classificationFacet.isEmpty()) {
            dataset.put("facets", Map.of("dtsGovernance", classificationFacet));
        }
        return dataset;
    }

    private Map<String, Object> lineageClassificationFacet(IngestionTask task) {
        JsonNode seal = task == null ? null : task.getClassificationSeal();
        if (seal == null || !seal.isObject()) {
            return Map.of();
        }
        String effectiveLevel;
        try {
            effectiveLevel = SecurityLevelCatalog
                .requireDataLevel(seal.path("effectiveLevel").asText(null))
                .code();
        } catch (IllegalArgumentException ex) {
            return Map.of();
        }
        Map<String, Object> facet = new LinkedHashMap<>();
        facet.put("classification", effectiveLevel);
        copySealFacet(seal, facet, "sealId");
        copySealFacet(seal, facet, "subjectKey");
        copySealFacet(seal, facet, "snapshotVersion");
        copySealFacet(seal, facet, "checksum");
        return Map.copyOf(facet);
    }

    private void copySealFacet(JsonNode seal, Map<String, Object> facet, String field) {
        JsonNode value = seal.get(field);
        if (value == null || value.isNull()) {
            return;
        }
        if (value.isIntegralNumber()) {
            facet.put(field, value.longValue());
            return;
        }
        if (StringUtils.hasText(value.asText())) {
            facet.put(field, value.asText());
        }
    }

    private String pythonJsonLoads(String json) {
        if (!StringUtils.hasText(json)) {
            return "";
        }
        return "json.loads(r'''" + json.replace("'''", "\\'\\'\\'") + "''')";
    }

    private String resolveOpenLineageUrl() {
        String baseUrl = StringUtils.hasText(outboundPlatformProperties.getBaseUrl())
            ? outboundPlatformProperties.getBaseUrl().trim()
            : "http://dts-platform:8081";
        String apiPath = StringUtils.hasText(outboundPlatformProperties.getApiPath())
            ? outboundPlatformProperties.getApiPath().trim()
            : "/api";
        return joinUrl(joinUrl(baseUrl, apiPath), "/internal/lineage/openlineage");
    }

    private String joinUrl(String left, String right) {
        String normalizedLeft = StringUtils.hasText(left) ? left.trim() : "";
        String normalizedRight = StringUtils.hasText(right) ? right.trim() : "";
        if (!StringUtils.hasText(normalizedLeft)) {
            return normalizedRight;
        }
        if (!StringUtils.hasText(normalizedRight)) {
            return normalizedLeft;
        }
        return normalizedLeft.replaceAll("/+$", "") + "/" + normalizedRight.replaceAll("^/+", "");
    }

    private String stripQualifier(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String text = value.trim();
        int idx = text.lastIndexOf('.');
        return idx >= 0 && idx < text.length() - 1 ? text.substring(idx + 1) : text;
    }

    private String buildScheduleExpression(String schedule) {
        if (!StringUtils.hasText(schedule)) {
            return "None";
        }
        String normalized = schedule.trim();
        String lower = normalized.toLowerCase(Locale.ROOT);
        if ("manual".equals(lower) || "none".equals(lower)) {
            return "None";
        }
        if (lower.startsWith("interval:")) {
            String intervalText = normalized.substring("interval:".length()).trim();
            try {
                int minutes = Integer.parseInt(intervalText);
                if (minutes > 0) {
                    return "timedelta(minutes=" + minutes + ")";
                }
            } catch (NumberFormatException ignored) {}
            LOG.warn("[airflow] invalid interval schedule {}, fallback to manual trigger", normalized);
            return "None";
        }
        if (lower.startsWith("cron:")) {
            String cron = normalized.substring("cron:".length()).trim();
            if (!StringUtils.hasText(cron)) {
                LOG.warn("[airflow] empty cron schedule {}, fallback to manual trigger", normalized);
                return "None";
            }
            return "\"" + escapePythonString(cron) + "\"";
        }
        return "\"" + escapePythonString(normalized) + "\"";
    }

    private String resolveAddaxJobDir() {
        String fallback = addaxProperties.getJobDir();
        return normalizePath(fallback, "/opt/airflow/dags");
    }

    private String resolveDefaultJobPath(IngestionTask task) {
        String jobPath = task == null ? null : task.getAddaxJobPath();
        if (StringUtils.hasText(jobPath)) {
            Path path = Path.of(jobPath.trim());
            Path file = path.getFileName();
            if (file != null) {
                return "/opt/addax/jobs/" + file.toString();
            }
        }
        return "/opt/addax/jobs/job.json";
    }

    private String resolveAddaxImage() {
        return addaxProperties.getImage();
    }

    private String escapePythonString(String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    // ---- File source helpers for DAG pre-task table creation ----

    private boolean isFileSourceType(IngestionTask task) {
        if (task == null) return false;
        String st = task.getSourceType();
        if (!StringUtils.hasText(st)) return false;
        String lower = st.trim().toLowerCase();
        return "excel".equals(lower) || "csv".equals(lower)
            || "excelreader".equals(lower) || "txtfilereader".equals(lower);
    }

    private String sanitizeTag(String value, String fallback) {
        if (!StringUtils.hasText(value)) {
            return fallback;
        }
        String tag = NON_SAFE.matcher(value.trim().toLowerCase()).replaceAll("-");
        tag = tag.replaceAll("^-+", "").replaceAll("-+$", "");
        return StringUtils.hasText(tag) ? tag : fallback;
    }

    /**
     * Build a thin Airflow DAG for API ingestion.
     * Business runtime stays in dts-ingestion; Airflow only triggers and polls it.
     */
    private long nativeExecutionTimeoutSeconds(IngestionTask task) {
        JsonNode sync = task == null ? null : task.getSyncConfig();
        long seconds = sync == null ? 3600 : sync.path("executionTimeoutSeconds").asLong(3600);
        if (seconds < 1 || seconds > 86400)
            throw new IllegalArgumentException("EXECUTION_TIMEOUT_INVALID: executionTimeoutSeconds must be between 1 and 86400");
        return seconds;
    }

    private String buildApiDagSource(String dagId, IngestionTask task) {
        String taskName = task.getName() == null ? "" : task.getName();
        String scheduleLiteral = buildScheduleExpression(task.getSyncSchedule());
        String taskIdLiteral = resolveTaskId(task);
        long ingestionTaskId = task.getId() == null ? 0L : task.getId();
        boolean apiSource = com.yuzhi.dts.ingestion.service.etl.api.ApiConnectorTypes.isApiSourceType(task.getSourceType());
        JsonNode sync = task.getSyncConfig();
        long executionTimeoutSeconds = apiSource ? Math.max(1L, apiProperties.getExecutionTimeout().toSeconds())
            : nativeExecutionTimeoutSeconds(task);
        if (executionTimeoutSeconds < 1 || executionTimeoutSeconds > 86400)
            throw new IllegalArgumentException("EXECUTION_TIMEOUT_INVALID: executionTimeoutSeconds must be between 1 and 86400");
        JsonNode governance = sync == null ? null : sync.path("governance");
        int maxActiveRuns = governance == null ? 1 : governance.path("maxConcurrentRuns").asInt(1);
        if (maxActiveRuns < 1 || maxActiveRuns > 64)
            throw new IllegalArgumentException("EXECUTION_CONCURRENCY_INVALID: maxConcurrentRuns must be between 1 and 64");
        // This DAG orchestrates a submission. The actual writer/committed API execution owns data lineage.

        return """
            from __future__ import annotations

            import json
            import os
            import time
            import urllib.error
            import urllib.request
            import uuid
            from datetime import datetime, timedelta

            from airflow import DAG
            from airflow.operators.python import PythonOperator

            INGESTION_TASK_ID = %d
            INGESTION_TASK_NAME = "%s"
            INGESTION_BASE_URL = os.getenv("DTS_INGESTION_INTERNAL_BASE_URL", "http://dts-ingestion:8083").rstrip("/")
            SERVICE_NAME = "dts-airflow"
            SERVICE_TOKEN = os.getenv("DTS_AIRFLOW_TO_INGESTION_TOKEN", "")
            POLL_INTERVAL_SECONDS = max(1, min(60, int(os.getenv("DTS_API_INGESTION_POLL_INTERVAL_SECONDS", "5"))))
            EXECUTION_TIMEOUT_SECONDS = %d
            POLL_TIMEOUT_SECONDS = max(1, min(EXECUTION_TIMEOUT_SECONDS,
                int(os.getenv("DTS_API_INGESTION_POLL_TIMEOUT_SECONDS", str(EXECUTION_TIMEOUT_SECONDS)))))
            _DTS_INTERNAL_HTTP_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


            def _dag_conf(context, key):
                run = context.get("dag_run") if isinstance(context, dict) else None
                conf = getattr(run, "conf", None) or {}
                return conf.get(key)


            def _call_ingestion_api(method, path, payload=None):
                headers = {
                    "Content-Type": "application/json",
                    "X-DTS-Service": SERVICE_NAME,
                }
                if SERVICE_TOKEN:
                    headers["X-DTS-Service-Token"] = SERVICE_TOKEN
                body = json.dumps(payload).encode("utf-8") if payload is not None else None
                request = urllib.request.Request(
                    INGESTION_BASE_URL + path,
                    data=body,
                    method=method,
                    headers=headers,
                )
                try:
                    with _DTS_INTERNAL_HTTP_OPENER.open(request, timeout=30) as response:
                        raw = response.read().decode("utf-8")
                        return json.loads(raw) if raw else {}
                except urllib.error.HTTPError as ex:
                    raw = ex.read().decode("utf-8", "ignore")
                    raise RuntimeError(f"DTS_API_INGESTION_HTTP_{ex.code}: {raw}") from ex


            def _copy_conf(payload, context, field, *aliases):
                for key in (field, *aliases):
                    value = _dag_conf(context, key)
                    if value is not None:
                        payload[field] = value
                        return


            def _cancel_submitted_execution(execution_id, payload):
                fields = ("taskId", "revisionId", "configChecksum", "airflowDagId", "airflowRunId")
                if not all(payload.get(field) is not None for field in fields):
                    return  # Legacy API workers enforce their own execution deadline.
                _call_ingestion_api("POST", f"/internal/api-ingestion/submissions/{execution_id}/cancel",
                    {field: payload[field] for field in fields})


            def _trigger_api_ingestion(**context):
                batch_id = _dag_conf(context, "batchId") or _dag_conf(context, "batch_id") or str(uuid.uuid4())
                payload = {
                    "taskId": INGESTION_TASK_ID,
                    "batchId": batch_id,
                    "airflowRunId": context.get("run_id"),
                    "logicalDate": str(context.get("logical_date") or ""),
                }
                _copy_conf(payload, context, "mode")
                _copy_conf(payload, context, "backfillWindowStart", "backfill_window_start")
                _copy_conf(payload, context, "backfillWindowEnd", "backfill_window_end")
                _copy_conf(payload, context, "backfillCursorColumn", "backfill_cursor_column")

                response = _call_ingestion_api("POST", "/internal/api-ingestion/executions", payload)
                execution_id = response.get("id") or response.get("executionId")
                if not execution_id:
                    raise RuntimeError("DTS_API_INGESTION_EXECUTION_ID_MISSING")

                deadline = time.monotonic() + POLL_TIMEOUT_SECONDS
                last_status = "UNKNOWN"
                terminal = False
                try:
                    while time.monotonic() < deadline:
                        state = _call_ingestion_api("GET", f"/internal/api-ingestion/executions/{execution_id}")
                        last_status = str(state.get("status") or "").upper()
                        if last_status in ("SUCCEEDED", "SUCCESS", "COMPLETED", "DONE"):
                            terminal = True
                            return state
                        if last_status in ("FAILED", "ERROR", "CANCELED", "CANCELLED"):
                            terminal = True
                            message = state.get("errorMessage") or state.get("message") or last_status
                            raise RuntimeError(f"DTS_API_INGESTION_FAILED: {message}")
                        time.sleep(POLL_INTERVAL_SECONDS)
                    raise TimeoutError(f"DTS_API_INGESTION_TIMEOUT: execution={execution_id} status={last_status}")
                finally:
                    if not terminal:
                        try:
                            _cancel_submitted_execution(execution_id, payload)
                        except Exception as failure:
                            # Keep the original wait failure; cancellation intent or stop proof may still be pending.
                            context["ti"].log.warning("INGESTION_CANCEL_UNCONFIRMED execution=%%s error_type=%%s",
                                execution_id, type(failure).__name__)


            with DAG(
                dag_id="%s",
                description="Ingestion submission: " + INGESTION_TASK_NAME,
                start_date=datetime(2024, 1, 1),
                schedule=%s,
                catchup=False,
                max_active_runs=%d,
                default_args={
                    "owner": "dts-ingestion",
                    "retries": 0,
                    "execution_timeout": timedelta(seconds=%d),
                },
                tags=["dts", "ingestion", "%s"],
            ) as dag:
                api_run = PythonOperator(
                    task_id="%s",
                    python_callable=_trigger_api_ingestion,
                )
            """.formatted(
                ingestionTaskId,
                escapePythonString(taskName),
                executionTimeoutSeconds,
                escapePythonString(dagId),
                scheduleLiteral,
                maxActiveRuns,
                executionTimeoutSeconds + 60,
                apiSource ? "api" : "submission",
                escapePythonString(taskIdLiteral)
            );
    }

}
