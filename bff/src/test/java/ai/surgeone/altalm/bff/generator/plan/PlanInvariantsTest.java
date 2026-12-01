package ai.surgeone.altalm.bff.generator.plan;

import ai.surgeone.altalm.bff.generator.GenEntity;
import ai.surgeone.altalm.bff.generator.GeneratorFixtures;
import ai.surgeone.altalm.bff.generator.ProjectContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The properties PlanResolver promises by construction, checked over 200 seeds with plan shapes
 * that also vary by seed. Each one is a probe-verified way for a run to fail live:
 * {@code parent-id -1} (probe 27), a test in the root folder (probe 38), a duplicate link (probes 38,
 * 39), coverage on a subtype that refuses it, and a child written before its parent.
 */
class PlanInvariantsTest {

    private static final ProjectContext CTX = GeneratorFixtures.sandboxContext();
    private static final PlanResolver RESOLVER = new PlanResolver("ALTALM-GEN");
    private static final Set<String> COVERABLE = Set.of("0", "3", "5", "6", "66");

    static LongStream seeds() {
        return LongStream.rangeClosed(1, 200).map(i -> i * 0x9E3779B97F4A7C15L);
    }

    @ParameterizedTest(name = "seed #{index}")
    @MethodSource("seeds")
    @DisplayName("every invariant holds")
    void invariants(long seed) {
        // The shape varies with the seed too, from a stream the resolver never sees.
        SplitMix64 shape = new SplitMix64(seed).stream("TEST-SHAPE");
        GenerationPlan plan = GeneratorFixtures.plan(seed, shape.nextInt(5), shape.nextInt(6),
                shape.nextInt(12), shape.nextInt(101) / 100.0, "MANUAL", null);
        ResolvedRun run = RESOLVER.resolve(plan, CTX, "000000", seed);

        Map<String, Integer> index = new HashMap<>();
        Map<String, GenNode> byKey = new HashMap<>();
        Set<String> names = new HashSet<>();
        Set<List<FieldValue>> pairs = new HashSet<>();
        for (int i = 0; i < run.nodes().size(); i++) {
            GenNode n = run.nodes().get(i);
            assertThat(index.put(n.key(), i)).as("duplicate key %s", n.key()).isNull();
            byKey.put(n.key(), n);

            // Topological order, and levels that agree with it.
            for (String dep : n.dependsOn()) {
                assertThat(index).as("%s depends on %s, which must come first", n.key(), dep).containsKey(dep);
                assertThat(byKey.get(dep).level()).isLessThan(n.level());
            }
            // Every Ref points at an earlier node it also declares a dependency on.
            n.fields().values().stream().flatMap(List::stream)
                    .filter(FieldValue.Ref.class::isInstance).map(v -> ((FieldValue.Ref) v).nodeKey())
                    .forEach(ref -> assertThat(n.dependsOn()).contains(ref));

            FieldValue parent = n.single("parent-id");
            if (parent instanceof FieldValue.Literal l) {
                assertThat(l.value()).isNotEqualTo("-1");
            }
            if (parent instanceof FieldValue.Root r) {
                assertThat(CTX.rootId(r.collection())).isNotEqualTo("-1").matches("\\d+");
            }

            switch (n.entity()) {
                case TEST -> {
                    // Never the root subject folder: always a planned folder.
                    assertThat(parent).isInstanceOf(FieldValue.Ref.class);
                    assertThat(byKey.get(((FieldValue.Ref) parent).nodeKey()).entity()).isEqualTo(GenEntity.TEST_FOLDER);
                }
                case REQUIREMENT -> assertThat(((FieldValue.Literal) n.single("type-id")).value()).isIn(COVERABLE);
                case REQ_COVERAGE -> assertThat(pairs.add(List.of(n.single("requirement-id"), n.single("test-id"))))
                        .as("duplicate coverage pair at %s", n.key()).isTrue();
                default -> { }
            }
            if (n.entity().named()) {
                String name = ((FieldValue.Literal) n.single("name")).value();
                // Unique ignoring case: probe 42 found ALM's name filter case-insensitive.
                assertThat(names.add(name.toLowerCase(java.util.Locale.ROOT))).isTrue();
                assertThat(name).matches("^ALTALM-GEN-000000-[A-Z]+-\\d{3,}$");
            }
        }
        assertThat(run.nodes()).hasSize(run.counts().values().stream().mapToInt(Integer::intValue).sum());
    }

    @ParameterizedTest(name = "seed #{index}")
    @MethodSource("seeds")
    @DisplayName("S6: trees, traces and the release branch keep every invariant")
    void s6Invariants(long seed) {
        SplitMix64 shape = new SplitMix64(seed).stream("TEST-SHAPE-S6");
        int depth = 1 + shape.nextInt(3);
        GenerationPlan.Counts counts = new GenerationPlan.Counts(shape.nextInt(3), shape.nextInt(3),
                shape.nextInt(4), depth, depth == 1 ? 0 : 1 + shape.nextInt(3), shape.nextInt(3),
                shape.nextInt(3), shape.nextInt(4), shape.nextInt(4));
        GenerationPlan.Density density = new GenerationPlan.Density(shape.nextInt(101) / 100.0,
                shape.nextInt(101) / 100.0);
        GenerationPlan plan = new GenerationPlan("DOM", "SANDBOX", seed, counts, density,
                new GenerationPlan.Options("MANUAL", java.time.LocalDate.of(2026, 1, 1)));
        ResolvedRun run = RESOLVER.resolve(plan, CTX, "000000", seed);

        Map<String, Integer> index = new HashMap<>();
        Map<String, GenNode> byKey = new HashMap<>();
        Set<String> parentsOfRequirements = new HashSet<>();
        Set<List<String>> traces = new HashSet<>();
        for (int i = 0; i < run.nodes().size(); i++) {
            GenNode n = run.nodes().get(i);
            assertThat(index.put(n.key(), i)).isNull();
            byKey.put(n.key(), n);
            for (String dep : n.dependsOn()) {
                assertThat(index).containsKey(dep);
                assertThat(byKey.get(dep).level()).isLessThan(n.level());
            }
            FieldValue parent = n.single("parent-id");
            if (parent instanceof FieldValue.Literal l) {
                assertThat(l.value()).isNotEqualTo("-1");
            }
            switch (n.entity()) {
                case RELEASE -> assertThat(parentEntity(parent, byKey)).isEqualTo(GenEntity.RELEASE_FOLDER);
                case RELEASE_CYCLE, MILESTONE -> {
                    assertThat(parentEntity(parent, byKey)).isEqualTo(GenEntity.RELEASE);
                    GenNode release = byKey.get(((FieldValue.Ref) parent).nodeKey());
                    assertThat(window(release).strictlyContains(window(n)))
                            .as("%s inside %s", n.key(), release.key()).isTrue();
                }
                case REQUIREMENT -> {
                    if (parent instanceof FieldValue.Ref r) {
                        parentsOfRequirements.add(r.nodeKey());
                        assertThat(depthOf(n, byKey)).isLessThanOrEqualTo(depth);
                    }
                }
                case REQ_TRACE -> {
                    String from = ((FieldValue.Ref) n.single("from-req-id")).nodeKey();
                    String to = ((FieldValue.Ref) n.single("to-req-id")).nodeKey();
                    // Lower key -> higher key: no self, no reverse pair, no cycle (probe 43: ALM
                    // stores all three, so nothing else would stop them).
                    assertThat(index.get(from)).isLessThan(index.get(to));
                    assertThat(traces.add(List.of(from, to))).isTrue();
                    assertThat(traces).doesNotContain(List.of(to, from));
                }
                default -> { }
            }
        }
        for (GenNode n : run.nodes()) {
            if (n.entity() == GenEntity.REQUIREMENT) {
                String type = ((FieldValue.Literal) n.single("type-id")).value();
                if (parentsOfRequirements.contains(n.key())) {
                    assertThat(type).as("internal %s takes the container subtype", n.key()).isEqualTo("1");
                } else {
                    assertThat(type).as("leaf %s is coverable", n.key()).isIn(COVERABLE);
                }
            }
            if (n.entity() == GenEntity.REQ_COVERAGE) {
                String req = ((FieldValue.Ref) n.single("requirement-id")).nodeKey();
                assertThat(parentsOfRequirements).as("coverage lands on leaves only").doesNotContain(req);
            }
        }
        assertThat(run.nodes()).hasSize(run.counts().values().stream().mapToInt(Integer::intValue).sum());
        assertThat(ai.surgeone.altalm.bff.generator.GeneratorGate.worstCaseRows(counts,
                density.coveragePerRequirement(), density.tracesPerRequirement()))
                .as("the gate's worst case bounds the run").isGreaterThanOrEqualTo(run.nodes().size());
        assertThat(run.counts().get("requirements")).isEqualTo((int) counts.requirementsTotal());
    }

    @ParameterizedTest(name = "seed #{index}")
    @MethodSource("seeds")
    @DisplayName("S7: the test chain, defects and their links keep every invariant")
    void s7Invariants(long seed) {
        SplitMix64 shape = new SplitMix64(seed).stream("TEST-SHAPE-S7");
        GenerationPlan.Counts counts = new GenerationPlan.Counts(1 + shape.nextInt(2), shape.nextInt(3),
                shape.nextInt(3), 1, 0, 0, 0, 0, 0, shape.nextInt(4), shape.nextInt(4), shape.nextInt(5));
        GenerationPlan.Density density = new GenerationPlan.Density(shape.nextInt(101) / 100.0, 0,
                shape.nextInt(101) / 100.0, shape.nextInt(101) / 100.0);
        GenerationPlan plan = new GenerationPlan("DOM", "SANDBOX", seed, counts, density,
                new GenerationPlan.Options("MANUAL", java.time.LocalDate.of(2026, 1, 1)));
        ResolvedRun run = RESOLVER.resolve(plan, CTX, "000000", seed);
        assertThat(run.problems()).isEmpty();

        Map<String, GenNode> byKey = new HashMap<>();
        Map<String, Integer> index = new HashMap<>();
        Set<List<String>> defectPairs = new HashSet<>();
        Set<List<String>> stepParamPairs = new HashSet<>();
        Map<String, Set<String>> paramNamesByTest = new HashMap<>();
        for (int i = 0; i < run.nodes().size(); i++) {
            GenNode n = run.nodes().get(i);
            byKey.put(n.key(), n);
            index.put(n.key(), i);
            for (String dep : n.dependsOn()) {
                assertThat(byKey).as("%s depends on an earlier node", n.key()).containsKey(dep);
                assertThat(byKey.get(dep).level()).isLessThan(n.level());
            }
            // Every link endpoint and reference is a node of this run (transitive provenance).
            n.fields().values().forEach(vs -> vs.forEach(v -> {
                if (v instanceof FieldValue.Ref r) {
                    assertThat(byKey).containsKey(r.nodeKey());
                }
                if (v instanceof FieldValue.Literal l) {
                    assertThat(l.value()).as("no raw parameter token").doesNotContain("<<<");
                }
            }));
            switch (n.entity()) {
                case DESIGN_STEP -> assertThat(parentEntity(n.single("parent-id"), byKey)).isEqualTo(GenEntity.TEST);
                case TEST_PARAMETER -> {
                    assertThat(parentEntity(n.single("parent-id"), byKey)).isEqualTo(GenEntity.TEST);
                    String test = ((FieldValue.Ref) n.single("parent-id")).nodeKey();
                    String name = ((FieldValue.Literal) n.single("name")).value().toLowerCase(java.util.Locale.ROOT);
                    assertThat(paramNamesByTest.computeIfAbsent(test, k -> new HashSet<>()).add(name))
                            .as("parameter names unique per test, ignoring case (probe 41)").isTrue();
                    assertThat(((FieldValue.Literal) n.single("ref-count")).value()).isEqualTo("0");
                }
                case STEP_PARAMETER -> {
                    GenNode step = byKey.get(((FieldValue.Ref) n.single("used-by-owner-id")).nodeKey());
                    GenNode param = byKey.get(((FieldValue.Ref) n.single("parent-id")).nodeKey());
                    assertThat(step.entity()).isEqualTo(GenEntity.DESIGN_STEP);
                    assertThat(param.entity()).isEqualTo(GenEntity.TEST_PARAMETER);
                    assertThat(step.single("parent-id")).as("same test").isEqualTo(param.single("parent-id"));
                    assertThat(stepParamPairs.add(List.of(param.key(), step.key())))
                            .as("at most one per pair: ALM stores duplicates (probe 44)").isTrue();
                }
                case DEFECT -> {
                    assertThat(n.fields()).doesNotContainKey("parent-id").containsKeys("detected-by", "creation-time", "severity");
                    assertThat(CTX.users()).contains(((FieldValue.Literal) n.single("detected-by")).value());
                    for (String f : List.of("severity", "priority")) {
                        int listId = CTX.defectLookups().get(f).listId();
                        assertThat(CTX.lists().get(listId).values())
                                .contains(((FieldValue.Literal) n.single(f)).value());
                    }
                }
                case DEFECT_LINK -> {
                    String a = ((FieldValue.Ref) n.single("first-endpoint-id")).nodeKey();
                    String b = ((FieldValue.Ref) n.single("second-endpoint-id")).nodeKey();
                    assertThat(byKey.get(a).entity()).isEqualTo(GenEntity.DEFECT);
                    assertThat(a).as("never a self-link (probe 44)").isNotEqualTo(b);
                    String type = ((FieldValue.Literal) n.single("second-endpoint-type")).value();
                    assertThat(byKey.get(b).entity().entity()).isEqualTo(type);
                    List<String> pair = byKey.get(b).entity() == GenEntity.DEFECT
                            ? List.of(index.get(a) < index.get(b) ? a : b, index.get(a) < index.get(b) ? b : a)
                            : List.of(a, b);
                    if (byKey.get(b).entity() == GenEntity.DEFECT) {
                        assertThat(index.get(a)).as("a defect pair is owned by its lower key").isLessThan(index.get(b));
                    }
                    assertThat(defectPairs.add(pair)).as("no pair twice, in either direction").isTrue();
                }
                default -> { }
            }
        }
        if (density.stepParameterDensity() == 0) {
            assertThat(run.counts().get("step-parameters")).isZero();
        }
        assertThat(run.counts().get("design-steps")).isEqualTo((int) (counts.tests() * counts.designStepsPerTest()));
        assertThat(run.counts().get("test-parameters")).isEqualTo((int) (counts.tests() * counts.parametersPerTest()));
        assertThat(run.counts().get("defects")).isEqualTo(counts.defects());
        assertThat(ai.surgeone.altalm.bff.generator.GeneratorGate.worstCaseRows(counts,
                density.coveragePerRequirement(), density.tracesPerRequirement(),
                density.stepParameterDensity(), density.defectLinkDensity()))
                .isGreaterThanOrEqualTo(run.nodes().size());
    }

    private static GenEntity parentEntity(FieldValue parent, Map<String, GenNode> byKey) {
        assertThat(parent).isInstanceOf(FieldValue.Ref.class);
        return byKey.get(((FieldValue.Ref) parent).nodeKey()).entity();
    }

    private static DateWindows.Window window(GenNode n) {
        return new DateWindows.Window(java.time.LocalDate.parse(((FieldValue.Literal) n.single("start-date")).value()),
                java.time.LocalDate.parse(((FieldValue.Literal) n.single("end-date")).value()));
    }

    private static int depthOf(GenNode n, Map<String, GenNode> byKey) {
        int d = 1;
        FieldValue p = n.single("parent-id");
        while (p instanceof FieldValue.Ref r) {
            d++;
            p = byKey.get(r.nodeKey()).single("parent-id");
        }
        return d;
    }
}
