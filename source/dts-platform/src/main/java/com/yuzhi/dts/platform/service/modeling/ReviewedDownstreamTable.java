package com.yuzhi.dts.platform.service.modeling;

import java.util.UUID;

/** The observed physical table approved for a single revision of a downstream model. */
public record ReviewedDownstreamTable(UUID dataSourceId, String databaseName, String schemaName, String tableName,
        long objectId, String columnSignature, String baseline, String mode, java.util.List<String> dependentViews) {
    public static final String MODE_ARCHIVE_FOR_VIEW = "ARCHIVE_FOR_VIEW";
    public static final String MODE_REUSE = "REUSE";
    public static final String MODE_RECREATE = "RECREATE";

    public ReviewedDownstreamTable(UUID dataSourceId, String databaseName, String schemaName, String tableName,
            long objectId, String columnSignature, String baseline) {
        this(dataSourceId, databaseName, schemaName, tableName, objectId, columnSignature, baseline, MODE_REUSE, java.util.List.of());
    }

    public ReviewedDownstreamTable {
        dependentViews = java.util.List.copyOf(dependentViews == null ? java.util.List.of() : dependentViews);
        mode = mode == null ? MODE_REUSE : mode.toUpperCase(java.util.Locale.ROOT);
        if (!java.util.Set.of(MODE_REUSE, MODE_RECREATE, MODE_ARCHIVE_FOR_VIEW).contains(mode))
            throw new IllegalArgumentException("Unknown reviewed table mode: " + mode);
    }

    public boolean archiveForView() {
        return MODE_ARCHIVE_FOR_VIEW.equals(mode);
    }

    public boolean recreate() {
        return MODE_RECREATE.equals(mode);
    }

    public boolean matches(OdsTargetSchemaInspector.Observation observed) {
        return observed != null && dataSourceId.equals(observed.dataSourceId()) && databaseName.equals(observed.database())
                && schemaName.equals(observed.schema()) && tableName.equals(observed.table()) && "TABLE".equals(observed.structure().kind())
                && Long.valueOf(objectId).equals(observed.structure().objectId()) && columnSignature.equals(observed.columnSignature());
    }
}
