package com.yuzhi.dts.platform.service.development;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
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
 * Default {@link ScriptExecutionRunner} supporting hardened container execution
 * ({@code CONTAINER_SANDBOX}) and OS resource-limited subprocess execution
 * ({@code RESTRICTED_SUBPROCESS_RLIMIT}).
 */
@Component
public class SandboxedScriptExecutionRunner implements ScriptExecutionRunner {

    public static final String MODE_CONTAINER_SANDBOX = "CONTAINER_SANDBOX";
    public static final String MODE_RESTRICTED_SUBPROCESS_RLIMIT = "RESTRICTED_SUBPROCESS_RLIMIT";

    public static final int DEFAULT_TIMEOUT_SECONDS = 60;
    public static final int DEFAULT_MAX_OUTPUT_BYTES = 64 * 1024;
    public static final int DEFAULT_MAX_MEMORY_MB = 512;
    public static final int DEFAULT_MAX_CPU_SECONDS = 60;
    public static final int DEFAULT_MAX_PROCESSES = 64;

    private static final int DEFAULT_MAX_FILE_BLOCKS = 20_480; // 10 MiB in 512-byte blocks
    private static final int DEFAULT_MAX_OPEN_FILES = 64;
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
        if ("CONTAINER".equals(configuredIsolationMode)) {
            requireValidContainerConfig();
            return MODE_CONTAINER_SANDBOX;
        }
        if ("RESTRICTED_SUBPROCESS".equals(configuredIsolationMode)) {
            return MODE_RESTRICTED_SUBPROCESS_RLIMIT;
        }
        if (StringUtils.hasText(sandboxImage) && SAFE_IMAGE_PATTERN.matcher(sandboxImage).matches() && isContainerRuntimeAvailable(containerRuntime)) {
            return MODE_CONTAINER_SANDBOX;
        }
        return MODE_RESTRICTED_SUBPROCESS_RLIMIT;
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

            List<String> command;
            if (MODE_CONTAINER_SANDBOX.equals(effectiveMode)) {
                applyPosixPermissions(workDir, "rwxr-xr-x");
                applyPosixPermissions(scriptFile, "rw-r--r--");
                command = buildContainerCommand(request, workDir, scriptFileName);
            } else {
                applyPosixPermissions(workDir, "rwx------");
                applyPosixPermissions(scriptFile, "rw-------");
                command = buildRestrictedSubprocessCommand(request, scriptFile);
            }

            ProcessBuilder pb = new ProcessBuilder(command);
            pb.directory(workDir.toFile());
            sanitizeEnvironment(pb.environment(), workDir);

            Process process = pb.start();
            CompletableFuture<String> stdoutFuture = CompletableFuture.supplyAsync(() -> drainStream(process.getInputStream(), maxOutputBytes));
            CompletableFuture<String> stderrFuture = CompletableFuture.supplyAsync(() -> drainStream(process.getErrorStream(), maxOutputBytes));

            try {
                boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
                if (!finished) {
                    destroyProcessTree(process);
                    String stdout = stdoutFuture.completeOnTimeout("", 2, TimeUnit.SECONDS).join();
                    String stderr = stderrFuture.completeOnTimeout("", 2, TimeUnit.SECONDS).join();
                    return new ExecutionResult(-1, true, stdout, stderr, effectiveMode);
                }

                String stdout = stdoutFuture.get(5, TimeUnit.SECONDS);
                String stderr = stderrFuture.get(5, TimeUnit.SECONDS);
                return new ExecutionResult(process.exitValue(), false, stdout, stderr, effectiveMode);
            } catch (InterruptedException ex) {
                destroyProcessTree(process);
                throw ex;
            }
        } finally {
            deleteDirectoryRecursively(workDir);
        }
    }

    public List<String> buildContainerCommand(ExecutionRequest request, Path workDir, String scriptFileName) {
        requireValidContainerConfig();
        String scriptType = normalizeScriptType(request.scriptType());
        int maxMemoryMb = request.maxMemoryMb() > 0 ? request.maxMemoryMb() : DEFAULT_MAX_MEMORY_MB;
        int maxProcesses = request.maxProcesses() > 0 ? request.maxProcesses() : DEFAULT_MAX_PROCESSES;

        List<String> command = new ArrayList<>();
        command.add(containerRuntime);
        command.add("run");
        command.add("--rm");
        if (request.networkDisabled()) {
            command.add("--network=none");
        }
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
        command.add("-v");
        command.add(workDir.toAbsolutePath() + ":/work:ro");
        command.add("-w");
        command.add("/work");
        command.add(sandboxImage);

        String containerScript = "/work/" + scriptFileName;
        if ("PYTHON".equals(scriptType)) {
            command.add("python3");
            command.add("-I");
            command.add("-S");
            command.add(containerScript);
        } else {
            command.add("bash");
            command.add("--noprofile");
            command.add("--norc");
            command.add(containerScript);
        }
        return List.copyOf(command);
    }

    public List<String> buildRestrictedSubprocessCommand(ExecutionRequest request, Path scriptFile) {
        String scriptType = normalizeScriptType(request.scriptType());
        int timeoutSeconds = request.timeoutSeconds() > 0 ? request.timeoutSeconds() : DEFAULT_TIMEOUT_SECONDS;
        int cpuSeconds = request.maxCpuSeconds() > 0 ? request.maxCpuSeconds() : timeoutSeconds;
        int maxMemoryMb = request.maxMemoryMb() > 0 ? request.maxMemoryMb() : DEFAULT_MAX_MEMORY_MB;
        long memKb = (long) maxMemoryMb * 1024L;

        String execCommand = "PYTHON".equals(scriptType)
            ? "exec python3 -I -S \"$1\""
            : "exec bash --noprofile --norc \"$1\"";
        String wrapper =
            "umask 077; " +
            "ulimit -c 0 -t " + cpuSeconds + " -v " + memKb + " -f " + DEFAULT_MAX_FILE_BLOCKS + " -n " + DEFAULT_MAX_OPEN_FILES +
            " 2>/dev/null || ulimit -c 0 -t " + cpuSeconds + " -f " + DEFAULT_MAX_FILE_BLOCKS + " -n " + DEFAULT_MAX_OPEN_FILES + "; " +
            execCommand;

        return List.of("bash", "--noprofile", "--norc", "-c", wrapper, "_", scriptFile.toAbsolutePath().toString());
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
            throw new IllegalStateException("CONTAINER 隔离模式需要配置合法的 dts.development.script.sandbox-image");
        }
        if (!SAFE_RUNTIME_PATTERN.matcher(containerRuntime).matches()) {
            throw new IllegalStateException("CONTAINER 隔离模式的容器运行时命令非法: " + containerRuntime);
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

    private static void applyPosixPermissions(Path path, String perms) {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(perms));
        } catch (UnsupportedOperationException | IOException ignored) {}
    }

    private static void destroyProcessTree(Process process) {
        try {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (Exception ignored) {}
        process.destroyForcibly();
        try {
            process.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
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
