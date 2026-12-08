package ai.surgeone.altalm.bff.alm.read;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumMap;
import java.util.Map;

/**
 * What ALM has answered badly lately, for My Homepage's connection-health card (P7b slice 5): a 5xx on a read (each
 * one, including those a retry then survived), a read that failed after every retry, a dead session dropped from the
 * pool, and a write whose outcome is unknown (a 5xx or a dropped connection - it may have committed).
 *
 * <p>Counts and times only, in memory, bounded, since this process started. Never a URL, a body or a message: those
 * can carry the host, a project or a record.
 */
public final class AlmUpstreamErrors {

    public enum Kind { READ_5XX, READ_FAILED, SESSION_DROPPED, WRITE_UNKNOWN }

    public record Event(Instant at, Kind kind, int status) {
    }

    /** Counts within the window, and the newest event of any age (null when there has been none). */
    public record Summary(Duration window, Map<Kind, Integer> counts, Event last) {
    }

    /** Enough for an hour of a bad afternoon; older events fall off the front. */
    static final int CAPACITY = 1000;

    private final Clock clock;
    private final Deque<Event> events = new ArrayDeque<>();

    public AlmUpstreamErrors() {
        this(Clock.systemUTC());
    }

    public AlmUpstreamErrors(Clock clock) {
        this.clock = clock;
    }

    public synchronized void record(Kind kind, int status) {
        events.addLast(new Event(clock.instant(), kind, status));
        while (events.size() > CAPACITY) {
            events.removeFirst();
        }
    }

    public synchronized Summary summary(Duration window) {
        Instant since = clock.instant().minus(window);
        Map<Kind, Integer> counts = new EnumMap<>(Kind.class);
        for (Kind k : Kind.values()) {
            counts.put(k, 0);
        }
        for (Event e : events) {
            if (!e.at().isBefore(since)) {
                counts.merge(e.kind(), 1, Integer::sum);
            }
        }
        return new Summary(window, Map.copyOf(counts), events.peekLast());
    }
}
