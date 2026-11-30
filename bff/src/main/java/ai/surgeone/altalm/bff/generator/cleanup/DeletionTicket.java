package ai.surgeone.altalm.bff.generator.cleanup;

import java.util.Objects;

/**
 * Leave to delete exactly one row — the only thing {@code GeneratorWriter.delete} accepts.
 *
 * <p>The constructor is package-private, and {@code GeneratorIsGatedTest} fails the build if
 * {@code new DeletionTicket(} appears outside {@code generator.cleanup}. Tickets are made only by
 * {@link GeneratorCleaner}, and only from a {@link CleanupPreview} row it verified as this run's
 * own: so there is no bare-delete path, and the property is structural rather than a convention
 * (P4a AC6).
 */
public final class DeletionTicket {

    /** Where the row came from. */
    public enum Source {
        /** A Settled line of the run's own manifest. */
        MANIFEST,
        /** The run-scoped prefix sweep (the manifest is lost). */
        SWEEP
    }

    private final String collection;
    private final String id;
    private final Source source;

    DeletionTicket(String collection, String id, Source source) {
        this.collection = Objects.requireNonNull(collection, "collection");
        this.id = Objects.requireNonNull(id, "id");
        this.source = Objects.requireNonNull(source, "source");
        if (id.isBlank()) {
            throw new IllegalArgumentException("a ticket needs an id");
        }
    }

    public String collection() {
        return collection;
    }

    public String id() {
        return id;
    }

    public Source source() {
        return source;
    }

    @Override
    public String toString() {
        return "DeletionTicket[" + collection + "/" + id + ", " + source + "]";
    }
}
