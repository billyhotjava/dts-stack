package com.yuzhi.dts.platform.service.modeling;

import java.util.UUID;

/** The observed physical table approved for a single revision of a downstream model. */
public record ReviewedDownstreamTable(UUID dataSourceId, String databaseName, String schemaName, String tableName,
        long objectId, String columnSignature, String baseline, String mode) {
    public static final String MODE_REUSE = "REUSE";
    public static final String MODE_RECREATE = "RECREATE";

    public ReviewedDownstreamTable(UUID dataSourceId, String databaseName, String schemaName, String tableName,
            long objectId, String columnSignature, String baseline) {
        this(dataSourceId, databaseName, schemaName, tableName, objectId, columnSignature, baseline, MODE_REUSE);
    }

    public ReviewedDownstreamTable {
        mode = MODE_RECREATE.equalsIgnoreCase(mode) ? MODE_RECREATE : MODE_REUSE;
    }

    public boolean recreate() {
        return MODE_RECREATE.equals(mode);
    }

    public ReviewedDownstreamTable asRecreate() {
        return new ReviewedDownstreamTable(dataSourceId, databaseName, schemaName, tableName, objectId, columnSignature, baseline, MODE_RECREATE);
    }

    public boolean matches(OdsTargetSchemaInspector.Observation observed) {
        return observed != null && dataSourceId.equals(observed.dataSourceId()) && databaseName.equals(observed.database())
                && schemaName.equals(observed.schema()) && tableName.equals(observed.table()) && "TABLE".equals(observed.structure().kind())
                && Long.valueOf(objectId).equals(observed.structure().objectId()) && columnSignature.equals(observed.columnSignature());
    }
}
