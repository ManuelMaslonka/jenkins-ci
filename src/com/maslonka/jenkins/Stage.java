package com.maslonka.jenkins;

/**
 * A stage of a pipeline or a step in it. Parallel stages overlap in time; {@code detail} may be null.
 * {@code duration} contains the time {@code paused}, which the stage waited for input.
 */
record Stage(String id, String name, String detail, Status status, long started, long duration, long paused) {
    /** Jenkins freezes the duration in the answer, so a running stage has to be measured here. */
    long end(long now) {
        return status.active() ? Math.max(now, started) : started + duration;
    }

    /** The time without waiting for input, which says more about the stage than about the people. */
    long working(long now) {
        return Math.max(0, end(now) - started - paused);
    }

    String title() {
        return detail == null || detail.equals(name) ? name : name + ": " + detail.lines().findFirst().orElse("").trim();
    }
}
