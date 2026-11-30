package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Linking one record to another — requirement traceability, test coverage, and defect links.
 *
 * <h2>The write shape is derived, not written down here</h2>
 *
 * <p>There is no per-entity case in this class. The fields a link row needs come from the same
 * relation metadata that fills the tab showing them, resolved by {@link TabService} into a
 * {@link TabDto.Link} and handed to the SPA alongside the rows. That is ADR 0005 applied to a
 * write: {@code requirement-coverage} stores its endpoints in {@code requirement-id} and
 * {@code test-id} <em>in this project</em>, and hardcoding those names is a claim about every other
 * project.
 *
 * <p>⚠️ The derivation was checked against evidence rather than trusted: for all three collections
 * it reproduces the probe-verified create body in api-ref 6.2, 6.3 and 6.5 exactly, and for
 * {@code defect-links} it does so from <strong>both</strong> directions — from a requirement the
 * open record lands at {@code second-endpoint-id} with {@code second-endpoint-type: requirement},
 * and from a defect it lands at {@code first-endpoint-id} with the discriminator describing the far
 * end. Code that treated "first" and "second" as fixed positions would be right in one direction
 * and silently wrong in the other.
 *
 * <h2>What this class refuses</h2>
 *
 * <p>It writes only where the strip it just read says a link may be created. A caller cannot name a
 * collection: it names a tab and a table, and the shape comes back from metadata. So the set of
 * writes reachable through here is exactly the set the UI was offered — and
 * {@link AlmCollections#isLinkable} narrows even that to the three collections whose create body is
 * probe-verified.
 *
 * <p>The record generator (P4a S2) has no tab to name, so {@link #shapeFor} selects by collection
 * instead — still from the same strip, and refusing rather than guessing when the strip offers more
 * than one match. {@link #linkWith} then writes through a shape already in hand, and re-checks the
 * allowlist itself because it cannot see where the shape came from.
 *
 * <h2>Unlinking</h2>
 *
 * <p>Has no method here on purpose. A link row is an ordinary row with an id, so removing one is
 * {@code DELETE /api/records/{link-collection}/{row-id}} through {@link RecordService}, which
 * already carries the delete hazards. A second delete path would be a second place for them to be
 * got wrong.
 *
 * <p>⚠️ One consequence is <strong>UNVERIFIED</strong> and matters: creating a
 * {@code requirement-coverage} row auto-creates exactly one {@code test-config-coverage} row
 * (api-ref 6.2). Whether deleting the coverage removes that row too has not been probed. If it does
 * not, unlinking coverage leaves an orphan nothing in this app lists. Settling experiment: create a
 * coverage row, note the {@code test-config-coverages} row whose {@code first-endpoint-id} is its
 * id, delete the coverage, and query for that row again.
 */
@Service
public class LinkService {

    private final TabService tabs;
    private final RecordService records;
    private final LinkShapes shapes;

    public LinkService(TabService tabs, RecordService records) {
        this.tabs = tabs;
        this.records = records;
        // Stateless over the same TabService, so a private instance selects exactly as the
        // LinkShapes bean does — and the constructor every existing caller uses is unchanged.
        this.shapes = new LinkShapes(tabs);
    }

    /**
     * Links the open record to another, through one table of one tab.
     *
     * @param collection the open record's collection
     * @param id         the open record — the owner end of the new link
     * @param tabKey     the tab whose table takes the link
     * @param tableKey   the table within it. ALM's Requirement Traceability holds two, and they
     *                   write opposite directions of the same collection, so this cannot default
     * @param targetId   the record being linked to
     */
    public WriteDto.WriteResponse link(AlmProjectRef project, String collection, String id,
                                       String tabKey, String tableKey, String targetId) {
        // Checked BEFORE the strip is read, as it always was: a missing or malformed end is the
        // caller's mistake and should be named as such, not surface as a metadata read.
        checkEnds(id, targetId);

        TabDto.Table table = tableOf(project, collection, tabKey, tableKey);
        // ⚠️ Equal ids are the same record only when both ends are rows of the same collection.
        // Requirement 21 and test 21 are different records — ids are per-table sequences — and
        // refusing to cover one with the other was a bug (found building P4a S3, where the
        // generator's freshly created requirements and tests collide on ids routinely).
        return linkWith(project, table.link(), id, targetId,
                collection.equals(table.targetCollection()));
    }

    /**
     * Creates one link row from a shape the caller already holds.
     *
     * <p>Split out of {@link #link} for the record generator (P4a S2), which links records it has
     * just created and has no tab or table key to name — it resolves the shape once with
     * {@link #shapeFor} and then writes many rows through it. The body, the identity handed to
     * verification and every refusal are exactly what {@link #link} has always sent, because
     * {@link #link} is now this method plus a lookup.
     *
     * <p>⚠️ The shape must come from {@link #shapeFor} or {@link TabService#strip}, never be built by
     * hand: the whole argument of this class is that link columns are derived from this project's
     * relation metadata (ADR 0005), and a hand-built {@link TabDto.Link} quietly reintroduces the
     * hardcoding that argument exists to rule out. Provenance cannot be checked here, but the one
     * property that matters most can: the collection is re-checked against
     * {@link AlmCollections#isLinkable}, so a {@code Link} naming any other collection is refused
     * rather than becoming a way to create arbitrary rows through the link path.
     *
     * <p>This overload cannot see which collections the two ends live in, so it refuses equal ids
     * conservatively, as if both ends were the same collection. A caller that knows better says so
     * with {@link #linkWith(AlmProjectRef, TabDto.Link, String, String, boolean)}.
     *
     * @param shape    the write shape, from {@link #shapeFor}
     * @param ownerId  the owner end — what the strip calls the open record
     * @param targetId the far end; must be a record id
     */
    public WriteDto.WriteResponse linkWith(AlmProjectRef project, TabDto.Link shape,
                                           String ownerId, String targetId) {
        return linkWith(project, shape, ownerId, targetId, true);
    }

    /**
     * {@link #linkWith(AlmProjectRef, TabDto.Link, String, String)}, told whether the two ends are
     * rows of the same collection.
     *
     * <p>⚠️ Only then can equal ids be one record linked to itself. ALM ids are per-table sequences,
     * so requirement 21 and test 21 are unrelated, and a coverage between them is an ordinary
     * coverage. The record generator, which links rows it has just created, hits such collisions
     * routinely; refusing them would halt a run on a link that is perfectly valid.
     *
     * @param endsShareCollection true when owner and target are rows of the same collection — a
     *                            requirement-to-requirement trace, a defect-to-defect link
     */
    public WriteDto.WriteResponse linkWith(AlmProjectRef project, TabDto.Link shape,
                                           String ownerId, String targetId,
                                           boolean endsShareCollection) {
        if (shape == null) {
            throw new IllegalArgumentException("a link shape is required");
        }
        // Null-guarded: Set.of(...).contains(null) throws rather than answering false.
        if (shape.collection() == null || !AlmCollections.isLinkable(shape.collection())) {
            throw new IllegalArgumentException("'" + shape.collection() + "' is not a link "
                    + "collection — only requirement traceability, test coverage and defect links "
                    + "are linkable");
        }
        checkEnds(ownerId, targetId);
        if (endsShareCollection && ownerId.equals(targetId)) {
            // ALM's own view of a record linked to itself is untested, and this is the one case
            // where refusing costs nothing: no tab in the stock client offers it either.
            throw new IllegalArgumentException("a record cannot be linked to itself");
        }

        Map<String, List<String>> fields = new LinkedHashMap<>();
        fields.put(shape.ownerField(), List.of(ownerId));
        fields.put(shape.targetField(), List.of(targetId));
        shape.fixed().forEach((field, value) -> fields.put(field, List.of(value)));

        // The identity of a link is complete: it is the row joining these two records, of this
        // kind. Without it a 5xx create would be reported as "we cannot tell whether this link
        // exists" — for the one write in this app whose row is fully described by what was sent.
        Map<String, String> identity = new LinkedHashMap<>();
        identity.put(shape.ownerField(), ownerId);
        identity.put(shape.targetField(), targetId);
        identity.putAll(shape.fixed());

        return records.create(project, shape.collection(), fields, identity);
    }

    /**
     * The one link shape the strip for {@code ownerCollection} offers into {@code linkCollection}
     * towards {@code targetCollection}.
     *
     * <p>For callers that know <em>what</em> they want to link but have no UI tab to name — the
     * record generator (P4a S2) linking a requirement to a test it just created. The shape is still
     * read from {@link TabService#strip}, so it is still derived from this project's relation
     * metadata and still subject to {@link AlmCollections#isLinkable}; this method only replaces
     * "which tab and table" with "which collections".
     *
     * <p>⚠️ Ambiguity is refused rather than resolved by picking the first match. Requirement
     * traceability offers <strong>two</strong> tables into {@code req-traces}, both towards
     * {@code requirements}, writing {@code from-req-id} and {@code to-req-id} opposite ways round
     * (see {@code TabServiceTest.traceabilityWritesBothDirections}). A "first match" would file
     * every trace in whichever direction the relation list happened to list first — consistently,
     * and therefore invisibly. {@code ownerFieldOrNull} is how a caller says which direction it means.
     *
     * @param ownerCollection   the collection whose strip to read, e.g. {@code requirements}
     * @param linkCollection    the collection the link row is created in, e.g.
     *                          {@code requirement-coverages}
     * @param targetCollection  the far end's module, as {@link TabDto.Table#targetCollection()}
     *                          names it, e.g. {@code tests}
     * @param ownerFieldOrNull  when non-null, only a shape whose {@link TabDto.Link#ownerField()}
     *                          equals it matches — e.g. {@code from-req-id} for "this requirement
     *                          traces to the target"
     * @throws IllegalArgumentException when zero or several tables match; the message names the
     *                                  counts, so a caller can tell "not offered" from "ambiguous"
     */
    public TabDto.Link shapeFor(AlmProjectRef project, String ownerCollection,
                                String linkCollection, String targetCollection,
                                String ownerFieldOrNull) {
        // The selection itself lives in LinkShapes, a read-only class the record generator can hold
        // without holding a write path (P4a S2c); this method stays for callers that already have
        // a LinkService, and both select by the same code.
        return shapes.shapeFor(project, ownerCollection, linkCollection, targetCollection,
                ownerFieldOrNull);
    }

    /** The checks both write entry points share — see {@link #link} for the reasons. */
    private static void checkEnds(String id, String targetId) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("id is required");
        }
        if (targetId == null || targetId.isBlank()) {
            throw new IllegalArgumentException("targetId is required");
        }
        // ⚠️ An id, not free text. ALM's ids are integers throughout the model, and the check is
        // here rather than left to the server because this value is also used to VERIFY the write:
        // a target carrying ALM's own grammar characters would make AlmQuery refuse the identity
        // query, turning a knowable outcome back into UNKNOWN. Refusing early says which value was
        // wrong; the alternative says the write may or may not have happened.
        if (!targetId.chars().allMatch(Character::isDigit)) {
            throw new IllegalArgumentException("targetId must be a record id, got '" + targetId + "'");
        }
        // The self-link refusal is NOT here: whether equal ids are one record depends on whether
        // both ends share a collection, which only the callers of linkWith know.
    }

    /**
     * The table that takes this link, carrying the write shape the strip advertises for it.
     *
     * <p>Read from {@link TabService#strip} rather than re-derived, so the create can only ever use
     * a shape the client was actually shown. Metadata is cached, so this costs no ALM call in the
     * common case.
     *
     * @throws IllegalArgumentException when the tab, the table, or its linkability is missing —
     *                                  three separate messages, because "cannot link" and "no such
     *                                  tab" send a caller to completely different places
     */
    private TabDto.Table tableOf(AlmProjectRef project, String collection, String tabKey,
                                 String tableKey) {
        TabDto.Tab tab = tabs.strip(project, collection).tabs().stream()
                .filter(t -> t.key().equals(tabKey))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "no tab '" + tabKey + "' on " + collection));

        TabDto.Table table = tab.tables().stream()
                .filter(t -> t.key().equals(tableKey))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "no table '" + tableKey + "' on tab '" + tabKey + "'"));

        if (table.link() == null) {
            throw new IllegalArgumentException(
                    "'" + table.label() + "' does not take new links — it is filled by a relation "
                            + "this API does not create rows for. Only requirement traceability, "
                            + "test coverage and defect links are linkable");
        }
        return table;
    }
}
