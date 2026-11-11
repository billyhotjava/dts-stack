package com.yuzhi.dts.platform.service.modeling;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** User-facing progress, independent of definition publication and physical build facts. */
public record ModelCurrentProgress(
    State state, String reasonCode, String message, Long taskId, Long executionId,
    List<Upstream> upstreams, Instant observedAt
) {
    public enum State { NOT_READY, PROCESSING, READY, NEEDS_ATTENTION }

    public ModelCurrentProgress {
        upstreams = List.copyOf(upstreams);
    }

    public record Upstream(
        UUID modelSpecId, String tableName, State state, String reasonCode, String message,
        Long taskId, Long executionId
    ) {}
}
