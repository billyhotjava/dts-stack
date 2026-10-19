package com.yuzhi.dts.platform.service.modeling.imports.preview;

import java.time.Clock;
import java.time.Instant;
import java.time.Duration;
import java.util.UUID;

/** Fenced progress and cancellation for both archive checks and previews. */
final class ModelImportDurableJobProgress implements ModelSpecImportPreviewProgress.Listener {
    private final ModelImportDurableJobPayloads payloads;
    private final String tenant;
    private final UUID job;
    private final UUID token;
    private final Clock clock;
    private Instant lastWrite = Instant.EPOCH;
    private boolean cancelled;

    ModelImportDurableJobProgress(ModelImportDurableJobPayloads payloads, String tenant, UUID job, UUID token, Clock clock) {
        this.payloads = payloads; this.tenant = tenant; this.job = job; this.token = token; this.clock = clock;
    }
    public void progress(int done, int total) {
        Instant now = clock.instant();
        if (done != total && done != 0 && Duration.between(lastWrite, now).toMillis() < 1000) return;
        lastWrite = now;
        cancelled = payloads.progress(tenant, job, token, done, total, now);
        if (cancelled) throw new ModelSpecImportPreviewProgress.CancelledException();
    }
    public boolean cancelRequested() { return cancelled; }
}
