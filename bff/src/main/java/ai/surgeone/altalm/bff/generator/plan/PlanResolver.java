package ai.surgeone.altalm.bff.generator.plan;

import ai.surgeone.altalm.bff.alm.metadata.AlmEntityType;
import ai.surgeone.altalm.bff.alm.metadata.AlmList;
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
 *   <li>requirement-coverage, then req-traces (one level past everything they join);</li>
 *   <li>S7: per test, its design steps then its test-parameters (level 2); step-parameters (level 3);
 *       defects (level 0); defect links (one level past both ends).</li>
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
 *   <li>a step-parameter joins a test-parameter and a design step <em>of the same test</em>, at most
 *       once per pair — ALM stores a duplicate (probe 44);</li>
 *   <li>a defect's {@code detected-by} is one of the project's users and its lookups come from their
 *       own lists; nothing is invented (an unusable field is a problem, not a guess);</li>
 *   <li>a defect-to-defect link is stored once per unordered pair, owned by the lower key, never to
 *       itself — ALM refuses B-to-A after A-to-B and a self-link (probe 44);</li>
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

    /** A linked defect is linked to between one and this many records of the run. */
    public static final int MAX_LINKS_PER_DEFECT = 2;

    /** How far before the date anchor a generated defect's {@code creation-time} may fall. */
    static final int DEFECT_BACK_DAYS = 30;

    /** Node-key tags for nameless rows, which have no provenance code of their own. */
    static final String COVERAGE_TAG = "COV";
    static final String TRACE_TAG = "TRC";
    static final String STEP_PARAMETER_TAG = "SPAR";
    static final String DEFECT_LINK_TAG = "DLNK";
    static final String INSTANCE_TAG = "TINS";
    static final String RUN_TAG = "RUN";
    /** P5: the stream rich-text decoration draws from, so plain content is the same with it on or off. */
    static final String RICH_TAG = "RICH";
    /** P6: links from a defect to a failed run - their own key series, so earlier defect links keep theirs. */
    static final String RUN_DEFECT_TAG = "DLRUN";
    static final List<String> ENVIRONMENTS = List.of("DEV", "QA", "UAT", "Staging");
    /**
     * P4b S2: a started run's verdict - the spec's pass/fail mix (Passed 65 / Failed 20 / Blocked 5), with its
     * "No Run" 10% as {@code Not Completed}: a run that exists has been started, and an instance the plan does
     * not run is what {@code runsPerInstance = 0} is for.
     */
    static final String NOT_COMPLETED = "Not Completed";

    static String verdict(int percentile) {
        return percentile < 65 ? "Passed" : percentile < 85 ? "Failed" : percentile < 90 ? "Blocked" : NOT_COMPLETED;
    }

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

        planTestChain(plan, runId, rng, testKeys, nodes);
        planTestLab(plan, context, runId, rng, testKeys, nodes, unverified);
        planDefects(plan, context, runId, rng, requirementKeys, testKeys, nodes, problems, unverified);
        planFailedRunDefects(plan, context, rng, nodes, unverified);

        SortedCounts sorted = new SortedCounts();
        nodes.forEach(node -> sorted.add(node.entity()));

        String digest = CanonicalJson.digest(nodes, context.fingerprint(), plan.options().dateAnchor());
        return new ResolvedRun(runId, seed, plan.options().dateAnchor(), digest, nodes,
                sorted.counts, unverified, problems);
    }

    /** ALM's built-in test-set type (probe 5 created sets with it); the only one the generator writes. */
    static final String TEST_SET_SUBTYPE = "hp.qc.test-set.default";

    /**
     * P4b: test-set folders under the discovered root (level 0), test sets in them (level 1), and in every set
     * {@code instancesPerSet} distinct generated tests (level 2). An instance's {@code cycle-id} is the TEST SET
     * (ALM's legacy name, data-model §2.7) and its type is derived from the test's at write time
     * ({@code InstanceService}), so the plan holds only the two ends. Its own random stream: a plan without a
     * Test Lab branch resolves exactly as before, digest included.
     */
    private void planTestLab(GenerationPlan plan, ProjectContext context, String runId, SplitMix64 rng,
                             List<String> testKeys, List<GenNode> nodes, List<String> unverified) {
        GenerationPlan.Counts counts = plan.counts();
        if (counts.testSetFolders() <= 0) {
            return;
        }
        // The root as a LITERAL id, not FieldValue.root(): the context fingerprint does not sign this root
        // (ProjectContext#fingerprintModel), so the digest must - a resume against a root that moved, or that
        // discovery now answers differently (probe 15), is refused as a changed plan instead of writing there.
        String root = context.rootIds().get(ProjectContext.TEST_SET_FOLDERS);
        if (root == null) {
            throw new ai.surgeone.altalm.bff.generator.GeneratorRefusedException(
                    ai.surgeone.altalm.bff.generator.Refusal.Code.ROOT_UNRESOLVED,
                    "this project's test-set root could not be found, so the plan's test sets have nowhere to go");
        }
        if (counts.testSetsPerFolder() > 0) {
            unverified.add("test sets are created with ALM's built-in type " + TEST_SET_SUBTYPE
                    + " (probe 5), which is not checked against this project's test-set types");
        }
        List<String> setKeys = new ArrayList<>();
        int setOrdinal = 0;
        for (int i = 1; i <= counts.testSetFolders(); i++) {
            String folderKey = key(GenEntity.TEST_SET_FOLDER.code(), i);
            nodes.add(named(folderKey, GenEntity.TEST_SET_FOLDER, 0, runId, i,
                    FieldValue.literal(root), List.of(), new LinkedHashMap<>()));
            for (int s = 0; s < Math.max(0, counts.testSetsPerFolder()); s++) {
                String setKey = key(GenEntity.TEST_SET.code(), ++setOrdinal);
                setKeys.add(setKey);
                nodes.add(named(setKey, GenEntity.TEST_SET, 1, runId, setOrdinal, FieldValue.ref(folderKey),
                        List.of(folderKey), single("subtype-id", FieldValue.literal(TEST_SET_SUBTYPE))));
            }
        }
        int perSet = Math.min(Math.max(0, counts.instancesPerSet()), testKeys.size());
        if (perSet == 0) {
            return;
        }
        SplitMix64 instRng = rng.stream(INSTANCE_TAG);
        int n = 0;
        List<String> instanceKeys = new ArrayList<>();
        for (String setKey : setKeys) {
            // A partial shuffle: perSet distinct tests, deterministic for the seed.
            List<String> pool = new ArrayList<>(testKeys);
            for (int i = 0; i < perSet; i++) {
                int j = i + instRng.nextInt(pool.size() - i);
                String picked = pool.get(j);
                pool.set(j, pool.get(i));
                pool.set(i, picked);
                SequencedMap<String, List<FieldValue>> fields = new LinkedHashMap<>();
                fields.put("cycle-id", List.of(FieldValue.ref(setKey)));
                fields.put("test-id", List.of(FieldValue.ref(picked)));
                SequencedMap<String, FieldValue> identity = new LinkedHashMap<>();
                identity.put("cycle-id", FieldValue.ref(setKey));
                identity.put("test-id", FieldValue.ref(picked));
                String instanceKey = key(INSTANCE_TAG, ++n);
                instanceKeys.add(instanceKey);
                nodes.add(new GenNode(instanceKey, GenEntity.TEST_INSTANCE, 2, fields, identity,
                        List.of(setKey, picked)));
            }
        }
        if (counts.runsPerInstance() <= 0) {
            return;
        }
        // S2: one run per instance (the gate caps it at 1). Its own stream, so adding runs to a plan moves
        // nothing that was planned before them. Identity is the instance alone: on resume, the one run on
        // a generated instance is ours (a second one halts as ambiguous rather than being guessed at).
        SplitMix64 runRng = rng.stream(RUN_TAG);
        int r = 0;
        for (String instanceKey : instanceKeys) {
            SequencedMap<String, List<FieldValue>> fields = new LinkedHashMap<>();
            fields.put("testcycl-id", List.of(FieldValue.ref(instanceKey)));
            fields.put("status", List.of(FieldValue.literal(verdict(runRng.nextInt(100)))));
            SequencedMap<String, FieldValue> identity = new LinkedHashMap<>();
            identity.put("testcycl-id", FieldValue.ref(instanceKey));
            nodes.add(new GenNode(key(RUN_TAG, ++r), GenEntity.RUN, 3, fields, identity, List.of(instanceKey)));
        }
    }

    /**
     * S7: per test, its design steps and test-parameters (level 2), then the step-parameters joining
     * them (level 3). Steps carry HTML memo text with no {@code <<<token>>>} ({@link HtmlText}); the
     * parameters are created directly (Route A) with the {@code ref-count=0} probe 9 requires.
     */
    private void planTestChain(GenerationPlan plan, String runId, SplitMix64 rng, List<String> testKeys,
                               List<GenNode> nodes) {
        GenerationPlan.Counts counts = plan.counts();
        int steps = Math.max(0, counts.designStepsPerTest());
        int params = Math.max(0, counts.parametersPerTest());
        if (testKeys.isEmpty() || (steps == 0 && params == 0)) {
            return;
        }
        SplitMix64 stepRng = rng.stream(GenEntity.DESIGN_STEP.code());
        Map<String, List<String>> stepsOf = new LinkedHashMap<>();
        Map<String, List<String>> paramsOf = new LinkedHashMap<>();
        boolean rich = plan.options().richText();
        // P5: rich decoration draws from its OWN stream, so the sentences every step gets are the same either way.
        SplitMix64 richRng = rng.stream(RICH_TAG);
        // Probe 53: a step's token REGISTERS a parameter that does not exist yet, after which the direct create
        // is refused as a duplicate. So with tokens, parameters go first; without them, the order S7 signed.
        List<GenNode> stepNodes = new ArrayList<>();
        List<GenNode> paramNodes = new ArrayList<>();
        int stepOrdinal = 0;
        int paramOrdinal = 0;
        for (int t = 0; t < testKeys.size(); t++) {
            String test = testKeys.get(t);
            List<String> mine = new ArrayList<>();
            for (int i = 0; i < steps; i++) {
                String key = key(GenEntity.DESIGN_STEP.code(), ++stepOrdinal);
                SequencedMap<String, FieldValue> extra = new LinkedHashMap<>();
                List<String> actions = TextCorpus.sentences(stepRng, 1, 2, TextCorpus::action);
                String expectation = TextCorpus.expectation(stepRng);
                if (rich) {
                    List<String> blocks = new ArrayList<>();
                    actions.forEach(a -> blocks.add(HtmlText.emphasised(a, richRng)));
                    // This test's own parameters, by the names the direct create gives them (ordinals are
                    // deterministic: tests in order, `params` each).
                    List<String> tokens = new ArrayList<>();
                    for (int j = 1; j <= params; j++) {
                        tokens.add(HtmlText.token(ProvenanceNames.name(prefix, runId, GenEntity.TEST_PARAMETER,
                                t * params + j)));
                    }
                    if (!tokens.isEmpty()) {
                        blocks.add("<p>Use " + String.join(" and ", tokens) + ".</p>");
                    }
                    extra.put("description", FieldValue.literal(HtmlText.document(blocks)));
                    extra.put("expected", FieldValue.literal(HtmlText.document(
                            List.of(HtmlText.emphasised(expectation, richRng)))));
                } else {
                    extra.put("description", FieldValue.literal(HtmlText.paragraphs(actions)));
                    extra.put("expected", FieldValue.literal(HtmlText.paragraph(expectation)));
                }
                stepNodes.add(named(key, GenEntity.DESIGN_STEP, 2, runId, stepOrdinal, FieldValue.ref(test),
                        List.of(test), extra));
                mine.add(key);
            }
            stepsOf.put(test, mine);
        }
        for (String test : testKeys) {
            List<String> mine = new ArrayList<>();
            for (int i = 0; i < params; i++) {
                String key = key(GenEntity.TEST_PARAMETER.code(), ++paramOrdinal);
                SequencedMap<String, FieldValue> extra = new LinkedHashMap<>();
                // Probe 9: omitting ref-count is an opaque 500 naming TP_REF_COUNT, although metadata
                // calls it read-only and optional. ParameterService sends the same body.
                extra.put("ref-count", FieldValue.literal("0"));
                extra.put("description", FieldValue.literal(HtmlText.paragraph(
                        "Input " + (i + 1) + " of the generated test.")));
                paramNodes.add(named(key, GenEntity.TEST_PARAMETER, 2, runId, paramOrdinal, FieldValue.ref(test),
                        List.of(test), extra));
                mine.add(key);
            }
            paramsOf.put(test, mine);
        }
        if (rich) {
            nodes.addAll(paramNodes);
            nodes.addAll(stepNodes);
        } else {
            nodes.addAll(stepNodes);
            nodes.addAll(paramNodes);
        }

        double density = plan.density().stepParameterDensity();
        if (density <= 0) {
            return;
        }
        SplitMix64 spRng = rng.stream(STEP_PARAMETER_TAG);
        int n = 0;
        for (String test : testKeys) {
            // Pairs within one test only, each at most once: ALM would store a second (probe 44).
            for (String param : paramsOf.get(test)) {
                for (String step : stepsOf.get(test)) {
                    if (!spRng.chance(density)) {
                        continue;
                    }
                    String key = key(STEP_PARAMETER_TAG, ++n);
                    // Canonical order, as probe 44 committed it: used-by-owner-id, parent-id, then
                    // used-by-owner-type, actual-value.
                    SequencedMap<String, List<FieldValue>> fields = new LinkedHashMap<>();
                    fields.put("used-by-owner-id", List.of(FieldValue.ref(step)));
                    fields.put("parent-id", List.of(FieldValue.ref(param)));
                    fields.put("used-by-owner-type", List.of(FieldValue.literal("design-step")));
                    fields.put("actual-value", List.of(FieldValue.literal(
                            HtmlText.paragraph("value-" + (1 + spRng.nextInt(999))))));
                    SequencedMap<String, FieldValue> identity = new LinkedHashMap<>();
                    identity.put("parent-id", FieldValue.ref(param));
                    identity.put("used-by-owner-id", FieldValue.ref(step));
                    identity.put("used-by-owner-type", FieldValue.literal("design-step"));
                    nodes.add(new GenNode(key, GenEntity.STEP_PARAMETER, 3, fields, identity, List.of(step, param)));
                }
            }
        }
    }

    /**
     * S7: defects (level 0, no parent) and their links. Every value is the project's own: a user from
     * its user list, lookups from their lists, the date relative to the stamped anchor.
     */
    private void planDefects(GenerationPlan plan, ProjectContext context, String runId, SplitMix64 rng,
                             List<String> requirementKeys, List<String> testKeys, List<GenNode> nodes,
                             List<RowProblem> problems, List<String> unverified) {
        int count = Math.max(0, plan.counts().defects());
        if (count == 0) {
            return;
        }
        if (context.users().isEmpty()) {
            problems.add(new RowProblem(RowProblem.PLAN, "counts.defects", "no-users",
                    "this project lists no active user, and a defect's detected-by must be a real one"));
            return;
        }
        LocalDate anchor = plan.options().dateAnchor();
        if (anchor == null) {
            throw new IllegalArgumentException("a plan with defects needs its date anchor stamped; "
                    + "the preview stamps it");
        }
        List<String> lookupFields = defectLookupFields(plan, context, problems, unverified);

        SplitMix64 defRng = rng.stream(GenEntity.DEFECT.code());
        SplitMix64 defectRichRng = rng.stream(RICH_TAG + "-" + GenEntity.DEFECT.code());
        List<String> defectKeys = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            String key = key(GenEntity.DEFECT.code(), i);
            SequencedMap<String, FieldValue> extra = new LinkedHashMap<>();
            AttachedImage attached = null;
            // The order probes 38 and 44 committed: name, detected-by, creation-time, severity.
            extra.put("detected-by", FieldValue.literal(FieldStrategies.user(context.users(), defRng)));
            extra.put("creation-time", FieldValue.literal(
                    DateWindows.wire(FieldStrategies.date(anchor, defRng, DEFECT_BACK_DAYS))));
            for (String field : lookupFields) {
                ProjectContext.LookupField lf = context.defectLookups().get(field);
                FieldStrategies.lookup(lf.listId(), context.lists(), defRng)
                        .ifPresent(v -> extra.put(field, FieldValue.literal(v)));
            }
            List<String> symptoms = TextCorpus.sentences(defRng, 1, 3, TextCorpus::symptom);
            if (plan.options().richText()) {
                // P5: what a filed defect looks like - the symptom, numbered steps, and the environment.
                SplitMix64 rr = defectRichRng;
                List<String> blocks = new ArrayList<>();
                symptoms.forEach(s -> blocks.add(HtmlText.emphasised(s, rr)));
                blocks.add("<p><b>Steps to reproduce</b></p>");
                blocks.add(HtmlText.list(true, TextCorpus.sentences(rr, 2, 4, TextCorpus::action)));
                blocks.add(HtmlText.table(List.of(
                        List.of("Environment", ENVIRONMENTS.get(rr.nextInt(ENVIRONMENTS.size()))),
                        List.of("Build", "1." + rr.nextInt(10) + "." + rr.nextInt(100)))));
                String alt = "Response times before and after the failure";
                if (plan.options().attachedImages()) {
                    // P6: the defect is created without its picture; a MEMO_IMAGE row then uploads it and puts
                    // the description back WITH it, pointing at the name ALM stored (spec section 6).
                    extra.put("description", FieldValue.literal(HtmlText.document(blocks)));
                    blocks.add(HtmlText.imageSlot(alt));
                    attached = new AttachedImage(rr.nextLong(), HtmlText.document(blocks));
                } else {
                    // The picture a reporter attaches, as an inline PNG.
                    blocks.add(HtmlText.image(rr, alt));
                    extra.put("description", FieldValue.literal(HtmlText.document(blocks)));
                }
            } else {
                extra.put("description", FieldValue.literal(HtmlText.paragraphs(symptoms)));
            }
            GenNode defect = named(key, GenEntity.DEFECT, 0, runId, i, null, List.of(), extra);
            nodes.add(defect);
            if (attached != null) {
                nodes.add(memoImage(key, i, defect, attached));
            }
            defectKeys.add(key);
        }

        double density = plan.density().defectLinkDensity();
        if (density <= 0) {
            return;
        }
        // The far ends a defect may link to, in a fixed order, kept only where a shape exists.
        record Candidate(String key, String collection) {
        }
        Map<String, TabDto.Link> shapeOf = new LinkedHashMap<>();
        for (String target : List.of(GenEntity.DEFECT.collection(), GenEntity.REQUIREMENT.collection(),
                GenEntity.TEST.collection())) {
            TabDto.Link shape = context.linkShapes().get(ProjectContext.defectLinkKey(target));
            if (shape != null) {
                shapeOf.put(target, shape);
            }
        }
        if (shapeOf.isEmpty()) {
            problems.add(new RowProblem(RowProblem.PLAN, "density.defectLinkDensity", "no-defect-link-shape",
                    "this project's relation metadata offers no defect-link shape from a defect, so no "
                            + "defect link can be planned"));
            return;
        }
        Map<String, Integer> levelOf = new java.util.HashMap<>();
        nodes.forEach(nd -> levelOf.put(nd.key(), nd.level()));
        SplitMix64 linkRng = rng.stream(DEFECT_LINK_TAG);
        Set<List<String>> edges = new LinkedHashSet<>();
        List<Candidate> edgeEnds = new ArrayList<>();
        for (int d = 0; d < defectKeys.size(); d++) {
            String defect = defectKeys.get(d);
            List<Candidate> pool = new ArrayList<>();
            if (shapeOf.containsKey(GenEntity.DEFECT.collection())) {
                for (String other : defectKeys) {
                    if (!other.equals(defect)) {
                        pool.add(new Candidate(other, GenEntity.DEFECT.collection()));
                    }
                }
            }
            if (shapeOf.containsKey(GenEntity.REQUIREMENT.collection())) {
                requirementKeys.forEach(k -> pool.add(new Candidate(k, GenEntity.REQUIREMENT.collection())));
            }
            if (shapeOf.containsKey(GenEntity.TEST.collection())) {
                testKeys.forEach(k -> pool.add(new Candidate(k, GenEntity.TEST.collection())));
            }
            if (pool.isEmpty() || !linkRng.chance(density)) {
                continue;
            }
            int k = 1 + linkRng.nextInt(Math.min(MAX_LINKS_PER_DEFECT, pool.size()));
            TreeSet<Integer> picked = new TreeSet<>();
            while (picked.size() < k) {
                picked.add(linkRng.nextInt(pool.size()));
            }
            for (int idx : picked) {
                Candidate c = pool.get(idx);
                String owner = defect;
                String target = c.key();
                if (c.collection().equals(GenEntity.DEFECT.collection())
                        && defectKeys.indexOf(target) < defectKeys.indexOf(defect)) {
                    // An unordered pair, stored once and owned by the lower key (probe 44).
                    owner = target;
                    target = defect;
                }
                if (edges.add(List.of(owner, target))) {
                    edgeEnds.add(new Candidate(owner + " " + target, c.collection()));
                }
            }
        }
        int n = 0;
        for (Candidate e : edgeEnds) {
            String[] ends = e.key().split(" ");
            int level = Math.max(levelOf.get(ends[0]), levelOf.get(ends[1])) + 1;
            nodes.add(link(key(DEFECT_LINK_TAG, ++n), GenEntity.DEFECT_LINK, level, shapeOf.get(e.collection()),
                    ends[0], ends[1]));
        }
    }

    /**
     * P6 (probe 54): every FAILED run is linked to one generated defect - what a tester files when a step fails.
     * Only when the plan asks for defect links at all ({@code defectLinkDensity > 0}) and has both defects and
     * runs, so no plan resolved before this changes. The defect is drawn from its own stream; each run is linked
     * once, so no pair repeats (ALM refuses a duplicate with a 500, probe 54 H5).
     */
    private void planFailedRunDefects(GenerationPlan plan, ProjectContext context, SplitMix64 rng,
                                      List<GenNode> nodes, List<String> unverified) {
        if (plan.density().defectLinkDensity() <= 0) {
            return;
        }
        List<String> defects = nodes.stream().filter(n -> n.entity() == GenEntity.DEFECT).map(GenNode::key).toList();
        List<GenNode> failed = nodes.stream()
                .filter(n -> n.entity() == GenEntity.RUN)
                .filter(n -> n.single("status") instanceof FieldValue.Literal l && "Failed".equals(l.value()))
                .toList();
        if (defects.isEmpty() || failed.isEmpty()) {
            return;
        }
        TabDto.Link shape = context.linkShapes().get(ProjectContext.defectLinkKey(ProjectContext.RUNS));
        if (shape == null) {
            unverified.add("this project's relation metadata offers no defect-link shape towards runs, so the "
                    + failed.size() + " failed run(s) get no linked defect");
            return;
        }
        Map<String, Integer> levelOf = new java.util.HashMap<>();
        nodes.forEach(nd -> levelOf.put(nd.key(), nd.level()));
        SplitMix64 pick = rng.stream(RUN_DEFECT_TAG);
        int n = 0;
        for (GenNode run : failed) {
            String defect = defects.get(pick.nextInt(defects.size()));
            int level = Math.max(levelOf.get(defect), levelOf.get(run.key())) + 1;
            nodes.add(link(key(RUN_DEFECT_TAG, ++n), GenEntity.DEFECT_LINK, level, shape, defect, run.key()));
        }
    }

    /**
     * The defect lookup fields a run fills: the plan's, then any other field the project marks
     * required. A plan field that is not a LookupList of this project, or a required one with nothing
     * in its list, is a problem; an optional one with an empty list is left out and said so.
     */
    private static List<String> defectLookupFields(GenerationPlan plan, ProjectContext context,
                                                   List<RowProblem> problems, List<String> unverified) {
        List<String> out = new ArrayList<>();
        // The default list is a convenience, not an operator's request: a project without one of
        // its fields is told so, not refused.
        boolean defaults = GenerationPlan.Options.DEFAULT_DEFECT_LOOKUPS.equals(plan.options().defectLookupFields());
        for (String f : plan.options().defectLookupFields()) {
            if (!context.defectLookups().containsKey(f) && defaults) {
                unverified.add("default defect field '" + f + "' is not a LookupList of this project's "
                        + "defects, so it is left empty");
                continue;
            }
            if (!context.defectLookups().containsKey(f)) {
                problems.add(new RowProblem(RowProblem.PLAN, "options.defectLookupFields", "not-a-lookup",
                        "'" + f + "' is not a LookupList field of this project's defects"));
                continue;
            }
            out.add(f);
        }
        context.defectLookups().forEach((f, lf) -> {
            if (lf.required() && !out.contains(f)) {
                out.add(f);
            }
        });
        List<String> usable = new ArrayList<>();
        for (String f : out) {
            ProjectContext.LookupField lf = context.defectLookups().get(f);
            AlmList list = lf.listId() > 0 ? context.lists().get(lf.listId()) : null;
            if (list != null && !list.values().isEmpty()) {
                usable.add(f);
            } else if (lf.required()) {
                problems.add(new RowProblem(RowProblem.PLAN, "options.defectLookupFields", "empty-lookup",
                        "the required defect field '" + f + "' has no list values to choose from"));
            } else {
                unverified.add("defect field '" + f + "' is left empty: its list has no values to choose from");
            }
        }
        return usable;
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
    /** An attached picture's seed, and the description its defect gets once the picture is filed. */
    private record AttachedImage(long seed, String description) {
    }

    /**
     * A defect's ATTACHED picture (P6): a nameless row keyed by its defect and its file name - the defect's own
     * generated name plus {@code -chart.png}, so the provenance is in the file name. The seed re-draws the PNG at
     * send time ({@link InlineImage#png}); the description carries {@link HtmlText#IMAGE_SLOT} for its address.
     */
    static final String MEMO_IMAGE_TAG = "IMG";

    private GenNode memoImage(String defectKey, int ordinal, GenNode defect, AttachedImage image) {
        String file = ((FieldValue.Literal) defect.single("name")).value() + "-chart.png";
        SequencedMap<String, List<FieldValue>> fields = new LinkedHashMap<>();
        fields.put("defect-id", List.of(FieldValue.ref(defectKey)));
        fields.put("name", List.of(FieldValue.literal(file)));
        fields.put("seed", List.of(FieldValue.literal(Long.toString(image.seed()))));
        fields.put("description", List.of(FieldValue.literal(image.description())));
        SequencedMap<String, FieldValue> identity = new LinkedHashMap<>();
        identity.put("defect-id", FieldValue.ref(defectKey));
        identity.put("name", FieldValue.literal(file));
        return new GenNode(key(MEMO_IMAGE_TAG, ordinal), GenEntity.MEMO_IMAGE, 1, fields, identity,
                List.of(defectKey));
    }

    private GenNode named(String key, GenEntity entity, int level, String runId, int ordinal,
                          FieldValue parent, List<String> dependsOn, SequencedMap<String, FieldValue> extra) {
        FieldValue name = FieldValue.literal(ProvenanceNames.name(prefix, runId, entity, ordinal));
        SequencedMap<String, List<FieldValue>> fields = new LinkedHashMap<>();
        fields.put("name", List.of(name));
        // A null parent is a parentless entity (a defect): identity is the name alone.
        if (parent != null) {
            fields.put("parent-id", List.of(parent));
        }
        extra.forEach((f, v) -> fields.put(f, List.of(v)));
        SequencedMap<String, FieldValue> identity = new LinkedHashMap<>();
        identity.put("name", name);
        if (parent != null) {
            identity.put("parent-id", parent);
        }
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
