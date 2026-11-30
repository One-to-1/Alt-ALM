package ai.surgeone.altalm.bff.generator.cleanup;

import java.util.List;
import java.util.Optional;

/**
 * What a cleanup did.
 *
 * @param planned       rows the preview listed
 * @param deleted       rows this cleanup's delete removed
 * @param alreadyAbsent rows that were gone already — tombstoned, not found by the preview, or taken
 *                      by a cascade before their own turn
 * @param stoppedAt     the row the cleanup stopped at, with why; empty when it ran to the end. Rows
 *                      after it were not attempted
 * @param refused       rows the preview would not delete (provenance check failed), carried over
 */
public record CleanupResult(String runId, int planned, int deleted, int alreadyAbsent,
                            Optional<String> stoppedAt, List<String> refused) {

    public CleanupResult {
        stoppedAt = stoppedAt == null ? Optional.empty() : stoppedAt;
        refused = refused == null ? List.of() : List.copyOf(refused);
    }

    /** Whether every listed row is now gone. */
    public boolean complete() {
        return stoppedAt.isEmpty() && deleted + alreadyAbsent == planned;
    }
}
