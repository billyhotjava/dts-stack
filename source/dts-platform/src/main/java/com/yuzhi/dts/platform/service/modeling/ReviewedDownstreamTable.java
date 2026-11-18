package com.yuzhi.dts.platform.service.modeling;

import java.util.UUID;

/** The observed physical table approved for a single revision of a downstream model. */
public record ReviewedDownstreamTable(UUID dataSourceId, String databaseName, String schemaName, String tableName,
        long objectId, String columnSignature, String baseline) {
    public boolean matches(OdsTargetSchemaInspector.Observation observed) {
        return observed != null && dataSourceId.equals(observed.dataSourceId()) && databaseName.equals(observed.database())
                && schemaName.equals(observed.schema()) && tableName.equals(observed.table()) && "TABLE".equals(observed.structure().kind())
                && Long.valueOf(objectId).equals(observed.structure().objectId()) && columnSignature.equals(observed.columnSignature());
    }
}
