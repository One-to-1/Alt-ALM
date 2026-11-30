package ai.surgeone.altalm.bff.generator.plan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The digest's bytes must not depend on map order, platform, encoding or a library's whims. */
class CanonicalJsonTest {

    @Test
    @DisplayName("object keys are sorted whatever the map's own order; arrays keep theirs")
    void ordering() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("b", List.of("z", "a"));
        a.put("a", 1);
        Map<String, Object> b = new HashMap<>();
        b.put("a", 1);
        b.put("b", List.of("z", "a"));
        assertThat(CanonicalJson.write(a)).isEqualTo(CanonicalJson.write(b))
                .isEqualTo("{\n  \"a\": 1,\n  \"b\": [\n    \"z\",\n    \"a\"\n  ]\n}\n");
    }

    @Test
    @DisplayName("escapes control and non-ASCII characters, so the bytes are pure ASCII")
    void escaping() {
        assertThat(CanonicalJson.write("a\"b\\c\nd\u0001é")).isEqualTo("\"a\\\"b\\\\c\\nd\\u0001\\u00e9\"\n");
    }

    @Test
    @DisplayName("dates are ISO strings, null is null, and floating point is refused rather than formatted")
    void valueModel() {
        Map<String, Object> m = new HashMap<>();
        m.put("d", LocalDate.of(2026, 1, 2));
        m.put("n", null);
        assertThat(CanonicalJson.write(m)).isEqualTo("{\n  \"d\": \"2026-01-02\",\n  \"n\": null\n}\n");
        assertThatThrownBy(() -> CanonicalJson.write(0.5)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("the digest is lower-case hex SHA-256")
    void sha() {
        // SHA-256 of the empty string, a published test vector.
        assertThat(CanonicalJson.sha256(""))
                .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    }
}
