package ai.surgeone.altalm.bff.generator.plan;

import ai.surgeone.altalm.bff.generator.GenEntity;
import ai.surgeone.altalm.bff.generator.GeneratorFixtures;
import ai.surgeone.altalm.bff.generator.ProjectContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** P4b: the Test Lab branch of a plan — test-set folders, test sets, and instances of generated tests. */
class TestLabPlanTest {

    private static final LocalDate ANCHOR = LocalDate.of(2026, 1, 1);
    private final PlanResolver resolver = new PlanResolver("ALTALM-GEN");
    private final ProjectContext ctx = GeneratorFixtures.sandboxContext();

    private ResolvedRun resolve(int setFolders, int setsPerFolder, int instancesPerSet, long seed) {
        GenerationPlan.Counts counts = new GenerationPlan.Counts(2, 3, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0,
                setFolders, setsPerFolder, instancesPerSet);
        GenerationPlan plan = new GenerationPlan("DOM", "SANDBOX", seed, counts, new GenerationPlan.Density(0),
                new GenerationPlan.Options("MANUAL", ANCHOR));
        return resolver.resolve(plan, ctx, "000000", seed);
    }

    private static List<GenNode> of(ResolvedRun run, GenEntity e) {
        return run.nodes().stream().filter(n -> n.entity() == e).toList();
    }

    @Test
    @DisplayName("folders under the discovered root, sets in them with ALM's default set type")
    void setsAndFolders() {
        ResolvedRun run = resolve(2, 2, 0, 42L);
        assertThat(of(run, GenEntity.TEST_SET_FOLDER)).hasSize(2)
                .allSatisfy(n -> assertThat(n.level()).isZero());
        List<GenNode> sets = of(run, GenEntity.TEST_SET);
        assertThat(sets).hasSize(4).allSatisfy(n -> {
            assertThat(n.level()).isEqualTo(1);
            assertThat(n.single("subtype-id").toString()).contains("hp.qc.test-set.default");
            assertThat(n.dependsOn()).hasSize(1).allSatisfy(d -> assertThat(d).startsWith("SFLD-"));
        });
        assertThat(of(run, GenEntity.TEST_INSTANCE)).isEmpty();
    }

    @Test
    @DisplayName("each set holds instancesPerSet DISTINCT generated tests; cycle-id is the set, after both ends")
    void instances() {
        ResolvedRun run = resolve(1, 3, 4, 7L);
        List<GenNode> instances = of(run, GenEntity.TEST_INSTANCE);
        assertThat(instances).hasSize(12);
        Map<String, List<GenNode>> bySet = instances.stream()
                .collect(Collectors.groupingBy(n -> n.dependsOn().getFirst()));
        assertThat(bySet).hasSize(3);
        bySet.values().forEach(inSet -> {
            Set<String> tests = new HashSet<>();
            inSet.forEach(n -> tests.add(n.dependsOn().get(1)));
            assertThat(tests).as("no test twice in one set").hasSize(4);
        });
        instances.forEach(n -> {
            assertThat(n.level()).isEqualTo(2);
            assertThat(n.fields()).containsOnlyKeys("cycle-id", "test-id");
            assertThat(n.dependsOn().getFirst()).startsWith("TSET-");
            assertThat(n.dependsOn().get(1)).startsWith("TEST-");
        });
    }

    @Test
    @DisplayName("instancesPerSet above the run's tests is capped at the tests there are")
    void capped() {
        assertThat(of(resolve(1, 1, 50, 3L), GenEntity.TEST_INSTANCE)).hasSize(6);
    }

    @Test
    @DisplayName("⚠️ a plan without a Test Lab branch resolves to the same digest as before P4b")
    void digestUnchanged() {
        GenerationPlan.Counts old = new GenerationPlan.Counts(2, 3, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0);
        GenerationPlan plan = new GenerationPlan("DOM", "SANDBOX", 42L, old, new GenerationPlan.Density(0),
                new GenerationPlan.Options("MANUAL", ANCHOR));
        assertThat(resolver.resolve(plan, ctx, "000000", 42L).digest())
                .isEqualTo(resolve(0, 0, 0, 42L).digest());
        assertThat(resolve(1, 1, 1, 42L).digest()).isNotEqualTo(resolve(0, 0, 0, 42L).digest());
    }
}
