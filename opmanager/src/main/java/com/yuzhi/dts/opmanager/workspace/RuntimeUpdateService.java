package com.yuzhi.dts.opmanager.workspace;

import com.yuzhi.dts.opmanager.config.OpManagerProperties;
import com.yuzhi.dts.opmanager.runtime.CommandResult;
import com.yuzhi.dts.opmanager.runtime.CommandRunner;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

@Service
public class RuntimeUpdateService {

    private final OpManagerProperties properties;
    private final CommandRunner commandRunner;

    public RuntimeUpdateService(OpManagerProperties properties, CommandRunner commandRunner) {
        this.properties = properties;
        this.commandRunner = commandRunner;
    }

    public synchronized WorkspaceOperationResult prepareRuntime() {
        Path root = properties.getPackageRoots().getFirst().toAbsolutePath().normalize();
        Path target = properties.getTargetStackDir().toAbsolutePath().normalize();
        Path operations = properties.getDataDir().resolve("operations").toAbsolutePath().normalize();
        Path script = null;
        try {
            Files.createDirectories(operations);
            script = Files.createTempFile(operations, "runtime-update-", ".sh");
            try (var input = new ClassPathResource("runtime-update.sh").getInputStream()) {
                Files.copy(input, script, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            String id = Instant.now().toString().replace(':', '-') + "-" + UUID.randomUUID();
            Path backup = properties.getDataDir().resolve("runtime-backups").resolve(id).toAbsolutePath().normalize();
            CommandResult result = commandRunner.run(
                List.of("bash", script.toString(), root.resolve("dts-stack").toString(), target.toString(),
                    root.resolve("misc").toString(), root.resolve("images").toString(), backup.toString()),
                Duration.ofMinutes(15)
            );
            return new WorkspaceOperationResult(result.success(), result.success() ? "runtime files and delivered image versions prepared" : "runtime preparation failed; retain backups for recovery",
                List.of(new WorkspaceCommandOutput(List.of("opmanager", "prepare-runtime", root.toString(), target.toString()), result.success(), result.summary())));
        } catch (IOException e) {
            throw new IllegalStateException("failed to prepare runtime update command", e);
        } finally {
            if (script != null) {
                try { Files.deleteIfExists(script); } catch (IOException ignored) { /* The operation result still reports the update outcome. */ }
            }
        }
    }
}
