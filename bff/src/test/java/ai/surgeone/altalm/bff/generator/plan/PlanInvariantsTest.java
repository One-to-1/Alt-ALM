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
}
