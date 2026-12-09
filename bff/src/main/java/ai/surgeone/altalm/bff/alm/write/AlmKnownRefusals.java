package ai.surgeone.altalm.bff.alm.write;

import java.util.List;
import java.util.regex.Pattern;

/**
 * The few ALM server errors that are probe-verified to have <strong>committed nothing</strong>.
 *
 * <p>Every 5xx write is {@link AlmWriteOutcome#UNKNOWN} by default, and that default is right: an
 * ALM 500 may have committed the row (probe 4), so "failed" is a claim nobody can make from the
 * status alone. But a few refusals arrive as a 500 for no better reason than that ALM has no 4xx
 * for them, and reporting those as "we cannot tell whether it was saved" sends the user to go and
 * look for a row that the probe showed is never there. This list is how such a refusal becomes the
 * {@code REJECTED} it is.
 *
 * <p>⚠️ <strong>An entry needs evidence, not a plausible message.</strong> Each one cites the probe
 * that wrote the refused request and then re-read the collection to confirm nothing was stored. A
 * title that merely <em>sounds</em> like a refusal stays {@code UNKNOWN}: guessing wrong here turns a
 * write that committed into a "rejected" the user will retry, which is the duplicate this whole
 * outcome model exists to prevent.
 *
 * <p>Matched on the {@code QCRestException} {@code Title}, anchored at its start. The {@code Id} is
 * {@code qccore.general-error} for all of them and distinguishes nothing.
 */
public final class AlmKnownRefusals {

    /**
     * Probe 41: a second parameter with a name already on the test — including one differing only in
     * case, and a rename onto an existing name — answers
     * {@code 500 "Duplicate Test Parameter: '<name>'"} and the parameter list is unchanged
     * afterwards, three cases out of three.
     */
    private static final List<Pattern> NOTHING_COMMITTED = List.of(
            Pattern.compile("^Duplicate Test Parameter: "),
            // Probe 44 (and probe 38 before it): an identical req-trace, coverage or defect-link sent
            // a second time answers these 500s, and a re-read filtered on the link's own tuple finds
            // exactly the ONE row that was there before — nothing committed. The defect-link title also
            // answers B->A after A->B between two defects, again with one row after (probe 44 §3).
            Pattern.compile("^These requirements are already traced"),
            Pattern.compile("^Duplicate coverage"),
            Pattern.compile("^These entities are already linked"),
            // Probe 72 §5: a parent-id PUT that would put a test folder, or a requirement, under one of its own
            // descendants answers this 500, and a re-read shows parent-id and hierarchical-path unchanged (2 of 2).
            Pattern.compile("^A parent item cannot be placed under one of its sub-items"));

    private AlmKnownRefusals() {
    }

    /**
     * Whether a 5xx with this title is a refusal that stored nothing.
     *
     * @param errorTitle the {@code Title} of ALM's error body; null or blank is never a match
     */
    public static boolean committedNothing(String errorTitle) {
        if (errorTitle == null || errorTitle.isBlank()) {
            return false;
        }
        return NOTHING_COMMITTED.stream().anyMatch(p -> p.matcher(errorTitle).find());
    }
}
