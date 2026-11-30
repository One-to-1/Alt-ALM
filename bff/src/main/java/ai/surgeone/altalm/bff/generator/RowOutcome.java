package ai.surgeone.altalm.bff.generator;

import java.util.Set;

/**
 * What became of one planned row — the generator's own reading of a write, stricter than the write
 * path's.
 *
 * <p>The shared write path answers COMMITTED, REJECTED or UNKNOWN. The generator needs one more
 * distinction on top, because its next step depends on it: <strong>does this row now have an id a
 * child can point at?</strong> Only {@link #settled()} rows do, and every other kind halts the run
 * (P4a decision: no automatic retry inside a run; resume finds before it re-sends).
 *
 * @param kind     the generator's classification — see {@link Kind}
 * @param id       the row's id when one is known, else null
 * @param outcome  the write path's own outcome ({@code COMMITTED}/{@code REJECTED}/{@code UNKNOWN}),
 *                 kept verbatim so a manifest still says "UNKNOWN" for a coverage row that settled by
 *                 verification (probes 38/39). Null when no write response exists
 * @param verified true when an UNKNOWN write was resolved by a follow-up query
 * @param retried  true when the write path's single missing-required-field retry fired (probe 9)
 * @param errorId  ALM's or Alt-ALM's machine-readable code, or empty
 * @param detail   one line for the operator, with the project named by pseudonym only — never an
 *                 upstream exception message, which may carry a request URL
 * @param requests HTTP requests this row is <em>estimated</em> to have cost: the POST, plus one for a
 *                 retry, plus one verify read for an UNKNOWN. Derived from the response, not counted
 *                 on the wire — the contract test counts the real number
 */
public record RowOutcome(Kind kind, String id, String outcome, boolean verified, boolean retried,
                         String errorId, String detail, int requests) {

    public enum Kind {
        /** ALM answered 2xx with an id. Settled. */
        COMMITTED,
        /** ALM answered 5xx and a query found exactly this row — every coverage row here (probes 38/39). Settled. */
        VERIFIED_UNKNOWN,
        /** Found by identity on resume, without re-sending. Settled. */
        RECOVERED,
        /** ALM answered 5xx (or the connection failed) and nothing could say whether it committed. Halts. */
        UNRESOLVED_UNKNOWN,
        /** ALM refused the write cleanly; nothing committed. Halts. */
        REJECTED,
        /** Refused before any I/O — validator, access policy or generator gate. Halts. */
        NOT_SENT,
        /** Something threw after the write may have been sent. Conservatively a halt, never NOT_SENT. */
        MAY_HAVE_COMMITTED,
        /** Resume's find returned more than one row for this identity; sending would make another. Halts. */
        LOOKUP_AMBIGUOUS,
        /** Resume's find could not be answered; "could not ask" is not "absent". Halts. */
        LOOKUP_FAILED,
        /** A row this one depends on has no settled id, so it was not sent. Halts. */
        BLOCKED,
        /** The run was asked to stop between rows; this row was not sent. Halts. */
        STOPPED
    }

    private static final Set<Kind> SETTLING = Set.of(Kind.COMMITTED, Kind.VERIFIED_UNKNOWN, Kind.RECOVERED);

    public RowOutcome {
        if (kind == null) {
            throw new IllegalArgumentException("kind is required");
        }
        errorId = errorId == null ? "" : errorId;
        detail = detail == null ? "" : detail;
    }

    /** Whether this row has an id a dependant may use: settled kind <em>and</em> an id. */
    public boolean settled() {
        return settles(kind) && id != null && !id.isBlank();
    }

    /** Whether a kind settles a row (given an id). */
    public static boolean settles(Kind kind) {
        return SETTLING.contains(kind);
    }

    /** A row refused before anything was sent. */
    static RowOutcome notSent(String errorId, String detail) {
        return new RowOutcome(Kind.NOT_SENT, null, null, false, false, errorId, detail, 0);
    }
}
