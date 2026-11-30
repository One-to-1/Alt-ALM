package ai.surgeone.altalm.bff.generator.cleanup;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * What a cleanup would delete, in the order it would delete it — and nothing it may delete that is
 * not listed here.
 *
 * <p>Made only by {@link GeneratorCleaner}: a class, not a record, precisely so the constructor can
 * be package-private (a public record's canonical constructor must be public). That is what keeps
 * "no method accepts a free-form id list" true — the executor's input is a preview, and a preview
 * cannot be assembled by hand outside this package.
 *
 * <p>{@link #digest()} covers the project's pseudonym, the source, the run id and every listed
 * {@code collection/id}. The operator approves a digest; execution re-takes the preview and must get
 * the same one ({@code GeneratorGate.permitCleanup}), so a row that appeared in between is never
 * deleted unseen.
 */
public final class CleanupPreview {

    /**
     * One row to delete.
     *
     * @param label   the generated name, or the manifest key; always this run's own text
     * @param present false when the row is already gone (tombstoned, or not found when checked) — it
     *                costs no request and counts as already absent
     */
    public record Item(String collection, String id, String label, boolean present) {
        public Item {
            Objects.requireNonNull(collection, "collection");
            Objects.requireNonNull(id, "id");
            label = label == null ? "" : label;
        }
    }

    private final AlmProjectRef project;
    private final String runId;
    private final DeletionTicket.Source source;
    private final List<Item> items;
    private final List<String> refused;
    private final String digest;

    CleanupPreview(AlmProjectRef project, String runId, DeletionTicket.Source source, List<Item> items,
                   List<String> refused) {
        this.project = Objects.requireNonNull(project, "project");
        this.runId = Objects.requireNonNull(runId, "runId");
        this.source = Objects.requireNonNull(source, "source");
        this.items = List.copyOf(items);
        this.refused = List.copyOf(refused);
        this.digest = digestOf(project, runId, source, this.items);
    }

    public AlmProjectRef project() {
        return project;
    }

    public String runId() {
        return runId;
    }

    public DeletionTicket.Source source() {
        return source;
    }

    /** The rows, in deletion order: links first, deepest tree rows before their parents. */
    public List<Item> items() {
        return items;
    }

    /**
     * Rows that matched but failed the provenance check — never deleted. Each entry is
     * {@code collection/id: reason}, never the row's own text: a row that is not ours may belong to
     * someone else.
     */
    public List<String> refused() {
        return refused;
    }

    public String digest() {
        return digest;
    }

    /** Rows that still need a delete request. */
    public long toDelete() {
        return items.stream().filter(Item::present).count();
    }

    private static String digestOf(AlmProjectRef project, String runId, DeletionTicket.Source source,
                                   List<Item> items) {
        StringBuilder b = new StringBuilder()
                .append(project.pseudonym()).append('\n')
                .append(source).append('\n')
                .append(runId).append('\n');
        for (Item i : items) {
            b.append(i.collection()).append('/').append(i.id()).append('\n');
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(b.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every JRE", e);
        }
    }

    /** Never renders the project's real name. */
    @Override
    public String toString() {
        return "CleanupPreview[" + project.pseudonym() + ", run " + runId + ", " + source + ", "
                + items.size() + " rows, " + refused.size() + " refused]";
    }
}
