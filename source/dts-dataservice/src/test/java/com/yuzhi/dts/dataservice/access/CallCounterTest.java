package com.yuzhi.dts.dataservice.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.yuzhi.dts.dataservice.access.AccessModels.CounterDelta;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

class CallCounterTest {

    private final ExternalAppRepository repository = mock(ExternalAppRepository.class);

    @Test
    @SuppressWarnings("unchecked")
    void countsRollOverAtBeijingMidnight() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-16T15:59:59Z")); // 23:59:59 Beijing
        CallCounter counter = new CallCounter(repository, clock);
        UUID app = UUID.randomUUID();
        counter.record(app, ApiCodes.MDM_USERS, false);
        counter.record(app, ApiCodes.MDM_USERS, true);
        clock.now = Instant.parse("2026-11-16T16:00:01Z"); // 00:00:01 next day
        counter.record(app, ApiCodes.MDM_USERS, false);
        counter.flush();

        ArgumentCaptor<List<CounterDelta>> captor = ArgumentCaptor.forClass(List.class);
        verify(repository).addCounters(captor.capture());
        List<CounterDelta> deltas = new ArrayList<>(captor.getValue());
        deltas.sort((a, b) -> a.day().compareTo(b.day()));
        assertThat(deltas).containsExactly(
            new CounterDelta(app, ApiCodes.MDM_USERS, LocalDate.of(2026, 11, 16), 2, 1),
            new CounterDelta(app, ApiCodes.MDM_USERS, LocalDate.of(2026, 11, 17), 1, 0)
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void failedFlushKeepsCountsForNextRun() {
        CallCounter counter = new CallCounter(repository, Clock.fixed(Instant.parse("2026-11-16T02:00:00Z"), ZoneOffset.UTC));
        UUID app = UUID.randomUUID();
        counter.record(app, ApiCodes.MDM_DEPTS, false);
        doThrow(new DataAccessResourceFailureException("down")).when(repository).addCounters(anyList());
        counter.flush();
        org.mockito.Mockito.reset(repository);
        counter.flush();
        ArgumentCaptor<List<CounterDelta>> captor = ArgumentCaptor.forClass(List.class);
        verify(repository).addCounters(captor.capture());
        assertThat(captor.getValue()).singleElement().extracting(CounterDelta::calls).isEqualTo(1L);
    }

    static final class MutableClock extends Clock {

        Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            MutableClock self = this;
            return new Clock() {
                @Override
                public java.time.ZoneId getZone() {
                    return zone;
                }

                @Override
                public Clock withZone(java.time.ZoneId z) {
                    return self.withZone(z);
                }

                @Override
                public Instant instant() {
                    return self.now;
                }
            };
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
