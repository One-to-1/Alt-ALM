package ai.surgeone.altalm.bff.generator.plan;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * The date windows of the release branch: a release's, and its cycles' and milestones' inside it.
 *
 * <p>Pure, like the resolver: every date derives from the plan's stamped {@code dateAnchor} and a
 * {@link SplitMix64} stream, never the clock — a run executed after midnight is the run previewed.
 *
 * <p><strong>Why "strictly" inside.</strong> Probe 43: ALM refuses a cycle or milestone that starts
 * before its release or ends after it (a 500 that commits nothing), and <em>accepts</em> one exactly
 * on the release's bounds. So the rule is inclusive, and a child touching a bound would be legal. The
 * generator keeps a day's margin anyway: it costs nothing, and survives an instance whose rule turns
 * out to be exclusive — probe 43 is one sandbox, one version.
 */
public final class DateWindows {

    /** Shortest release, in days from start to end. Leaves room for {@link #MAX_CHILDREN} cycles. */
    static final int MIN_RELEASE_DAYS = 42;
    /** Longest release, in days from start to end. */
    static final int MAX_RELEASE_DAYS = 120;
    /** Earliest and latest start of a release, in days after the anchor. */
    static final int MIN_LEAD_DAYS = 7;
    static final int MAX_LEAD_DAYS = 60;
    /** The most cycles, or milestones, one release may hold — what {@link #consecutive} can fit. */
    public static final int MAX_CHILDREN = 12;

    private static final DateTimeFormatter WIRE = DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT);

    private DateWindows() {
    }

    /** A closed date range: both ends are days the window includes. */
    public record Window(LocalDate start, LocalDate end) {
        public Window {
            Objects.requireNonNull(start, "start");
            Objects.requireNonNull(end, "end");
            if (end.isBefore(start)) {
                throw new IllegalArgumentException("a window cannot end before it starts");
            }
        }

        /** Days from start to end; 0 for a one-day window. */
        public long span() {
            return ChronoUnit.DAYS.between(start, end);
        }

        /** Whether {@code inner} starts after this starts and ends before this ends. */
        public boolean strictlyContains(Window inner) {
            return inner.start.isAfter(start) && inner.end.isBefore(end);
        }
    }

    /** ALM's {@code Date} wire format (probe 43 sent and read back exactly this). */
    public static String wire(LocalDate date) {
        return WIRE.format(date);
    }

    /** A release: starting 7–60 days after the anchor, lasting 42–120 days. */
    public static Window release(SplitMix64 r, LocalDate anchor) {
        Objects.requireNonNull(anchor, "a release window needs the plan's date anchor");
        LocalDate start = anchor.plusDays(MIN_LEAD_DAYS + r.nextInt(MAX_LEAD_DAYS - MIN_LEAD_DAYS + 1));
        LocalDate end = start.plusDays(MIN_RELEASE_DAYS + r.nextInt(MAX_RELEASE_DAYS - MIN_RELEASE_DAYS + 1));
        return new Window(start, end);
    }

    /**
     * A random window strictly inside {@code parent}: starts after it starts, ends before it ends.
     *
     * @throws IllegalArgumentException when {@code parent} spans fewer than two days, so has no
     *                                  interior day at all
     */
    public static Window strictlyInside(SplitMix64 r, Window parent) {
        LocalDate first = parent.start().plusDays(1);
        LocalDate last = parent.end().minusDays(1);
        if (last.isBefore(first)) {
            throw new IllegalArgumentException("a window must span at least two days to hold one strictly inside it");
        }
        int days = (int) ChronoUnit.DAYS.between(first, last) + 1;
        LocalDate start = first.plusDays(r.nextInt(days));
        int remaining = (int) ChronoUnit.DAYS.between(start, last) + 1;
        return new Window(start, start.plusDays(r.nextInt(remaining)));
    }

    /**
     * {@code n} consecutive, non-overlapping windows strictly inside {@code parent}, together covering
     * its interior — how a release's cycles follow one another. Deterministic: no draw is needed, and
     * none is taken, so adding cycles to a plan does not reshuffle any other date.
     *
     * @throws IllegalArgumentException when the interior has fewer days than {@code n}
     */
    public static List<Window> consecutive(Window parent, int n) {
        if (n <= 0) {
            return List.of();
        }
        LocalDate first = parent.start().plusDays(1);
        long interior = parent.span() - 1;
        if (interior < n) {
            throw new IllegalArgumentException("a window's interior of " + Math.max(0, interior)
                    + " day(s) cannot hold " + n + " consecutive windows");
        }
        long each = interior / n;
        List<Window> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            LocalDate start = first.plusDays(i * each);
            LocalDate end = i == n - 1 ? parent.end().minusDays(1) : start.plusDays(each - 1);
            out.add(new Window(start, end));
        }
        return List.copyOf(out);
    }
}
