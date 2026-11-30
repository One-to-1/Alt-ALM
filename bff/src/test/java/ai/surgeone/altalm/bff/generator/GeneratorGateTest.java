package ai.surgeone.altalm.bff.generator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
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
