package ai.surgeone.altalm.bff.generator.plan;

import ai.surgeone.altalm.bff.api.TabDto;
import ai.surgeone.altalm.bff.generator.GenEntity;
import ai.surgeone.altalm.bff.generator.GeneratorFixtures;
import ai.surgeone.altalm.bff.generator.ProjectContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** P6 (probe 54): every failed generated run is linked to a generated defect. */
class FailedRunDefectsTest {

    private static final LocalDate ANCHOR = LocalDate.of(2026, 1, 1);
    private static final TabDto.Link RUN_SHAPE = new TabDto.Link("defect-links", "first-endpoint-id",
            "second-endpoint-id", Map.of("second-endpoint-type", "run"));
    private final PlanResolver resolver = new PlanResolver("ALTALM-GEN");

    private static ProjectContext context(boolean withRunShape) {
        ProjectContext c = TestLabPlanTest.withTestSetRoot(GeneratorFixtures.sandboxContext(), "0");
        Map<String, TabDto.Link> shapes = new HashMap<>(c.linkShapes());
        if (withRunShape) {
            shapes.put(ProjectContext.defectLinkKey(ProjectContext.RUNS), RUN_SHAPE);
        }
        return ProjectContext.of(c.project(), c.rootIds(), c.requirementTypes(), c.testTypes(), c.lists(), shapes,
                c.unverified(), c.users(), c.defectLookups());
    }

    private ResolvedRun resolve(double linkDensity, ProjectContext ctx) {
        // 1 folder x 6 tests, 1 set of 6 instances, a run each; 3 defects
        GenerationPlan.Counts counts = new GenerationPlan.Counts(1, 6, 0, 1, 0, 0, 0, 0, 0, 0, 0, 3, 1, 1, 6, 1);
        GenerationPlan plan = new GenerationPlan("DOM", "SANDBOX", 77L, counts,
                new GenerationPlan.Density(0, 0, 0, linkDensity), new GenerationPlan.Options("MANUAL", ANCHOR));
        return resolver.resolve(plan, ctx, "000000", 77L);
    }

    private static List<GenNode> runLinks(ResolvedRun run) {
        return run.nodes().stream().filter(n -> n.key().startsWith(PlanResolver.RUN_DEFECT_TAG + "-")).toList();
    }

    @Test
    @DisplayName("one link per FAILED run, from a generated defect, after both ends")
    void oneLinkPerFailedRun() {
        ResolvedRun run = resolve(0.5, context(true));
        List<String> failed = run.nodes().stream().filter(n -> n.entity() == GenEntity.RUN)
                .filter(n -> n.single("status").toString().contains("Failed")).map(GenNode::key).toList();
        List<GenNode> links = runLinks(run);
        assertThat(links).hasSize(failed.size());
        Map<String, Integer> levelOf = new HashMap<>();
        run.nodes().forEach(n -> levelOf.put(n.key(), n.level()));
        links.forEach(l -> {
            assertThat(l.entity()).isEqualTo(GenEntity.DEFECT_LINK);
            assertThat(l.dependsOn().getFirst()).startsWith("DEF-");
            assertThat(failed).contains(l.dependsOn().get(1));
            assertThat(l.level()).isGreaterThan(Math.max(levelOf.get(l.dependsOn().get(0)), levelOf.get(l.dependsOn().get(1))));
        });
    }

    @Test
    @DisplayName("no defect links asked for, or no shape towards runs: nothing planned, and the latter said so")
    void gated() {
        assertThat(runLinks(resolve(0, context(true)))).isEmpty();
        ResolvedRun noShape = resolve(0.5, context(false));
        assertThat(runLinks(noShape)).isEmpty();
        assertThat(noShape.unverified()).anyMatch(u -> u.contains("towards runs"));
    }

    @Test
    @DisplayName("⚠️ the run shape is not in the fingerprint: every run planned before P6 still resumes")
    void fingerprintUnchanged() {
        assertThat(context(true).fingerprint()).isEqualTo(context(false).fingerprint());
    }
}
