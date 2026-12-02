package com.yuzhi.dts.platform.service.development;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.domain.development.DevScriptAsset;
import com.yuzhi.dts.platform.domain.development.DevScriptRun;
import com.yuzhi.dts.platform.domain.development.DevScriptVersion;
import com.yuzhi.dts.platform.repository.development.DevScriptAssetRepository;
import com.yuzhi.dts.platform.repository.development.DevScriptRunRepository;
import com.yuzhi.dts.platform.repository.development.DevScriptVersionRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.development.dto.ScriptRunRequest;
import com.yuzhi.dts.platform.service.modeling.DataStandardSecurity;
import com.yuzhi.dts.platform.service.security.OrganizationVisibilityService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class ScriptStudioSandboxRunnerTest {

    @Test
    void restrictedPythonExecutionCapturesStdoutStderrSanitizesEnvAndCleansWorkDir(@TempDir Path tempRoot) throws Exception {
        SandboxedScriptExecutionRunner runner = new SandboxedScriptExecutionRunner("RESTRICTED_SUBPROCESS", "", "docker");
        Path runDir = tempRoot.resolve("py-run");
        String script = """
            import os, sys
            print("PY_OUT=ok")
            print("PY_CWD=" + os.getcwd())
            print("PY_ENV=" + ",".join(sorted(os.environ.keys())))
            sys.stderr.write("PY_ERR=warn\\n")
            """;

        ScriptExecutionRunner.ExecutionResult result = runner.execute(
            new ScriptExecutionRunner.ExecutionRequest(
                UUID.randomUUID(),
                "PYTHON",
                script,
                15,
                64 * 1024,
                512,
                15,
                64,
                true,
                runDir
            )
        );

        assertThat(result.exitCode()).isZero();
        assertThat(result.timedOut()).isFalse();
        assertThat(result.isolationMode()).isEqualTo(SandboxedScriptExecutionRunner.MODE_RESTRICTED_SUBPROCESS_RLIMIT);
        assertThat(result.stdout()).contains("PY_OUT=ok");
        assertThat(result.stdout()).contains("PY_CWD=" + runDir.toAbsolutePath());
        assertThat(result.stdout()).contains("PYTHONDONTWRITEBYTECODE");
        assertThat(result.stdout()).contains("PYTHONNOUSERSITE");
        assertThat(result.stdout()).doesNotContain("SPRING_DATASOURCE_PASSWORD");
        assertThat(result.stdout()).doesNotContain("SSH_AUTH_SOCK");
        assertThat(result.stdout()).doesNotContain("JAVA_HOME");
        assertThat(result.stderr()).contains("PY_ERR=warn");
        assertThat(Files.exists(runDir)).isFalse();
    }

    @Test
    void restrictedShellExecutionCapturesOutputAndCleansWorkDir(@TempDir Path tempRoot) throws Exception {
        SandboxedScriptExecutionRunner runner = new SandboxedScriptExecutionRunner("AUTO", "", "docker");
        Path runDir = tempRoot.resolve("sh-run");
        String script = """
            echo "SH_OUT=hello"
            echo "SH_HOME=$HOME"
            echo "SH_TMP=$TMPDIR"
            echo "SH_ERR=notice" >&2
            """;

        ScriptExecutionRunner.ExecutionResult result = runner.execute(
            new ScriptExecutionRunner.ExecutionRequest(
                UUID.randomUUID(),
                "SHELL",
                script,
                15,
                64 * 1024,
                512,
                15,
                64,
                true,
                runDir
            )
        );

        assertThat(result.exitCode()).isZero();
        assertThat(result.timedOut()).isFalse();
        assertThat(result.isolationMode()).isEqualTo(SandboxedScriptExecutionRunner.MODE_RESTRICTED_SUBPROCESS_RLIMIT);
        assertThat(result.stdout()).contains("SH_OUT=hello");
        assertThat(result.stdout()).contains("SH_HOME=" + runDir.toAbsolutePath());
        assertThat(result.stdout()).contains("SH_TMP=" + runDir.toAbsolutePath());
        assertThat(result.stderr()).contains("SH_ERR=notice");
        assertThat(Files.exists(runDir)).isFalse();
    }

    @Test
    void restrictedExecutionEnforcesTimeoutForceKillsDescendantsAndCleansWorkDir(@TempDir Path tempRoot) throws Exception {
        SandboxedScriptExecutionRunner runner = new SandboxedScriptExecutionRunner("RESTRICTED_SUBPROCESS", "", "docker");
        Path runDir = tempRoot.resolve("timeout-run");

        long startNanos = System.nanoTime();
        ScriptExecutionRunner.ExecutionResult result = runner.execute(
            new ScriptExecutionRunner.ExecutionRequest(
                UUID.randomUUID(),
                "SHELL",
                "echo started\nsleep 30\necho never_reached",
                1,
                64 * 1024,
                512,
                10,
                64,
                true,
                runDir
            )
        );
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;

        assertThat(result.timedOut()).isTrue();
        assertThat(result.exitCode()).isEqualTo(-1);
        assertThat(result.isolationMode()).isEqualTo(SandboxedScriptExecutionRunner.MODE_RESTRICTED_SUBPROCESS_RLIMIT);
        assertThat(result.stdout()).doesNotContain("never_reached");
        assertThat(elapsedMs).isLessThan(10_000L);
        assertThat(Files.exists(runDir)).isFalse();
    }

    @Test
    void restrictedExecutionTruncatesOversizedOutputSafely(@TempDir Path tempRoot) throws Exception {
        SandboxedScriptExecutionRunner runner = new SandboxedScriptExecutionRunner("RESTRICTED_SUBPROCESS", "", "docker");
        Path runDir = tempRoot.resolve("truncate-run");

        ScriptExecutionRunner.ExecutionResult result = runner.execute(
            new ScriptExecutionRunner.ExecutionRequest(
                UUID.randomUUID(),
                "PYTHON",
                "print('A' * 4096)",
                15,
                256,
                512,
                15,
                64,
                true,
                runDir
            )
        );

        assertThat(result.exitCode()).isZero();
        assertThat(result.timedOut()).isFalse();
        assertThat(result.stdout()).contains("已截断");
        assertThat(Files.exists(runDir)).isFalse();
    }

    @Test
    void sanitizeEnvironmentStripsParentSecretsAndKeepsSandboxWhitelist(@TempDir Path workDir) {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("PATH", "/usr/bin:/bin");
        env.put("SPRING_DATASOURCE_PASSWORD", "db-secret");
        env.put("KEYCLOAK_CLIENT_SECRET", "kc-secret");
        env.put("DTS_JWT_SECRET", "jwt-secret");
        env.put("AWS_SECRET_ACCESS_KEY", "aws-secret");

        SandboxedScriptExecutionRunner.sanitizeEnvironment(env, workDir);

        assertThat(env).containsOnlyKeys(
            "PATH",
            "HOME",
            "TMPDIR",
            "LANG",
            "LC_ALL",
            "PYTHONDONTWRITEBYTECODE",
            "PYTHONNOUSERSITE"
        );
        assertThat(env.get("HOME")).isEqualTo(workDir.toAbsolutePath().toString());
        assertThat(env.get("TMPDIR")).isEqualTo(workDir.toAbsolutePath().toString());
        assertThat(env.get("LANG")).isEqualTo("C.UTF-8");
        assertThat(env.get("PYTHONDONTWRITEBYTECODE")).isEqualTo("1");
        assertThat(env.get("PYTHONNOUSERSITE")).isEqualTo("1");
        assertThat(env).doesNotContainKeys("SPRING_DATASOURCE_PASSWORD", "KEYCLOAK_CLIENT_SECRET", "DTS_JWT_SECRET", "AWS_SECRET_ACCESS_KEY");
    }

    @Test
    void containerModeBuildsHardenedDockerCommandWithNoNetworkReadOnlyCapDropAndPidsLimit(@TempDir Path workDir) {
        SandboxedScriptExecutionRunner runner = new SandboxedScriptExecutionRunner(
            "CONTAINER",
            "registry.local/dts/script-sandbox:3.12",
            "docker"
        );
        assertThat(runner.resolveEffectiveIsolationMode()).isEqualTo(SandboxedScriptExecutionRunner.MODE_CONTAINER_SANDBOX);

        ScriptExecutionRunner.ExecutionRequest pyReq = new ScriptExecutionRunner.ExecutionRequest(
            UUID.randomUUID(),
            "PYTHON",
            "print('ok')",
            30,
            64 * 1024,
            256,
            30,
            32,
            true,
            workDir
        );
        List<String> pyCmd = runner.buildContainerCommand(pyReq, workDir, "script.py");

        assertThat(pyCmd).containsSequence("docker", "run", "--rm");
        assertThat(pyCmd).contains(
            "--network=none",
            "--read-only",
            "--cap-drop=ALL",
            "--security-opt=no-new-privileges",
            "--memory=256m",
            "--cpus=1",
            "--pids-limit=32",
            workDir.toAbsolutePath() + ":/work:ro",
            "registry.local/dts/script-sandbox:3.12"
        );
        assertThat(pyCmd).containsSequence("--user", "65534:65534");
        assertThat(pyCmd).containsSequence("python3", "-I", "-S", "/work/script.py");

        ScriptExecutionRunner.ExecutionRequest shReq = new ScriptExecutionRunner.ExecutionRequest(
            UUID.randomUUID(),
            "SHELL",
            "echo ok",
            30,
            64 * 1024,
            128,
            30,
            16,
            true,
            workDir
        );
        List<String> shCmd = runner.buildContainerCommand(shReq, workDir, "script.sh");
        assertThat(shCmd).contains("--memory=128m", "--pids-limit=16");
        assertThat(shCmd).containsSequence("bash", "--noprofile", "--norc", "/work/script.sh");
    }

    @Test
    void containerModeWithoutSandboxImageFailsClosed() {
        SandboxedScriptExecutionRunner runner = new SandboxedScriptExecutionRunner("CONTAINER", "", "docker");
        assertThatThrownBy(runner::resolveEffectiveIsolationMode)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("sandbox-image");
    }

    @Test
    void scriptStudioServiceDelegatesToCustomExecutionRunnerSpiAndPersistsIsolationMetadata() throws Exception {
        DevScriptAssetRepository assetRepo = mock(DevScriptAssetRepository.class);
        DevScriptVersionRepository versionRepo = mock(DevScriptVersionRepository.class);
        DevScriptRunRepository runRepo = mock(DevScriptRunRepository.class);
        DataStandardSecurity security = mock(DataStandardSecurity.class);
        when(security.hasInstituteScope()).thenReturn(true);

        Map<UUID, DevScriptRun> savedRuns = new LinkedHashMap<>();
        when(runRepo.save(any(DevScriptRun.class))).thenAnswer(inv -> {
            DevScriptRun r = inv.getArgument(0);
            if (r.getId() == null) {
                r.setId(UUID.randomUUID());
            }
            savedRuns.put(r.getId(), r);
            return r;
        });
        when(runRepo.findById(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(savedRuns.get(inv.getArgument(0))));

        UUID scriptId = UUID.randomUUID();
        DevScriptAsset asset = new DevScriptAsset();
        asset.setId(scriptId);
        asset.setName("etl_transform.py");
        asset.setScriptType("PYTHON");
        asset.setStatus("READY");
        asset.setLatestVersionNo(2);
        asset.setEnabled(Boolean.TRUE);

        DevScriptVersion version = new DevScriptVersion();
        version.setId(UUID.randomUUID());
        version.setAsset(asset);
        version.setVersionNo(2);
        version.setStatus("READY");
        version.setContent("print('from-spi')");

        when(assetRepo.findById(scriptId)).thenReturn(Optional.of(asset));
        when(versionRepo.findTopByAsset_IdOrderByVersionNoDesc(scriptId)).thenReturn(Optional.of(version));

        ScriptExecutionRunner customRunner = mock(ScriptExecutionRunner.class);
        AtomicReference<Path> observedWorkDir = new AtomicReference<>();
        when(customRunner.execute(any(ScriptExecutionRunner.ExecutionRequest.class))).thenAnswer(inv -> {
            ScriptExecutionRunner.ExecutionRequest req = inv.getArgument(0);
            observedWorkDir.set(req.workDir());
            return new ScriptExecutionRunner.ExecutionResult(
                0,
                false,
                "from-spi\n",
                "",
                SandboxedScriptExecutionRunner.MODE_CONTAINER_SANDBOX
            );
        });

        ScriptStudioService service = new ScriptStudioService(
            assetRepo,
            versionRepo,
            runRepo,
            mock(AuditService.class),
            mock(OrganizationVisibilityService.class),
            security
        );
        service.setAsyncExecutor(Runnable::run);
        service.setScriptExecutionRunner(customRunner);

        var response = service.runScript(scriptId, new ScriptRunRequest(null, 25), null, () -> "dev1");
        DevScriptRun finished = savedRuns.get(response.id());

        ArgumentCaptor<ScriptExecutionRunner.ExecutionRequest> captor = ArgumentCaptor.forClass(ScriptExecutionRunner.ExecutionRequest.class);
        verify(customRunner, times(1)).execute(captor.capture());
        ScriptExecutionRunner.ExecutionRequest delegated = captor.getValue();
        assertThat(delegated.scriptType()).isEqualTo("PYTHON");
        assertThat(delegated.content()).isEqualTo("print('from-spi')");
        assertThat(delegated.timeoutSeconds()).isEqualTo(25);
        assertThat(delegated.networkDisabled()).isTrue();
        assertThat(delegated.maxOutputBytes()).isEqualTo(64 * 1024);

        assertThat(finished.getStatus()).isEqualTo("SUCCESS");
        assertThat(finished.getExitCode()).isZero();
        assertThat(finished.getLogText()).contains("CONTAINER_SANDBOX");
        assertThat(finished.getLogText()).contains("from-spi");
        assertThat(finished.getOutputPreviewJson()).contains("CONTAINER_SANDBOX");
        assertThat(response.isolationMode()).isEqualTo(SandboxedScriptExecutionRunner.MODE_CONTAINER_SANDBOX);
        assertThat(service.getRun(response.id(), null).isolationMode())
            .isEqualTo(SandboxedScriptExecutionRunner.MODE_CONTAINER_SANDBOX);
        assertThat(observedWorkDir.get()).isNotNull();
        assertThat(Files.exists(observedWorkDir.get())).isFalse();
    }
}
