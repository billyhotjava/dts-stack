package com.yuzhi.dts.mdm.domain;

import java.time.Instant;
import java.util.Map;

public record MdmMigrationRowLog(
    Long id,
    String batchId,
    String entityType,
    String entityCode,
    String action,
    Map<String, Object> originalState,
    Map<String, Object> migratedState,
    String status,
    Instant migratedAt,
    Instant rolledBackAt
) {
    public static final String STATUS_APPLIED = "APPLIED";
    public static final String STATUS_ROLLED_BACK = "ROLLED_BACK";
    public static final String STATUS_SKIPPED_MODIFIED = "SKIPPED_MODIFIED";

    public static final String ACTION_INSERT = "INSERT";
    public static final String ACTION_UPDATE = "UPDATE";
}
