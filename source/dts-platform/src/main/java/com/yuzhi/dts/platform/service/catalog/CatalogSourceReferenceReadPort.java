package com.yuzhi.dts.platform.service.catalog;

import java.util.Optional;
import java.util.UUID;

/** Immutable Catalog boundary used by planning and lineage consumers. */
public interface CatalogSourceReferenceReadPort {

    SourceSnapshot resolveTable(UUID tableId, String actorDepartmentId);

    /** Reads current physical evidence for an already-confirmed background execution binding. */
    SourceSnapshot resolveTableForExecution(UUID tableId);

    SourceSnapshot resolveConnectionTable(
        UUID sourceId,
        String namespace,
        String objectName,
        String actorDepartmentId
    );

    /** Reads current physical evidence for an already-confirmed background execution binding. */
    SourceSnapshot resolveConnectionTableForExecution(UUID sourceId, String namespace, String objectName);

    Optional<String> findDatasetAssetKey(UUID datasetId);

    Optional<String> findDatasetAssetKeyByTableId(UUID tableId);

    Optional<String> findDatasetAssetKey(UUID sourceId, String namespace, String objectName);

    record SourceField(String name, String dataType, Boolean nullable) {}

    /** Field metadata follows the same catalog authorization boundary as source snapshots. */
    default java.util.List<SourceField> readFields(UUID tableId, UUID sourceId, String namespace, String objectName, String actorDepartmentId) {
        return java.util.List.of();
    }

    record SourceFieldDetails(String name, String dataType, Boolean nullable, String comment, String securityLevel) {}

    /** Authorized local field metadata for design; it does not establish data or execution availability. */
    record DefinitionSchema(SourceStatus status, String schemaFingerprint, java.util.List<SourceFieldDetails> fields) {
        public DefinitionSchema {
            fields = java.util.List.copyOf(fields);
        }
    }

    /** Copies known catalog structure without requiring harvest, landing or connection health. */
    DefinitionSchema readDefinitionSchema(UUID tableId, String actorDepartmentId);

    default java.util.List<SourceFieldDetails> readFieldDetails(UUID tableId, String actorDepartmentId) {
        return readFields(tableId, null, null, null, actorDepartmentId).stream()
            .map(field -> new SourceFieldDetails(field.name(), field.dataType(), field.nullable(), null, null)).toList();
    }

    enum SourceStatus {
        AVAILABLE,
        MISSING,
        FORBIDDEN,
        PROVIDER_ERROR,
    }

    record SourceSnapshot(
        SourceStatus status,
        CatalogAssetType assetType,
        String assetKey,
        String displayName,
        String schemaFingerprint
    ) {
        public SourceSnapshot {
            if (status == null) {
                throw new IllegalArgumentException("status is required");
            }
            if (status != SourceStatus.AVAILABLE &&
                (assetType != null || assetKey != null || displayName != null || schemaFingerprint != null)) {
                throw new IllegalArgumentException("unavailable source snapshots cannot expose metadata");
            }
            if (status == SourceStatus.AVAILABLE &&
                (assetType == null || assetKey == null || assetKey.isBlank() || displayName == null ||
                    displayName.isBlank() || schemaFingerprint == null || schemaFingerprint.isBlank())) {
                throw new IllegalArgumentException("available source snapshot is incomplete");
            }
        }

        public static SourceSnapshot available(
            CatalogAssetType assetType,
            String assetKey,
            String displayName,
            String schemaFingerprint
        ) {
            return new SourceSnapshot(SourceStatus.AVAILABLE, assetType, assetKey, displayName, schemaFingerprint);
        }

        public static SourceSnapshot missing() {
            return unavailable(SourceStatus.MISSING);
        }

        public static SourceSnapshot forbidden() {
            return unavailable(SourceStatus.FORBIDDEN);
        }

        public static SourceSnapshot providerError() {
            return unavailable(SourceStatus.PROVIDER_ERROR);
        }

        private static SourceSnapshot unavailable(SourceStatus status) {
            return new SourceSnapshot(status, null, null, null, null);
        }
    }
}
