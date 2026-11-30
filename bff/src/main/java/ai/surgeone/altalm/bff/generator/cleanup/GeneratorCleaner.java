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
 * row must still carry the run's prefix, and a coverage row must join two rows of the same run
 * (data-generator-spec §2.5, transitive provenance). A manifest is a local file; this is what makes a
 * stale or edited one unable to aim a delete at somebody else's record.
 *
 * <p>⚠️ The coverage endpoint fields ({@code requirement-id}, {@code test-id}) are the names api-ref
 * 6.2 and probes 38/39 verified, and that every coverage shape this BFF derives has carried. They are
 * named here rather than derived because a cleanup must work when the metadata it would derive from
 * is the thing that changed.
 */
@Component
public class GeneratorCleaner {

    /** The most rows one cleanup will consider — ten runs' worth at the default per-run limit. */
    static final int MAX_ROWS = 5000;
    /** Ids per {@code filterAnyOf} query: well inside the URL lengths probed (Q48). */
    static final int CHUNK = 100;

    private static final Pattern RUN_ID = Pattern.compile("^[0-9a-f]{6}$");
    private static final String COVERAGE = GenEntity.REQ_COVERAGE.collection();
    private static final String COV_REQUIREMENT = "requirement-id";
    private static final String COV_TEST = "test-id";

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
        // The run's own requirement and test ids: a coverage row is ours only if it joins two of them.
        Set<String> runReqs = new LinkedHashSet<>();
        Set<String> runTests = new LinkedHashSet<>();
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
            if (s.collection().equals(GenEntity.REQUIREMENT.collection())) {
                runReqs.add(s.id());
            } else if (s.collection().equals(GenEntity.TEST.collection())) {
                runTests.add(s.id());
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
                Optional<String> why = notOurs(s.collection(), row, runPrefix, runReqs, runTests);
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
        items = withoutHeldOpen(project, items, ours, refused);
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
        for (GenEntity e : List.of(GenEntity.REQUIREMENT, GenEntity.TEST_FOLDER, GenEntity.TEST)) {
            List<AlmEntityPage.AlmEntity> ours = new ArrayList<>();
            for (AlmEntityPage.AlmEntity row : entities.pageAll(project, e.collection(),
                    AlmQuery.none().filterPrefix("name", runPrefix).fields("id", "name", "parent-id"),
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

        Set<String> reqIds = idsOf(named.get(GenEntity.REQUIREMENT));
        Set<String> testIds = idsOf(named.get(GenEntity.TEST));

        // Nameless children, by foreign key into swept parents only — never {name[..]} on a
        // collection without a name, which ALM answers with a 404 (probes 28/38).
        // ⚠️ One query PER requirement, not an OR list: {requirement-id[a OR b]} on this collection
        // is HTTP 500 "Failed to set params in the parametrized query" (S4 live check, 2026-11-30;
        // test-id the same), while a single value is verified (probe log §1469). An OR list on id
        // works, which is why the replay's id reads can batch and this cannot.
        List<CleanupPreview.Item> items = new ArrayList<>();
        Set<String> coverageSeen = new LinkedHashSet<>();
        for (String reqId : reqIds) {
            for (AlmEntityPage.AlmEntity row : entities.pageAll(project, COVERAGE,
                    AlmQuery.none().filter(COV_REQUIREMENT, reqId)
                            .fields("id", COV_REQUIREMENT, COV_TEST), MAX_ROWS)) {
                String id = row.id().orElse("");
                if (id.isBlank() || !coverageSeen.add(id)) {
                    continue;
                }
                Optional<String> why = notOurs(COVERAGE, row, runPrefix, reqIds, testIds);
                if (why.isPresent()) {
                    refused.add(COVERAGE + "/" + id + ": " + why.get());
                    continue;
                }
                items.add(new CleanupPreview.Item(COVERAGE, id, "coverage", true));
            }
        }

        // Reverse DAG: links, tests, test folders (deepest first), requirements (deepest first).
        for (GenEntity e : List.of(GenEntity.TEST, GenEntity.TEST_FOLDER, GenEntity.REQUIREMENT)) {
            for (AlmEntityPage.AlmEntity row : deepestFirst(named.get(e))) {
                items.add(new CleanupPreview.Item(e.collection(), row.id().orElseThrow(),
                        row.first("name").orElse(""), true));
            }
        }
        Map<GenEntity, Map<String, String>> ours = new LinkedHashMap<>();
        named.forEach((e, rows) -> rows.forEach(r -> ours.computeIfAbsent(e, k -> new LinkedHashMap<>())
                .put(r.id().orElseThrow(), r.first("parent-id").orElse(""))));
        items = withoutHeldOpen(project, items, ours, refused);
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
                                            Set<String> runReqs, Set<String> runTests) {
        GenEntity entity = GenEntity.ofCollection(collection).orElseThrow();
        if (entity.named()) {
            return row.first("name").orElse("").startsWith(runPrefix)
                    ? Optional.empty()
                    : Optional.of("its name lacks the run prefix");
        }
        String req = row.first(COV_REQUIREMENT).orElse("");
        String test = row.first(COV_TEST).orElse("");
        return runReqs.contains(req) && runTests.contains(test)
                ? Optional.empty()
                : Optional.of("it links a record this run did not create");
    }

    private List<AlmEntityPage.AlmEntity> readByIds(AlmProjectRef project, String collection, List<String> ids) {
        GenEntity entity = GenEntity.ofCollection(collection).orElseThrow();
        String[] fields = entity.named()
                ? new String[] {"id", "name", "parent-id"}
                : new String[] {"id", COV_REQUIREMENT, COV_TEST};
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
     * <p>⚠️ Whether deleting a test folder or a requirement takes its children with it is UNVERIFIED
     * (probe 8 saw an OTA folder delete <em>orphan</em> tests; REST may differ). Either answer is bad
     * for a child that is not ours: deleted with the parent, or orphaned under nothing. So a folder
     * somebody filed a real test in, or a requirement somebody hung a real child under, is left in
     * place with that child.
     *
     * @param ours per entity, our live row ids → their parent-id
     */
    private List<CleanupPreview.Item> withoutHeldOpen(AlmProjectRef project, List<CleanupPreview.Item> items,
                                                      Map<GenEntity, Map<String, String>> ours,
                                                      List<String> refused) {
        Map<String, String> folders = ours.getOrDefault(GenEntity.TEST_FOLDER, Map.of());
        Map<String, String> reqs = ours.getOrDefault(GenEntity.REQUIREMENT, Map.of());
        Set<String> kept = new LinkedHashSet<>();
        kept.addAll(parentsOfForeignChildren(project, GenEntity.TEST, folders.keySet(),
                ours.getOrDefault(GenEntity.TEST, Map.of()).keySet(), GenEntity.TEST_FOLDER));
        kept.addAll(parentsOfForeignChildren(project, GenEntity.TEST_FOLDER, folders.keySet(),
                folders.keySet(), GenEntity.TEST_FOLDER));
        kept.addAll(parentsOfForeignChildren(project, GenEntity.REQUIREMENT, reqs.keySet(),
                reqs.keySet(), GenEntity.REQUIREMENT));
        // A kept row keeps its parent, up the tree, within the run's own rows.
        boolean grew = true;
        while (grew) {
            grew = false;
            for (String ref : List.copyOf(kept)) {
                String collection = ref.substring(0, ref.indexOf('/'));
                String id = ref.substring(ref.indexOf('/') + 1);
                Map<String, String> parents = collection.equals(GenEntity.REQUIREMENT.collection()) ? reqs : folders;
                String parent = parents.get(id);
                if (parent != null && parents.containsKey(parent) && kept.add(collection + "/" + parent)) {
                    grew = true;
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

    /** {@code container/id} for every container in {@code parentIds} with a child not in {@code ourChildIds}. */
    private Set<String> parentsOfForeignChildren(AlmProjectRef project, GenEntity child, Set<String> parentIds,
                                                 Set<String> ourChildIds, GenEntity container) {
        Set<String> out = new LinkedHashSet<>();
        for (List<String> chunk : chunks(List.copyOf(parentIds))) {
            for (AlmEntityPage.AlmEntity row : entities.pageAll(project, child.collection(),
                    AlmQuery.none().filterAnyOf("parent-id", chunk).fields("id", "parent-id"), MAX_ROWS)) {
                String id = row.id().orElse("");
                if (!ourChildIds.contains(id)) {
                    row.first("parent-id").ifPresent(p -> out.add(container.collection() + "/" + p));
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
