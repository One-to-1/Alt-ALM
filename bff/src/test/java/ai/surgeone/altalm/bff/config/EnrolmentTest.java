package ai.surgeone.altalm.bff.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@code alt-alm.alm.readable-projects}: names, {@code DOMAIN/*} and {@code *} (2026-12-21). Invented names. */
class EnrolmentTest {

    @Test
    @DisplayName("names, a domain wildcard and the all-domains wildcard are told apart")
    void parsesAllThreeForms() {
        var e = AlmConfiguration.Enrolment.parse(List.of("D/ONE", " D2/* ", "*", "D/TWO"));
        assertThat(e.named()).containsExactly(new AlmProjectRef("D", "ONE"), new AlmProjectRef("D", "TWO"));
        assertThat(e.wildcards().all()).isTrue();
        assertThat(e.wildcards().domains()).containsExactly("D2");
    }

    @Test
    @DisplayName("no wildcard: exactly the named list, as before")
    void namesOnly() {
        var e = AlmConfiguration.Enrolment.parse(List.of("D/ONE"));
        assertThat(e.wildcards().all()).isFalse();
        assertThat(e.wildcards().domains()).isEmpty();
    }

    @Test
    @DisplayName("alt-alm.alm.discover-projects is a '*' without touching the named list")
    void discoverSwitch() {
        var e = AlmConfiguration.Enrolment.parse(List.of("D/ONE"), true);
        assertThat(e.wildcards().all()).isTrue();
        assertThat(e.named()).containsExactly(new AlmProjectRef("D", "ONE"));
    }

    @Test
    @DisplayName("a malformed entry names its position, never its value")
    void malformed() {
        assertThatThrownBy(() -> AlmConfiguration.Enrolment.parse(List.of("D/ONE", "SECRET-NAME")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("[1]")
                .hasMessageNotContaining("SECRET-NAME");
    }
}
