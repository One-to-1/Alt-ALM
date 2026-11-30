package ai.surgeone.altalm.bff.generator.run;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * How fast this session of a run went — the first numbers anyone has for generator throughput
 * (data-generator-spec §3: no per-write latency had been measured; every rows-per-minute figure was
 * UNVERIFIED until a sandbox run recorded one).
 *
 * <p>Covers the rows this session wrote or recovered, not rows a previous session settled.
 *
 * @param rows            rows written or recovered in this session
 * @param requests        estimated requests (see {@code RowOutcome.requests}) — the contract test
 *                        also counts the real number on the wire
 * @param p50Ms           median per-row latency, nearest rank
 * @param p95Ms           95th-percentile per-row latency, nearest rank
 * @param rowsPerMinute   rows over the session's wall time
 * @param verifiedUnknown rows that settled only by verification (every coverage row here)
 * @param retried         rows on which the missing-required-field retry fired
 */
public record Throughput(int rows, int requests, long p50Ms, long p95Ms, double rowsPerMinute,
                         int verifiedUnknown, int retried) {

    /** Nothing measured yet. */
    public static Throughput none() {
        return new Throughput(0, 0, 0, 0, 0, 0, 0);
    }

    /** Accumulates one session's rows. */
    static final class Meter {
        private final long startedMs;
        private final List<Long> latencies = new ArrayList<>();
        private int requests;
        private int verifiedUnknown;
        private int retried;

        Meter(long startedMs) {
            this.startedMs = startedMs;
        }

        void row(long elapsedMs, int requestCount, boolean verifiedUnknownRow, boolean retriedRow) {
            latencies.add(Math.max(0, elapsedMs));
            requests += requestCount;
            verifiedUnknown += verifiedUnknownRow ? 1 : 0;
            retried += retriedRow ? 1 : 0;
        }

        Throughput at(long nowMs) {
            if (latencies.isEmpty()) {
                return none();
            }
            List<Long> sorted = new ArrayList<>(latencies);
            Collections.sort(sorted);
            long wall = Math.max(1, nowMs - startedMs);
            return new Throughput(sorted.size(), requests, rank(sorted, 0.50), rank(sorted, 0.95),
                    sorted.size() * 60_000.0 / wall, verifiedUnknown, retried);
        }

        private static long rank(List<Long> sorted, double p) {
            int idx = (int) Math.ceil(p * sorted.size()) - 1;
            return sorted.get(Math.max(0, Math.min(sorted.size() - 1, idx)));
        }
    }
}
