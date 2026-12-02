package ai.surgeone.altalm.bff.generator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import ai.surgeone.altalm.bff.generator.plan.RowProblem;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The generator's safety model (data-generator-spec §2). On the office deployment there is no login,
 * so these gates are the only thing between anyone on the LAN and a project full of synthetic rows.
 */
class GeneratorGateTest {

    private static final AlmProjectRef SANDBOX = new AlmProjectRef("DOM", "SANDBOX");
    private static final AlmProjectRef OTHER = new AlmProjectRef("DOM", "OTHER-TEAM");
    private static final AlmProjectRef STRANGER = new AlmProjectRef("DOM", "NOT-ENROLLED");

    private final AlmAccessPolicy policy = new AlmAccessPolicy(SANDBOX, Set.of(OTHER));

    private static GeneratorProperties props(List<String> allowed, boolean nonSandbox, boolean execute) {
        GeneratorProperties p = new GeneratorProperties();
        p.setAllowedProjects(allowed);
        p.setAllowNonSandbox(nonSandbox);
        p.setExecuteEnabled(execute);
        return p;
    }

    private GeneratorGate gate(List<String> allowed, boolean nonSandbox, boolean execute) {
        return new GeneratorGate(props(allowed, nonSandbox, execute), policy);
    }

    private static Refusal.Code codeOf(Runnable r) {
        try {
            r.run();
        } catch (GeneratorRefusedException e) {
            return e.refusal().code();
        }
        throw new AssertionError("expected a refusal");
    }

    @Test
    @DisplayName("⚠️ the default — an empty allowlist — refuses even the sandbox")
    void emptyAllowlistRefusesEverything() {
        GeneratorGate g = new GeneratorGate(new GeneratorProperties(), policy);
        assertThat(codeOf(() -> g.requirePlannable(SANDBOX))).isEqualTo(Refusal.Code.NOT_ALLOWLISTED);
    }

    @Test
    @DisplayName("'@sandbox' means the credentialed project")
    void sandboxSymbol() {
        assertThat(gate(List.of("@sandbox"), false, false).requirePlannable(SANDBOX)).isEqualTo(SANDBOX);
    }

    @Test
    @DisplayName("enrolled is not allowlisted: being editable is not consent to fill a project with fake rows")
    void enrolledButNotAllowlisted() {
        assertThat(codeOf(() -> gate(List.of("@sandbox"), true, true).requirePlannable(OTHER)))
                .isEqualTo(Refusal.Code.NOT_ALLOWLISTED);
    }

    @Test
    @DisplayName("allowlisting a project that is not enrolled fails startup, naming the property and never the value")
    void allowlistedButNotEnrolledFailsStartup() {
        assertThatThrownBy(() -> gate(List.of("DOM/NOT-ENROLLED"), true, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("allowed-projects[0]")
                .hasMessageNotContaining("NOT-ENROLLED");
        assertThatThrownBy(() -> gate(List.of("no-slash"), true, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("no-slash");
    }

    @Test
    @DisplayName("a non-sandbox project is refused unless allow-non-sandbox is on")
    void nonSandbox() {
        assertThat(codeOf(() -> gate(List.of("DOM/OTHER-TEAM"), false, true).requirePlannable(OTHER)))
                .isEqualTo(Refusal.Code.NON_SANDBOX);
        assertThat(gate(List.of("DOM/OTHER-TEAM"), true, true).requirePlannable(OTHER)).isEqualTo(OTHER);
    }

    @Test
    @DisplayName("a project nobody enrolled is refused, and so is no project at all")
    void strangers() {
        GeneratorGate g = gate(List.of("@sandbox"), true, true);
        assertThat(codeOf(() -> g.requirePlannable(STRANGER))).isEqualTo(Refusal.Code.NOT_ALLOWLISTED);
        assertThat(codeOf(() -> g.requirePlannable(null))).isEqualTo(Refusal.Code.NOT_ALLOWLISTED);
    }

    @Test
    @DisplayName("execution is off by default: preview works, permit is refused")
    void executeDisabledByDefault() {
        GeneratorGate g = gate(List.of("@sandbox"), false, false);
        g.requirePlannable(SANDBOX); // planning is fine
        assertThat(codeOf(() -> g.permit(SANDBOX, "d", preview("abc123", "d")))).isEqualTo(Refusal.Code.EXECUTE_DISABLED);
    }

    @Test
    @DisplayName("⚠️ a run whose digest differs from the approved preview is refused")
    void planChanged() {
        GeneratorGate g = gate(List.of("@sandbox"), false, true);
        assertThat(codeOf(() -> g.permit(SANDBOX, "previewed", preview("abc123", "now-different"))))
                .isEqualTo(Refusal.Code.PLAN_CHANGED);
        assertThat(codeOf(() -> g.permit(SANDBOX, null, preview("abc123", "x")))).isEqualTo(Refusal.Code.PLAN_CHANGED);
        assertThat(codeOf(() -> g.permit(SANDBOX, "x", null))).isEqualTo(Refusal.Code.PLAN_INVALID);
        assertThat(codeOf(() -> g.permit(SANDBOX, "x", preview(" ", "x")))).isEqualTo(Refusal.Code.PLAN_INVALID);

        WritePermit permit = g.permit(SANDBOX, "same", preview("abc123", "same"));
        assertThat(permit.project()).isEqualTo(SANDBOX);
        assertThat(permit.digest()).isEqualTo("same");
        assertThat(permit.runId()).isEqualTo("abc123");
    }

    @Test
    @DisplayName("⚠️ a run executes only if its current preview has ZERO problems")
    void problemsRefuseThePermit() {
        GeneratorGate g = gate(List.of("@sandbox"), false, true);
        DryRunPreview withProblem = preview("abc123", "same", new RowProblem(RowProblem.PLAN,
                "options.testSubtypeId", "unknown-subtype", "'X' is not a test subtype"));

        assertThatThrownBy(() -> g.permit(SANDBOX, "same", withProblem))
                .isInstanceOf(GeneratorRefusedException.class)
                .satisfies(e -> {
                    Refusal r = ((GeneratorRefusedException) e).refusal();
                    assertThat(r.code()).isEqualTo(Refusal.Code.PLAN_INVALID);
                    assertThat(r.detail()).contains("1 problem").contains("unknown-subtype")
                            .contains("plan.options.testSubtypeId");
                });
        // The digest check runs first: a changed run is PLAN_CHANGED whatever its problems.
        assertThat(codeOf(() -> g.permit(SANDBOX, "other", withProblem))).isEqualTo(Refusal.Code.PLAN_CHANGED);
    }

    @Test
    @DisplayName("a permit is re-checked before each write: gates 1–3 and the execute switch")
    void requireExecutable() {
        WritePermit permit = gate(List.of("@sandbox"), false, true).permit(SANDBOX, "d", preview("abc123", "d"));
        gate(List.of("@sandbox"), false, true).requireExecutable(permit); // still fine
        assertThat(codeOf(() -> gate(List.of(), false, true).requireExecutable(permit)))
                .isEqualTo(Refusal.Code.NOT_ALLOWLISTED);
        assertThat(codeOf(() -> gate(List.of("@sandbox"), false, false).requireExecutable(permit)))
                .isEqualTo(Refusal.Code.EXECUTE_DISABLED);
        assertThat(codeOf(() -> gate(List.of("@sandbox"), false, true).requireExecutable(null)))
                .isEqualTo(Refusal.Code.EXECUTE_DISABLED);
    }

    private static DryRunPreview preview(String runId, String digest, RowProblem... problems) {
        return new DryRunPreview(runId, "42", digest, null, new TreeMap<>(), List.of(), Map.of(),
                List.of(problems), 0, List.of());
    }

    @Test
    @DisplayName("refusal details name projects by pseudonym only")
    void detailsArePseudonymous() {
        GeneratorGate g = gate(List.of("@sandbox"), false, false);
        for (Runnable r : List.<Runnable>of(() -> g.requirePlannable(OTHER), () -> g.requirePlannable(STRANGER))) {
            try {
                r.run();
            } catch (GeneratorRefusedException e) {
                assertThat(e.getMessage()).doesNotContain("OTHER-TEAM").doesNotContain("NOT-ENROLLED")
                        .doesNotContain("DOM/").contains("PROJECT-");
            }
        }
    }

    private static GenerationPlan plan(Long seed, int folders, int perFolder, int reqs, double density) {
        return new GenerationPlan("DOM", "SANDBOX", seed, new GenerationPlan.Counts(folders, perFolder, reqs),
                new GenerationPlan.Density(density), null);
    }

    @Test
    @DisplayName("checkPlan: a well-formed plan passes, and the seed is not its business")
    void checkPlanAccepts() {
        GeneratorGate g = gate(List.of(), false, false);
        g.checkPlan(plan(null, 2, 3, 4, 0.7));
        g.checkPlan(plan(1L, 0, 0, 1, 1.0));
    }

    @Test
    @DisplayName("checkPlan: negative counts, density outside [0,1] and an empty plan are PLAN_INVALID")
    void checkPlanRefusesMalformed() {
        GeneratorGate g = gate(List.of(), false, false);
        for (GenerationPlan bad : List.of(plan(1L, -1, 1, 1, 0.5), plan(1L, 1, -1, 1, 0.5),
                plan(1L, 1, 1, -1, 0.5), plan(1L, 1, 1, 1, -0.01), plan(1L, 1, 1, 1, 1.01),
                plan(1L, 1, 1, 1, Double.NaN), plan(1L, 0, 0, 0, 0.5))) {
            assertThat(codeOf(() -> g.checkPlan(bad))).isEqualTo(Refusal.Code.PLAN_INVALID);
        }
        assertThat(codeOf(() -> g.checkPlan(null))).isEqualTo(Refusal.Code.PLAN_INVALID);
    }

    @Test
    @DisplayName("checkPlan: tests with no folder to hold them are refused — the root refuses tests (probe 38)")
    void checkPlanRefusesTestsWithoutFolders() {
        assertThat(codeOf(() -> gate(List.of(), false, false).checkPlan(plan(1L, 0, 5, 0, 0))))
                .isEqualTo(Refusal.Code.PLAN_INVALID);
    }

    private static GenerationPlan s7(int folders, int tests, int reqs, int steps, int params, int defects,
                                     double stepParams, double defectLinks) {
        return new GenerationPlan("DOM", "SANDBOX", 1L,
                new GenerationPlan.Counts(folders, tests, reqs, 1, 0, 0, 0, 0, 0, steps, params, defects),
                new GenerationPlan.Density(0, 0, stepParams, defectLinks), GenerationPlan.Options.defaults());
    }

    private static GenerationPlan lab(int folders, int tests, int setFolders, int setsPer, int perSet) {
        return new GenerationPlan("DOM", "SANDBOX", 1L,
                new GenerationPlan.Counts(folders, tests, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, setFolders, setsPer, perSet),
                new GenerationPlan.Density(0), GenerationPlan.Options.defaults());
    }

    @Test
    @DisplayName("P4b: sets need a folder, instances need sets, and never more per set than the run has tests")
    void checkPlanTestLab() {
        GeneratorGate g = gate(List.of(), false, false);
        g.checkPlan(lab(1, 3, 1, 2, 3));
        g.checkPlan(lab(0, 0, 2, 0, 0));
        java.util.Map<GenerationPlan, String> bad = new java.util.LinkedHashMap<>();
        bad.put(lab(1, 3, 0, 2, 0), "testSetsPerFolder needs at least one test-set folder");
        bad.put(lab(1, 3, 1, 0, 2), "instancesPerSet needs at least one test set");
        bad.put(lab(1, 2, 1, 1, 3), "instancesPerSet cannot exceed the run's tests");
        bad.put(lab(1, 2, -1, 0, 0), "testSetFolders is negative");
        bad.forEach((plan, reason) -> assertThatThrownBy(() -> g.checkPlan(plan))
                .isInstanceOf(GeneratorRefusedException.class).hasMessageContaining(reason));
        // 1 folder + 3 tests, 1 set folder + 2 sets, 2 x 3 instances
        assertThat(GeneratorGate.worstCaseRows(lab(1, 3, 1, 2, 3).counts(), 0, 0, 0, 0)).isEqualTo(1 + 3 + 1 + 2 + 6);
    }

    @Test
    @DisplayName("P4b S2: runsPerInstance is 0 or 1, needs instances, and counts one row per instance")
    void checkPlanRuns() {
        GeneratorGate g = gate(List.of(), false, false);
        java.util.function.IntFunction<GenerationPlan> runs = n -> new GenerationPlan("DOM", "SANDBOX", 1L,
                new GenerationPlan.Counts(1, 3, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 1, 2, 3, n),
                new GenerationPlan.Density(0), GenerationPlan.Options.defaults());
        g.checkPlan(runs.apply(1));
        assertThatThrownBy(() -> g.checkPlan(runs.apply(2))).isInstanceOf(GeneratorRefusedException.class)
                .hasMessageContaining("0 or 1");
        GenerationPlan noInstances = new GenerationPlan("DOM", "SANDBOX", 1L,
                new GenerationPlan.Counts(1, 3, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 1, 2, 0, 1),
                new GenerationPlan.Density(0), GenerationPlan.Options.defaults());
        assertThatThrownBy(() -> g.checkPlan(noInstances)).isInstanceOf(GeneratorRefusedException.class)
                .hasMessageContaining("runsPerInstance needs instances");
        // 1 folder + 3 tests, 1 set folder + 2 sets, 6 instances, 6 runs
        assertThat(GeneratorGate.worstCaseRows(runs.apply(1).counts(), 0, 0, 0, 0)).isEqualTo(1 + 3 + 1 + 2 + 6 + 6);
    }

    @Test
    @DisplayName("S7: the test chain and defects are accepted when each has what it hangs on")
    void checkPlanS7Accepts() {
        GeneratorGate g = gate(List.of(), false, false);
        g.checkPlan(s7(1, 2, 0, 3, 2, 4, 0.5, 0.5));
        g.checkPlan(s7(0, 0, 0, 0, 0, 2, 0, 1));
        g.checkPlan(s7(0, 0, 1, 0, 0, 1, 0, 1));
    }

    @Test
    @DisplayName("S7: steps/params need tests, step-parameters need both, defect links need a defect and a far end")
    void checkPlanS7Refuses() {
        GeneratorGate g = gate(List.of(), false, false);
        java.util.Map<GenerationPlan, String> bad = new java.util.LinkedHashMap<>();
        bad.put(s7(0, 0, 1, 2, 0, 0, 0, 0), "need at least one test");
        bad.put(s7(1, 1, 0, 2, 0, 0, 0.5, 0), "stepParameterDensity needs design steps and parameters");
        bad.put(s7(1, 1, 0, 2, 2, 0, 1.5, 0), "stepParameterDensity must be between 0 and 1");
        bad.put(s7(0, 0, 1, 0, 0, 0, 0, 0.5), "defectLinkDensity needs at least one defect");
        bad.put(s7(0, 0, 0, 0, 0, 1, 0, 0.5), "something to link a defect to");
        bad.put(s7(0, 0, 0, 0, 0, -1, 0, 0), "defects is negative");
        bad.forEach((plan, reason) -> assertThatThrownBy(() -> g.checkPlan(plan))
                .isInstanceOf(GeneratorRefusedException.class).hasMessageContaining(reason));
    }

    @Test
    @DisplayName("S7 worst case: steps, params, every pair a step-parameter, every defect linked twice")
    void worstCaseS7() {
        // 2 tests: 6 steps, 4 params, 2×3×2 = 12 step-parameters; 4 defects, 8 links; plus 1 folder
        // and the 2 tests themselves.
        assertThat(GeneratorGate.worstCaseRows(s7(1, 2, 0, 3, 2, 4, 0.5, 0.5).counts(), 0, 0, 0.5, 0.5))
                .isEqualTo(1 + 2 + 6 + 4 + 12 + 4 + 8);
        assertThat(GeneratorGate.worstCaseRows(s7(1, 2, 0, 3, 2, 4, 0, 0).counts(), 0, 0, 0, 0))
                .isEqualTo(1 + 2 + 6 + 4 + 4);
    }

    private static GenerationPlan s6(int depth, int fanout, int rfld, int relPer, int cyc, int ms, double traces) {
        return new GenerationPlan("DOM", "SANDBOX", 1L,
                new GenerationPlan.Counts(0, 0, 2, depth, fanout, rfld, relPer, cyc, ms),
                new GenerationPlan.Density(0, traces), GenerationPlan.Options.defaults());
    }

    @Test
    @DisplayName("checkPlan S6: trees, release branches and traces that can be placed pass")
    void checkPlanS6Accepts() {
        GeneratorGate g = gate(List.of(), false, false);
        g.checkPlan(s6(3, 2, 1, 2, 2, 1, 0.3));
        g.checkPlan(s6(1, 0, 0, 0, 0, 0, 0.5));
        g.checkPlan(s6(6, 1, 0, 0, 0, 0, 0));
    }

    @Test
    @DisplayName("checkPlan S6: shapes that cannot be placed are PLAN_INVALID, each with its reason")
    void checkPlanS6Refuses() {
        GeneratorGate g = gate(List.of(), false, false);
        java.util.Map<GenerationPlan, String> bad = new java.util.LinkedHashMap<>();
        bad.put(s6(3, 0, 0, 0, 0, 0, 0), "requirementFanout of at least 1");
        bad.put(s6(1, 2, 0, 0, 0, 0, 0), "no effect");
        bad.put(s6(7, 1, 0, 0, 0, 0, 0), "requirementDepth must be between 1 and 6");
        bad.put(s6(-1, 1, 0, 0, 0, 0, 0), "requirementDepth");
        bad.put(s6(1, 0, 0, 2, 0, 0, 0), "needs at least one release folder");
        bad.put(s6(1, 0, 1, 0, 2, 0, 0), "need at least one release");
        bad.put(s6(1, 0, 1, 1, 13, 0, 0), "at most 12");
        bad.put(s6(1, 0, 1, 1, 0, 0, 1.5), "tracesPerRequirement must be between 0 and 1");
        bad.put(new GenerationPlan("DOM", "SANDBOX", 1L, new GenerationPlan.Counts(0, 0, 1),
                new GenerationPlan.Density(0, 0.5), null), "at least two requirements");
        bad.put(s6(1, 0, -1, 0, 0, 0, 0), "releaseFolders is negative");
        bad.forEach((plan, reason) -> assertThatThrownBy(() -> g.checkPlan(plan))
                .isInstanceOf(GeneratorRefusedException.class).hasMessageContaining(reason));
    }

    @Test
    @DisplayName("worst case S6: every named row exactly, links at their maximum, saturating not wrapping")
    void worstCaseS6() {
        // 1 folder, 2 releases, 2×(2 cycles + 1 milestone) = 9 release-branch rows; 2 trees of
        // depth 3 fanout 2 = 14 requirements; traces at most 14 × 2 = 28.
        assertThat(GeneratorGate.worstCaseRows(s6(3, 2, 1, 2, 2, 1, 0.3).counts(), 0, 0.3)).isEqualTo(9 + 14 + 28);
        assertThat(GeneratorGate.worstCaseRows(new GenerationPlan.Counts(0, 0, Integer.MAX_VALUE, 6,
                Integer.MAX_VALUE, 0, 0, 0, 0), 0, 0)).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    @DisplayName("checkPlan: the row limit is checked against the worst case, never one seed's draw")
    void checkPlanRowLimit() {
        GeneratorProperties p = props(List.of(), false, false);
        p.setMaxRowsPerRun(30);
        GeneratorGate g = new GeneratorGate(p, policy);
        // 2 + 10 + 6 = 18 rows without coverage; worst-case coverage adds 6 × 3 = 18 → 36 > 30.
        g.checkPlan(plan(1L, 2, 5, 6, 0));
        assertThat(codeOf(() -> g.checkPlan(plan(1L, 2, 5, 6, 0.1)))).isEqualTo(Refusal.Code.PLAN_INVALID);
        // Overflow-safe: absurd counts are refused, not wrapped into a small number.
        assertThat(codeOf(() -> g.checkPlan(plan(1L, Integer.MAX_VALUE, Integer.MAX_VALUE, 1, 0))))
                .isEqualTo(Refusal.Code.PLAN_INVALID);
    }

    @Test
    @DisplayName("requireSeed: execution without the previewed seed is MISSING_SEED")
    void requireSeed() {
        GeneratorGate g = gate(List.of(), false, false);
        assertThat(codeOf(() -> g.requireSeed(plan(null, 1, 1, 1, 0)))).isEqualTo(Refusal.Code.MISSING_SEED);
        assertThat(g.requireSeed(plan(7L, 1, 1, 1, 0))).isEqualTo(7L);
    }

    @Test
    @DisplayName("a preview assigns a seed from SecureRandom only when none was given, and keeps a given one")
    void assignedSeed() {
        SecureRandom random = new SecureRandom();
        assertThat(plan(null, 1, 1, 1, 0).withAssignedSeed(random).seed()).isNotNull();
        assertThat(plan(5L, 1, 1, 1, 0).withAssignedSeed(random).seed()).isEqualTo(5L);
    }

    @Test
    @DisplayName("a provenance prefix that does not start ALTALM- fails startup")
    void prefixRule() {
        GeneratorProperties p = props(List.of(), false, false);
        p.setPrefix("GEN");
        assertThatThrownBy(() -> new GeneratorGate(p, policy)).isInstanceOf(IllegalStateException.class);
        p.setPrefix("ALTALM-gen");
        assertThatThrownBy(() -> new GeneratorGate(p, policy)).isInstanceOf(IllegalStateException.class);
    }
}
