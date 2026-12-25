package io.github.felixsimbolon.rebut.gateway.stream;

import java.time.Duration;

/** When one stream next has to do something, in {@link System#nanoTime} terms. Used by its own thread only. */
public final class StreamSchedule {

    private final long end;
    private final long heartbeat;
    private final long quiet;
    private long lastWrite;
    private long lastNews;

    public StreamSchedule(long now, Duration lifetime, Duration heartbeat, Duration quiet) {
        this.end = now + lifetime.toNanos();
        this.heartbeat = heartbeat.toNanos();
        this.quiet = quiet.toNanos();
        this.lastWrite = now;
        this.lastNews = now;
    }

    /** The stream has lived its lifetime. */
    public boolean over(long now) {
        return now - end >= 0;
    }

    /** Nothing has been written for a heartbeat. */
    public boolean heartbeatDue(long now) {
        return now - lastWrite >= heartbeat;
    }

    /** Nothing has been heard about the subject for the quiet interval. */
    boolean quietDue(long now) {
        return now - lastNews >= quiet;
    }

    public void wrote(long now) {
        lastWrite = now;
    }

    void heard(long now) {
        lastNews = now;
    }

    /** Nanoseconds until the first of the three falls due, never negative. */
    public long untilNext(long now) {
        long next = Math.min(end - now, Math.min(lastWrite + heartbeat - now, lastNews + quiet - now));
        return Math.max(0, next);
    }
}
