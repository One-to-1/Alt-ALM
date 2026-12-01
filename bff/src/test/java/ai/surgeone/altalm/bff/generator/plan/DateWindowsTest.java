package ai.surgeone.altalm.bff.generator.plan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The release branch's dates. Probe 43: ALM refuses a cycle or milestone outside its release with a
 * 500 that commits nothing, so every child window here must lie inside its parent's — and the
 * generator keeps a day's margin on each side although ALM's rule is inclusive.
 */
class DateWindowsTest {

    private static final LocalDate ANCHOR = LocalDate.of(2026, 1, 1);

    @Test
    @DisplayName("over 1000 seeds: releases are in range, children strictly inside, cycles consecutive")
    void property() {
        for (long seed = 1; seed <= 1000; seed++) {
            SplitMix64 r = new SplitMix64(seed * 0x9E3779B97F4A7C15L);
            DateWindows.Window rel = DateWindows.release(r, ANCHOR);
            assertThat(rel.span()).isBetween((long) DateWindows.MIN_RELEASE_DAYS, (long) DateWindows.MAX_RELEASE_DAYS);
            assertThat(rel.start()).isAfterOrEqualTo(ANCHOR.plusDays(DateWindows.MIN_LEAD_DAYS))
                    .isBeforeOrEqualTo(ANCHOR.plusDays(DateWindows.MAX_LEAD_DAYS));

            DateWindows.Window ms = DateWindows.strictlyInside(r, rel);
            assertThat(rel.strictlyContains(ms)).as("seed %d: %s in %s", seed, ms, rel).isTrue();

            int n = 1 + r.nextInt(DateWindows.MAX_CHILDREN);
            List<DateWindows.Window> cycles = DateWindows.consecutive(rel, n);
            assertThat(cycles).hasSize(n);
            for (int i = 0; i < n; i++) {
                assertThat(rel.strictlyContains(cycles.get(i))).isTrue();
                if (i > 0) {
                    assertThat(cycles.get(i).start()).isEqualTo(cycles.get(i - 1).end().plusDays(1));
                }
            }
            assertThat(cycles.getFirst().start()).isEqualTo(rel.start().plusDays(1));
            assertThat(cycles.getLast().end()).isEqualTo(rel.end().minusDays(1));
        }
    }

    @Test
    @DisplayName("the smallest parent that can hold a strictly-inside child is two days wide")
    void smallestParent() {
        DateWindows.Window two = new DateWindows.Window(ANCHOR, ANCHOR.plusDays(2));
        DateWindows.Window inner = DateWindows.strictlyInside(new SplitMix64(1), two);
        assertThat(inner).isEqualTo(new DateWindows.Window(ANCHOR.plusDays(1), ANCHOR.plusDays(1)));
        assertThatThrownBy(() -> DateWindows.strictlyInside(new SplitMix64(1),
                new DateWindows.Window(ANCHOR, ANCHOR.plusDays(1))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DateWindows.consecutive(two, 2)).isInstanceOf(IllegalArgumentException.class);
        assertThat(DateWindows.consecutive(two, 0)).isEmpty();
    }

    @Test
    @DisplayName("the wire format is the one probe 43 sent and read back: uuuu-MM-dd")
    void wire() {
        assertThat(DateWindows.wire(LocalDate.of(2027, 2, 1))).isEqualTo("2027-02-01");
    }
}
