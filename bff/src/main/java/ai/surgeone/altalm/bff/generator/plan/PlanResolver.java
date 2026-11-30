package ai.surgeone.altalm.bff.generator.plan;

import ai.surgeone.altalm.bff.alm.metadata.AlmEntityType;
import ai.surgeone.altalm.bff.api.TabDto;
import ai.surgeone.altalm.bff.generator.GenEntity;
import ai.surgeone.altalm.bff.generator.ProjectContext;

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
 * forked by label ({@code "REQ"}, {@code "COV"}), so a future draw added to one entity does not
 * reshuffle another's.
 *
 * <p><strong>S2's walking skeleton</strong> (build plan S2): test-folders under the test-folder root,
 * tests under those folders, requirements flat under the requirement root, and requirement-coverage
 * between them. Each body is the probe-verified minimal field set (spec §4) and nothing more —
 * descriptions and field-strategy dispatch arrive with the breadth slices, where each new field is
 * one more thing a golden diff shows on purpose.
 *
 * <p>Invariants that hold <em>by construction</em>, each pinned by {@code PlanInvariantsTest} over
 * 200 seeds:
 * <ul>
 *   <li>no {@code parent-id} is ever {@code -1}: parents are either a {@link FieldValue.Root}, which
 *       the context resolved to a real row id, or a {@link FieldValue.Ref} to a planned folder
 *       (probe 27: {@code -1} is the sentinel above the root, and a child posted against it 500s);</li>
 *   <li>no test is placed under the test-folder root — ALM refuses with "Test can't be created in
 *       the root subject folder" (probe 38) — so tests always go into a planned folder;</li>
 *   <li>a requirement's {@code type-id} is drawn only from subtypes with
 *       {@code has-direct-coverage=Y}, so every coverage row lands on a requirement that accepts one;</li>
 *   <li>coverage pairs are a set: ALM answers a duplicate link with a 500 that commits nothing, and
 *       verification would then "find" the pre-existing row and overclaim (probes 38, 39);</li>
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

    /** Node-key tag for coverage rows, which have no provenance code of their own. */
    static final String COVERAGE_TAG = "COV";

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
     *                                  coverage shape. Operator mistakes are {@code GeneratorGate.checkPlan}'s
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

        // ---- level 0: test-folders, directly under the discovered root -------------------------
        List<String> folderKeys = new ArrayList<>();
        for (int i = 1; i <= Math.max(0, counts.testFolders()); i++) {
            String key = key(GenEntity.TEST_FOLDER.code(), i);
            folderKeys.add(key);
            nodes.add(named(key, GenEntity.TEST_FOLDER, 0, runId, i,
                    FieldValue.root(GenEntity.TEST_FOLDER.collection()), List.of(), Map.of()));
        }

        // ---- level 0: requirements, flat under the requirement root ------------------------------
        // Root id 0 on the sandbox IS a row and accepts children; the -1 above it is not (probe 27).
        List<AlmEntityType> coverable = context.directlyCoverableRequirementTypes();
        SplitMix64 reqRng = rng.stream(GenEntity.REQUIREMENT.code());
        List<String> requirementKeys = new ArrayList<>();
        for (int i = 1; i <= Math.max(0, counts.requirements()); i++) {
            if (coverable.isEmpty()) {
                throw new IllegalArgumentException("the context has no directly coverable requirement "
                        + "subtype; ProjectContextLoader refuses such a project");
            }
            String key = key(GenEntity.REQUIREMENT.code(), i);
            requirementKeys.add(key);
            Map<String, FieldValue> extra = Map.of("type-id",
                    FieldValue.literal(reqRng.pick(coverable).id()));
            nodes.add(named(key, GenEntity.REQUIREMENT, 0, runId, i,
                    FieldValue.root(GenEntity.REQUIREMENT.collection()), List.of(), extra));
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
                        List.of(folderKey), Map.of("subtype-id", FieldValue.literal(subtype))));
            }
        }
        if (!testKeys.isEmpty()) {
            checkSubtype(subtype, context.testTypes(), problems, unverified);
        }

        // ---- level 2: requirement-coverage, a deduplicated set of pairs --------------------------
        double density = plan.density().coveragePerRequirement();
        if (!requirementKeys.isEmpty() && !testKeys.isEmpty() && density > 0) {
            TabDto.Link shape = context.linkShapes().get(GenEntity.REQ_COVERAGE.collection());
            if (shape == null) {
                throw new IllegalArgumentException("the context carries no requirement-coverage link shape");
            }
            SplitMix64 covRng = rng.stream(COVERAGE_TAG);
            Set<List<String>> pairs = new LinkedHashSet<>();
            for (String req : requirementKeys) {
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
            for (List<String> pair : pairs) {
                nodes.add(coverage(key(COVERAGE_TAG, ++n), shape, pair.get(0), pair.get(1)));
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
            List<String> ids = testTypes.stream().map(AlmEntityType::id).toList();
            String shown = ids.size() <= 8
                    ? String.join(", ", ids)
                    : String.join(", ", ids.subList(0, 8)) + ", … (" + ids.size() + " total)";
            problems.add(new RowProblem(RowProblem.PLAN, "options.testSubtypeId", "unknown-subtype",
                    "'" + subtype + "' is not a test subtype of this project; it lists " + shown));
        }
    }

    /**
     * A named row: {@code name}, {@code parent-id}, then any extra fields in the order given —
     * which is {@code AlmEntityBody}'s order too (name first, ids next, discriminators last).
     * Identity is {@code {name, parent-id}}: unique per run, and probe 42 showed ALM matches names
     * case-insensitively, which these upper-case, run-scoped names survive.
     */
    private GenNode named(String key, GenEntity entity, int level, String runId, int ordinal,
                          FieldValue parent, List<String> dependsOn, Map<String, FieldValue> extra) {
        FieldValue name = FieldValue.literal(ProvenanceNames.name(prefix, runId, entity, ordinal));
        SequencedMap<String, List<FieldValue>> fields = new LinkedHashMap<>();
        fields.put("name", List.of(name));
        fields.put("parent-id", List.of(parent));
        new TreeMap<>(extra).forEach((f, v) -> fields.put(f, List.of(v)));
        SequencedMap<String, FieldValue> identity = new LinkedHashMap<>();
        identity.put("name", name);
        identity.put("parent-id", parent);
        return new GenNode(key, entity, level, fields, identity, dependsOn);
    }

    /**
     * A coverage row, built from the metadata-derived shape exactly as {@code LinkService.linkWith}
     * builds one: owner, target, then the fixed clauses (sorted here, since the shape's map is
     * unordered and the canonical form must not depend on hash order).
     */
    private static GenNode coverage(String key, TabDto.Link shape, String requirementKey, String testKey) {
        SequencedMap<String, List<FieldValue>> fields = new LinkedHashMap<>();
        SequencedMap<String, FieldValue> identity = new LinkedHashMap<>();
        fields.put(shape.ownerField(), List.of(FieldValue.ref(requirementKey)));
        identity.put(shape.ownerField(), FieldValue.ref(requirementKey));
        fields.put(shape.targetField(), List.of(FieldValue.ref(testKey)));
        identity.put(shape.targetField(), FieldValue.ref(testKey));
        new TreeMap<>(shape.fixed()).forEach((f, v) -> {
            fields.put(f, List.of(FieldValue.literal(v)));
            identity.put(f, FieldValue.literal(v));
        });
        return new GenNode(key, GenEntity.REQ_COVERAGE, 2, fields, identity, List.of(requirementKey, testKey));
    }

    private static String key(String tag, int ordinal) {
        // Locale.ROOT: a default locale with non-ASCII digits would otherwise change the keys.
        return tag + "-" + String.format(Locale.ROOT, "%03d", ordinal);
    }

    /** Rows per collection, with every S2 collection present even when zero. */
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
