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
