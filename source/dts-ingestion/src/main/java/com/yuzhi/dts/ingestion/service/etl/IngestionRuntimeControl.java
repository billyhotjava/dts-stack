package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Immutable shared-volume facts; none of these operations run in a metadata transaction. */
@Component
public class IngestionRuntimeControl {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_RECORD_BYTES = 65536;
    private static final int MAX_DIRECTORY_ENTRIES = 4096;
    private static final Pattern ATTEMPT_FILE = Pattern.compile("start-[0-9a-f]{32}\\.json");

    public JsonNode snapshot(Path dagFile, String dagId, String runId, List<String> writerTaskIds) {
        if (writerTaskIds.isEmpty() || writerTaskIds.size() > 1024 || writerTaskIds.stream().anyMatch(writer -> writer.isBlank() || writer.length() > 250))
            throw new IllegalArgumentException("RUNTIME_CONTROL_WRITERS");
        Path directory = checked(dagFile.toAbsolutePath().getParent())
            .resolve(".dts-runtime").resolve(digest(dagId)).resolve(digest(runId));
        ObjectNode snapshot = JSON.createObjectNode();
        snapshot.put("schemaVersion", 1).put("dagId", dagId).put("runId", runId)
            .put("nonce", UUID.randomUUID().toString().replace("-", ""))
            .put("directory", directory.toString()).put("requiresCommitRecovery", false);
        snapshot.set("writerTaskIds", JSON.valueToTree(writerTaskIds));
        return snapshot;
    }

    public void publish(JsonNode snapshot) {
        Path directory = directory(snapshot);
        try {
            Path root = directory.getParent().getParent();
            for (Path path : List.of(root, directory.getParent(), directory)) {
                try {
                    Files.createDirectory(path);
                } catch (FileAlreadyExistsException exists) {
                    if (!Files.isDirectory(checked(path), LinkOption.NOFOLLOW_LINKS)) throw exists;
                }
                // Airflow runs as uid 50000/gid 0; a root process umask must not remove group write.
                Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwxrwx---"));
                forceDirectory(path.getParent());
            }
            writeOnce(directory.resolve("manifest.json"), manifest(snapshot));
        } catch (IOException failure) {
            throw new IllegalStateException("RUNTIME_CONTROL_PUBLISH_FAILED", failure);
        }
    }

    /** The marker is published before scanning starts; a later attempt cannot launch. */
    public void requestCancellation(JsonNode snapshot) {
        Path directory = directory(snapshot);
        try {
            requireEqual(read(directory.resolve("manifest.json")), manifest(snapshot));
            writeOnce(directory.resolve("cancel.json"), manifest(snapshot));
        } catch (IOException failure) {
            throw new IllegalStateException("RUNTIME_CONTROL_CANCEL_MARKER_FAILED", failure);
        }
    }

    public boolean stopped(JsonNode snapshot) {
        return stopped(snapshot, true);
    }

    /** Read-only observation for retention preview; cleanup still seals the run before deletion. */
    public boolean attemptsStopped(JsonNode snapshot) {
        return stopped(snapshot, false);
    }

    private boolean stopped(JsonNode snapshot, boolean requireCancelMarker) {
        Path directory = directory(snapshot);
        JsonNode manifest = manifest(snapshot);
        try {
            requireEqual(read(directory.resolve("manifest.json")), manifest);
            if (requireCancelMarker) requireEqual(read(directory.resolve("cancel.json")), manifest);
            List<Path> entries;
            try (var paths = Files.list(checked(directory))) {
                entries = paths.limit(MAX_DIRECTORY_ENTRIES + 1L).toList();
            }
            if (entries.size() > MAX_DIRECTORY_ENTRIES) throw new IllegalStateException("RUNTIME_CONTROL_BUDGET");
            JsonNode image = null;
            boolean imageRequired = manifest.path("runtimeImageContractVersion").asInt() == 1;
            if (imageRequired) {
                try {
                    image = read(directory.resolve("image.json"));
                    if (image.path("schemaVersion").asInt() != 1
                        || !manifest.path("nonce").equals(image.path("nonce"))
                        || !manifest.path("runtimeImageRef").equals(image.path("imageRef"))
                        || !image.path("imageId").asText().matches("sha256:[0-9a-f]{64}")
                        || !image.path("sourceRevision").asText().matches("[0-9a-f]{40,64}")) {
                        throw new IllegalStateException("RUNTIME_IMAGE_IDENTITY");
                    }
                } catch (NoSuchFileException notBound) {
                    // No attempt may launch before binding its image. A cancellation marker still blocks late starts.
                }
            }
            boolean stopped = true;
            for (Path path : entries) {
                String filename = path.getFileName().toString();
                if (!filename.startsWith("start-")) continue;
                if (!ATTEMPT_FILE.matcher(filename).matches()) throw new IllegalStateException("RUNTIME_CONTROL_IDENTITY");
                JsonNode start = read(path);
                String attemptId = path.getFileName().toString().substring(6, 38);
                validateAttempt(start, manifest, attemptId);
                if (imageRequired) {
                    if (image == null) throw new IllegalStateException("RUNTIME_IMAGE_IDENTITY_REQUIRED");
                    requireEqual(start.get("imageId"), image.get("imageId"));
                    requireEqual(start.get("sourceRevision"), image.get("sourceRevision"));
                }
                Path stopFile = directory.resolve("stop-" + attemptId + ".json");
                JsonNode stop;
                try {
                    stop = read(stopFile);
                } catch (NoSuchFileException missing) {
                    stopped = false; // A registered attempt without proof is still active or unknown.
                    continue;
                }
                for (String field : List.of("schemaVersion", "nonce", "attemptId", "taskId", "mapIndex", "tryNumber"))
                    requireEqual(stop.get(field), start.get(field));
                if (imageRequired) {
                    requireEqual(stop.get("imageId"), image.get("imageId"));
                    requireEqual(stop.get("sourceRevision"), image.get("sourceRevision"));
                }
                String reason = stop.path("reason").asText();
                if ("not_started".equals(reason) && !stop.has("containerId")) continue;
                if (!"container_stopped".equals(reason) || !stop.path("containerId").asText().matches("[0-9a-f]{64}"))
                    throw new IllegalStateException("RUNTIME_CONTROL_IDENTITY");
            }
            return stopped;
        } catch (IOException failure) {
            throw new IllegalStateException("RUNTIME_CONTROL_READ_FAILED", failure);
        }
    }

    public List<String> writers(JsonNode snapshot) {
        directory(snapshot); // Validate the frozen header before using its task identities.
        return JSON.convertValue(snapshot.get("writerTaskIds"), new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {});
    }

    private static void validateAttempt(JsonNode attempt, JsonNode manifest, String attemptId) {
        if (attempt.path("schemaVersion").asInt() != 1 || !attemptId.equals(attempt.path("attemptId").asText())
            || !manifest.path("nonce").equals(attempt.path("nonce"))
            || !attempt.path("mapIndex").isIntegralNumber() || attempt.path("mapIndex").asInt() < -1
            || !attempt.path("tryNumber").isIntegralNumber() || attempt.path("tryNumber").asInt() < 1
            || !JSON.convertValue(manifest.get("writerTaskIds"), List.class).contains(attempt.path("taskId").asText()))
            throw new IllegalStateException("RUNTIME_CONTROL_IDENTITY");
    }

    private static Path directory(JsonNode snapshot) {
        if (snapshot == null || snapshot.path("schemaVersion").asInt() != 1
            || !snapshot.path("nonce").asText().matches("[0-9a-f]{32}")
            || !snapshot.path("requiresCommitRecovery").isBoolean()
            || !snapshot.path("writerTaskIds").isArray() || snapshot.path("writerTaskIds").isEmpty())
            throw new IllegalStateException("RUNTIME_CONTROL_IDENTITY");
        if (snapshot.has("runtimeImageContractVersion") && (snapshot.path("runtimeImageContractVersion").asInt() != 1
            || !snapshot.path("runtimeImageRef").isTextual() || snapshot.path("runtimeImageRef").asText().isBlank())) {
            throw new IllegalStateException("RUNTIME_IMAGE_CONTRACT");
        }
        Path directory = checked(Path.of(snapshot.path("directory").asText()));
        if (!directory.getFileName().toString().equals(digest(snapshot.path("runId").asText()))
            || !directory.getParent().getFileName().toString().equals(digest(snapshot.path("dagId").asText()))
            || !directory.getParent().getParent().getFileName().toString().equals(".dts-runtime"))
            throw new IllegalStateException("RUNTIME_CONTROL_PATH");
        return directory;
    }

    private static ObjectNode manifest(JsonNode snapshot) {
        ObjectNode manifest = snapshot.deepCopy();
        manifest.remove("directory");
        return manifest;
    }

    private static Path checked(Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        for (Path part = absolute; part != null; part = part.getParent())
            if (Files.isSymbolicLink(part)) throw new IllegalStateException("RUNTIME_CONTROL_PATH");
        return absolute;
    }

    private static JsonNode read(Path path) throws IOException {
        checked(path);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && Files.exists(path, LinkOption.NOFOLLOW_LINKS))
            throw new IllegalStateException("RUNTIME_CONTROL_PATH");
        try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(MAX_RECORD_BYTES + 1);
            if (bytes.length > MAX_RECORD_BYTES) throw new IllegalStateException("RUNTIME_CONTROL_SIZE");
            JsonNode value = JSON.readTree(bytes);
            if (value == null || !value.isObject()) throw new IllegalStateException("RUNTIME_CONTROL_IDENTITY");
            return value;
        }
    }

    private static void writeOnce(Path path, JsonNode record) throws IOException {
        checked(path);
        byte[] encoded = JSON.writeValueAsBytes(record);
        if (encoded.length > MAX_RECORD_BYTES) throw new IllegalStateException("RUNTIME_CONTROL_SIZE");
        Path temporary = path.getParent().resolve(".pending-" + UUID.randomUUID());
        try {
            try (FileChannel channel = FileChannel.open(temporary,
                java.util.Set.of(StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW, LinkOption.NOFOLLOW_LINKS),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-r-----")))) {
                ByteBuffer data = ByteBuffer.wrap(encoded);
                while (data.hasRemaining()) channel.write(data);
                channel.force(true);
            }
            try {
                Files.createLink(path, temporary);
            } catch (FileAlreadyExistsException exists) {
                requireEqual(read(path), record);
            }
            forceDirectory(path.getParent());
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void forceDirectory(Path directory) throws IOException {
        try (var channel = FileChannel.open(checked(directory), StandardOpenOption.READ)) {
            channel.force(true);
        }
    }

    private static void requireEqual(JsonNode actual, JsonNode expected) {
        if (actual == null || !actual.equals(expected)) throw new IllegalStateException("RUNTIME_CONTROL_IDENTITY");
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
