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
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class ScriptStudioIsolationTest {

    private DevScriptAssetRepository assetRepo;
    private DevScriptVersionRepository versionRepo;
    private DevScriptRunRepository runRepo;
    private DataStandardSecurity security;
    private ScriptStudioService service;
    private Map<UUID, DevScriptRun> savedRuns;

    @BeforeEach
    void setUp() {
        assetRepo = mock(DevScriptAssetRepository.class);
        versionRepo = mock(DevScriptVersionRepository.class);
        runRepo = mock(DevScriptRunRepository.class);
        security = mock(DataStandardSecurity.class);
        when(security.hasInstituteScope()).thenReturn(true);

        savedRuns = new LinkedHashMap<>();
        when(runRepo.save(any(DevScriptRun.class))).thenAnswer(inv -> {
            DevScriptRun r = inv.getArgument(0);
            if (r.getId() == null) {
                r.setId(UUID.randomUUID());
            }
            savedRuns.put(r.getId(), r);
            return r;
        });
        when(runRepo.findById(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(savedRuns.get(inv.getArgument(0))));

        service = new ScriptStudioService(
            assetRepo,
            versionRepo,
            runRepo,
            mock(AuditService.class),
            mock(OrganizationVisibilityService.class),
            security
        );
        cleanupTxSync();
    }

    @AfterEach
    void tearDown() {
        cleanupTxSync();
    }

    @Test
    void runScriptDefersAsyncDispatchUntilAfterTransactionCommit() {
        UUID scriptId = UUID.randomUUID();
        DevScriptAsset asset = scriptAsset(scriptId, "SHELL");
        DevScriptVersion version = scriptVersion(asset, 1, "echo hello");
        when(assetRepo.findById(scriptId)).thenReturn(Optional.of(asset));
        when(versionRepo.findTopByAsset_IdOrderByVersionNoDesc(scriptId)).thenReturn(Optional.of(version));

        AtomicInteger dispatches = new AtomicInteger(0);
        service.setAsyncExecutor(r -> dispatches.incrementAndGet());

        // Inside an active transaction: must NOT dispatch before commit
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        service.runScript(scriptId, new ScriptRunRequest(null, 10), null, () -> "dev1");
        assertThat(dispatches.get()).isZero();
        assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);

        // Trigger afterCommit -> now dispatches exactly once
        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCommit();
        }
        assertThat(dispatches.get()).isEqualTo(1);
        cleanupTxSync();

        // Outside a transaction: dispatches immediately
        service.runScript(scriptId, new ScriptRunRequest(null, 10), null, () -> "dev1");
        assertThat(dispatches.get()).isEqualTo(2);
    }

    @Test
    void sanitizeEnvironmentStripsSensitiveVarsAndKeepsMinimalWhitelist(@TempDir Path workDir) {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("PATH", "/usr/bin:/bin");
        env.put("LANG", "zh_CN.UTF-8");
        env.put("LC_ALL", "C.UTF-8");
        env.put("HOME", "/root");
        env.put("SPRING_DATASOURCE_PASSWORD", "top-secret-db-pass");
        env.put("KEYCLOAK_CLIENT_SECRET", "kc-secret-123");
        env.put("DTS_JWT_SECRET", "jwt-signing-key");

        ScriptStudioService.sanitizeEnvironment(env, workDir);

        assertThat(env.keySet()).containsExactlyInAnyOrder("PATH", "LANG", "LC_ALL", "HOME");
        assertThat(env.get("HOME")).isEqualTo(workDir.toAbsolutePath().toString());
        assertThat(env).doesNotContainKeys("SPRING_DATASOURCE_PASSWORD", "KEYCLOAK_CLIENT_SECRET", "DTS_JWT_SECRET");
    }

    @Test
    void shellSubprocessRunsInIsolatedTempDirAndCleansUpAfterwards() {
        UUID scriptId = UUID.randomUUID();
        DevScriptAsset asset = scriptAsset(scriptId, "SHELL");
        String content = """
            echo "WORKDIR=$(pwd)"
            echo "HOME_DIR=$HOME"
            echo "ENV_COUNT=$(env | wc -l)"
            mkdir -p nested_sub && echo "temp" > nested_sub/artifact.txt
            """;
        DevScriptVersion version = scriptVersion(asset, 1, content);
        when(assetRepo.findById(scriptId)).thenReturn(Optional.of(asset));
        when(versionRepo.findTopByAsset_IdOrderByVersionNoDesc(scriptId)).thenReturn(Optional.of(version));

        // Synchronous executor so test is deterministic with no race
        service.setAsyncExecutor(Runnable::run);

        var response = service.runScript(scriptId, new ScriptRunRequest(null, 15), null, () -> "dev1");
        DevScriptRun finished = savedRuns.get(response.id());
        assertThat(finished.getStatus()).isEqualTo("SUCCESS");
        assertThat(finished.getExitCode()).isEqualTo(0);
        assertThat(finished.getLogText()).contains("WORKDIR=");
        assertThat(finished.getLogText()).contains("dts-script-run-");

        // Extract the temp directory path from stdout and assert it was recursively deleted in finally
        AtomicReference<String> workDirPath = new AtomicReference<>();
        for (String line : finished.getLogText().split("\\R")) {
            if (line.startsWith("WORKDIR=")) {
                workDirPath.set(line.substring("WORKDIR=".length()).trim());
            }
        }
        assertThat(workDirPath.get()).isNotBlank();
        assertThat(Files.exists(Path.of(workDirPath.get()))).isFalse();
    }

    @Test
    void shellSubprocessEnforcesTimeoutAndTerminatesForcibly() {
        UUID scriptId = UUID.randomUUID();
        DevScriptAsset asset = scriptAsset(scriptId, "SHELL");
        DevScriptVersion version = scriptVersion(asset, 1, "echo before_sleep\nsleep 30\necho never_printed");
        when(assetRepo.findById(scriptId)).thenReturn(Optional.of(asset));
        when(versionRepo.findTopByAsset_IdOrderByVersionNoDesc(scriptId)).thenReturn(Optional.of(version));

        service.setAsyncExecutor(Runnable::run);

        long startMs = System.currentTimeMillis();
        var response = service.runScript(scriptId, new ScriptRunRequest(null, 1), null, () -> "dev1");
        long elapsedMs = System.currentTimeMillis() - startMs;

        DevScriptRun finished = savedRuns.get(response.id());
        assertThat(finished.getStatus()).isEqualTo("FAILED");
        assertThat(finished.getFailureType()).isEqualTo("TIMEOUT");
        assertThat(finished.getExitCode()).isEqualTo(-1);
        assertThat(finished.getLogText()).doesNotContain("never_printed");
        assertThat(elapsedMs).isLessThan(10_000L);
    }

    private DevScriptAsset scriptAsset(UUID id, String scriptType) {
        DevScriptAsset asset = new DevScriptAsset();
        asset.setId(id);
        asset.setName("test-script");
        asset.setScriptType(scriptType);
        asset.setStatus("READY");
        asset.setLatestVersionNo(1);
        asset.setEnabled(Boolean.TRUE);
        return asset;
    }

    private DevScriptVersion scriptVersion(DevScriptAsset asset, int versionNo, String content) {
        DevScriptVersion v = new DevScriptVersion();
        v.setId(UUID.randomUUID());
        v.setAsset(asset);
        v.setVersionNo(versionNo);
        v.setStatus("READY");
        v.setContent(content);
        return v;
    }

    private void cleanupTxSync() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }
}
