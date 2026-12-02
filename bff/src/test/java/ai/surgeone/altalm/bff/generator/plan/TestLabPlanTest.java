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
    private final ProjectContext ctx = withTestSetRoot(GeneratorFixtures.sandboxContext(), "0");

    /** The fixture context plus a test-set root (or none, for null). */
    static ProjectContext withTestSetRoot(ProjectContext c, String root) {
        Map<String, String> roots = new java.util.HashMap<>(c.rootIds());
        if (root == null) {
            roots.remove(ProjectContext.TEST_SET_FOLDERS);
        } else {
            roots.put(ProjectContext.TEST_SET_FOLDERS, root);
        }
        return ProjectContext.of(c.project(), roots, c.requirementTypes(), c.testTypes(), c.lists(), c.linkShapes(),
                c.unverified(), c.users(), c.defectLookups());
    }

    private ResolvedRun resolve(int setFolders, int setsPerFolder, int instancesPerSet, long seed) {
        return resolve(setFolders, setsPerFolder, instancesPerSet, seed, ctx);
    }

    private ResolvedRun resolve(int setFolders, int setsPerFolder, int instancesPerSet, long seed, ProjectContext ctx) {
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
        assertThat(run.unverified()).anySatisfy(u -> assertThat(u).contains("hp.qc.test-set.default"));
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

    private ResolvedRun resolveRuns(int runsPerInstance, long seed) {
        GenerationPlan.Counts counts = new GenerationPlan.Counts(2, 3, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 1, 3, 4,
                runsPerInstance);
        GenerationPlan plan = new GenerationPlan("DOM", "SANDBOX", seed, counts, new GenerationPlan.Density(0),
                new GenerationPlan.Options("MANUAL", ANCHOR));
        return resolver.resolve(plan, ctx, "000000", seed);
    }

    @Test
    @DisplayName("S2: one run per instance, after it, found by its instance alone, with a verdict from the mix")
    void runs() {
        ResolvedRun run = resolveRuns(1, 7L);
        List<GenNode> instances = of(run, GenEntity.TEST_INSTANCE);
        List<GenNode> runs = of(run, GenEntity.RUN);
        assertThat(runs).hasSize(instances.size());
        Set<String> verdicts = new HashSet<>();
        runs.forEach(r -> {
            assertThat(r.level()).isEqualTo(3);
            assertThat(r.identity()).containsOnlyKeys("testcycl-id");
            assertThat(r.dependsOn()).hasSize(1).allSatisfy(d -> assertThat(d).startsWith("TINS-"));
            verdicts.add(r.single("status").toString());
        });
        assertThat(runs.stream().map(r -> r.dependsOn().getFirst()).distinct()).hasSize(instances.size());
        assertThat(verdicts).allSatisfy(v -> assertThat(v).containsAnyOf("Passed", "Failed", "Blocked", "Not Completed"));
        // The mix (65/20/5/10), on the percentile alone.
        assertThat(PlanResolver.verdict(0)).isEqualTo("Passed");
        assertThat(PlanResolver.verdict(64)).isEqualTo("Passed");
        assertThat(PlanResolver.verdict(65)).isEqualTo("Failed");
        assertThat(PlanResolver.verdict(85)).isEqualTo("Blocked");
        assertThat(PlanResolver.verdict(90)).isEqualTo("Not Completed");
    }

    @Test
    @DisplayName("S2: adding runs leaves every earlier node as it was, and no runs is S1's digest")
    void runsMoveNothingElse() {
        ResolvedRun without = resolveRuns(0, 9L);
        ResolvedRun with = resolveRuns(1, 9L);
        assertThat(with.nodes().stream().filter(n -> n.entity() != GenEntity.RUN).toList())
                .isEqualTo(without.nodes());
        assertThat(without.digest()).isEqualTo(resolve(1, 3, 4, 9L).digest());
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

    @Test
    @DisplayName("review #15: the test-set root is signed through the nodes - a moved root changes the digest")
    void rootSignedInNodes() {
        assertThat(resolve(1, 1, 0, 42L, withTestSetRoot(GeneratorFixtures.sandboxContext(), "7")).digest())
                .isNotEqualTo(resolve(1, 1, 0, 42L).digest());
        assertThat(of(resolve(1, 0, 0, 42L), GenEntity.TEST_SET_FOLDER).getFirst().single("parent-id").toString())
                .contains("0");
    }

    @Test
    @DisplayName("review #15: a plan with test sets and no test-set root is refused at resolve, not mid-run")
    void missingRootRefused() {
        ProjectContext none = withTestSetRoot(GeneratorFixtures.sandboxContext(), null);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> resolve(1, 1, 0, 42L, none))
                .isInstanceOf(ai.surgeone.altalm.bff.generator.GeneratorRefusedException.class)
                .hasMessageContaining("test-set root");
        assertThat(resolve(0, 0, 0, 42L, none).problems()).as("no Test Lab branch, no need for the root").isEmpty();
    }
}
