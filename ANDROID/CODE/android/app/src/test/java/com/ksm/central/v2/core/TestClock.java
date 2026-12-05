package com.ksm.central.v2.core;

import java.util.function.LongSupplier;

/** A clock that moves {@code step} ms on every look, so every operation gets its own time (like the Python tests' Clock). */
final class TestClock implements LongSupplier {
    static final long START = 1793600000000L;
    private long t;
    private final long step;

    TestClock(long start, long step) {
        this.t = start;
        this.step = step;
    }

    static TestClock ms(long start) {
        return new TestClock(start, 1);
    }

    @Override
    public synchronized long getAsLong() {
        t += step;
        return t;
    }
}
