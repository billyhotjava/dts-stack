package com.yuzhi.dts.dataservice.access;

import com.yuzhi.dts.dataservice.access.AccessModels.CounterDelta;
import com.yuzhi.dts.dataservice.mdm.MdmSnapshotSyncService;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Call statistics only (never used to block). Counts accumulate in memory and are flushed every
 * few seconds; the Beijing calendar day is part of the key, so counts roll over to a new row at
 * midnight automatically.
 */
@Component
public class CallCounter {

    private static final Logger log = LoggerFactory.getLogger(CallCounter.class);

    private final ExternalAppRepository repository;
    private final Clock clock;
    private final ConcurrentMap<Key, Counts> pending = new ConcurrentHashMap<>();

    public CallCounter(ExternalAppRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    public void record(UUID appId, String apiCode, boolean denied) {
        if (appId == null || apiCode == null) {
            return;
        }
        Counts counts = pending.computeIfAbsent(new Key(appId, apiCode, today()), k -> new Counts());
        counts.calls.increment();
        if (denied) {
            counts.denied.increment();
        }
    }

    public LocalDate today() {
        return LocalDate.now(clock.withZone(MdmSnapshotSyncService.BEIJING));
    }

    /** Moves accumulated counts into the database; failed deltas are put back for the next flush. */
    public synchronized void flush() {
        List<CounterDelta> deltas = new ArrayList<>();
        for (Key key : List.copyOf(pending.keySet())) {
            Counts counts = pending.remove(key);
            if (counts == null) {
                continue;
            }
            long calls = counts.calls.sum();
            long denied = counts.denied.sum();
            if (calls > 0 || denied > 0) {
                deltas.add(new CounterDelta(key.appId(), key.apiCode(), key.day(), calls, denied));
            }
        }
        if (deltas.isEmpty()) {
            return;
        }
        try {
            repository.addCounters(deltas);
        } catch (DataAccessException ex) {
            log.warn("event=call_counter_flush_failed rows={} cause={}", deltas.size(), ex.getClass().getSimpleName());
            for (CounterDelta delta : deltas) {
                Counts restored = pending.computeIfAbsent(new Key(delta.appId(), delta.apiCode(), delta.day()), k -> new Counts());
                restored.calls.add(delta.calls());
                restored.denied.add(delta.denied());
            }
        }
    }

    @PreDestroy
    void flushOnShutdown() {
        flush();
    }

    private record Key(UUID appId, String apiCode, LocalDate day) {}

    private static final class Counts {

        private final LongAdder calls = new LongAdder();
        private final LongAdder denied = new LongAdder();
    }
}
