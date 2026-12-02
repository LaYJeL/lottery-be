package com.game.lottery.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Test clock: by default it follows the system clock; tests can pin it ({@link #setInstant(Instant)}) or move it
 * forward ({@link #advance(Duration)}). {@link #reset()} restores the system clock (call it after each test, the Spring
 * context and therefore this bean are shared between test classes).
 */
public class MutableClock extends Clock {

    private final AtomicReference<Instant> fixedInstant = new AtomicReference<>();
    private final AtomicReference<Duration> offset = new AtomicReference<>(Duration.ZERO);
    private final ZoneId zone;

    public MutableClock() {
        this(ZoneOffset.UTC);
    }

    private MutableClock(ZoneId zone) {
        this.zone = zone;
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        MutableClock copy = new MutableClock(zone);
        copy.fixedInstant.set(fixedInstant.get());
        copy.offset.set(offset.get());
        return copy;
    }

    @Override
    public Instant instant() {
        Instant base = fixedInstant.get();
        return (base != null ? base : Instant.now()).plus(offset.get());
    }

    /** Pins the clock to {@code instant} (offset cleared). */
    public void setInstant(Instant instant) {
        offset.set(Duration.ZERO);
        fixedInstant.set(instant);
    }

    /** Moves the clock forward (or backward for a negative duration). */
    public void advance(Duration duration) {
        offset.accumulateAndGet(duration, Duration::plus);
    }

    /** Back to the system clock. */
    public void reset() {
        fixedInstant.set(null);
        offset.set(Duration.ZERO);
    }
}
