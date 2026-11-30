package ai.surgeone.altalm.bff.alm.metadata;

/**
 * A metadata read that a strict caller cannot do without has failed.
 *
 * <p>Thrown only by the {@code *Strict} methods of {@link AlmMetadataCatalog}. The lenient methods
 * deliberately turn a failed read into "no constraint" — the right answer for a grid or an editor,
 * where refusing every value because a list could not be read would turn a degraded cache into an
 * outage. It is the wrong answer for the record generator (P4a S2): a plan resolved against an
 * empty list set or an empty subtype set is not a smaller plan, it is a <em>different</em> plan,
 * and it would be written. So strict callers get this instead, and the generator maps it to its
 * {@code METADATA_UNAVAILABLE} refusal.
 *
 * <p>⚠️ The message names the project by {@code AlmProjectRef.pseudonym()} only. The <em>cause</em>
 * is kept for diagnosis but is an upstream exception whose text may include the request URL — and
 * so the real domain and project names. Never render {@link #getCause()}'s message to a user or a
 * committed artefact.
 */
public class MetadataUnavailableException extends RuntimeException {

    public MetadataUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
