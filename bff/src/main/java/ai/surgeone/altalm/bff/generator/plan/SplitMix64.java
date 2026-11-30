package ai.surgeone.altalm.bff.generator.plan;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The generator's one source of randomness: SplitMix64, hand-rolled.
 *
 * <p><strong>Why not the JDK's generators.</strong> The same seed
 * must produce a byte-identical plan on every machine and every JDK (acceptance criterion: seed
 * reproducibility), and a golden dry-run file is only reviewable if its bytes are stable. The JDK
 * generators are specified, but this is twenty lines whose output nobody can change underneath us.
 *
 * <p><strong>Label-forked streams.</strong> {@link #stream(String)} derives an independent generator
 * from this one's seed and a label (e.g. {@code "REQ"}), without consuming from this one. So adding a
 * draw while generating requirements does not reshuffle the tests — a golden diff then shows only
 * what actually changed.
 *
 * <p>Not thread-safe, and not cryptographic: it decides which fake record looks like what, nothing
 * more. The run id, which must not be guessable from the seed, comes from {@code SecureRandom}.
 */
public final class SplitMix64 {

    private static final long GOLDEN_GAMMA = 0x9E3779B97F4A7C15L;

    private final long seed;
    private long state;

    public SplitMix64(long seed) {
        this.seed = seed;
        this.state = seed;
    }

    /** The next 64 bits (Steele, Lea &amp; Flood, "Fast splittable pseudorandom number generators"). */
    public long nextLong() {
        state += GOLDEN_GAMMA;
        return mix64(state);
    }

    /** Uniform in {@code [0, bound)}, without modulo bias. */
    public int nextInt(int bound) {
        if (bound <= 0) {
            throw new IllegalArgumentException("bound must be positive");
        }
        // Lemire-style rejection on the top 31 bits: exact uniformity, deterministic across JDKs.
        long limit = (1L << 31) - ((1L << 31) % bound);
        long r;
        do {
            r = nextLong() >>> 33;
        } while (r >= limit);
        return (int) (r % bound);
    }

    /** True with probability {@code p} (clamped to [0,1]). */
    public boolean chance(double p) {
        if (p <= 0) {
            return false;
        }
        if (p >= 1) {
            return true;
        }
        // 53 random bits → a double in [0,1), the same construction as Random.nextDouble.
        double u = (nextLong() >>> 11) * 0x1.0p-53;
        return u < p;
    }

    /** One element, uniformly. The list must be in a deterministic order — sort it at load. */
    public <T> T pick(List<T> items) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("cannot pick from an empty list");
        }
        return items.get(nextInt(items.size()));
    }

    /** An independent stream for {@code label}; does not advance this one. */
    public SplitMix64 stream(String label) {
        return new SplitMix64(seed ^ mix64(fnv1a64(label)));
    }

    static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /** FNV-1a over UTF-8 — a stable label hash, unlike {@code String.hashCode}'s 32 bits. */
    static long fnv1a64(String label) {
        long h = 0xCBF29CE484222325L;
        for (byte b : label.getBytes(StandardCharsets.UTF_8)) {
            h ^= (b & 0xFF);
            h *= 0x100000001B3L;
        }
        return h;
    }
}
