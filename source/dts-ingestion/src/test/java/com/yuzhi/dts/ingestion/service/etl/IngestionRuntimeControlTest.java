package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IngestionRuntimeControlTest {
    @TempDir Path root;
    final IngestionRuntimeControl control = new IngestionRuntimeControl();
    final ObjectMapper json = new ObjectMapper();

    JsonNode snapshot() {
        return control.snapshot(root.resolve("task.py"), "dag1", "run1", List.of("writer"));
    }
    Path directory(JsonNode snapshot) { return Path.of(snapshot.path("directory").asText()); }
    ObjectNode start(JsonNode snapshot, String id) {
        return json.createObjectNode().put("schemaVersion", 1).put("nonce", snapshot.path("nonce").asText())
            .put("attemptId", id).put("taskId", "writer").put("mapIndex", -1).put("tryNumber", 1);
    }
    void write(Path file, JsonNode node) throws Exception { Files.writeString(file, json.writeValueAsString(node)); }

    @Test
    void imageBindingMustMatchEveryStartAndStopReceipt() throws Exception {
        ObjectNode snapshot = (ObjectNode) snapshot();
        snapshot.put("runtimeImageContractVersion", 1).put("runtimeImageRef", "dts-addax:6.0.8");
        control.publish(snapshot);
        control.requestCancellation(snapshot);
        var image = json.createObjectNode().put("schemaVersion", 1).put("nonce", snapshot.path("nonce").asText())
            .put("imageRef", "dts-addax:6.0.8").put("imageId", "sha256:" + "b".repeat(64)).put("sourceRevision", "d".repeat(40));
        write(directory(snapshot).resolve("image.json"), image);
        String id = "1".repeat(32);
        var attempt = start(snapshot, id).put("imageId", image.path("imageId").asText())
            .put("sourceRevision", image.path("sourceRevision").asText());
        write(directory(snapshot).resolve("start-" + id + ".json"), attempt);
        assertThat(control.stopped(snapshot)).isFalse();
        var stop = attempt.deepCopy().put("reason", "container_stopped").put("containerId", "a".repeat(64));
        write(directory(snapshot).resolve("stop-" + id + ".json"), stop);
        assertThat(control.stopped(snapshot)).isTrue();

        stop.put("sourceRevision", "e".repeat(40));
        write(directory(snapshot).resolve("stop-" + id + ".json"), stop);
        assertThatThrownBy(() -> control.stopped(snapshot)).hasMessageContaining("RUNTIME_CONTROL_IDENTITY");
    }

    @Test
    void anUnboundRunCanStopOnlyWhileItHasNoRegisteredAttempts() throws Exception {
        ObjectNode snapshot = (ObjectNode) snapshot();
        snapshot.put("runtimeImageContractVersion", 1).put("runtimeImageRef", "dts-addax:6.0.8");
        control.publish(snapshot);
        control.requestCancellation(snapshot);
        assertThat(control.stopped(snapshot)).isTrue();
        String id = "1".repeat(32);
        write(directory(snapshot).resolve("start-" + id + ".json"), start(snapshot, id));
        assertThatThrownBy(() -> control.stopped(snapshot)).hasMessageContaining("RUNTIME_IMAGE_IDENTITY_REQUIRED");
    }

    @Test
    void emptyRunOnlyStopsAfterDurableCancellationMarker() throws Exception {
        var snapshot = snapshot();
        control.publish(snapshot);
        for (Path path : List.of(directory(snapshot), directory(snapshot).getParent(), directory(snapshot).getParent().getParent()))
            assertThat(Files.getPosixFilePermissions(path)).isEqualTo(java.nio.file.attribute.PosixFilePermissions.fromString("rwxrwx---"));
        assertThatThrownBy(() -> control.stopped(snapshot)).hasMessage("RUNTIME_CONTROL_READ_FAILED");
        control.requestCancellation(snapshot);
        assertThat(control.stopped(snapshot)).isTrue();
        control.requestCancellation(snapshot); // Repeated browser commands do not change the marker.
        control.publish(snapshot);
        assertThat(control.stopped(snapshot)).isTrue();
    }

    @Test
    void everyRegisteredAttemptNeedsItsOwnMatchingStop() throws Exception {
        var snapshot = snapshot();
        control.publish(snapshot);
        control.requestCancellation(snapshot);
        String one = "1".repeat(32), two = "2".repeat(32);
        var first = start(snapshot, one);
        write(directory(snapshot).resolve("start-" + one + ".json"), first);
        assertThat(control.stopped(snapshot)).isFalse();
        write(directory(snapshot).resolve("stop-" + one + ".json"),
            first.deepCopy().put("reason", "container_stopped").put("containerId", "a".repeat(64)));
        assertThat(control.stopped(snapshot)).isTrue();
        var second = start(snapshot, two);
        write(directory(snapshot).resolve("start-" + two + ".json"), second);
        assertThat(control.stopped(snapshot)).isFalse();
        write(directory(snapshot).resolve("stop-" + two + ".json"), second.deepCopy().put("reason", "not_started"));
        assertThat(control.stopped(snapshot)).isTrue();
    }

    @Test
    void corruptForeignAndUntrackedReceiptsNeverBecomeStopped() throws Exception {
        var snapshot = snapshot();
        control.publish(snapshot);
        control.requestCancellation(snapshot);
        String id = "1".repeat(32);
        var attempt = start(snapshot, id);
        Path startPath = directory(snapshot).resolve("start-" + id + ".json");
        Path stopPath = directory(snapshot).resolve("stop-" + id + ".json");
        write(startPath, attempt);
        write(stopPath, attempt.deepCopy().put("nonce", "b".repeat(32)).put("reason", "not_started"));
        assertThatThrownBy(() -> control.stopped(snapshot)).hasMessage("RUNTIME_CONTROL_IDENTITY");
        Files.writeString(stopPath, "{");
        assertThatThrownBy(() -> control.stopped(snapshot)).hasMessage("RUNTIME_CONTROL_READ_FAILED");
        write(stopPath, attempt.deepCopy().put("reason", "airflow_failed"));
        assertThatThrownBy(() -> control.stopped(snapshot)).hasMessage("RUNTIME_CONTROL_IDENTITY");
        write(startPath, attempt.deepCopy().put("taskId", "other"));
        assertThatThrownBy(() -> control.stopped(snapshot)).hasMessage("RUNTIME_CONTROL_IDENTITY");
    }

    @Test
    void missingManifestAndNonceCollisionCannotBePublishedOver() throws Exception {
        var snapshot = snapshot();
        assertThatThrownBy(() -> control.requestCancellation(snapshot)).hasMessage("RUNTIME_CONTROL_CANCEL_MARKER_FAILED");
        control.publish(snapshot);
        var other = snapshot();
        assertThatThrownBy(() -> control.publish(other)).hasMessage("RUNTIME_CONTROL_IDENTITY");
        try (var files = Files.list(directory(snapshot))) {
            assertThat(files).noneMatch(path -> path.getFileName().toString().startsWith(".pending-"));
        }
    }

    @Test
    void pathsAndFileBudgetsFailClosed() throws Exception {
        var snapshot = snapshot();
        control.publish(snapshot);
        Path manifest = directory(snapshot).resolve("manifest.json");
        Files.delete(manifest);
        Files.createSymbolicLink(manifest, root.resolve("foreign"));
        assertThatThrownBy(() -> control.requestCancellation(snapshot)).hasMessage("RUNTIME_CONTROL_PATH");
        Files.delete(manifest);
        Files.writeString(manifest, " ".repeat(65537));
        assertThatThrownBy(() -> control.requestCancellation(snapshot)).hasMessage("RUNTIME_CONTROL_SIZE");
        var escaped = snapshot.deepCopy();
        ((ObjectNode) escaped).put("directory", root.toString());
        assertThatThrownBy(() -> control.publish(escaped)).hasMessage("RUNTIME_CONTROL_PATH");
        assertThatThrownBy(() -> control.snapshot(root.resolve("task.py"), "dag1", "run1", List.of()))
            .hasMessage("RUNTIME_CONTROL_WRITERS");
    }

    @Test
    void directoryScanIsBoundedAndWrongContainerProofRejected() throws Exception {
        var snapshot = snapshot();
        control.publish(snapshot);
        control.requestCancellation(snapshot);
        String id = "1".repeat(32);
        var attempt = start(snapshot, id);
        write(directory(snapshot).resolve("start-" + id + ".json"), attempt);
        write(directory(snapshot).resolve("stop-" + id + ".json"),
            attempt.deepCopy().put("reason", "container_stopped").put("containerId", "unknown"));
        assertThatThrownBy(() -> control.stopped(snapshot)).hasMessage("RUNTIME_CONTROL_IDENTITY");
        for (int i = 0; i < 4097; i++) Files.createFile(directory(snapshot).resolve("extra-" + i));
        assertThatThrownBy(() -> control.stopped(snapshot)).hasMessage("RUNTIME_CONTROL_BUDGET");
    }

    @Test
    void snapshotPathMatchesPythonHashProtocolAndDoesNotFollowAliases() throws Exception {
        var snapshot = snapshot();
        assertThat(directory(snapshot).getFileName().toString()).isEqualTo(
            "34e9aedefffddf04c3cf3f9e055ba714e9ebe21b828e6170eeb7b610123d9f7d");
        Path actual = Files.createDirectory(root.resolve("actual"));
        Path alias = Files.createSymbolicLink(root.resolve("alias"), actual);
        assertThatThrownBy(() -> control.snapshot(alias.resolve("task.py"), "dag1", "run1", List.of("writer")))
            .hasMessage("RUNTIME_CONTROL_PATH");
        assertThat(control.writers(snapshot)).containsExactly("writer");
    }

    @Test
    void oversizedManifestIsRejectedBeforeAnyRuntimeCanBeTriggered() {
        var snapshot = control.snapshot(root.resolve("task.py"), "dag1", "run1",
            java.util.Collections.nCopies(1024, "a".repeat(250)));
        assertThatThrownBy(() -> control.publish(snapshot)).hasMessage("RUNTIME_CONTROL_SIZE");
        assertThat(directory(snapshot).resolve("manifest.json")).doesNotExist();
        assertThatThrownBy(() -> control.snapshot(root.resolve("task.py"), "dag1", "run1", List.of("a".repeat(251))))
            .hasMessage("RUNTIME_CONTROL_WRITERS");
    }
}
