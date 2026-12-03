package ai.surgeone.altalm.bff.generator.cleanup;

import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import ai.surgeone.altalm.bff.generator.GenEntity;
import ai.surgeone.altalm.bff.generator.GeneratorGate;
import ai.surgeone.altalm.bff.generator.GeneratorRefusedException;
import ai.surgeone.altalm.bff.generator.GeneratorWriter;
import ai.surgeone.altalm.bff.generator.Refusal;
import ai.surgeone.altalm.bff.generator.WritePermit;
import ai.surgeone.altalm.bff.generator.plan.ProvenanceNames;
import ai.surgeone.altalm.bff.generator.run.Manifest;
import ai.surgeone.altalm.bff.generator.run.ManifestLine;
import ai.surgeone.altalm.bff.generator.run.ManifestStore;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The generator's own cleanup (P4a S4): removes exactly what one run created, and nothing else.
 *
 * <p>Two ways to find the rows, one way to delete them:
 * <ul>
 *   <li><strong>Manifest replay</strong> — the ids in the run's Settled lines, in reverse order.</li>
 *   <li><strong>Run-scoped sweep</strong> — for a run whose manifest is lost: named rows by the run's
 *       name prefix, then nameless link rows <em>only</em> by foreign key into rows the sweep found.
 *       A run id is required; there is no all-runs mode (spec §2.7).</li>
 * </ul>
 * Either produces a {@link CleanupPreview}, which is a read and deletes nothing. Execution takes a
 * {@link WritePermit} from {@link GeneratorGate#permitCleanup} — minted only when a freshly re-taken
 * preview has the digest the operator approved — and deletes only that preview's rows.
 *
 * <p><strong>Every row is checked against ALM before it is listed</strong>, in both modes: a named
 * row must still carry the run's prefix, and a link row must join two rows of the same run
 * (data-generator-spec §2.5, transitive provenance). A manifest is a local file; this is what makes a
 * stale or edited one unable to aim a delete at somebody else's record.
 *
 * <p>⚠️ The link endpoint fields — coverage {@code requirement-id}/{@code test-id} (api-ref 6.2,
 * probes 38/39), traces {@code from-req-id}/{@code to-req-id} (api-ref 6.3, probe 43), defect links
 * {@code first-endpoint-id}/{@code second-endpoint-id} with {@code second-endpoint-type}, and
 * step-parameters {@code parent-id}/{@code used-by-owner-id} with {@code used-by-owner-type} (probe 44)
 * — are named here rather than derived because a cleanup must work when the metadata it would derive
 * from is the thing that changed.
 *
 * <p>⚠️ <strong>Known gap:</strong> a link somebody else made <em>into</em> a generated record (a real
 * requirement covered by a generated test, a real defect linked to a generated one), or a value
 * somebody recorded against a generated step, is not looked for — and probe 44 showed ALM
 * <strong>cascades</strong>: deleting a test takes its coverage, a defect its defect-links, a design
 * step its step-parameters. So such a foreign row goes with the generated record. Finding them would
 * cost one read per generated record per endpoint field, because an OR-list over a link's foreign key
 * is a 500 (S4; {@code first-endpoint-id} too, S7).
 */
@Component
public class GeneratorCleaner {

    /** The most rows one cleanup will consider — ten runs' worth at the default per-run limit. */
    static final int MAX_ROWS = 5000;
    /** Ids per {@code filterAnyOf} query: well inside the URL lengths probed (Q48). */
    static final int CHUNK = 100;

    private static final Pattern RUN_ID = Pattern.compile("^[0-9a-f]{6}$");
    /**
     * The two endpoints of each link entity the generator writes: the field holding each end, and
     * which entity it points into.
     */
    record LinkEnds(String ownerField, GenEntity owner, String targetField, GenEntity target,
                    String typeField, Map<String, GenEntity> targetByType, String label) {

        LinkEnds(String ownerField, GenEntity owner, String targetField, GenEntity target, String label) {
            this(ownerField, owner, targetField, target, null, Map.of(), label);
        }

        /** The entity the target end points into for this row, or null when its type is not one of ours. */
        GenEntity targetOf(AlmEntityPage.AlmEntity row) {
            return typeField == null ? target : targetByType.get(row.first(typeField).orElse(""));
        }

        String[] readFields() {
            return typeField == null
                    ? new String[] {"id", ownerField, targetField}
                    : new String[] {"id", ownerField, targetField, typeField};
        }
    }

    /**
     * Every nameless entity: its two ends. A polymorphic end — a defect link's far end, a
     * step-parameter's owner — names its entity in a type field, and only the types the generator
     * writes are recognised; any other is "not ours".
     */
    static final Map<GenEntity, LinkEnds> LINK_ENDS = Map.of(
            GenEntity.REQ_COVERAGE, new LinkEnds("requirement-id", GenEntity.REQUIREMENT, "test-id", GenEntity.TEST,
                    "coverage"),
            GenEntity.REQ_TRACE, new LinkEnds("from-req-id", GenEntity.REQUIREMENT, "to-req-id", GenEntity.REQUIREMENT,
                    "trace"),
            GenEntity.DEFECT_LINK, new LinkEnds("first-endpoint-id", GenEntity.DEFECT, "second-endpoint-id", null,
                    "second-endpoint-type", Map.of("defect", GenEntity.DEFECT, "requirement", GenEntity.REQUIREMENT,
                    "test", GenEntity.TEST, "run", GenEntity.RUN), "defect-link"),
            GenEntity.STEP_PARAMETER, new LinkEnds("parent-id", GenEntity.TEST_PARAMETER, "used-by-owner-id", null,
                    "used-by-owner-type", Map.of("design-step", GenEntity.DESIGN_STEP, "test", GenEntity.TEST),
                    "step-parameter"),
            // P4b: an instance's ends are its set (cycle-id, ALM's legacy name) and its test.
            GenEntity.TEST_INSTANCE, new LinkEnds("cycle-id", GenEntity.TEST_SET, "test-id", GenEntity.TEST,
                    "test instance"));

    /**
     * Named entities with no {@code parent-id} field at all. ⚠️ ALM refuses a whole read that names a
     * field the entity lacks (400 {@code qccore.unknown-field-name}) — the S7 live run's first cleanup
     * preview failed exactly so, asking a defect for its parent.
     */
    static final Set<GenEntity> PARENTLESS = Set.of(GenEntity.DEFECT);

    static String[] namedFields(GenEntity e) {
        return PARENTLESS.contains(e) ? new String[] {"id", "name"} : new String[] {"id", "name", "parent-id"};
    }

    /** Named entities, in the order the sweep deletes them: every child before its container. */
    static final List<GenEntity> SWEEP_DELETE_ORDER = List.of(
            GenEntity.DESIGN_STEP, GenEntity.TEST_PARAMETER, GenEntity.TEST, GenEntity.TEST_FOLDER,
            GenEntity.REQUIREMENT, GenEntity.MILESTONE, GenEntity.RELEASE_CYCLE, GenEntity.RELEASE,
            GenEntity.RELEASE_FOLDER, GenEntity.DEFECT, GenEntity.TEST_SET, GenEntity.TEST_SET_FOLDER);

    /** Nameless entities, in the order the sweep deletes them — before any named row. */
    static final List<GenEntity> SWEEP_LINK_ORDER = List.of(
            GenEntity.STEP_PARAMETER, GenEntity.DEFECT_LINK, GenEntity.REQ_COVERAGE, GenEntity.REQ_TRACE,
            // P4b: before its set and test. Probe 51: deleting a set takes its instances and their runs with
            // it, so this order is not what prevents orphans - it keeps every delete one the preview listed.
            GenEntity.TEST_INSTANCE);

    /**
     * Container → the entities that sit in it by {@code parent-id}. A container holding a child this
     * run did not create is left in place, with its ancestors.
     */
    static final Map<GenEntity, List<GenEntity>> CHILDREN_OF = Map.of(
            GenEntity.TEST_FOLDER, List.of(GenEntity.TEST, GenEntity.TEST_FOLDER),
            // A test is a container too since S7: a design step or parameter somebody added to a
            // generated test would be deleted with it.
            GenEntity.TEST, List.of(GenEntity.DESIGN_STEP, GenEntity.TEST_PARAMETER),
            GenEntity.REQUIREMENT, List.of(GenEntity.REQUIREMENT),
            GenEntity.RELEASE_FOLDER, List.of(GenEntity.RELEASE, GenEntity.RELEASE_FOLDER),
            GenEntity.RELEASE, List.of(GenEntity.RELEASE_CYCLE, GenEntity.MILESTONE),
            GenEntity.TEST_SET_FOLDER, List.of(GenEntity.TEST_SET, GenEntity.TEST_SET_FOLDER));

    /** A generated container's own parent entity, when that parent may also be the run's. */
    static final Map<GenEntity, GenEntity> PARENT_OF = Map.of(
            GenEntity.TEST_FOLDER, GenEntity.TEST_FOLDER,
            GenEntity.TEST, GenEntity.TEST_FOLDER,
            GenEntity.REQUIREMENT, GenEntity.REQUIREMENT,
            GenEntity.RELEASE_FOLDER, GenEntity.RELEASE_FOLDER,
            GenEntity.RELEASE, GenEntity.RELEASE_FOLDER,
            GenEntity.TEST_SET_FOLDER, GenEntity.TEST_SET_FOLDER,
            GenEntity.TEST_SET, GenEntity.TEST_SET_FOLDER);

    /**
     * A row's own parts, which stay when it stays. Unlike the tree walk up ({@link #PARENT_OF}), this goes
     * DOWN, and only into a test's parts: a test kept because somebody's instance or run uses it keeps the
     * steps and parameters that instance runs - a run copies its steps from them (probe 49). A kept folder
     * does not keep its other tests.
     */
    static final Map<GenEntity, List<GenEntity>> PARTS_OF = Map.of(
            GenEntity.TEST, List.of(GenEntity.DESIGN_STEP, GenEntity.TEST_PARAMETER),
            GenEntity.TEST_PARAMETER, List.of(GenEntity.STEP_PARAMETER));

    private final GeneratorGate gate;
    private final GeneratorWriter writer;
    private final ManifestStore store;
    private final AlmEntityClient entities;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public GeneratorCleaner(GeneratorGate gate, GeneratorWriter writer, ManifestStore store,
                            AlmEntityClient entities) {
        this(gate, writer, store, entities, Clock.systemUTC());
    }

    GeneratorCleaner(GeneratorGate gate, GeneratorWriter writer, ManifestStore store,
                     AlmEntityClient entities, Clock clock) {
        this.gate = gate;
        this.writer = writer;
        this.store = store;
        this.entities = entities;
        this.clock = clock;
    }

    // ==========================================================================================
    // Previews — reads only
    // ==========================================================================================

    /**
     * What replaying this run's manifest would delete. Refused before any request when the project
     * is not plannable, and before any ALM request when the manifest is missing or belongs to another
     * project (PROJECT_MISMATCH).
     */
    public CleanupPreview previewReplay(AlmProjectRef project, String runId) {
        gate.requirePlannable(project);
        requireRunId(runId);
        List<ManifestLine.Settled> settled;
        Set<String> tombstones;
        try (Manifest manifest = store.openFor(project, runId)) {
            settled = new ArrayList<>(manifest.settledRows().values());
            tombstones = manifest.tombstones();
        }
        settled.sort(Comparator.comparingInt(ManifestLine.Settled::seq).reversed());

        String runPrefix = runPrefix(runId);
        List<String> refused = new ArrayList<>();
        // The run's own ids per entity: a link row is ours only if it joins two of them.
        Map<GenEntity, Set<String>> runIds = new HashMap<>();
        Map<String, List<ManifestLine.Settled>> byCollection = new LinkedHashMap<>();
        Set<String> seen = new LinkedHashSet<>();
        for (ManifestLine.Settled s : settled) {
            if (GenEntity.ofCollection(s.collection()).isEmpty()) {
                refused.add(s.collection() + "/" + s.id() + ": not a collection the generator writes");
                continue;
            }
            if (!seen.add(s.collection() + "/" + s.id())) {
                continue;
            }
            runIds.computeIfAbsent(GenEntity.ofCollection(s.collection()).orElseThrow(), k -> new LinkedHashSet<>())
                    .add(s.id());
            if (GenEntity.ofCollection(s.collection()).orElseThrow() == GenEntity.RUN) {
                // S2: a run is never deleted on its own - it goes with its instance (probe 51), and
                // runs are not a collection the record API deletes. Recorded only to tell ours from others'.
                continue;
            }
            if (GenEntity.ofCollection(s.collection()).orElseThrow() == GenEntity.MEMO_IMAGE) {
                // P6: an attached memo picture goes with its defect (probe 58) - never deleted on its own.
                continue;
            }
            byCollection.computeIfAbsent(s.collection(), c -> new ArrayList<>()).add(s);
        }

        // One read per chunk per collection: which listed rows are still there, and are they ours?
        Map<String, AlmEntityPage.AlmEntity> live = new HashMap<>();
        for (Map.Entry<String, List<ManifestLine.Settled>> e : byCollection.entrySet()) {
            List<String> ids = e.getValue().stream()
                    .filter(s -> !tombstones.contains(e.getKey() + "/" + s.id()))
                    .map(ManifestLine.Settled::id).toList();
            for (AlmEntityPage.AlmEntity row : readByIds(project, e.getKey(), ids)) {
                row.id().ifPresent(id -> live.put(e.getKey() + "/" + id, row));
            }
        }

        List<CleanupPreview.Item> items = new ArrayList<>();
        for (ManifestLine.Settled s : settled) {
            String ref = s.collection() + "/" + s.id();
            if (!byCollection.containsKey(s.collection()) || !byCollection.get(s.collection()).contains(s)) {
                continue;
            }
            AlmEntityPage.AlmEntity row = live.get(ref);
            if (row != null) {
                Optional<String> why = notOurs(s.collection(), row, runPrefix, runIds);
                if (why.isPresent()) {
                    refused.add(ref + ": " + why.get());
                    continue;
                }
            }
            items.add(new CleanupPreview.Item(s.collection(), s.id(), s.key(), row != null));
        }
        Map<GenEntity, Map<String, String>> ours = new LinkedHashMap<>();
        for (CleanupPreview.Item i : items) {
            AlmEntityPage.AlmEntity row = live.get(i.collection() + "/" + i.id());
            if (row != null) {
                ours.computeIfAbsent(GenEntity.ofCollection(i.collection()).orElseThrow(), k -> new LinkedHashMap<>())
                        .put(i.id(), row.first("parent-id").orElse(""));
            }
        }
        items = withoutHeldOpen(project, items, ours, refused, runIds.getOrDefault(GenEntity.RUN, Set.of()));
        return new CleanupPreview(project, runId, DeletionTicket.Source.MANIFEST, items, refused);
    }

    /**
     * What the run-scoped sweep would delete — for a run whose manifest is gone.
     *
     * @throws GeneratorRefusedException PLAN_INVALID for a missing or malformed run id: there is no
     *                                   all-runs mode
     */
    public CleanupPreview previewSweep(AlmProjectRef project, String runId) {
        gate.requirePlannable(project);
        requireRunId(runId);
        String runPrefix = runPrefix(runId);
        List<String> refused = new ArrayList<>();

        Map<GenEntity, List<AlmEntityPage.AlmEntity>> named = new LinkedHashMap<>();
        for (GenEntity e : SWEEP_DELETE_ORDER) {
            List<AlmEntityPage.AlmEntity> ours = new ArrayList<>();
            for (AlmEntityPage.AlmEntity row : entities.pageAll(project, e.collection(),
                    AlmQuery.none().filterPrefix("name", runPrefix).fields(namedFields(e)),
                    MAX_ROWS)) {
                String id = row.id().orElse("");
                // ALM matches names case-insensitively, and '*' is the only wildcard we rely on: a
                // row that came back without the exact prefix is reported, never deleted.
                if (id.isBlank() || !row.first("name").orElse("").startsWith(runPrefix)) {
                    refused.add(e.collection() + "/" + (id.isBlank() ? "?" : id)
                            + ": matched the sweep but its name lacks the run prefix");
                    continue;
                }
                ours.add(row);
            }
            named.put(e, ours);
        }

        Map<GenEntity, Set<String>> runIds = new HashMap<>();
        named.forEach((e, rows) -> runIds.put(e, idsOf(rows)));

        // Nameless link rows, by foreign key into swept owners only — never {name[..]} on a
        // collection without a name, which ALM answers with a 404 (probes 28/38).
        // ⚠️ One query PER owner, not an OR list: {requirement-id[a OR b]} on coverage is HTTP 500
        // "Failed to set params in the parametrized query" (S4 live check, 2026-11-30; test-id the
        // same), while a single value is verified (probe log §1469). An OR list on id works, which
        // is why the replay's id reads can batch and this cannot.
        List<CleanupPreview.Item> items = new ArrayList<>();
        // Each nameless row's owner end, so the held-open walk sees them like the replay does (PARTS_OF).
        Map<GenEntity, Map<String, String>> linkOwners = new LinkedHashMap<>();
        for (GenEntity link : SWEEP_LINK_ORDER) {
            LinkEnds ends = LINK_ENDS.get(link);
            Set<String> linkSeen = new LinkedHashSet<>();
            for (String ownerId : runIds.getOrDefault(ends.owner(), Set.of())) {
                for (AlmEntityPage.AlmEntity row : entities.pageAll(project, link.collection(),
                        AlmQuery.none().filter(ends.ownerField(), ownerId).fields(ends.readFields()), MAX_ROWS)) {
                    String id = row.id().orElse("");
                    if (id.isBlank() || !linkSeen.add(id)) {
                        continue;
                    }
                    Optional<String> why = notOurs(link.collection(), row, runPrefix, runIds);
                    if (why.isPresent()) {
                        refused.add(link.collection() + "/" + id + ": " + why.get());
                        continue;
                    }
                    items.add(new CleanupPreview.Item(link.collection(), id, ends.label(), true));
                    linkOwners.computeIfAbsent(link, k -> new LinkedHashMap<>())
                            .put(id, row.first(ends.ownerField()).orElse(""));
                }
            }
        }

        // Reverse DAG: tests, test folders, requirements, then the release branch — each tree
        // deepest first, so every child goes before its container.
        for (GenEntity e : SWEEP_DELETE_ORDER) {
            for (AlmEntityPage.AlmEntity row : deepestFirst(named.get(e))) {
                items.add(new CleanupPreview.Item(e.collection(), row.id().orElseThrow(),
                        row.first("name").orElse(""), true));
            }
        }
        Map<GenEntity, Map<String, String>> ours = new LinkedHashMap<>();
        named.forEach((e, rows) -> rows.forEach(r -> ours.computeIfAbsent(e, k -> new LinkedHashMap<>())
                .put(r.id().orElseThrow(), r.first("parent-id").orElse(""))));
        linkOwners.forEach((e, rows) -> ours.computeIfAbsent(e, k -> new LinkedHashMap<>()).putAll(rows));
        // A sweep has no manifest, so it cannot tell this run's runs from anyone's: they go with their
        // instance unchecked - the same known gap as the cascades in the class comment.
        items = withoutHeldOpen(project, items, ours, refused, null);
        return new CleanupPreview(project, runId, DeletionTicket.Source.SWEEP, items, refused);
    }

    // ==========================================================================================
    // Execution
    // ==========================================================================================

    /**
     * Deletes the rows of a preview, in its order, stopping at the first row that is still present
     * after its delete (or whose presence cannot be told). Rows already absent cost no request.
     *
     * <p>For a replay, every row's fate is appended to the run's manifest as a tombstone; a sweep
     * does the same when the manifest happens to exist.
     *
     * @param current the preview re-taken now — the one whose digest the permit was minted for
     * @throws GeneratorRefusedException PLAN_CHANGED when the permit was minted for another preview
     */
    public CleanupResult execute(WritePermit permit, CleanupPreview current) {
        if (permit == null || current == null
                || !permit.project().equals(current.project())
                || !permit.runId().equals(current.runId())
                || !permit.digest().equals(current.digest())) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_CHANGED,
                    "the permit was not issued for this cleanup preview — preview it again");
        }
        Optional<Manifest> manifest = openForTombstones(current);
        try {
            int deleted = 0;
            int absent = 0;
            for (CleanupPreview.Item item : current.items()) {
                if (!item.present()) {
                    absent++;
                    tombstone(manifest, item, "ALREADY_ABSENT");
                    continue;
                }
                GeneratorWriter.DeleteOutcome outcome = writer.delete(permit,
                        new DeletionTicket(item.collection(), item.id(), current.source()));
                switch (outcome.state()) {
                    case DELETED -> {
                        deleted++;
                        tombstone(manifest, item, "DELETED");
                    }
                    case ALREADY_ABSENT -> {
                        absent++;
                        tombstone(manifest, item, "ALREADY_ABSENT");
                    }
                    case FAILED -> {
                        return new CleanupResult(current.runId(), current.items().size(), deleted, absent,
                                Optional.of(item.collection() + "/" + item.id() + " (" + item.label()
                                        + "): " + outcome.detail()),
                                current.refused());
                    }
                }
            }
            return new CleanupResult(current.runId(), current.items().size(), deleted, absent,
                    Optional.empty(), current.refused());
        } finally {
            manifest.ifPresent(Manifest::close);
        }
    }

    // ==========================================================================================

    private Optional<Manifest> openForTombstones(CleanupPreview preview) {
        if (preview.source() == DeletionTicket.Source.MANIFEST) {
            return Optional.of(store.openFor(preview.project(), preview.runId()));
        }
        try {
            return Optional.of(store.openFor(preview.project(), preview.runId()));
        } catch (GeneratorRefusedException e) {
            // A sweep runs precisely when the manifest is gone; one made in another project is not
            // this run's log either.
            return Optional.empty();
        }
    }

    private void tombstone(Optional<Manifest> manifest, CleanupPreview.Item item, String result) {
        manifest.ifPresent(m -> m.append(new ManifestLine.Deleted(item.collection(), item.id(), result,
                clock.instant())));
    }

    /**
     * Why a live row is not this run's to delete, or empty when it is.
     */
    private static Optional<String> notOurs(String collection, AlmEntityPage.AlmEntity row, String runPrefix,
                                            Map<GenEntity, Set<String>> runIds) {
        GenEntity entity = GenEntity.ofCollection(collection).orElseThrow();
        if (entity.named()) {
            return row.first("name").orElse("").startsWith(runPrefix)
                    ? Optional.empty()
                    : Optional.of("its name lacks the run prefix");
        }
        LinkEnds ends = LINK_ENDS.get(entity);
        if (ends == null) {
            return Optional.of("it is a link the cleanup does not know the endpoints of");
        }
        String owner = row.first(ends.ownerField()).orElse("");
        String target = row.first(ends.targetField()).orElse("");
        GenEntity targetEntity = ends.targetOf(row);
        if (targetEntity == null) {
            return Optional.of("its far end is of a type the generator does not create");
        }
        return runIds.getOrDefault(ends.owner(), Set.of()).contains(owner)
                && runIds.getOrDefault(targetEntity, Set.of()).contains(target)
                ? Optional.empty()
                : Optional.of("it links a record this run did not create");
    }

    private List<AlmEntityPage.AlmEntity> readByIds(AlmProjectRef project, String collection, List<String> ids) {
        GenEntity entity = GenEntity.ofCollection(collection).orElseThrow();
        LinkEnds ends = LINK_ENDS.get(entity);
        String[] fields = entity.named() || ends == null
                ? namedFields(entity)
                : ends.readFields();
        List<AlmEntityPage.AlmEntity> out = new ArrayList<>();
        for (List<String> chunk : chunks(ids)) {
            out.addAll(entities.pageAll(project, collection,
                    AlmQuery.none().filterAnyOf("id", chunk).fields(fields), MAX_ROWS));
        }
        return out;
    }

    /**
     * Drops every container that holds a record this run did not create — and, since a kept row
     * keeps its parent too, every ancestor of one — reporting each as refused.
     *
     * <p>⚠️ Whether deleting a container takes its children with it is UNVERIFIED (probe 8 saw an OTA
     * folder delete <em>orphan</em> tests; REST may differ). Either answer is bad for a child that is
     * not ours: deleted with the parent, or orphaned under nothing. So a folder somebody filed a real
     * test in, a requirement somebody hung a real child under, or a release somebody added a cycle
     * to, is left in place with that child ({@link #CHILDREN_OF}).
     *
     * @param ours per entity, our live row ids → their parent-id
     */
    private List<CleanupPreview.Item> withoutHeldOpen(AlmProjectRef project, List<CleanupPreview.Item> items,
                                                      Map<GenEntity, Map<String, String>> ours,
                                                      List<String> refused, Set<String> ourRuns) {
        Set<String> kept = new LinkedHashSet<>();
        for (Map.Entry<GenEntity, List<GenEntity>> c : CHILDREN_OF.entrySet()) {
            Set<String> containers = ours.getOrDefault(c.getKey(), Map.of()).keySet();
            if (containers.isEmpty()) {
                continue;
            }
            for (GenEntity child : c.getValue()) {
                kept.addAll(parentsOfForeignChildren(project, child, containers,
                        ours.getOrDefault(child, Map.of()).keySet(), c.getKey()));
            }
        }
        kept.addAll(holdersOfForeignInstances(project, items, ours));
        if (ourRuns != null) {
            kept.addAll(holdersOfForeignRuns(project, ours, ourRuns));
        }
        // A kept row keeps its parent, up the tree, within the run's own rows.
        boolean grew = true;
        while (grew) {
            grew = false;
            for (String ref : List.copyOf(kept)) {
                GenEntity entity = GenEntity.ofCollection(ref.substring(0, ref.indexOf('/'))).orElseThrow();
                String id = ref.substring(ref.indexOf('/') + 1);
                GenEntity parentEntity = PARENT_OF.get(entity);
                if (parentEntity == null) {
                    continue;
                }
                String parent = ours.getOrDefault(entity, Map.of()).get(id);
                if (parent != null && ours.getOrDefault(parentEntity, Map.of()).containsKey(parent)
                        && kept.add(parentEntity.collection() + "/" + parent)) {
                    grew = true;
                }
            }
        }
        grew = !kept.isEmpty();
        while (grew) {
            grew = false;
            for (Map.Entry<GenEntity, List<GenEntity>> owner : PARTS_OF.entrySet()) {
                for (GenEntity part : owner.getValue()) {
                    for (Map.Entry<String, String> row : ours.getOrDefault(part, Map.of()).entrySet()) {
                        if (kept.contains(owner.getKey().collection() + "/" + row.getValue())
                                && kept.add(part.collection() + "/" + row.getKey())) {
                            grew = true;
                        }
                    }
                }
            }
        }
        if (kept.isEmpty()) {
            return items;
        }
        List<CleanupPreview.Item> out = new ArrayList<>();
        for (CleanupPreview.Item i : items) {
            if (kept.contains(i.collection() + "/" + i.id())) {
                refused.add(i.collection() + "/" + i.id()
                        + ": it holds records this run did not create, so it is left in place");
            } else {
                out.add(i);
            }
        }
        return out;
    }

    /**
     * P4b: test instances hang off a set by {@code cycle-id} and off a test by {@code test-id}, not by
     * {@code parent-id}, so {@link #CHILDREN_OF} cannot see them. A generated set somebody added a real test to,
     * or a generated test somebody placed in their own set, holds an instance (and its runs) this run did not
     * create; deleting the container would delete or orphan it.
     *
     * <p>⚠️ Read with an OR filter over our containers' ids, NOT a group-by: ALM answers a group-by on an
     * id-valued field ({@code cycle-id}, {@code test-id}, {@code parent-id}) with HTTP 500 on test-instances,
     * test-sets and requirements, while {@code status}/{@code subtype-id} group fine (live, 2026-12-02 - the
     * first version of this method did exactly that and broke every cleanup preview).
     */
    static final Map<GenEntity, String> INSTANCE_HOLDERS = Map.of(GenEntity.TEST_SET, "cycle-id", GenEntity.TEST, "test-id");

    private Set<String> holdersOfForeignInstances(AlmProjectRef project, List<CleanupPreview.Item> items,
                                                  Map<GenEntity, Map<String, String>> ours) {
        Set<String> ourInstances = new HashSet<>();
        for (CleanupPreview.Item i : items) {
            if (i.collection().equals(GenEntity.TEST_INSTANCE.collection())) {
                ourInstances.add(i.id());
            }
        }
        Set<String> out = new LinkedHashSet<>();
        for (Map.Entry<GenEntity, String> h : INSTANCE_HOLDERS.entrySet()) {
            Set<String> mine = ours.getOrDefault(h.getKey(), Map.of()).keySet();
            if (mine.isEmpty()) {
                continue;
            }
            out.addAll(holdersOfForeign(project, GenEntity.TEST_INSTANCE, h.getValue(), mine, ourInstances,
                    h.getKey()));
        }
        return out;
    }

    /**
     * S2: a generated instance somebody ran by hand holds a run this run did not start, and deleting the
     * instance - or its set or test, which cascade to it (probe 51) - would delete that run. So the instance is
     * kept, and with it the set and test it joins (an instance has no {@code parent-id} for the tree walk).
     */
    private Set<String> holdersOfForeignRuns(AlmProjectRef project, Map<GenEntity, Map<String, String>> ours,
                                             Set<String> ourRuns) {
        Set<String> instances = ours.getOrDefault(GenEntity.TEST_INSTANCE, Map.of()).keySet();
        if (instances.isEmpty()) {
            return Set.of();
        }
        Set<String> held = holdersOfForeign(project, GenEntity.RUN, "testcycl-id", instances, ourRuns,
                GenEntity.TEST_INSTANCE);
        Set<String> out = new LinkedHashSet<>(held);
        List<String> heldIds = held.stream().map(r -> r.substring(r.indexOf('/') + 1)).toList();
        for (List<String> chunk : chunks(heldIds)) {
            for (AlmEntityPage.AlmEntity row : entities.pageAll(project, GenEntity.TEST_INSTANCE.collection(),
                    AlmQuery.none().filterAnyOf("id", chunk).fields("id", "cycle-id", "test-id"), MAX_ROWS)) {
                row.first("cycle-id").filter(ours.getOrDefault(GenEntity.TEST_SET, Map.of())::containsKey)
                        .ifPresent(s -> out.add(GenEntity.TEST_SET.collection() + "/" + s));
                row.first("test-id").filter(ours.getOrDefault(GenEntity.TEST, Map.of())::containsKey)
                        .ifPresent(t -> out.add(GenEntity.TEST.collection() + "/" + t));
            }
        }
        return out;
    }

    /** {@code container/id} for every container in {@code parentIds} with a child not in {@code ourChildIds}. */
    private Set<String> parentsOfForeignChildren(AlmProjectRef project, GenEntity child, Set<String> parentIds,
                                                 Set<String> ourChildIds, GenEntity container) {
        return holdersOfForeign(project, child, "parent-id", parentIds, ourChildIds, container);
    }

    /** {@code container/id} for every id in {@code holderIds} that {@code field} of a foreign {@code child} names. */
    private Set<String> holdersOfForeign(AlmProjectRef project, GenEntity child, String field, Set<String> holderIds,
                                        Set<String> ourChildIds, GenEntity container) {
        Set<String> out = new LinkedHashSet<>();
        for (List<String> chunk : chunks(List.copyOf(holderIds))) {
            for (AlmEntityPage.AlmEntity row : entities.pageAll(project, child.collection(),
                    AlmQuery.none().filterAnyOf(field, chunk).fields("id", field), MAX_ROWS)) {
                String id = row.id().orElse("");
                if (!ourChildIds.contains(id)) {
                    row.first(field).ifPresent(p -> out.add(container.collection() + "/" + p));
                }
            }
        }
        return out;
    }

    /** Rows whose parent is another listed row come before that parent; ties by descending id. */
    static List<AlmEntityPage.AlmEntity> deepestFirst(List<AlmEntityPage.AlmEntity> rows) {
        Map<String, String> parentOf = new HashMap<>();
        for (AlmEntityPage.AlmEntity r : rows) {
            parentOf.put(r.id().orElseThrow(), r.first("parent-id").orElse(""));
        }
        Map<String, Integer> depth = new HashMap<>();
        for (String id : parentOf.keySet()) {
            int d = 0;
            String p = parentOf.get(id);
            Set<String> path = new LinkedHashSet<>(List.of(id));
            while (parentOf.containsKey(p) && path.add(p)) {
                d++;
                p = parentOf.get(p);
            }
            depth.put(id, d);
        }
        List<AlmEntityPage.AlmEntity> out = new ArrayList<>(rows);
        out.sort(Comparator.<AlmEntityPage.AlmEntity>comparingInt(r -> depth.get(r.id().orElseThrow()))
                .reversed()
                .thenComparing(r -> numeric(r.id().orElseThrow()), Comparator.reverseOrder()));
        return out;
    }

    private static long numeric(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            return Long.MIN_VALUE;
        }
    }

    private static Set<String> idsOf(List<AlmEntityPage.AlmEntity> rows) {
        Set<String> out = new LinkedHashSet<>();
        rows.forEach(r -> r.id().ifPresent(out::add));
        return out;
    }

    private static List<List<String>> chunks(List<String> ids) {
        List<List<String>> out = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += CHUNK) {
            out.add(ids.subList(i, Math.min(ids.size(), i + CHUNK)));
        }
        return out;
    }

    /** {@code <prefix>-<runId>-}: the trailing hyphen keeps run {@code abc123} from matching {@code abc1234}. */
    private String runPrefix(String runId) {
        return ProvenanceNames.runPrefix(gate.properties().getPrefix(), runId) + "-";
    }

    private static void requireRunId(String runId) {
        if (runId == null || !RUN_ID.matcher(runId).matches()) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_INVALID,
                    "a cleanup needs one run id (six lower-case hex characters); there is no all-runs mode");
        }
    }
}
