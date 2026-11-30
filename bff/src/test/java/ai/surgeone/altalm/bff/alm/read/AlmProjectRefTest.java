package ai.surgeone.altalm.bff.alm.read;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link AlmProjectRef#parse} — the one place a configured {@code 'DOMAIN/PROJECT'} string becomes a
 * project, shared by the read allowlist and (P4a S2) the generator allowlist.
 *
 * <p>The refusal cases matter as much as the happy path, and so does what the refusal does
 * <em>not</em> say: these strings name other teams' live projects, so the message must never echo
 * the value it rejected.
 */
class AlmProjectRefTest {

    @Test
    @DisplayName("parses DOMAIN/PROJECT, trimming the outside only")
    void parsesAndTrims() {
        assertThat(AlmProjectRef.parse("  DOM/PROJ \t")).isEqualTo(new AlmProjectRef("DOM", "PROJ"));
    }

    @Test
    @DisplayName("the FIRST slash separates domain from project, as the original parse did")
    void firstSlashWins() {
        assertThat(AlmProjectRef.parse("DOM/PROJ/X")).isEqualTo(new AlmProjectRef("DOM", "PROJ/X"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "NOSLASH", "/PROJ", "DOM/", "  DOM/  ", "/"})
    @DisplayName("malformed values are refused without echoing the value")
    void malformedIsRefusedWithoutEcho(String raw) {
        assertThatThrownBy(() -> AlmProjectRef.parse(raw))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("must be 'DOMAIN/PROJECT'");
    }

    @Test
    @DisplayName("null is malformed, not a NullPointerException")
    void nullIsMalformed() {
        assertThatThrownBy(() -> AlmProjectRef.parse(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("must be 'DOMAIN/PROJECT'");
    }

    @Test
    @DisplayName("a secret-looking value never appears in the message")
    void messageNeverContainsTheValue() {
        assertThatThrownBy(() -> AlmProjectRef.parse("SECRET_TEAM_PROJECT"))
                .hasMessageNotContaining("SECRET_TEAM_PROJECT");
    }
}
