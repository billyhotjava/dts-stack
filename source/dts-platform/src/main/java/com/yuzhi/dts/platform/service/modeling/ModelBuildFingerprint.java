package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.DimensionProfile;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ImplementationPolicy;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelField;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ScdPolicy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * Computes a deterministic structural fingerprint for a {@link ModelSpecView} or stored {@code snapshot_json},
 * deliberately ignoring purely descriptive metadata (table {@code description}, logical display {@code name} when
 * {@code physicalName} is fixed, field {@code displayName}, standard bindings, and security labels) so description-only
 * edits do not force an unnecessary physical table rebuild.
 */
public final class ModelBuildFingerprint {
    private static final ObjectMapper JSON = new ObjectMapper();

    private ModelBuildFingerprint() {}

    public static String fromView(ModelSpecView view) {
        if (view == null) return "";
        ImplementationPolicy policy = view.implementationPolicy();
        String physicalName = policy != null && notBlank(policy.physicalName())
            ? normalize(policy.physicalName())
            : normalize(view.name());
        List<String> parts = new ArrayList<>();
        parts.add(view.modelType() == null ? "" : view.modelType().name());
        parts.add(view.layer() == null ? "" : view.layer().name());
        parts.add(normalize(view.materialization()));
        parts.add(physicalName);
        parts.add(policy == null || policy.loadStrategy() == null ? "" : policy.loadStrategy().name());
        parts.add(policy == null || policy.retentionDays() == null ? "" : policy.retentionDays().toString());
        if (policy != null && policy.partitionFields() != null) {
            parts.add("partitions:" + String.join(",", policy.partitionFields().stream().map(ModelBuildFingerprint::normalize).toList()));
        } else {
            parts.add("partitions:");
        }
        DimensionProfile dim = view.dimensionProfile();
        ScdPolicy scd = dim == null ? null : dim.scdPolicy();
        parts.add(scd == null || scd.type() == null ? "" : scd.type().name());
        parts.add(scd == null ? "" : normalize(scd.effectiveFromField()));
        parts.add(scd == null ? "" : normalize(scd.effectiveToField()));
        parts.add(scd == null ? "" : normalize(scd.currentFlagField()));
        List<ModelField> fields = view.fields() == null ? List.of() : view.fields();
        parts.add("fieldCount:" + fields.size());
        for (ModelField field : fields) {
            parts.add(normalizeLower(field.name()));
            parts.add(normalizeLower(field.dataType()));
            parts.add(Boolean.toString(!Boolean.FALSE.equals(field.nullable())));
            parts.add(field.role() == null ? "" : field.role().name());
        }
        return digest(parts);
    }

    public static String fromSnapshotJson(String snapshotJson) {
        if (snapshotJson == null || snapshotJson.isBlank()) return "";
        try {
            JsonNode root = JSON.readTree(snapshotJson);
            JsonNode policy = root.path("implementationPolicy");
            String rawPhysical = text(policy, "physicalName");
            String physicalName = !rawPhysical.isEmpty() ? rawPhysical : text(root, "name");
            List<String> parts = new ArrayList<>();
            parts.add(text(root, "modelType"));
            parts.add(text(root, "layer"));
            parts.add(text(root, "materialization"));
            parts.add(physicalName);
            parts.add(text(policy, "loadStrategy"));
            parts.add(policy.hasNonNull("retentionDays") ? policy.get("retentionDays").asText("") : "");
            List<String> partitions = new ArrayList<>();
            if (policy.path("partitionFields").isArray()) {
                for (JsonNode item : policy.path("partitionFields")) {
                    partitions.add(normalize(item.asText("")));
                }
            }
            parts.add("partitions:" + String.join(",", partitions));
            JsonNode scd = root.path("dimensionProfile").path("scdPolicy");
            parts.add(text(scd, "type"));
            parts.add(text(scd, "effectiveFromField"));
            parts.add(text(scd, "effectiveToField"));
            parts.add(text(scd, "currentFlagField"));
            JsonNode fields = root.path("fields");
            int count = fields.isArray() ? fields.size() : 0;
            parts.add("fieldCount:" + count);
            if (fields.isArray()) {
                for (JsonNode field : fields) {
                    parts.add(normalizeLower(text(field, "name")));
                    parts.add(normalizeLower(text(field, "dataType")));
                    boolean nullable = !field.hasNonNull("nullable") || field.get("nullable").asBoolean(true);
                    parts.add(Boolean.toString(nullable));
                    parts.add(text(field, "role"));
                }
            }
            return digest(parts);
        } catch (IOException malformed) {
            return "";
        }
    }

    private static boolean notBlank(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) return "";
        return normalize(node.get(field).asText(""));
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    private static String normalizeLower(String value) {
        return normalize(value).toLowerCase(Locale.ROOT);
    }

    private static String digest(List<String> parts) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                sha.update(part.getBytes(StandardCharsets.UTF_8));
                sha.update((byte) 0);
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
