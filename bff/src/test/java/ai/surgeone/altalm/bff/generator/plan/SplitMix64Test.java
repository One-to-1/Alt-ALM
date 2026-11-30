package ai.surgeone.altalm.bff.generator.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The generator's determinism rests on this class: same seed → same plan, byte for byte, on every
 * machine. The vectors below are the published SplitMix64 reference outputs, re-derived by an
 * independent Python implementation when this test was written.
 */
class SplitMix64Test {

    @Test
    @DisplayName("matches the SplitMix64 reference vectors")
    void referenceVectors() {
        SplitMix64 r = new SplitMix64(1234567L);
        assertThat(List.of(r.nextLong(), r.nextLong(), r.nextLong(), r.nextLong(), r.nextLong()))
                .containsExactly(6457827717110365317L, 3203168211198807973L, -8629252141511181193L,
                        4593380528125082431L, -2037821214251327795L);

        SplitMix64 zero = new SplitMix64(0L);
        assertThat(List.of(zero.nextLong(), zero.nextLong(), zero.nextLong()))
                .containsExactly(-2152535657050944081L, 7960286522194355700L, 487617019471545679L);
    }

    @Test
    @DisplayName("a labelled stream is reproducible and does not advance its parent")
    void streams() {
        SplitMix64 parent = new SplitMix64(42L);
        assertThat(parent.stream("REQ").nextLong()).isEqualTo(6215189573747410362L);

        SplitMix64 untouched = new SplitMix64(42L);
        parent.stream("REQ").nextLong();
        assertThat(parent.nextLong()).as("forking consumed nothing").isEqualTo(untouched.nextLong());
    }

    @Test
    @DisplayName("drawing from one stream does not shift another — golden diffs stay local")
    void streamsAreIndependent() {
        SplitMix64 a = new SplitMix64(7L);
        long testFirst = a.stream("TEST").nextLong();

        SplitMix64 b = new SplitMix64(7L);
        SplitMix64 req = b.stream("REQ");
        for (int i = 0; i < 100; i++) {
            req.nextLong();
        }
        assertThat(b.stream("TEST").nextLong()).isEqualTo(testFirst);
    }

    @Test
    @DisplayName("nextInt stays in range and covers it; chance honours its bounds")
    void bounds() {
        SplitMix64 r = new SplitMix64(1L);
        boolean[] seen = new boolean[7];
        for (int i = 0; i < 2000; i++) {
            int v = r.nextInt(7);
            assertThat(v).isBetween(0, 6);
            seen[v] = true;
        }
        for (boolean s : seen) {
            assertThat(s).isTrue();
        }
        assertThat(r.chance(0)).isFalse();
        assertThat(r.chance(1)).isTrue();
        assertThatThrownBy(() -> r.nextInt(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> r.pick(List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("no other randomness or clock is used anywhere in the generator")
    void noOtherRandomness() throws IOException {
        Path root = Path.of("src/main/java/ai/surgeone/altalm/bff/generator");
        try (Stream<Path> files = Files.walk(root)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String src = Files.readString(f);
                assertThat(src).as(f.toString())
                        .doesNotContain("new Random(")
                        .doesNotContain("SplittableRandom")
                        .doesNotContain("ThreadLocalRandom")
                        .doesNotContain("Math.random")
                        .doesNotContain("System.nanoTime");
            }
        }
    }
}
