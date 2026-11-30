package ai.surgeone.altalm.bff.generator.plan;

import ai.surgeone.altalm.bff.generator.GenEntity;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The provenance marker on every generated name (data-generator-spec §2.4):
 * {@code <prefix>-<runid>-<CODE>-<nnn>}, e.g. {@code ALTALM-GEN-8f3a1c-REQ-014}.
 *
 * <p>⚠️ Names are restricted to {@code [A-Za-z0-9-]}. Not a style choice: cleanup and resume find a
 * run's records by filtering on this prefix, and ALM's query grammar has no escaping rule for
 * {@code ; [ ] }} — a name containing one could not be searched for at all. A space would need
 * quoting (probe 26), and {@code *} is the wildcard.
 */
public final class ProvenanceNames {

    private static final Pattern SAFE = Pattern.compile("^[A-Za-z0-9-]+$");

    private ProvenanceNames() {
    }

    /**
     * A fresh run id: six lower-case hex characters from {@code SecureRandom}. Never derived from the
     * seed, so the same seed can be replayed under a new marker and the two runs told apart.
     */
    public static String newRunId(SecureRandom random) {
        byte[] b = new byte[3];
        random.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    /** {@code <prefix>-<runId>}: what every name in the run starts with. */
    public static String runPrefix(String prefix, String runId) {
        String p = prefix + "-" + runId;
        requireSafe(p);
        return p;
    }

    /** The name of the {@code ordinal}-th record of {@code entity} in the run (1-based, ≥3 digits). */
    public static String name(String prefix, String runId, GenEntity entity, int ordinal) {
        if (!entity.named()) {
            throw new IllegalArgumentException(entity + " has no name to carry the prefix");
        }
        if (ordinal < 1) {
            throw new IllegalArgumentException("ordinal is 1-based");
        }
        String n = runPrefix(prefix, runId) + "-" + entity.code() + "-" + String.format(Locale.ROOT, "%03d", ordinal);
        requireSafe(n);
        return n;
    }

    private static void requireSafe(String s) {
        if (!SAFE.matcher(s).matches()) {
            throw new IllegalArgumentException("a provenance name may only contain letters, digits and '-'");
        }
    }
}
