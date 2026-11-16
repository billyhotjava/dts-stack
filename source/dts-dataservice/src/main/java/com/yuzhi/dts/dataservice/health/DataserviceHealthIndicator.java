package com.yuzhi.dts.dataservice.health;

import com.yuzhi.dts.dataservice.audit.AuditOutboxRepository;
import com.yuzhi.dts.dataservice.config.DataserviceProperties;
import com.yuzhi.dts.dataservice.mdm.MdmDataset;
import com.yuzhi.dts.dataservice.mdm.MdmSnapshotRepository;
import com.yuzhi.dts.dataservice.mdm.MdmSnapshotSyncService;
import com.yuzhi.dts.dataservice.mdm.SnapshotState;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.actuate.health.Status;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Snapshot and audit status. An empty or stale snapshot never makes the service DOWN (F2 contract);
 * it reports WARN (HTTP 200) so container health and restarts are not affected.
 */
@Component("dataservice")
public class DataserviceHealthIndicator implements HealthIndicator {

    public static final Status WARN = new Status("WARN");

    private final MdmSnapshotRepository snapshotRepository;
    private final AuditOutboxRepository outboxRepository;
    private final DataserviceProperties properties;
    private final Clock clock;
    private final Instant startedAt;

    public DataserviceHealthIndicator(
        MdmSnapshotRepository snapshotRepository,
        AuditOutboxRepository outboxRepository,
        DataserviceProperties properties,
        Clock clock
    ) {
        this.snapshotRepository = snapshotRepository;
        this.outboxRepository = outboxRepository;
        this.properties = properties;
        this.clock = clock;
        this.startedAt = clock.instant();
    }

    @Override
    public Health health() {
        Instant now = clock.instant();
        List<String> warnings = new ArrayList<>();
        Map<String, Object> snapshots = new LinkedHashMap<>();
        long backlog;
        long rejected;
        try {
            Map<String, SnapshotState> states = new LinkedHashMap<>();
            snapshotRepository.findAllStates().forEach(state -> states.put(state.dataset(), state));
            for (MdmDataset dataset : MdmDataset.values()) {
                SnapshotState state = states.get(dataset.key());
                snapshots.put(dataset.key(), describe(state));
                Instant reference = state != null && state.lastSuccessAt() != null ? state.lastSuccessAt() : startedAt;
                if (reference.plus(properties.getMdm().getStaleWarnAfter()).isBefore(now)) {
                    warnings.add(dataset.key() + (state != null && state.everSynced() ? " snapshot stale" : " snapshot never synced"));
                }
            }
            backlog = outboxRepository.countPending();
            rejected = outboxRepository.countRejected();
        } catch (DataAccessException ex) {
            return Health.down().withDetail("error", "DB_UNAVAILABLE").build();
        }
        if (backlog > properties.getAudit().getBacklogWarn()) {
            warnings.add("audit backlog " + backlog);
        }
        Health.Builder builder = warnings.isEmpty() ? Health.up() : Health.status(WARN);
        return builder.withDetail("snapshots", snapshots).withDetail("auditBacklog", backlog).withDetail("auditRejected", rejected).withDetail("warnings", warnings).build();
    }

    private static Map<String, Object> describe(SnapshotState state) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (state == null) {
            out.put("synced", false);
            return out;
        }
        out.put("synced", state.everSynced());
        out.put("asOf", MdmSnapshotSyncService.formatWireTime(state.asOf()));
        out.put("lastSuccessAt", MdmSnapshotSyncService.formatWireTime(state.lastSuccessAt()));
        out.put("lastAttemptAt", MdmSnapshotSyncService.formatWireTime(state.lastAttemptAt()));
        out.put("rows", state.rowCount());
        out.put("lastError", state.lastError());
        return out;
    }
}
