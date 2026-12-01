package ai.surgeone.altalm.bff.generator.plan;

import ai.surgeone.altalm.bff.alm.metadata.AlmEntityType;
import ai.surgeone.altalm.bff.api.TabDto;
import ai.surgeone.altalm.bff.generator.GenEntity;
import ai.surgeone.altalm.bff.generator.ProjectContext;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.SequencedMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Turns a plan, a seed and a project context into the exact rows a run would create.
 *
 * <p><strong>Pure</strong>: no clock, no I/O, no JDK randomness — the same inputs give a
 * byte-identical {@link ResolvedRun} on every machine, which is what makes a digest worth approving
 * and a golden file worth reviewing. Every stochastic choice comes from a {@link SplitMix64} stream
 * forked by label ({@code "REQ"}, {@code "COV"}, {@code "TRC"}, {@code "REL"}, {@code "MS"}), so a
 * draw added to one entity does not reshuffle another's — an S2 plan resolves to the same rows it did
 * before S6 existed.
 *
 * <p><strong>What it plans</strong> (build plan S2 + S6), in this node order, which is topological:
 * <ol>
 *   <li>test-folders under the test-folder root; release-folders under the release-folder root; the
 *       top requirement of each tree under the requirement root (level 0);</li>
 *   <li>tests in their folder; releases in their folder (level 1);</li>
 *   <li>the deeper levels of each requirement tree, breadth first (level = depth − 1);</li>
 *   <li>per release, its cycles then its milestones (level 2);</li>
 *   <li>requirement-coverage, then req-traces (one level past everything they join).</li>
 * </ol>
 * Each body is the probe-verified minimal field set (spec §4) and nothing more.
 *
 * <p>Invariants that hold <em>by construction</em>, each pinned by {@code PlanInvariantsTest}:
 * <ul>
 *   <li>no {@code parent-id} is ever {@code -1}: parents are either a {@link FieldValue.Root}, which
 *       the context resolved to a real row id, or a {@link FieldValue.Ref} to a planned row
 *       (probe 27: {@code -1} is the sentinel above the root, and a child posted against it 500s);</li>
 *   <li>no test is placed under the test-folder root (probe 38), and no release under the
 *       release-folder root (UNVERIFIED — probe 43 created one only inside a folder);</li>
 *   <li>only the <em>deepest</em> requirements are covered, and their {@code type-id} is drawn only
 *       from subtypes with {@code has-direct-coverage=Y}; internal ones take the container subtype;</li>
 *   <li>a subtype named {@code Folder} is never placed under a non-Folder parent — ALM's one nesting
 *       rule (probe 43b, matched by the name its message uses);</li>
 *   <li>every cycle and milestone window lies strictly inside its release's (probe 43: ALM refuses one
 *       outside with a 500 that commits nothing);</li>
 *   <li>trace edges go only from a lower requirement key to a higher one: no self-trace, no reverse
 *       pair, so the trace graph is acyclic. ⚠️ ALM enforces none of this — probe 43 stored a
 *       self-trace and a reverse pair with 201s — so this is the only guard there is;</li>
 *   <li>link pairs are sets: ALM answers a duplicate with a 500 that commits nothing, and
 *       verification would then "find" the pre-existing row and overclaim (probes 38, 39, 43);</li>
 *   <li>nodes are in topological order: every {@code dependsOn} key appears earlier.</li>
 * </ul>
 *
 * <p>Problems with the plan's own options (a test subtype the project does not list) go into
 * {@link ResolvedRun#problems()}, never an exception — the preview shows them alongside everything
 * else that is wrong.
 */
public final class PlanResolver {

    /** A covered requirement is linked to between one and this many distinct tests. */
    public static final int MAX_TESTS_PER_COVERED_REQUIREMENT = 3;

    /** A tracing requirement traces to between one and this many later requirements. */
    public static final int MAX_TRACES_PER_REQUIREMENT = 2;

    /** Node-key tags for link rows, which have no provenance code of their own. */
    static final String COVERAGE_TAG = "COV";
    static final String TRACE_TAG = "TRC";

    /** The subtype name ALM's one nesting rule is phrased in (probe 43b). */
    static final String FOLDER_TYPE_NAME = "Folder";

    private final String prefix;

    /** @param prefix the provenance marker, {@code alt-alm.generator.prefix} */
    public PlanResolver(String prefix) {
        this.prefix = Objects.requireNonNull(prefix, "prefix");
    }

    /**
     * @param runId the run marker, from {@code ProvenanceNames.newRunId} (or {@code 000000} in tests)
     * @param seed  the seed; must equal the plan's when the plan carries one
     * @throws IllegalArgumentException on inputs that are a caller's bug rather than an operator's
     *                                  choice — a seed that contradicts the plan, a context with no
     *                                  coverage shape, a release branch with no date anchor. Operator
     *                                  mistakes are {@code GeneratorGate.checkPlan}'s
     */
    public ResolvedRun resolve(GenerationPlan plan, ProjectContext context, String runId, long seed) {
        if (plan.seed() != null && plan.seed() != seed) {
            throw new IllegalArgumentException("the seed passed differs from the plan's own seed");
        }
        GenerationPlan.Counts counts = plan.counts();
        SplitMix64 rng = new SplitMix64(seed);
        List<GenNode> nodes = new ArrayList<>();
        List<RowProblem> problems = new ArrayList<>();
        List<String> unverified = new ArrayList<>(context.unverified());
        int depth = Math.max(1, counts.requirementDepth());

        // ---- level 0: test-folders, directly under the discovered root -------------------------
        List<String> folderKeys = new ArrayList<>();
        for (int i = 1; i <= Math.max(0, counts.testFolders()); i++) {
            String key = key(GenEntity.TEST_FOLDER.code(), i);
            folderKeys.add(key);
            nodes.add(named(key, GenEntity.TEST_FOLDER, 0, runId, i,
                    FieldValue.root(GenEntity.TEST_FOLDER.collection()), List.of(), new LinkedHashMap<>()));
        }

        // ---- level 0: release-folders, directly under the discovered root -----------------------
        List<String> releaseFolderKeys = new ArrayList<>();
        for (int i = 1; i <= Math.max(0, counts.releaseFolders()); i++) {
            String key = key(GenEntity.RELEASE_FOLDER.code(), i);
            releaseFolderKeys.add(key);
            nodes.add(named(key, GenEntity.RELEASE_FOLDER, 0, runId, i,
                    FieldValue.root(GenEntity.RELEASE_FOLDER.collection()), List.of(), new LinkedHashMap<>()));
        }

        // ---- level 0: the top of each requirement tree, under the requirement root ---------------
        // Root id 0 on the sandbox IS a row and accepts children; the -1 above it is not (probe 27).
        RequirementTypes types = requirementTypes(plan, context, depth, problems, unverified);
        SplitMix64 reqRng = rng.stream(GenEntity.REQUIREMENT.code());
        List<String> requirementKeys = new ArrayList<>();
        List<String> leafKeys = new ArrayList<>();
        int reqOrdinal = 0;
        List<String> currentLevel = new ArrayList<>();
        for (int i = 1; i <= Math.max(0, counts.requirements()); i++) {
            String key = key(GenEntity.REQUIREMENT.code(), ++reqOrdinal);
            boolean leaf = depth == 1;
            String typeId = leaf ? types.pickLeaf(reqRng, true) : types.container().id();
            nodes.add(named(key, GenEntity.REQUIREMENT, 0, runId, reqOrdinal,
                    FieldValue.root(GenEntity.REQUIREMENT.collection()), List.of(),
                    single("type-id", FieldValue.literal(typeId))));
            requirementKeys.add(key);
            currentLevel.add(key);
            if (leaf) {
                leafKeys.add(key);
            }
        }

        // ---- level 1: tests, always inside a planned folder, never the root (probe 38) -----------
        String subtype = plan.options().testSubtypeId();
        List<String> testKeys = new ArrayList<>();
        int testOrdinal = 0;
        for (String folderKey : folderKeys) {
            for (int t = 0; t < Math.max(0, counts.testsPerFolder()); t++) {
                testOrdinal++;
                String key = key(GenEntity.TEST.code(), testOrdinal);
                testKeys.add(key);
                nodes.add(named(key, GenEntity.TEST, 1, runId, testOrdinal, FieldValue.ref(folderKey),
                        List.of(folderKey), single("subtype-id", FieldValue.literal(subtype))));
            }
        }
        if (!testKeys.isEmpty()) {
            checkSubtype(subtype, context.testTypes(), problems, unverified);
        }

        // ---- level 1: releases, always inside a planned folder ------------------------------------
        LocalDate anchor = plan.options().dateAnchor();
        List<String> releaseKeys = new ArrayList<>();
        Map<String, DateWindows.Window> releaseWindows = new LinkedHashMap<>();
        if (!releaseFolderKeys.isEmpty() && counts.releasesPerFolder() > 0) {
            if (anchor == null) {
                throw new IllegalArgumentException("a plan with releases needs its date anchor stamped; "
                        + "the preview stamps it");
            }
            SplitMix64 relRng = rng.stream(GenEntity.RELEASE.code());
            int relOrdinal = 0;
            for (String folderKey : releaseFolderKeys) {
                for (int r = 0; r < counts.releasesPerFolder(); r++) {
                    String key = key(GenEntity.RELEASE.code(), ++relOrdinal);
                    DateWindows.Window w = DateWindows.release(relRng, anchor);
                    releaseKeys.add(key);
                    releaseWindows.put(key, w);
                    nodes.add(named(key, GenEntity.RELEASE, 1, runId, relOrdinal, FieldValue.ref(folderKey),
                            List.of(folderKey), dates(w)));
                }
            }
        }

        // ---- the deeper levels of each requirement tree, breadth first ---------------------------
        for (int level = 2; level <= depth; level++) {
            boolean leaf = level == depth;
            List<String> next = new ArrayList<>();
            for (String parentKey : currentLevel) {
                for (int c = 0; c < counts.requirementFanout(); c++) {
                    String key = key(GenEntity.REQUIREMENT.code(), ++reqOrdinal);
                    // A Folder-named leaf type may sit only under a Folder-named container (probe 43b).
                    String typeId = leaf ? types.pickLeaf(reqRng, types.containerIsFolder()) : types.container().id();
                    nodes.add(named(key, GenEntity.REQUIREMENT, level - 1, runId, reqOrdinal,
                            FieldValue.ref(parentKey), List.of(parentKey),
                            single("type-id", FieldValue.literal(typeId))));
                    requirementKeys.add(key);
                    next.add(key);
                    if (leaf) {
                        leafKeys.add(key);
                    }
                }
            }
            currentLevel = next;
        }

        // ---- level 2: per release, its cycles (consecutive) then its milestones ------------------
        SplitMix64 msRng = rng.stream(GenEntity.MILESTONE.code());
        int cycOrdinal = 0;
        int msOrdinal = 0;
        for (String relKey : releaseKeys) {
            DateWindows.Window window = releaseWindows.get(relKey);
            for (DateWindows.Window w : DateWindows.consecutive(window, Math.max(0, counts.cyclesPerRelease()))) {
                String key = key(GenEntity.RELEASE_CYCLE.code(), ++cycOrdinal);
                nodes.add(named(key, GenEntity.RELEASE_CYCLE, 2, runId, cycOrdinal, FieldValue.ref(relKey),
                        List.of(relKey), dates(w)));
            }
            for (int m = 0; m < Math.max(0, counts.milestonesPerRelease()); m++) {
                String key = key(GenEntity.MILESTONE.code(), ++msOrdinal);
                nodes.add(named(key, GenEntity.MILESTONE, 2, runId, msOrdinal, FieldValue.ref(relKey),
                        List.of(relKey), dates(DateWindows.strictlyInside(msRng, window))));
            }
        }

        int requirementTop = depth - 1;
        // ---- requirement-coverage: leaves only, a deduplicated set of pairs ----------------------
        double density = plan.density().coveragePerRequirement();
        if (!leafKeys.isEmpty() && !testKeys.isEmpty() && density > 0) {
            TabDto.Link shape = context.linkShapes().get(GenEntity.REQ_COVERAGE.collection());
            if (shape == null) {
                throw new IllegalArgumentException("the context carries no requirement-coverage link shape");
            }
            SplitMix64 covRng = rng.stream(COVERAGE_TAG);
            Set<List<String>> pairs = new LinkedHashSet<>();
            for (String req : leafKeys) {
                if (!covRng.chance(density)) {
                    continue;
                }
                int k = 1 + covRng.nextInt(Math.min(MAX_TESTS_PER_COVERED_REQUIREMENT, testKeys.size()));
                // Distinct by construction (a set of indices), then in test order so the golden file
                // reads top to bottom.
                TreeSet<Integer> picked = new TreeSet<>();
                while (picked.size() < k) {
                    picked.add(covRng.nextInt(testKeys.size()));
                }
                for (int idx : picked) {
                    pairs.add(List.of(req, testKeys.get(idx)));
                }
            }
            int n = 0;
            int level = Math.max(requirementTop, 1) + 1;
            for (List<String> pair : pairs) {
                nodes.add(link(key(COVERAGE_TAG, ++n), GenEntity.REQ_COVERAGE, level, shape, pair.get(0), pair.get(1)));
            }
        }

        // ---- req-traces: lower key -> higher key only, so acyclic, no self, no reverse pair -------
        double traceDensity = plan.density().tracesPerRequirement();
        if (requirementKeys.size() >= 2 && traceDensity > 0) {
            TabDto.Link shape = context.linkShapes().get(GenEntity.REQ_TRACE.collection());
            if (shape == null) {
                problems.add(new RowProblem(RowProblem.PLAN, "density.tracesPerRequirement", "no-trace-shape",
                        "this project's relation metadata offers no single requirement-to-requirement "
                                + "traceability shape, so no trace can be planned"));
            } else {
                SplitMix64 trcRng = rng.stream(TRACE_TAG);
                Set<List<String>> edges = new LinkedHashSet<>();
                for (int i = 0; i < requirementKeys.size(); i++) {
                    if (!trcRng.chance(traceDensity)) {
                        continue;
                    }
                    int later = requirementKeys.size() - 1 - i;
                    if (later == 0) {
                        continue;
                    }
                    int k = 1 + trcRng.nextInt(Math.min(MAX_TRACES_PER_REQUIREMENT, later));
                    TreeSet<Integer> picked = new TreeSet<>();
                    while (picked.size() < k) {
                        picked.add(i + 1 + trcRng.nextInt(later));
                    }
                    for (int idx : picked) {
                        edges.add(List.of(requirementKeys.get(i), requirementKeys.get(idx)));
                    }
                }
                int n = 0;
                for (List<String> edge : edges) {
                    nodes.add(link(key(TRACE_TAG, ++n), GenEntity.REQ_TRACE, requirementTop + 1, shape,
                            edge.get(0), edge.get(1)));
                }
            }
        }

        SortedCounts sorted = new SortedCounts();
        nodes.forEach(node -> sorted.add(node.entity()));

        String digest = CanonicalJson.digest(nodes, context.fingerprint(), plan.options().dateAnchor());
        return new ResolvedRun(runId, seed, plan.options().dateAnchor(), digest, nodes,
                sorted.counts, unverified, problems);
    }

    /**
     * The plan's test subtype against the project's list. An unknown one is a problem the operator
     * sees, not an exception; an empty list (no subtypes served) cannot judge, so it is recorded as
     * unverified and the value is sent as probe 4 sent it.
     */
    private static void checkSubtype(String subtype, List<AlmEntityType> testTypes,
                                     List<RowProblem> problems, List<String> unverified) {
        if (testTypes.isEmpty()) {
            unverified.add("test subtype-id '" + subtype + "' is not checked: the project served no "
                    + "test subtypes to check it against");
            return;
        }
        if (testTypes.stream().noneMatch(t -> t.id().equals(subtype))) {
            problems.add(new RowProblem(RowProblem.PLAN, "options.testSubtypeId", "unknown-subtype",
                    "'" + subtype + "' is not a test subtype of this project; it lists " + shown(testTypes)));
        }
    }

    /**
     * The requirement subtypes a run uses: the container for internal nodes, the coverable ones for
     * leaves. The container is only consulted when the tree is deeper than one level.
     */
    private static RequirementTypes requirementTypes(GenerationPlan plan, ProjectContext context, int depth,
                                                     List<RowProblem> problems, List<String> unverified) {
        List<AlmEntityType> all = context.requirementTypes();
        List<AlmEntityType> coverable = context.directlyCoverableRequirementTypes();
        if (plan.counts().requirements() > 0 && coverable.isEmpty()) {
            throw new IllegalArgumentException("the context has no directly coverable requirement "
                    + "subtype; ProjectContextLoader refuses such a project");
        }
        String asked = plan.options().containerTypeId();
        AlmEntityType container = null;
        if (asked != null) {
            container = all.stream().filter(t -> t.id().equals(asked)).findFirst().orElse(null);
            if (container == null) {
                problems.add(new RowProblem(RowProblem.PLAN, "options.containerTypeId", "unknown-subtype",
                        "'" + asked + "' is not a requirement subtype of this project; it lists " + shown(all)));
                container = new AlmEntityType(asked, asked, java.util.Optional.empty());
            }
        } else if (depth > 1) {
            container = all.stream().filter(t -> t.hasDirectCoverage().equals(java.util.Optional.of(false)))
                    .findFirst().orElse(null);
            if (container == null && !all.isEmpty()) {
                container = all.getFirst();
                unverified.add("this project has no requirement subtype marked has-direct-coverage=N, so "
                        + "internal requirements use subtype '" + container.id() + "' (probe 43b: every "
                        + "subtype held children on the sandbox)");
            }
        }
        return new RequirementTypes(container, coverable);
    }

    private record RequirementTypes(AlmEntityType container, List<AlmEntityType> coverable) {

        boolean containerIsFolder() {
            return container != null && isFolder(container);
        }

        /**
         * A coverable subtype for a leaf. Under a parent that is not a Folder, a Folder-named subtype
         * is left out of the draw — ALM refuses it there (probe 43b).
         */
        String pickLeaf(SplitMix64 r, boolean folderParentAllowed) {
            List<AlmEntityType> choices = folderParentAllowed
                    ? coverable
                    : coverable.stream().filter(t -> !isFolder(t)).toList();
            if (choices.isEmpty()) {
                throw new IllegalArgumentException("no coverable requirement subtype may be placed here");
            }
            return r.pick(choices).id();
        }
    }

    static boolean isFolder(AlmEntityType t) {
        return FOLDER_TYPE_NAME.equalsIgnoreCase(t.name());
    }

    private static String shown(List<AlmEntityType> types) {
        List<String> ids = types.stream().map(AlmEntityType::id).toList();
        return ids.size() <= 8
                ? String.join(", ", ids)
                : String.join(", ", ids.subList(0, 8)) + ", … (" + ids.size() + " total)";
    }

    /**
     * A named row: {@code name}, {@code parent-id}, then the extra fields <em>in the order given</em>
     * — which is {@code AlmEntityBody}'s order too (name first, ids next, discriminators last, the rest
     * as inserted). Identity is {@code {name, parent-id}}: unique per run, and probe 42 showed ALM
     * matches names case-insensitively, which these upper-case, run-scoped names survive.
     */
    private GenNode named(String key, GenEntity entity, int level, String runId, int ordinal,
                          FieldValue parent, List<String> dependsOn, SequencedMap<String, FieldValue> extra) {
        FieldValue name = FieldValue.literal(ProvenanceNames.name(prefix, runId, entity, ordinal));
        SequencedMap<String, List<FieldValue>> fields = new LinkedHashMap<>();
        fields.put("name", List.of(name));
        fields.put("parent-id", List.of(parent));
        extra.forEach((f, v) -> fields.put(f, List.of(v)));
        SequencedMap<String, FieldValue> identity = new LinkedHashMap<>();
        identity.put("name", name);
        identity.put("parent-id", parent);
        return new GenNode(key, entity, level, fields, identity, dependsOn);
    }

    private static SequencedMap<String, FieldValue> single(String field, FieldValue value) {
        SequencedMap<String, FieldValue> m = new LinkedHashMap<>();
        m.put(field, value);
        return m;
    }

    /** {@code start-date} then {@code end-date}: the order probe 43 sent, and every create committed. */
    private static SequencedMap<String, FieldValue> dates(DateWindows.Window w) {
        SequencedMap<String, FieldValue> m = new LinkedHashMap<>();
        m.put("start-date", FieldValue.literal(DateWindows.wire(w.start())));
        m.put("end-date", FieldValue.literal(DateWindows.wire(w.end())));
        return m;
    }

    /**
     * A link row, built from the metadata-derived shape exactly as {@code LinkService.linkWith}
     * builds one: owner, target, then the fixed clauses (sorted here, since the shape's map is
     * unordered and the canonical form must not depend on hash order).
     */
    private static GenNode link(String key, GenEntity entity, int level, TabDto.Link shape,
                                String ownerKey, String targetKey) {
        SequencedMap<String, List<FieldValue>> fields = new LinkedHashMap<>();
        SequencedMap<String, FieldValue> identity = new LinkedHashMap<>();
        fields.put(shape.ownerField(), List.of(FieldValue.ref(ownerKey)));
        identity.put(shape.ownerField(), FieldValue.ref(ownerKey));
        fields.put(shape.targetField(), List.of(FieldValue.ref(targetKey)));
        identity.put(shape.targetField(), FieldValue.ref(targetKey));
        new TreeMap<>(shape.fixed()).forEach((f, v) -> {
            fields.put(f, List.of(FieldValue.literal(v)));
            identity.put(f, FieldValue.literal(v));
        });
        return new GenNode(key, entity, level, fields, identity, List.of(ownerKey, targetKey));
    }

    private static String key(String tag, int ordinal) {
        // Locale.ROOT: a default locale with non-ASCII digits would otherwise change the keys.
        return tag + "-" + String.format(Locale.ROOT, "%03d", ordinal);
    }

    /** Rows per collection, with every generator collection present even when zero. */
    private static final class SortedCounts {
        final TreeMap<String, Integer> counts = new TreeMap<>();

        SortedCounts() {
            for (GenEntity e : GenEntity.values()) {
                counts.put(e.collection(), 0);
            }
        }

        void add(GenEntity e) {
            counts.merge(e.collection(), 1, Integer::sum);
        }
    }
}
