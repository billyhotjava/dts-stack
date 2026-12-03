package com.yuzhi.dts.platform.service.development;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Runs development scripts in an explicitly configured, isolated container.
 */
@Component
public class SandboxedScriptExecutionRunner implements ScriptExecutionRunner {

    public static final String MODE_CONTAINER_SANDBOX = "CONTAINER_SANDBOX";

    public static final int DEFAULT_TIMEOUT_SECONDS = 60;
    public static final int DEFAULT_MAX_OUTPUT_BYTES = 64 * 1024;
    public static final int DEFAULT_MAX_MEMORY_MB = 512;
    public static final int DEFAULT_MAX_CPU_SECONDS = 60;
    public static final int DEFAULT_MAX_PROCESSES = 64;

    private static final Pattern SAFE_IMAGE_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._/:@-]{0,254}$");
    private static final Pattern SAFE_RUNTIME_PATTERN = Pattern.compile("^[A-Za-z0-9._/-]{1,128}$");

    private final String configuredIsolationMode;
    private final String sandboxImage;
    private final String containerRuntime;

    public SandboxedScriptExecutionRunner() {
        this("AUTO", "", "docker");
    }

    @Autowired
    public SandboxedScriptExecutionRunner(
        @Value("${dts.development.script.isolation-mode:AUTO}") String isolationMode,
        @Value("${dts.development.script.sandbox-image:}") String sandboxImage,
        @Value("${dts.development.script.container-runtime:docker}") String containerRuntime
    ) {
        this.configuredIsolationMode = StringUtils.hasText(isolationMode) ? isolationMode.trim().toUpperCase(Locale.ROOT) : "AUTO";
        this.sandboxImage = sandboxImage == null ? "" : sandboxImage.trim();
        this.containerRuntime = StringUtils.hasText(containerRuntime) ? containerRuntime.trim() : "docker";
    }

    public String resolveEffectiveIsolationMode() {
        if (!"AUTO".equals(configuredIsolationMode) && !"CONTAINER".equals(configuredIsolationMode)) {
            throw new SandboxUnavailableException("脚本执行须配置容器沙箱，应用进程不执行用户脚本");
        }
        requireValidContainerConfig();
        if (!isContainerRuntimeAvailable(containerRuntime)) {
            throw new SandboxUnavailableException("已配置的脚本容器运行时不可用");
        }
        return MODE_CONTAINER_SANDBOX;
    }

    @Override
    public ExecutionResult execute(ExecutionRequest request) throws Exception {
        if (request == null) {
            throw new IllegalArgumentException("执行请求不能为空");
        }
        String scriptType = normalizeScriptType(request.scriptType());
        if (!StringUtils.hasText(request.content())) {
            throw new IllegalArgumentException("脚本内容不能为空");
        }

        String effectiveMode = resolveEffectiveIsolationMode();
        int timeoutSeconds = request.timeoutSeconds() > 0 ? request.timeoutSeconds() : DEFAULT_TIMEOUT_SECONDS;
        int maxOutputBytes = request.maxOutputBytes() > 0 ? request.maxOutputBytes() : DEFAULT_MAX_OUTPUT_BYTES;
        String scriptFileName = "PYTHON".equals(scriptType) ? "script.py" : "script.sh";

        Path workDir = request.workDir() != null ? request.workDir() : Files.createTempDirectory("dts-script-run-");
        try {
            Files.createDirectories(workDir);
            Path scriptFile = workDir.resolve(scriptFileName);
            Files.writeString(scriptFile, request.content(), StandardCharsets.UTF_8);

            requireLocalSandboxImage(workDir);
            ProcessBuilder pb = new ProcessBuilder(buildContainerCommand(request)).redirectInput(scriptFile.toFile());
            pb.directory(workDir.toFile());
            sanitizeEnvironment(pb.environment(), workDir);

            Process process = pb.start();
            CompletableFuture<String> stdoutFuture = CompletableFuture.supplyAsync(() -> drainStream(process.getInputStream(), maxOutputBytes));
            CompletableFuture<String> stderrFuture = CompletableFuture.supplyAsync(() -> drainStream(process.getErrorStream(), maxOutputBytes));

            try {
                boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
                if (!finished) {
                    stopSandbox(process, request, workDir);
                    String stdout = stdoutFuture.completeOnTimeout("", 2, TimeUnit.SECONDS).join();
                    String stderr = stderrFuture.completeOnTimeout("", 2, TimeUnit.SECONDS).join();
                    return new ExecutionResult(-1, true, stdout, stderr, effectiveMode);
                }

                String stdout = stdoutFuture.get(5, TimeUnit.SECONDS);
                String stderr = stderrFuture.get(5, TimeUnit.SECONDS);
                return new ExecutionResult(process.exitValue(), false, stdout, stderr, effectiveMode);
            } catch (InterruptedException ex) {
                stopSandbox(process, request, workDir);
                throw ex;
            }
        } finally {
            deleteDirectoryRecursively(workDir);
        }
    }

    public List<String> buildContainerCommand(ExecutionRequest request) {
        requireValidContainerConfig();
        String scriptType = normalizeScriptType(request.scriptType());
        int maxMemoryMb = request.maxMemoryMb() > 0 ? request.maxMemoryMb() : DEFAULT_MAX_MEMORY_MB;
        int maxProcesses = request.maxProcesses() > 0 ? request.maxProcesses() : DEFAULT_MAX_PROCESSES;

        List<String> command = new ArrayList<>();
        command.add(containerRuntime);
        command.add("run");
        command.add("--rm");
        command.add("-i");
        command.add("--name");
        command.add(containerName(request));
        command.add("--network=none");
        command.add("--read-only");
        command.add("--tmpfs");
        command.add("/tmp:rw,noexec,nosuid,size=64m");
        command.add("--cap-drop=ALL");
        command.add("--security-opt=no-new-privileges");
        command.add("--memory=" + maxMemoryMb + "m");
        command.add("--cpus=1");
        command.add("--pids-limit=" + maxProcesses);
        command.add("--user");
        command.add("65534:65534");
        command.add("-e");
        command.add("HOME=/tmp");
        command.add("-e");
        command.add("TMPDIR=/tmp");
        command.add("-e");
        command.add("LANG=C.UTF-8");
        command.add("-e");
        command.add("LC_ALL=C.UTF-8");
        command.add("-e");
        command.add("PYTHONDONTWRITEBYTECODE=1");
        command.add("-e");
        command.add("PYTHONNOUSERSITE=1");
        command.add("-w");
        command.add("/tmp");
        command.add("--entrypoint");
        boolean python = "PYTHON".equals(scriptType);
        command.add(python ? "python3" : "bash");
        command.add(sandboxImage);
        command.add(python ? "-I" : "--noprofile");
        command.add(python ? "-S" : "--norc");
        command.add(python ? "-" : "-s");
        return List.copyOf(command);
    }

    private void requireLocalSandboxImage(Path workDir) throws IOException, InterruptedException {
        ProcessBuilder inspect = new ProcessBuilder(containerRuntime, "image", "inspect", sandboxImage)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD);
        sanitizeEnvironment(inspect.environment(), workDir);
        Process process = inspect.start();
        try {
            if (!process.waitFor(5, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new SandboxUnavailableException("脚本容器运行时不可达，或配置的沙箱镜像尚未导入");
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    public static void sanitizeEnvironment(Map<String, String> env, Path workDir) {
        if (env == null) {
            return;
        }
        String inheritedPath = env.get("PATH");
        String workDirPath = workDir.toAbsolutePath().toString();
        env.clear();
        env.put("PATH", StringUtils.hasText(inheritedPath) ? inheritedPath : "/usr/local/bin:/usr/bin:/bin");
        env.put("HOME", workDirPath);
        env.put("TMPDIR", workDirPath);
        env.put("LANG", "C.UTF-8");
        env.put("LC_ALL", "C.UTF-8");
        env.put("PYTHONDONTWRITEBYTECODE", "1");
        env.put("PYTHONNOUSERSITE", "1");
    }

    public static void deleteDirectoryRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }

    private void requireValidContainerConfig() {
        if (!StringUtils.hasText(sandboxImage) || !SAFE_IMAGE_PATTERN.matcher(sandboxImage).matches()) {
            throw new SandboxUnavailableException("请配置 dts.development.script.sandbox-image 后再执行 Python 或 Shell");
        }
        if (!SAFE_RUNTIME_PATTERN.matcher(containerRuntime).matches()) {
            throw new SandboxUnavailableException("脚本容器运行时命令无效");
        }
    }

    private static String normalizeScriptType(String scriptType) {
        String normalized = scriptType == null ? "" : scriptType.trim().toUpperCase(Locale.ROOT);
        if ("PYTHON".equals(normalized) || "SHELL".equals(normalized)) {
            return normalized;
        }
        throw new IllegalArgumentException("沙箱执行器仅支持 PYTHON / SHELL 脚本，不支持: " + scriptType);
    }

    private static boolean isContainerRuntimeAvailable(String runtime) {
        if (!StringUtils.hasText(runtime) || !SAFE_RUNTIME_PATTERN.matcher(runtime).matches()) {
            return false;
        }
        if (runtime.contains("/")) {
            return Files.isExecutable(Path.of(runtime));
        }
        String pathEnv = System.getenv("PATH");
        if (!StringUtils.hasText(pathEnv)) {
            return false;
        }
        for (String segment : pathEnv.split(":")) {
            if (!StringUtils.hasText(segment)) {
                continue;
            }
            try {
                if (Files.isExecutable(Path.of(segment).resolve(runtime))) {
                    return true;
                }
            } catch (Exception ignored) {}
        }
        return false;
    }

    private static String containerName(ExecutionRequest request) {
        return "dts-script-" + request.runId();
    }

    private void stopSandbox(Process process, ExecutionRequest request, Path workDir) throws IOException, InterruptedException {
        process.destroyForcibly();
        process.waitFor(2, TimeUnit.SECONDS);
        ProcessBuilder cleanup = new ProcessBuilder(containerRuntime, "rm", "-f", containerName(request))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD);
        sanitizeEnvironment(cleanup.environment(), workDir);
        Process removal = cleanup.start();
        if (!removal.waitFor(5, TimeUnit.SECONDS)) {
            removal.destroyForcibly();
            throw new IOException("脚本容器清理超时");
        }
    }

    static final class SandboxUnavailableException extends IllegalStateException {
        SandboxUnavailableException(String message) {
            super(message);
        }
    }

    private static String drainStream(InputStream in, int maxOutputBytes) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        AtomicBoolean truncated = new AtomicBoolean(false);
        try (InputStream stream = in) {
            byte[] chunk = new byte[4096];
            int n;
            while ((n = stream.read(chunk)) != -1) {
                if (buffer.size() < maxOutputBytes) {
                    int allowed = Math.min(n, maxOutputBytes - buffer.size());
                    buffer.write(chunk, 0, allowed);
                    if (allowed < n) {
                        truncated.set(true);
                    }
                } else {
                    truncated.set(true);
                }
            }
        } catch (IOException ignored) {}
        String text = buffer.toString(StandardCharsets.UTF_8);
        if (truncated.get()) {
            return text + (text.endsWith("\n") ? "" : "\n") + "... [输出已超过 " + maxOutputBytes + "B 上限，已截断] ...";
        }
        return text;
    }
}
