package ai.surgeone.altalm.bff.generator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import java.security.SecureRandom;
import java.util.List;
import java.util.Set;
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
        assertThat(codeOf(() -> g.permit(SANDBOX, "abc123", "d", "d"))).isEqualTo(Refusal.Code.EXECUTE_DISABLED);
    }

    @Test
    @DisplayName("⚠️ a run whose digest differs from the approved preview is refused")
    void planChanged() {
        GeneratorGate g = gate(List.of("@sandbox"), false, true);
        assertThat(codeOf(() -> g.permit(SANDBOX, "abc123", "previewed", "now-different")))
                .isEqualTo(Refusal.Code.PLAN_CHANGED);
        assertThat(codeOf(() -> g.permit(SANDBOX, "abc123", null, "x"))).isEqualTo(Refusal.Code.PLAN_CHANGED);

        WritePermit permit = g.permit(SANDBOX, "abc123", "same", "same");
        assertThat(permit.project()).isEqualTo(SANDBOX);
        assertThat(permit.digest()).isEqualTo("same");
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
