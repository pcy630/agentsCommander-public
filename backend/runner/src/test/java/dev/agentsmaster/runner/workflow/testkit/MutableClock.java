package dev.agentsmaster.runner.workflow.testkit;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Objects;

/**
 * A deterministic clock for lease, timeout and receivedAt assertions.
 *
 * <p>It advances only when the test says so, so "the lease expired" or "the acceptance window elapsed"
 * never depends on a sleep. A test that needs concurrent time should still use a real clock; this one
 * removes wall-clock drift from protocol/state fixtures.
 */
public final class MutableClock extends Clock {

    private final ZoneId zone;
    private volatile Instant now;

    public MutableClock(Instant start) {
        this(ZoneOffset.UTC, start);
    }

    public MutableClock(ZoneId zone, Instant start) {
        this.zone = Objects.requireNonNull(zone, "zone");
        this.now = Objects.requireNonNull(start, "start");
    }

    @Override public ZoneId getZone() { return zone; }

    @Override public Clock withZone(ZoneId other) {
        return new MutableClock(Objects.requireNonNull(other, "zone"), now);
    }

    @Override public Instant instant() { return now; }

    /** Moves forward; a negative duration is rejected so time cannot silently rewind. */
    public synchronized void advance(Duration duration) {
        Objects.requireNonNull(duration, "duration");
        if (duration.isNegative()) throw new IllegalArgumentException("time cannot move backwards");
        now = now.plus(duration);
    }

    /** Sets an absolute instant, useful to replay a recorded timestamp exactly. */
    public synchronized void set(Instant instant) {
        now = Objects.requireNonNull(instant, "instant");
    }
}
