package com.yuzhi.dts.dataservice.mdm;

import java.time.Instant;

/** Row of {@code ds_snapshot_state}. */
public record SnapshotState(
    String dataset,
    Instant asOf,
    Instant lastSuccessAt,
    Instant lastAttemptAt,
    String lastError,
    Integer rowCount,
    String payloadSha256
) {
    public boolean everSynced() {
        return lastSuccessAt != null;
    }
}
